import { z } from 'zod';
import { type Album, type AlbumState, type Device, type Inventory, type Message, type PhotoInfo, activeIds, purgedIds, SHARED_DELETE_CAPABILITY, hashSchema, idSchema, inventorySchema, messageSchema } from './models';
import { concat, decode, encode, equalHex, hash, importKey, open, proof, randomHex, seal, sessionKey } from './crypto';
import { type Transport, readFrame, writeFrame } from './transport';

export interface Repository {
  readonly device: Device;
  album(id: string): Album | undefined;
  inventory(albumId: string): Promise<Inventory>;
  mergeInventory(inventory: Inventory): Promise<AlbumState>;
  hasPhoto(id: string): Promise<boolean>;
  hasSharedPhoto?(albumId: string, id: string): Promise<boolean>;
  readPhoto(id: string): Promise<Uint8Array>;
  savePhoto(info: PhotoInfo, bytes: Uint8Array, peer: Device): Promise<void>;
  saveSharedPhoto?(albumId: string, info: PhotoInfo, bytes: Uint8Array, peer: Device): Promise<void>;
  recordCopy(id: string, peer: Device): Promise<void>;
  recordCopies?(ids: string[], peer: Device): Promise<void>;
}
export type Progress = { message: string; sent: number; received: number; bytesSent: number; bytesReceived: number; plannedBytes?: number };
const nonceSchema = z.string().regex(/^[a-f0-9]{32}$/);
const helloSchema = z.object({ version: z.literal(1), albumId: idSchema, nonce: nonceSchema });
const challengeSchema = z.object({ nonce: nonceSchema, proof: hashSchema });
const photoChunkBytes = 65536 - 4 - 16 - 1; // frame length, GCM tag, record type

// Wire-compatible with the native Kotlin and Swift PeerSession implementations.
export class PeerSession {
  private sendKey!: CryptoKey;
  private receiveKey!: CryptoKey;
  private sendSequence = 0n;
  private receiveSequence = 0n;
  private progress: Progress = { message: 'Authenticating with your peer…', sent: 0, received: 0, bytesSent: 0, bytesReceived: 0 };
  private lastProgress = 0;
  constructor(private transport: Transport, private repository: Repository, private onProgress: (progress: Progress) => void) {}
  async connect(albumId: string): Promise<void> {
    const album = this.getAlbum(albumId); const clientNonce = randomHex(16);
    await this.writeJson({ version: 1, albumId, nonce: clientNonce });
    const challenge = challengeSchema.parse(await this.readJson());
    if (!equalHex(challenge.proof, await proof(album.secret, 'server', albumId, clientNonce, challenge.nonce))) throw new Error('This peer has a different album invitation');
    await this.writeJson({ proof: await proof(album.secret, 'client', albumId, clientNonce, challenge.nonce) });
    await this.keys(album.secret, clientNonce, challenge.nonce, true);
    const local = await this.repository.inventory(albumId);
    await this.send({ type: 'inventory', inventory: local });
    const remote = await this.expectInventory(albumId);
    const merged = await this.repository.mergeInventory(remote);
    this.planTransfer(local, remote, merged);
    await this.pull(remote, merged);
    await this.send({ type: 'turn' });
    await this.serve(local, remote.device, 'done');
    await this.send({ type: 'done' });
    this.emit(`Up to date with ${remote.device.name}`);
  }
  async accept(expectedAlbumId: string): Promise<void> {
    const hello = helloSchema.parse(await this.readJson());
    if (hello.albumId !== expectedAlbumId) throw new Error('The relay connected a different album');
    const album = this.getAlbum(hello.albumId); const serverNonce = randomHex(16);
    await this.writeJson({ nonce: serverNonce, proof: await proof(album.secret, 'server', hello.albumId, hello.nonce, serverNonce) });
    const response = z.object({ proof: hashSchema }).parse(await this.readJson());
    if (!equalHex(response.proof, await proof(album.secret, 'client', hello.albumId, hello.nonce, serverNonce))) throw new Error('Album authentication failed');
    await this.keys(album.secret, hello.nonce, serverNonce, false);
    const remote = await this.expectInventory(hello.albumId);
    const merged = await this.repository.mergeInventory(remote);
    const local = await this.repository.inventory(hello.albumId);
    this.planTransfer(local, remote, merged);
    await this.send({ type: 'inventory', inventory: local });
    await this.serve(local, remote.device, 'turn');
    await this.pull(remote, merged);
    await this.send({ type: 'done' });
    if ((await this.readMessage()).type !== 'done') throw new Error('Unexpected sync completion');
    this.emit(`Up to date with ${remote.device.name}`);
  }
  private getAlbum(id: string): Album { const album = this.repository.album(id); if (!album) throw new Error('Join this album first'); return album; }
  private async keys(secret: string, clientNonce: string, serverNonce: string, client: boolean): Promise<void> {
    [this.sendKey, this.receiveKey] = await Promise.all([
      sessionKey(secret, clientNonce, serverNonce, client ? 'client-to-server' : 'server-to-client').then(importKey),
      sessionKey(secret, clientNonce, serverNonce, client ? 'server-to-client' : 'client-to-server').then(importKey),
    ]);
  }
  private async expectInventory(albumId: string): Promise<Inventory> {
    const message = await this.readMessage();
    if (message.type !== 'inventory') throw new Error('Expected an album inventory');
    const inventory = inventorySchema.parse(message.inventory);
    if (inventory.album.id !== albumId || inventory.device.id === this.repository.device.id) throw new Error('This peer is not a different device in this album');
    if (!inventory.capabilities?.includes(SHARED_DELETE_CAPABILITY) && (purgedIds(inventory.album).length || purgedIds(this.getAlbum(albumId).state).length)) throw new Error('Update the other device to support shared deletions');
    return inventory;
  }
  private planTransfer(local: Inventory, remote: Inventory, merged: AlbumState): void {
    const active = new Set(activeIds(merged));
    const localIds = new Set(local.photos.map(photo => photo.id));
    const remoteIds = new Set(remote.photos.map(photo => photo.id));
    const missingBytes = (photos: PhotoInfo[], existing: Set<string>) => photos.reduce((sum, photo) =>
      sum + (active.has(photo.id) && !existing.has(photo.id) ? photo.size : 0), 0);
    this.progress.plannedBytes = missingBytes(local.photos, remoteIds) + missingBytes(remote.photos, localIds);
    this.emit('Compared album inventories');
  }
  private async pull(remote: Inventory, merged: AlbumState): Promise<void> {
    const active = new Set(activeIds(merged));
    const observed: string[] = [];
    for (const info of remote.photos.filter(photo => active.has(photo.id))) {
      if (this.repository.album(remote.album.id)?.state.entries[info.id]?.purged) continue;
      if (await (this.repository.hasSharedPhoto?.(remote.album.id, info.id) ?? this.repository.hasPhoto(info.id))) { observed.push(info.id); continue; }
      this.emit(`Receiving ${info.fileName}`);
      await this.send({ type: 'get', id: info.id });
      const start = await this.readMessage(); if (start.type !== 'start' || start.id !== info.id) throw new Error('Unexpected photo transfer');
      const bytes = new Uint8Array(info.size); let offset = 0;
      while (offset < bytes.length) {
        const chunk = await this.readEncrypted(65553);
        if (chunk[0] !== 2 || chunk.length <= 1 || offset + chunk.length - 1 > bytes.length) throw new Error('Invalid photo chunk');
        bytes.set(chunk.subarray(1), offset); offset += chunk.length - 1;
        this.progress.bytesReceived += chunk.length - 1; this.emit();
      }
      const end = await this.readMessage(); if (end.type !== 'end' || end.id !== info.id || await hash(bytes) !== info.id) throw new Error('Photo integrity check failed');
      if (this.repository.saveSharedPhoto) await this.repository.saveSharedPhoto(remote.album.id, info, bytes, remote.device);
      else { if (this.repository.album(remote.album.id)?.state.entries[info.id]?.purged) throw new Error('This item was deleted for everyone'); await this.repository.savePhoto(info, bytes, remote.device); }
      this.progress.received++; this.emit(`Saved ${info.fileName} on this laptop`);
      await this.send({ type: 'ack', id: info.id });
    }
    // Existing-copy observations need no transfer ACK. Commit them together so
    // an up-to-date large album doesn't rewrite the entire catalog per photo.
    if (this.repository.recordCopies) await this.repository.recordCopies(observed, remote.device);
    else for (const id of observed) await this.repository.recordCopy(id, remote.device);
  }
  private async serve(local: Inventory, peer: Device, terminal: 'turn' | 'done'): Promise<void> {
    const available = new Map(local.photos.map(photo => [photo.id, photo])); const served = new Set<string>();
    while (true) {
      const request = await this.readMessage();
      if (request.type === terminal) return;
      if (request.type !== 'get') throw new Error('Unexpected transfer request');
      const info = available.get(request.id);
      if (!info || served.has(info.id) || !this.repository.album(local.album.id)?.state.entries[info.id]?.present) throw new Error('Peer requested a photo outside this album');
      served.add(info.id); const bytes = await this.repository.readPhoto(info.id);
      if (bytes.length !== info.size || await hash(bytes) !== info.id) throw new Error('A local original is damaged. Reimport it before syncing.');
      this.emit(`Sending ${info.fileName}`);
      await this.send({ type: 'start', id: info.id });
      for (let offset = 0; offset < bytes.length; offset += photoChunkBytes) {
        if (!this.repository.album(local.album.id) || this.repository.album(local.album.id)?.state.entries[info.id]?.purged) throw new Error('This item was deleted from the shared album');
        const chunk = bytes.subarray(offset, offset + photoChunkBytes);
        await this.writeEncrypted(concat(new Uint8Array([2]), chunk)); this.progress.bytesSent += chunk.length; this.emit();
      }
      await this.send({ type: 'end', id: info.id });
      const ack = await this.readMessage(); if (ack.type !== 'ack' || ack.id !== info.id) throw new Error('Peer did not confirm the saved photo');
      await this.repository.recordCopy(info.id, peer); this.progress.sent++; this.emit(`Sent ${info.fileName}`);
    }
  }
  private emit(message?: string): void {
    if (message) this.progress.message = message;
    if (message || Date.now() - this.lastProgress > 80) { this.lastProgress = Date.now(); this.onProgress({ ...this.progress }); }
  }
  private async send(message: Message): Promise<void> { await this.writeEncrypted(concat(new Uint8Array([1]), encode(JSON.stringify(message)))); }
  private async readMessage(): Promise<Message> { const bytes = await this.readEncrypted(); if (bytes[0] !== 1) throw new Error('Expected a control message'); return messageSchema.parse(JSON.parse(decode(bytes.subarray(1)))); }
  private async writeEncrypted(bytes: Uint8Array): Promise<void> { await writeFrame(this.transport, await seal(this.sendKey, this.sendSequence++, bytes)); }
  private async readEncrypted(max?: number): Promise<Uint8Array> { return open(this.receiveKey, this.receiveSequence++, await readFrame(this.transport, max)); }
  private async writeJson(value: unknown): Promise<void> { await writeFrame(this.transport, encode(JSON.stringify(value))); }
  private async readJson(): Promise<unknown> { return JSON.parse(decode(await readFrame(this.transport, 4096))); }
}
