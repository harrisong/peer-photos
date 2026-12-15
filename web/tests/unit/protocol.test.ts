import { describe, expect, test } from 'vitest';
import { equalHex, hash, hex, importKey, open, proof, room, seal, sessionKey, unhex } from '../../src/core/crypto';
import { invitationLink, parseInvitation } from '../../src/core/invitations';
import { activeIds, inventorySchema, mergeAlbum, nextRevision, type Album, type AlbumState, type Device, type Inventory, type PhotoInfo } from '../../src/core/models';
import { PeerSession, type Repository } from '../../src/core/session';
import { readFrame, type Transport } from '../../src/core/transport';

const secret = '00'.repeat(31) + '01';
const base: AlbumState = { id: 'album-fixture-0001', title: 'Summer ☀️', description: '', createdAt: 1700000000000, revision: { counter: 1, actor: 'device-aaaaaaaa' }, entries: {} };

describe('native protocol compatibility', () => {
  test('matches Kotlin, CryptoKit, and independently generated Python crypto vectors', async () => {
    const clientNonce = '11'.repeat(16); const serverNonce = '22'.repeat(16);
    const bytes = await sessionKey(secret, clientNonce, serverNonce, 'client-to-server');
    expect(hex(bytes)).toBe('c02de53c7789f62c198191d469e3d54d6bae92ff630f4c26608b784e933b8ddb');
    expect(await proof(secret, 'server', base.id, clientNonce, serverNonce)).toBe('426dab36ded0c6bdaab93d0ee987431df895f5cfcc2ed920b52b8f8142fd9eb1');
    expect(await room(secret, base.id)).toBe('61d9f04dcf917993e8cc7c7f5b2bb7b0070195a1ff39779e0c2222bf97799a81');
    const key = await importKey(bytes); const plain = unhex('017b2274797065223a22646f6e65227d'); const sealed = await seal(key, 0n, plain);
    expect(hex(sealed)).toBe('8c6df8b3e9d512b5a7d9ba9311f62bffe8371b6909e08784ae10f205514b8b74');
    expect(await open(key, 0n, sealed)).toEqual(plain);
    await expect(open(key, 1n, sealed)).rejects.toThrow('verification failed');
    sealed[3] = sealed[3]! ^ 1;
    await expect(open(key, 0n, sealed)).rejects.toThrow('verification failed');
    expect(equalHex('00', '0000')).toBe(false);
  });

  test('opens native and HTTPS invitations and rejects unrelated schemes', () => {
    const album: Album = { state: base, secret, peers: {}, relay: { url: 'wss://relay.example.com/ws', accessToken: 'test-relay-access-token' } };
    const link = invitationLink(album);
    expect(parseInvitation(link).album).toEqual(base);
    expect(() => parseInvitation(link.replace('peerphotos:', 'unknownphotos:'))).toThrow();
    expect(parseInvitation(invitationLink(album, 'https://example.com/peer-photos/')).relay).toEqual(album.relay);
    expect(() => parseInvitation('https://example.com/#invite=invalid')).toThrow();
    expect(() => parseInvitation('peerphotos://join?invite=' + 'a'.repeat(10000))).toThrow();
  });

  test('concurrent rename and offline removal converge without resurrection', () => {
    const id = 'ab'.repeat(32);
    const added: AlbumState = { ...base, entries: { [id]: { present: true, revision: { counter: 2, actor: 'device-aaaaaaaa' } } } };
    const removed: AlbumState = { ...added, entries: { [id]: { present: false, revision: { counter: 3, actor: 'device-bbbbbbbb' } } } };
    const renamed: AlbumState = { ...added, title: 'New title', revision: { counter: 3, actor: 'device-aaaaaaaa' } };
    expect(mergeAlbum(removed, renamed)).toEqual(mergeAlbum(renamed, removed));
    expect(mergeAlbum(mergeAlbum(added, removed), added).entries[id]?.present).toBe(false);
    expect(mergeAlbum(removed, renamed).title).toBe('New title');
  });

  test('a permanent purge dominates later offline adds in every merge order', () => {
    const id = 'ab'.repeat(32);
    const purge: AlbumState = { ...base, entries: { [id]: { present: false, purged: true, revision: { counter: 2, actor: 'device-aaaaaaaa' } } } };
    const stale: AlbumState = { ...base, entries: { [id]: { present: true, revision: { counter: 999, actor: 'device-bbbbbbbb' } } } };
    expect(mergeAlbum(purge, stale)).toEqual(mergeAlbum(stale, purge));
    expect(mergeAlbum(mergeAlbum(purge, stale), stale)).toEqual(purge);
    expect(activeIds(mergeAlbum(purge, stale))).toEqual([]);
    expect(() => inventorySchema.parse({ device: { id: 'device-aaaaaaaa', name: 'A' }, album: { ...purge, entries: { [id]: { ...purge.entries[id], present: true } } }, photos: [] })).toThrow();
  });

  test('an album with purges cannot complete sync with an older client', async () => {
    const a = new MemoryRepository('device-aaaaaaaa'); const b = new MemoryRepository('device-bbbbbbbb');
    const id = await a.add(new Uint8Array([2, 3, 5]));
    a.value.state.entries[id] = { present: false, purged: true, revision: nextRevision(a.value.state, a.device.id) };
    expect((await exchange(a, b)).every(result => result.status === 'rejected')).toBe(true);
    expect(b.received).toBe(0);
  });

  test('rejects unsafe identifiers, duplicate/out-of-album entries and oversized frames', async () => {
    const info: PhotoInfo = { id: 'ab'.repeat(32), fileName: 'test.jpg', mimeType: 'image/jpeg', width: 1, height: 1, size: 3, takenAt: 1700000000000, caption: '' };
    expect(() => inventorySchema.parse({ device: { id: '__proto__', name: 'Peer' }, album: base, photos: [] })).toThrow();
    expect(() => inventorySchema.parse({ device: { id: 'device-aaaaaaaa', name: 'Peer' }, album: base, photos: [info] })).toThrow();
    const transport: Transport = { read: async () => new Uint8Array([255, 255, 255, 255]), write: async () => {} };
    await expect(readFrame(transport)).rejects.toThrow('invalid frame');
  });

  test('transfers both ways, scopes albums, and skips committed originals on reconnect', async () => {
    const a = new MemoryRepository('device-aaaaaaaa'); const b = new MemoryRepository('device-bbbbbbbb');
    const one = await a.add(new Uint8Array(180003).fill(15)); const two = await b.add(new Uint8Array(130071).fill(23));
    const hidden = await a.add(new Uint8Array([4, 5, 6]), false);
    expect((await exchange(a, b)).every(result => result.status === 'fulfilled')).toBe(true);
    expect(await b.hasPhoto(one)).toBe(true); expect(await a.hasPhoto(two)).toBe(true); expect(await b.hasPhoto(hidden)).toBe(false);
    expect(b.originals.get(one)).toEqual(a.originals.get(one)); expect(a.received).toBe(1); expect(b.received).toBe(1);
    await exchange(a, b); expect(a.received).toBe(1); expect(b.received).toBe(1);
  });

  test('a failed durable save never acknowledges a copy and is retried', async () => {
    const a = new MemoryRepository('device-aaaaaaaa'); const b = new MemoryRepository('device-bbbbbbbb');
    const id = await a.add(new Uint8Array(150001).fill(19)); b.failSave = true;
    expect((await exchange(a, b)).some(result => result.status === 'rejected')).toBe(true);
    expect(a.copies.has(id)).toBe(false); expect(await b.hasPhoto(id)).toBe(false);
    b.failSave = false; await exchange(a, b);
    expect(a.copies.has(id)).toBe(true); expect(await b.hasPhoto(id)).toBe(true);
  });

  test('rejects the wrong album capability before revealing inventories', async () => {
    const a = new MemoryRepository('device-aaaaaaaa'); const b = new MemoryRepository('device-bbbbbbbb'); b.value.secret = 'ab'.repeat(32);
    expect((await exchange(a, b)).every(result => result.status === 'rejected')).toBe(true);
    expect(a.merges).toBe(0); expect(b.merges).toBe(0);
  });

  test('the relay cannot route a responder into a different selected album', async () => {
    const a = new MemoryRepository('device-aaaaaaaa'); const b = new MemoryRepository('device-bbbbbbbb');
    expect((await exchange(a, b, 'album-not-selected')).every(result => result.status === 'rejected')).toBe(true);
    expect(a.merges).toBe(0); expect(b.merges).toBe(0);
  });
});

class Pipe {
  bytes: number[] = []; closed = false; waiting?: { count: number; resolve: (bytes: Uint8Array) => void; reject: (error: Error) => void };
  async read(count: number): Promise<Uint8Array> {
    if (this.bytes.length >= count) return Uint8Array.from(this.bytes.splice(0, count));
    if (this.closed) throw new Error('Closed');
    return new Promise((resolve, reject) => { this.waiting = { count, resolve, reject }; });
  }
  write(bytes: Uint8Array): void {
    if (this.closed) throw new Error('Closed');
    for (const byte of bytes) this.bytes.push(byte);
    if (this.waiting && this.bytes.length >= this.waiting.count) { const pending = this.waiting; this.waiting = undefined; pending.resolve(Uint8Array.from(this.bytes.splice(0, pending.count))); }
  }
  close(): void { this.closed = true; this.waiting?.reject(new Error('Closed')); this.waiting = undefined; }
}
async function exchange(a: MemoryRepository, b: MemoryRepository, expected = base.id) {
  const ab = new Pipe(); const ba = new Pipe();
  const client: Transport = { read: count => ba.read(count), write: async bytes => ab.write(bytes) };
  const server: Transport = { read: count => ab.read(count), write: async bytes => ba.write(bytes) };
  const wrap = (promise: Promise<void>) => promise.catch(error => { ab.close(); ba.close(); throw error; });
  return Promise.allSettled([wrap(new PeerSession(client, a, () => {}).connect(base.id)), wrap(new PeerSession(server, b, () => {}).accept(expected))]);
}
class MemoryRepository implements Repository {
  device: Device; value: Album = { state: structuredClone(base), secret, peers: {} };
  originals = new Map<string, Uint8Array>(); metadata = new Map<string, PhotoInfo>(); copies = new Set<string>(); received = 0; merges = 0; failSave = false;
  constructor(id: string) { this.device = { id, name: id }; }
  async add(bytes: Uint8Array, shared = true): Promise<string> {
    const id = await hash(bytes); this.originals.set(id, bytes);
    this.metadata.set(id, { id, fileName: 'test.jpg', mimeType: 'image/jpeg', width: 10, height: 10, size: bytes.length, takenAt: 1700000000000, caption: '' });
    if (shared) this.value.state.entries[id] = { present: true, revision: nextRevision(this.value.state, this.device.id) };
    return id;
  }
  album(id: string): Album | undefined { return id === this.value.state.id ? this.value : undefined; }
  async inventory(): Promise<Inventory> { const active = activeIds(this.value.state); return { device: this.device, album: structuredClone(this.value.state), photos: [...this.metadata.values()].filter(photo => active.includes(photo.id)) }; }
  async mergeInventory(inventory: Inventory): Promise<AlbumState> { this.merges++; this.value.state = mergeAlbum(this.value.state, inventory.album); return this.value.state; }
  async hasPhoto(id: string): Promise<boolean> { return this.originals.has(id); }
  async readPhoto(id: string): Promise<Uint8Array> { return this.originals.get(id)!; }
  async savePhoto(info: PhotoInfo, bytes: Uint8Array): Promise<void> { if (this.failSave) throw new Error('Disk full'); expect(await hash(bytes)).toBe(info.id); this.originals.set(info.id, bytes); this.metadata.set(info.id, info); this.received++; }
  async recordCopy(id: string): Promise<void> { this.copies.add(id); }
}
