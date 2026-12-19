import { openDB, type DBSchema, type IDBPDatabase, type IDBPTransaction } from 'idb';
import * as exifr from 'exifr';
import { activeIds, deviceSchema, limited, managedSchema, MAX_ALBUM_ITEMS, MAX_PHOTO_BYTES, mergeAlbum, nextRevision, photoInfoSchema, relaySchema, type Album, type AlbumState, type Catalog, type Device, type Inventory, type Invitation, type Photo, type PhotoInfo, type RelayConfig, type ManagedConfig } from '../core/models';
import { hash, randomHex } from '../core/crypto';
import type { Repository } from '../core/session';
import type { ManagedConfigInput } from '../core/models';
import { purgedIds, SHARED_DELETE_CAPABILITY, trysteroSchema, type TrysteroConfig, type MediaInsights } from '../core/models';
import * as People from '../core/people';
import { cameraFilenameDate, embeddedDate, imageDate } from './capture-date';

type StoredMedia = Blob | { bytes: ArrayBuffer; type: string };

interface VaultDB extends DBSchema {
  state: { key: string; value: Catalog | number };
  originals: { key: string; value: StoredMedia };
  thumbnails: { key: string; value: StoredMedia };
}
type WriteTransaction = IDBPTransaction<VaultDB, ['state', 'originals', 'thumbnails'], 'readwrite'>;
export type LibrarySnapshot = { catalog: Catalog; revision: number };

export class BrowserLibrary implements Repository {
  private state: LibrarySnapshot;
  private pending = Promise.resolve();
  private useBufferStorage = false;
  private listeners = new Set<() => void>();
  private urls = new Map<string, string>();
  private channel?: BroadcastChannel;
  private constructor(private db: IDBPDatabase<VaultDB>, catalog: Catalog, revision: number) {
    this.state = { catalog, revision };
    if ('BroadcastChannel' in globalThis) {
      this.channel = new BroadcastChannel('peerphotos-library-changes');
      this.channel.onmessage = () => { void this.refresh(); };
    }
  }
  static async open(): Promise<BrowserLibrary> {
    if (!globalThis.isSecureContext || !crypto?.subtle) throw new Error('Open PeerPhotos over HTTPS or localhost to use local storage and encrypted sync.');
    // Gate old, already-open app tabs: their membership writer does not preserve purges.
    // Keep the database name and original stores, upgrading the connection version in place.
    let connection: IDBPDatabase<VaultDB> | undefined; let blocked = false;
    const db = await new Promise<IDBPDatabase<VaultDB>>((resolve, reject) => {
      void openDB<VaultDB>('peerphotos-browser-v1', 4, {
        upgrade(db, oldVersion) { if (oldVersion < 1) { db.createObjectStore('state'); db.createObjectStore('originals'); db.createObjectStore('thumbnails'); } },
        blocked() { blocked = true; reject(new Error('Close other PeerPhotos tabs, then tap Try again to upgrade your library.')); },
        blocking() { connection?.close(); },
      }).then(opened => { connection = opened; if (blocked) opened.close(); else resolve(opened); }, reject);
    });
    const tx = db.transaction('state', 'readwrite');
    let catalog = await tx.store.get('catalog') as Catalog | undefined;
    if (!catalog) {
      catalog = { version: 4, device: { id: crypto.randomUUID(), name: 'My laptop' }, albums: {}, photos: {}, people: {} };
      await tx.store.put(catalog, 'catalog'); await tx.store.put(0, 'revision');
    }
    if (![1, 2, 3, 4].includes(catalog.version)) { tx.abort(); throw new Error('This library needs a newer PeerPhotos version.'); }
    deviceSchema.parse(catalog.device);
    let revision = (await tx.store.get('revision') as number | undefined) ?? 0;
    // Retire the old opt-out. Configured albums always sync while foregrounded.
    let migrated = catalog.version < 4;
    if (catalog.version < 3) {
      for (const album of Object.values(catalog.albums)) if (!album.trystero && !album.relay && !album.webrtc?.localOnly) { album.trystero = trysteroFrom(album.webrtc); album.webrtc = null; }
      if (catalog.internet?.webrtc && !catalog.internet.webrtc.localOnly) catalog.internet = { trystero: trysteroFrom(catalog.internet.webrtc) };
    }
    catalog.version = 4; catalog.people ??= {};
    for (const album of Object.values(catalog.albums)) {
      if ('autoSync' in album) { delete (album as typeof album & { autoSync?: unknown }).autoSync; migrated = true; }
    }
    for (const [id, photo] of Object.entries(catalog.photos)) if (!photo.sharedWith) {
      photo.sharedWith = Object.values(catalog.albums).filter(album => !!album.state.entries[id]).map(album => album.state.id);
      photo.retained = !Object.values(catalog.albums).some(album => album.state.entries[id]?.present);
      migrated = true;
    }
    if (migrated) { revision++; await tx.store.put(catalog, 'catalog'); await tx.store.put(revision, 'revision'); }
    await tx.done;
    const library = new BrowserLibrary(db, catalog, revision);
    await library.repairImportedDates();
    return library;
  }
  get device(): Device { return this.state.catalog.device; }
  get catalog(): Catalog { return this.state.catalog; }
  getSnapshot = (): LibrarySnapshot => this.state;
  subscribe = (callback: () => void): (() => void) => { this.listeners.add(callback); return () => { this.listeners.delete(callback); }; };
  private publish(catalog: Catalog, revision: number): void {
    if (revision < this.state.revision) return;
    this.revokeUrls(Object.keys(this.catalog.photos).filter(id => !catalog.photos[id]));
    this.state = { catalog, revision }; this.listeners.forEach(callback => callback());
  }
  private async refresh(): Promise<void> {
    const tx = this.db.transaction('state');
    const [catalog, revision] = await Promise.all([tx.store.get('catalog'), tx.store.get('revision')]);
    await tx.done;
    if (catalog && typeof catalog !== 'number') this.publish(catalog, typeof revision === 'number' ? revision : 0);
  }
  // Read the latest catalog inside the same transaction as every mutation.
  // IndexedDB serializes it across tabs, so stale UI snapshots cannot overwrite
  // another tab's albums, files, or preferences.
  private mutate(edit: (draft: Catalog) => void, write?: (tx: WriteTransaction) => Promise<unknown>): Promise<void> {
    const task = this.pending.then(async () => {
      const tx = this.db.transaction(['state', 'originals', 'thumbnails'], 'readwrite', { durability: 'strict' });
      void tx.done.catch(() => {});
      try {
        const draft = await tx.objectStore('state').get('catalog') as Catalog;
        const revision = Number(await tx.objectStore('state').get('revision') ?? 0) + 1;
        edit(draft);
        People.prunePeople(draft);
        if (write) await write(tx);
        await tx.objectStore('state').put(draft, 'catalog'); await tx.objectStore('state').put(revision, 'revision');
        await tx.done;
        this.publish(draft, revision); this.channel?.postMessage({ revision });
      } catch (error) {
        try { tx.abort(); } catch { /* Already aborted/committed. */ }
        if (error instanceof DOMException && error.name === 'QuotaExceededError') throw new Error('Browser storage is full. Free space before retrying this transfer.');
        throw error;
      }
    });
    this.pending = task.catch(() => {});
    return task;
  }
  album(id: string): Album | undefined { return this.catalog.albums[id]; }
  async inventory(albumId: string): Promise<Inventory> {
    const tx = this.db.transaction(['state', 'originals']);
    const state = tx.objectStore('state');
    const [catalog, revision] = await Promise.all([state.get('catalog'), state.get('revision')]);
    if (!catalog || typeof catalog === 'number' || !catalog.albums[albumId]) throw new Error('Join this album first');
    const album = catalog.albums[albumId];
    const candidates = activeIds(album.state).flatMap(id => {
      const photo = catalog.photos[id];
      return photo?.sharedWith?.includes(albumId) && photo.trashedAt === null ? [photo.info] : [];
    });
    // Key-only reads share one snapshot with membership; never load original blobs to inventory an album.
    const originals = tx.objectStore('originals');
    const present = await Promise.all(candidates.map(info => originals.getKey(info.id)));
    await tx.done;
    this.publish(catalog, typeof revision === 'number' ? revision : 0);
    return { device: catalog.device, album: album.state, photos: candidates.filter((_, i) => present[i] !== undefined), capabilities: [SHARED_DELETE_CAPABILITY] };
  }
  async mergeInventory(inventory: Inventory): Promise<AlbumState> {
    let merged!: AlbumState;
    let removed: string[] = [];
    await this.mutate(draft => {
      const local = draft.albums[inventory.album.id]; if (!local) throw new Error('Join this album first');
      const oldPurges = new Set(purgedIds(local.state));
      merged = mergeAlbum(local.state, inventory.album); local.state = merged;
      local.peers[inventory.device.id] = { name: inventory.device.name, lastSeen: Date.now() };
      // A phone can repair its gallery dates after this browser already has the
      // bytes. No file transfer occurs on that sync, so reconcile the inventory.
      const active = new Set(activeIds(merged));
      for (const remote of inventory.photos) {
        const photo = draft.photos[remote.id];
        if (!photo?.sharedWith?.includes(local.state.id) || !active.has(remote.id)) continue;
        const uncertain = photo.dateSource === 'file' || (!photo.dateSource &&
          (photo.copies[inventory.device.id] || Math.abs(photo.importedAt - photo.info.takenAt) <= 300_000));
        if (uncertain && remote.takenAt > 0 && remote.takenAt < photo.info.takenAt) photo.info.takenAt = remote.takenAt;
      }
      removed = applyPurges(draft, local.state.id, purgedIds(merged).filter(id => !oldPurges.has(id)), false);
    }, async tx => { for (const id of removed) { await tx.objectStore('originals').delete(id); await tx.objectStore('thumbnails').delete(id); } });
    this.revokeUrls(removed);
    return merged;
  }
  async hasPhoto(id: string): Promise<boolean> { return !!this.catalog.photos[id] && !!await this.db.count('originals', id); }
  async hasSharedPhoto(albumId: string, id: string): Promise<boolean> { return !!this.catalog.photos[id]?.sharedWith?.includes(albumId) && await this.hasPhoto(id); }
  private async readBlob(store: 'originals' | 'thumbnails', id: string): Promise<Blob | undefined> {
    const stored = await this.db.get(store, id);
    return !stored || stored instanceof Blob ? stored : new Blob([stored.bytes], { type: stored.type });
  }
  private async storeMedia(id: string, blob: Blob, thumb: Blob | undefined, edit: (draft: Catalog) => void): Promise<void> {
    const write = async (original: StoredMedia, thumbnail?: StoredMedia) => this.mutate(edit, async tx => {
      await tx.objectStore('originals').put(original, id);
      if (thumbnail) await tx.objectStore('thumbnails').put(thumbnail, id);
    });
    if (!this.useBufferStorage) {
      try { await write(blob, thumb); return; }
      catch (error) {
        // WebKit ephemeral stores support binary buffers but can reject Blob records.
        if (!(error instanceof Error) || !error.message.includes('Error preparing Blob/File data')) throw error;
        this.useBufferStorage = true;
      }
    }
    await write({ bytes: await blob.arrayBuffer(), type: blob.type }, thumb && { bytes: await thumb.arrayBuffer(), type: thumb.type });
  }
  async readPhoto(id: string): Promise<Uint8Array> { const blob = await this.readBlob('originals', id); if (!blob) throw new Error('An original is missing. Sync with another member to restore it.'); return new Uint8Array(await blob.arrayBuffer()); }
  async imageForTagging(id: string): Promise<Blob | undefined> {
    return (await this.readBlob('thumbnails', id)) ?? this.readBlob('originals', id);
  }
  async savePhoto(info: PhotoInfo, bytes: Uint8Array, peer: Device): Promise<void> { await this.storePhoto(info, bytes, peer); }
  async saveSharedPhoto(albumId: string, info: PhotoInfo, bytes: Uint8Array, peer: Device): Promise<void> { await this.storePhoto(info, bytes, peer, albumId); }
  private async storePhoto(info: PhotoInfo, bytes: Uint8Array, peer: Device, albumId?: string): Promise<void> {
    photoInfoSchema.parse(info); deviceSchema.parse(peer);
    if (bytes.length !== info.size || await hash(bytes) !== info.id) throw new Error('Photo integrity check failed');
    const blob = new Blob([Uint8Array.from(bytes)], { type: info.mimeType });
    const thumb = await makeThumbnail(blob, info.width, info.height);
    await this.storeMedia(info.id, blob, thumb, draft => {
      if (albumId && (!draft.albums[albumId] || draft.albums[albumId].state.entries[info.id]?.purged)) throw new Error('This item was deleted from the shared album');
      const photo = draft.photos[info.id] ?? freshPhoto(info);
      photo.sharedWith = [...new Set([...(photo.sharedWith ?? []), ...(albumId ? [albumId] : [])])];
      photo.retained = photo.retained || !albumId;
      if (peer.id !== draft.device.id) photo.copies[peer.id] = { name: peer.name, lastSeen: Date.now() };
      draft.photos[info.id] = photo;
    });
  }
  async recordCopy(id: string, peer: Device): Promise<void> {
    await this.recordCopies([id], peer);
  }
  async recordCopies(ids: string[], peer: Device): Promise<void> {
    if (!ids.length) return;
    await this.mutate(draft => { for (const id of ids) { const photo = draft.photos[id]; if (photo) photo.copies[peer.id] = { name: peer.name, lastSeen: Date.now() }; } });
  }
  async createAlbum(title: string, ids: string[] = []): Promise<string> {
    const id = crypto.randomUUID(); const secret = randomHex();
    await this.mutate(draft => {
      if (!title.trim()) throw new Error('Give the album a name');
      draft.albums[id] = { state: { id, title: limited(title.trim(), 120), description: '', createdAt: Date.now(), revision: { counter: 1, actor: draft.device.id }, entries: {} }, secret, peers: {}, relay: draft.internet?.relay, webrtc: draft.internet?.webrtc, trystero: draft.internet?.trystero ?? (!draft.internet?.relay && !draft.internet?.webrtc ? trysteroSchema.parse({}) : null) };
      if (ids.length) setMembership(draft, id, ids, true);
    });
    return id;
  }
  async join(invitation: Invitation): Promise<string> {
    await this.mutate(draft => {
      const old = draft.albums[invitation.album.id];
      if (old && old.secret !== invitation.secret) throw new Error('This invitation conflicts with your existing album');
      draft.albums[invitation.album.id] = old ? { ...old,
        relay: invitation.webrtc || invitation.trystero ? null : invitation.relay ?? old.relay,
        webrtc: invitation.relay || invitation.trystero ? null : invitation.webrtc ?? old.webrtc,
        trystero: invitation.relay || invitation.webrtc ? null : invitation.trystero ?? old.trystero,
      } : { state: invitation.album, secret: invitation.secret, peers: {}, relay: invitation.relay, webrtc: invitation.webrtc, trystero: invitation.trystero ?? (!invitation.relay && !invitation.webrtc ? trysteroSchema.parse({}) : null) };
    });
    return invitation.album.id;
  }
  async editAlbum(id: string, title: string, description: string): Promise<void> {
    await this.mutate(draft => {
      const album = draft.albums[id]; if (!album || !title.trim()) throw new Error('Give the album a name');
      album.state = { ...album.state, title: limited(title.trim(), 120), description: limited(description, 1000), revision: nextRevision(album.state, draft.device.id) };
    });
  }
  async setRelay(albumId: string | undefined, config: RelayConfig | null, useForNewAlbums = false): Promise<void> {
    if (config) relaySchema.parse(config);
    await this.mutate(draft => { if (albumId) { const album = draft.albums[albumId]; if (!album) throw new Error('Album not found'); album.relay = config; album.webrtc = null; album.trystero = null; } if (!albumId || useForNewAlbums) draft.internet = config ? { relay: config } : null; });
    }
  async setManaged(albumId: string | undefined, value: ManagedConfigInput, useForNewAlbums = false): Promise<void> {
    const config = managedSchema.parse(value);
    await this.mutate(draft => { if (albumId) { const album = draft.albums[albumId]; if (!album) throw new Error('Album not found'); album.webrtc = config; album.relay = null; album.trystero = null; } if (!albumId || useForNewAlbums) draft.internet = { webrtc: config }; });
    }
  async setTrystero(albumId: string | undefined, value: TrysteroConfig, useForNewAlbums = false): Promise<void> {
    const config = trysteroSchema.parse(value);
    await this.mutate(draft => { if (albumId) { const album = draft.albums[albumId]; if (!album) throw new Error('Album not found'); album.trystero = config; album.webrtc = null; album.relay = null; } if (!albumId || useForNewAlbums) draft.internet = { trystero: config }; });
  }
  async saveSemanticTags(id: string, tags: NonNullable<Photo['semanticTags']>): Promise<void> {
    await this.mutate(draft => { const photo = draft.photos[id]; if (photo && photo.trashedAt === null) photo.semanticTags ??= tags; });
  }
  async saveInsights(id: string, insights: MediaInsights): Promise<void> { await this.mutate(draft => { const photo = draft.photos[id]; if (photo && !photo.insights) photo.insights = insights; }); }
  async resetInsights(id: string): Promise<void> { await this.mutate(draft => { if (draft.photos[id]) delete draft.photos[id].insights; }); }
  async prepareFaces(id: string): Promise<void> { await this.mutate(draft => People.prepareFaces(draft, id)); }
  async applyFaceEmbeddings(id: string, generation: string, descriptors: Record<string, string | null>, error?: string): Promise<void> { await this.mutate(draft => People.applyEmbeddings(draft, id, generation, descriptors, error)); }
  async renamePerson(id: string, name: string): Promise<void> { await this.mutate(draft => People.renamePerson(draft, id, name)); }
  async assignFace(photoId: string, faceId: string, personId?: string, name = ''): Promise<void> { await this.mutate(draft => People.assignFace(draft, photoId, faceId, personId, name)); }
  async mergePeople(source: string, target: string): Promise<void> { await this.mutate(draft => People.mergePeople(draft, source, target)); }
  async namePlace(key: string, name: string): Promise<void> {
    const label = limited(name.trim(), 120);
    await this.mutate(draft => {
      draft.placeNames ??= {};
      if (label) draft.placeNames[key] = label; else delete draft.placeNames[key];
    });
  }
  async consolidatePeople(): Promise<void> {
    if (this.catalog.peopleDeduplicated) return;
    await this.mutate(draft => {
      if (!draft.peopleDeduplicated) { People.consolidateDuplicates(draft); draft.peopleDeduplicated = true; }
    });
  }
  async retryFaces(id: string): Promise<void> { await this.mutate(draft => People.retryFaces(draft, id)); }
  async changeMembership(albumId: string, ids: string[], present: boolean): Promise<void> { await this.mutate(draft => setMembership(draft, albumId, ids, present)); }
  async deleteAlbum(id: string): Promise<void> { await this.mutate(draft => { delete draft.albums[id]; for (const photo of Object.values(draft.photos)) if (photo.sharedWith?.includes(id)) photo.retained = true; }); }
  async deleteForEveryone(albumId: string, ids: string[]): Promise<void> {
    let removed: string[] = [];
    await this.mutate(draft => {
      const album = draft.albums[albumId]; if (!album || !ids.length || ids.some(id => !album.state.entries[id])) throw new Error('Choose items from this shared album');
      const revision = nextRevision(album.state, draft.device.id);
      const newly = ids.filter(id => !album.state.entries[id]?.purged);
      for (const id of newly) album.state.entries[id] = { present: false, purged: true, revision };
      removed = applyPurges(draft, albumId, newly, true);
    }, async tx => { for (const id of removed) { await tx.objectStore('originals').delete(id); await tx.objectStore('thumbnails').delete(id); } });
    this.revokeUrls(removed);
  }
  private revokeUrls(ids: string[]): void { for (const id of ids) for (const key of [`thumb:${id}`, `original:${id}`]) { const url = this.urls.get(key); if (url) URL.revokeObjectURL(url); this.urls.delete(key); } }
  async changePhotos(ids: string[], change: Partial<Pick<Photo, 'favorite' | 'archived' | 'trashedAt'>>): Promise<void> { await this.mutate(draft => { for (const id of ids) if (draft.photos[id]) Object.assign(draft.photos[id], change); }); }
  async caption(id: string, caption: string): Promise<void> { await this.mutate(draft => { if (draft.photos[id]) draft.photos[id].info.caption = limited(caption, 1000); }); }
  async renameDevice(name: string): Promise<void> { await this.mutate(draft => { draft.device.name = limited(name.trim(), 80) || 'My laptop'; }); }
  async deletePhotos(ids: string[]): Promise<void> {
    await this.mutate(draft => { for (const id of ids) delete draft.photos[id]; }, async tx => {
      for (const id of ids) { await tx.objectStore('originals').delete(id); await tx.objectStore('thumbnails').delete(id); }
    });
    for (const id of ids) for (const key of [`thumb:${id}`, `original:${id}`]) { const url = this.urls.get(key); if (url) URL.revokeObjectURL(url); this.urls.delete(key); }
  }
  async uri(id: string, full = false): Promise<string | undefined> {
    const key = `${full ? 'original' : 'thumb'}:${id}`;
    if (!this.urls.has(key)) {
      const blob = (!full ? await this.readBlob('thumbnails', id) : undefined) ?? ((!full && this.catalog.photos[id]?.info.mimeType.startsWith('video/')) ? undefined : await this.readBlob('originals', id));
      if (blob && this.catalog.photos[id]) { if (!this.urls.has(key)) this.urls.set(key, URL.createObjectURL(blob)); }
    }
    return this.urls.get(key);
  }
  private async repairImportedDates(): Promise<void> {
    if (await this.db.get('state', 'capture-date-repair-v2')) return;
    const corrections = new Map<string, { previous: number; captured: number }>();
    for (const photo of Object.values(this.catalog.photos)) {
      if (photo.dateSource === 'capture' || photo.dateSource === 'manual') continue;
      const blob = await this.readBlob('originals', photo.info.id);
      if (!blob) continue;
      const embedded = await embeddedDate(blob, photo.info.mimeType);
      const captured = embedded ?? cameraFilenameDate(photo.info.fileName);
      if (captured !== undefined && captured !== photo.info.takenAt && (embedded !== undefined || captured < photo.info.takenAt)) corrections.set(photo.info.id, { previous: photo.info.takenAt, captured });
    }
    if (corrections.size) await this.mutate(draft => {
      for (const [id, correction] of corrections) {
        const photo = draft.photos[id];
        if (photo && photo.dateSource !== 'manual' && photo.dateSource !== 'capture' && photo.info.takenAt === correction.previous) {
          photo.info.takenAt = correction.captured; photo.dateSource = 'capture';
        }
      }
    });
    await this.db.put('state', 1, 'capture-date-repair-v2');
  }
  async correctDate(id: string, takenAt: number): Promise<void> {
    photoInfoSchema.shape.takenAt.parse(takenAt);
    await this.mutate(draft => {
      const photo = draft.photos[id];
      if (photo) { photo.info.takenAt = takenAt; photo.dateSource = 'manual'; }
    });
  }
  async importFiles(files: File[], albumId: string | undefined, progress: (message: string) => void): Promise<{ count: number; failed: string[] }> {
    let count = 0; const failed: string[] = [];
    for (const [index, file] of files.entries()) {
      progress(`Saving file ${index + 1} of ${files.length}…`);
      try {
        if (!file.size || file.size > MAX_PHOTO_BYTES) throw new Error('File must be under 50 MB');
        const bytes = new Uint8Array(await file.arrayBuffer()); const id = await hash(bytes);
        const mimeType = mimeFor(file);
        const video = mimeType.startsWith('video/') ? await readVideo(new Blob([file], { type: mimeType })) : undefined;
        const metadata = video ? null : await exifr.parse(file, { pick: ['DateTimeOriginal', 'CreateDate', 'ExifImageWidth', 'ExifImageHeight', 'ImageWidth', 'ImageHeight'] }).catch(() => null) as Record<string, unknown> | null;
        let width = video?.width ?? Number(metadata?.ExifImageWidth ?? metadata?.ImageWidth ?? 0); let height = video?.height ?? Number(metadata?.ExifImageHeight ?? metadata?.ImageHeight ?? 0);
        if (!video) try { const image = await createImageBitmap(file); width = image.width; height = image.height; image.close(); } catch { /* Some formats expose dimensions through EXIF only. */ }
        if (!width || !height) throw new Error('This browser could not read the media dimensions');
        const originalDate = (video ? await embeddedDate(file, mimeType) : imageDate(metadata)) ?? cameraFilenameDate(file.name);
        const captured = originalDate ?? file.lastModified;
        const info = photoInfoSchema.parse({ id, fileName: limited(file.name, 240), mimeType, width, height, size: bytes.length, takenAt: Number.isFinite(captured) && captured >= 0 ? captured : Date.now(), caption: '' });
        const blob = new Blob([Uint8Array.from(bytes)], { type: mimeType }); const thumb = video?.thumbnail ?? await makeThumbnail(blob, width, height);
        await this.storeMedia(id, blob, thumb, draft => {
          if (albumId && (!draft.albums[albumId] || draft.albums[albumId].state.entries[id]?.purged)) throw new Error('This original was deleted for everyone and cannot be re-added to this album');
          const previous = draft.photos[id] ?? { ...freshPhoto(info), dateSource: originalDate === undefined ? 'file' as const : 'capture' as const };
          if (previous.dateSource === 'file' || (!previous.dateSource && Math.abs(previous.importedAt - previous.info.takenAt) <= 300_000)) {
            if (originalDate !== undefined) { previous.info.takenAt = originalDate; previous.dateSource = 'capture'; }
            else if (file.lastModified > 0 && file.lastModified < previous.info.takenAt) { previous.info.takenAt = file.lastModified; previous.dateSource = 'file'; }
          }
          draft.photos[id] = { ...previous, trashedAt: null, retained: previous.retained || !albumId };
          if (albumId) setMembership(draft, albumId, [id], true);
        });
        count++;
      } catch (error) { failed.push(`${file.name}: ${error instanceof Error ? error.message : 'Could not import'}`); }
    }
    return { count, failed };
  }
  async download(id: string): Promise<void> {
    const photo = this.catalog.photos[id]; const url = await this.uri(id, true);
    if (!photo || !url) throw new Error('Original not found');
    const anchor = document.createElement('a'); anchor.href = url; anchor.download = exportName(photo.info); document.body.append(anchor); anchor.click(); anchor.remove();
  }
  async exportFolder(ids: string[], progress: (message: string) => void): Promise<string> {
    const picker = (window as Window & { showDirectoryPicker?: (options: { mode: 'readwrite' }) => Promise<FileSystemDirectoryHandle> }).showDirectoryPicker;
    if (!picker) throw new Error('Folder export is supported by Chrome and Edge. You can download individual originals in this browser.');
    const folder = await picker.call(window, { mode: 'readwrite' });
    for (const [index, id] of ids.entries()) {
      const photo = this.catalog.photos[id]; if (!photo) throw new Error('A selected photo was removed. Already exported files are kept.');
      progress(`Exporting original ${index + 1} of ${ids.length}…`);
      const blob = await this.readBlob('originals', id); if (!blob) throw new Error(`${photo.info.fileName} is missing`);
      await exportWithoutOverwriting(folder, photo.info, blob);
    }
    return folder.name;
  }
}

function freshPhoto(info: PhotoInfo): Photo { return { info, importedAt: Date.now(), favorite: false, archived: false, trashedAt: null, copies: {}, sharedWith: [], retained: false }; }
function trysteroFrom(old?: ManagedConfig | null): TrysteroConfig { return { strategy: 'nostr', relayUrls: [], iceServers: old?.iceServers.length ? old.iceServers : trysteroSchema.parse({}).iceServers, forceRelay: old?.forceRelay ?? false, localOnly: false }; }
function applyPurges(catalog: Catalog, albumId: string, ids: string[], requestedHere: boolean): string[] {
  const used = new Set(Object.values(catalog.albums).flatMap(album => activeIds(album.state)));
  const removed = ids.filter(id => { const photo = catalog.photos[id]; return photo && !used.has(id) && photo.sharedWith?.includes(albumId) && (requestedHere || !photo.retained); });
  for (const id of removed) delete catalog.photos[id];
  return removed;
}
function setMembership(catalog: Catalog, albumId: string, ids: string[], present: boolean): void {
  const album = catalog.albums[albumId]; if (!album) throw new Error('Album not found');
  if (present && ids.some(id => album.state.entries[id]?.purged)) throw new Error('This original was deleted for everyone and cannot be re-added to this album');
  if (new Set([...Object.keys(album.state.entries), ...ids]).size > MAX_ALBUM_ITEMS) throw new Error('This album reached the 2,000-entry limit');
  const revision = nextRevision(album.state, catalog.device.id);
  for (const id of ids) {
    if (!album.state.entries[id]?.purged) album.state.entries[id] = { present, revision };
    const photo = catalog.photos[id]; if (photo) { photo.sharedWith = [...new Set([...(photo.sharedWith ?? []), albumId])]; photo.retained = photo.retained || !present; }
  }
}
function mimeFor(file: File): string {
  if (file.type && file.type !== 'application/octet-stream') return file.type;
  return ({ mp4: 'video/mp4', mov: 'video/quicktime', webm: 'video/webm', m4v: 'video/x-m4v', mkv: 'video/x-matroska', '3gp': 'video/3gpp', jpg: 'image/jpeg', jpeg: 'image/jpeg', png: 'image/png', webp: 'image/webp', heic: 'image/heic', heif: 'image/heif', gif: 'image/gif', avif: 'image/avif' } as Record<string, string>)[file.name.split('.').pop()?.toLowerCase() ?? ''] ?? 'application/octet-stream';
}
function exportName(info: PhotoInfo): string {
  const base = info.fileName.replace(/\.[^.]*$/, '').replace(/[^a-zA-Z0-9 _-]/g, '_').slice(0, 100) || 'Photo';
  const extension = ({ 'video/mp4': 'mp4', 'video/quicktime': 'mov', 'video/webm': 'webm', 'video/x-m4v': 'm4v', 'video/x-matroska': 'mkv', 'video/3gpp': '3gp', 'image/jpeg': 'jpg', 'image/png': 'png', 'image/webp': 'webp', 'image/heic': 'heic', 'image/heif': 'heif', 'image/gif': 'gif', 'image/avif': 'avif' } as Record<string, string>)[info.mimeType] ?? 'jpg';
  return `${base}-${info.id.slice(0, 16)}.${extension}`;
}
export async function exportWithoutOverwriting(folder: FileSystemDirectoryHandle, info: PhotoInfo, blob: Blob, checkpoint?: { pendingName?: string; claim(name: string): Promise<void> }): Promise<void> {
  const originalName = exportName(info);
  for (let suffix = 0; suffix < 1000; suffix++) {
    const name = suffix ? originalName.replace(/\.(\w+)$/, ` (${suffix}).$1`) : originalName;
    let resume: FileSystemFileHandle | undefined;
    try {
      const handle = await folder.getFileHandle(name); const existing = await handle.getFile();
      if (existing.size === info.size && await hash(new Uint8Array(await existing.arrayBuffer())) === info.id) return;
      // Only reclaim an empty placeholder that this copy queue journaled before
      // creating it. A reload can abort a writable before its atomic close.
      if (existing.size === 0 && checkpoint?.pendingName === name) resume = handle;
      else continue;
    } catch (error) { if (!(error instanceof DOMException && error.name === 'NotFoundError')) throw error; }
    await checkpoint?.claim(name);
    const file = resume ?? await folder.getFileHandle(name, { create: true });
    const writable = await file.createWritable();
    try { await writable.write(blob); await writable.close(); } catch (error) { await writable.abort().catch(() => {}); throw error; }
    return;
  }
  throw new Error('Too many files with this name. Choose a different export folder.');
}
async function makeThumbnail(blob: Blob, width: number, height: number): Promise<Blob | undefined> {
  if (blob.type.startsWith('video/')) return readVideo(blob).then(video => video.thumbnail).catch(() => undefined);
  let image: ImageBitmap | undefined;
  try {
    const scale = Math.min(1, 480 / Math.max(width, height));
    image = await createImageBitmap(blob, { resizeWidth: Math.max(1, Math.round(width * scale)), resizeHeight: Math.max(1, Math.round(height * scale)) });
    const canvas = document.createElement('canvas'); canvas.width = image.width; canvas.height = image.height;
    const context = canvas.getContext('2d'); if (!context) return;
    context.drawImage(image, 0, 0);
    return await new Promise(resolve => canvas.toBlob(blob => resolve(blob ?? undefined), 'image/jpeg', 0.78));
  } catch { return; } finally { image?.close(); }
}
async function readVideo(blob: Blob): Promise<{ width: number; height: number; thumbnail?: Blob }> {
  const video = document.createElement('video'); const url = URL.createObjectURL(blob);
  video.muted = true; video.preload = 'auto'; video.playsInline = true;
  try {
    await new Promise<void>((resolve, reject) => {
      const timer = setTimeout(() => { video.onloadeddata = null; video.onerror = null; reject(new Error('Video preview timed out')); }, 15000);
      video.onloadeddata = () => { clearTimeout(timer); resolve(); };
      video.onerror = () => { clearTimeout(timer); reject(new Error('This browser cannot decode this video format')); };
      video.src = url;
    });
    const width = video.videoWidth; const height = video.videoHeight;
    if (!width || !height) throw new Error('Video dimensions are unavailable');
    const scale = Math.min(1, 480 / Math.max(width, height)); const canvas = document.createElement('canvas');
    canvas.width = Math.max(1, Math.round(width * scale)); canvas.height = Math.max(1, Math.round(height * scale));
    canvas.getContext('2d')?.drawImage(video, 0, 0, canvas.width, canvas.height);
    const thumbnail = await new Promise<Blob | null>(resolve => canvas.toBlob(resolve, 'image/jpeg', 0.78));
    return { width, height, thumbnail: thumbnail ?? undefined };
  } finally { video.onloadeddata = null; video.onerror = null; video.pause(); video.removeAttribute('src'); video.load(); URL.revokeObjectURL(url); }
}
