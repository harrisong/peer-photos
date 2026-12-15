import { openDB, type DBSchema, type IDBPDatabase } from 'idb';
import { BrowserLibrary, exportWithoutOverwriting } from './library';

type Directory = FileSystemDirectoryHandle & {
  queryPermission(options: { mode: 'readwrite' }): Promise<PermissionState>;
  requestPermission(options: { mode: 'readwrite' }): Promise<PermissionState>;
};
type Config = { handle: Directory; generation: string };
interface FolderDB extends DBSchema {
  settings: { key: string; value: Config };
  saved: { key: string; value: boolean };
  pending: { key: string; value: string };
}
export type FolderState = { supported: boolean; folder?: string; phase: 'off' | 'ready' | 'saving' | 'permission' | 'error'; message: string; saved: number; total: number };
type PickerWindow = Window & { showDirectoryPicker?: (options: { mode: 'readwrite'; id: string; startIn: 'pictures' }) => Promise<Directory> };

/** An explicit, one-way original-file copy destination. Photo receipt ACKs still follow vault commits. */
export class FolderSync {
  private state: FolderState = { supported: typeof (window as PickerWindow).showDirectoryPicker === 'function', phase: 'off', message: 'Choose Pictures or another folder to save originals automatically.', saved: 0, total: 0 };
  private listeners = new Set<() => void>();
  private db?: IDBPDatabase<FolderDB>; private config?: Config;
  private ready: Promise<void>; private unsubscribe?: () => void; private channel?: BroadcastChannel;
  private active = false; private draining = false; private pending = false;
  constructor(private library: BrowserLibrary) {
    this.ready = this.initialize().catch(error => this.update({ phase: 'error', message: String(error) }));
  }
  getSnapshot = (): FolderState => this.state;
  subscribe = (callback: () => void): (() => void) => { this.listeners.add(callback); return () => { this.listeners.delete(callback); }; };
  private update(patch: Partial<FolderState>): void { this.state = { ...this.state, ...patch }; this.listeners.forEach(callback => callback()); }
  private async initialize(): Promise<void> {
    if (!this.state.supported) return;
    this.db = await openDB<FolderDB>('peerphotos-folder-sync-v1', 2, { upgrade(db, oldVersion) { if (oldVersion < 1) { db.createObjectStore('settings'); db.createObjectStore('saved'); } if (oldVersion < 2) db.createObjectStore('pending'); } });
    await this.load();
  }
  private async load(): Promise<void> {
    this.config = await this.db?.get('settings', 'destination');
    if (!this.config) { this.update({ folder: undefined, phase: 'off', message: 'Choose Pictures or another folder to save originals automatically.', saved: 0 }); return; }
    const permission = await this.config.handle.queryPermission({ mode: 'readwrite' });
    this.update({ folder: this.config.handle.name, phase: permission === 'granted' ? 'ready' : 'permission', message: permission === 'granted' ? 'Automatic folder saving is on.' : 'Allow folder access to resume saving originals.' });
    this.schedule();
  }
  start(): void {
    if (this.active) return; this.active = true;
    this.unsubscribe = this.library.subscribe(this.schedule);
    if ('BroadcastChannel' in window) { this.channel = new BroadcastChannel('peerphotos-folder-settings'); this.channel.onmessage = () => { void this.ready.then(() => this.load()).catch(error => this.update({ phase: 'error', message: String(error) })); }; }
    void this.ready.then(this.schedule);
  }
  stop(): void { this.active = false; this.pending = false; this.unsubscribe?.(); this.channel?.close(); this.channel = undefined; }
  async choose(): Promise<void> {
    const picker = (window as PickerWindow).showDirectoryPicker;
    if (!picker) throw new Error('Automatic folder saving requires Chrome or Edge. You can still download individual originals.');
    // Call directly from the click: awaiting database work first can lose user activation.
    const handle = await picker.call(window, { mode: 'readwrite', id: 'peerphotos-originals', startIn: 'pictures' });
    await this.ready;
    if (!this.db) throw new Error('Could not save the folder setting');
    const config = { handle, generation: crypto.randomUUID() };
    const tx = this.db.transaction(['settings', 'saved', 'pending'], 'readwrite');
    await tx.objectStore('settings').put(config, 'destination'); await tx.objectStore('saved').clear(); await tx.objectStore('pending').clear(); await tx.done;
    this.config = config; this.update({ folder: handle.name, phase: 'ready', message: 'Automatic folder saving is on.', saved: 0 });
    this.channel?.postMessage('changed'); this.schedule();
  }
  async allow(): Promise<void> {
    const handle = this.config?.handle;
    if (!handle) return this.choose();
    const permission = await handle.requestPermission({ mode: 'readwrite' });
    this.update({ phase: permission === 'granted' ? 'ready' : 'permission', message: permission === 'granted' ? 'Automatic folder saving is on.' : 'Folder access was not granted. Choose a folder or try Allow access again.' });
    if (permission === 'granted') this.schedule();
  }
  async recheck(): Promise<void> {
    await this.ready;
    if (!this.config || !this.db) return;
    await this.db.clear('saved'); this.update({ phase: 'ready', saved: 0, message: 'Checking originals in your folder…' }); this.schedule();
  }
  async disconnect(): Promise<void> {
    await this.ready; this.config = undefined; this.pending = false;
    if (this.db) { const tx = this.db.transaction(['settings', 'saved', 'pending'], 'readwrite'); await tx.objectStore('settings').delete('destination'); await tx.objectStore('saved').clear(); await tx.objectStore('pending').clear(); await tx.done; }
    this.update({ folder: undefined, phase: 'off', message: 'Automatic folder saving is off. Existing files are kept.', saved: 0 }); this.channel?.postMessage('changed');
  }
  private schedule = (): void => {
    if (!this.active || !this.config || ['permission', 'error'].includes(this.state.phase)) return;
    this.pending = true;
    if (!this.draining) void this.drain();
  };
  private async drain(): Promise<void> {
    this.draining = true;
    try {
      while (this.pending && this.active && this.config && this.db) {
        this.pending = false;
        const config = this.config; const db = this.db;
        const save = async (): Promise<void> => {
          if (await config.handle.queryPermission({ mode: 'readwrite' }) !== 'granted') { this.update({ phase: 'permission', message: 'Allow folder access to resume saving originals.' }); return; }
          const photos = Object.values(this.library.catalog.photos).filter(photo => photo.trashedAt === null);
          let saved = 0;
          for (const photo of photos) {
            if (!this.library.catalog.photos[photo.info.id]) continue;
            if (!this.active || this.config?.generation !== config.generation || (await db.get('settings', 'destination'))?.generation !== config.generation) return;
            if (!await db.get('saved', `${config.generation}:${photo.info.id}`)) {
              this.update({ phase: 'saving', message: `Saving ${photo.info.fileName} to ${config.handle.name}…`, saved, total: photos.length });
              let bytes: Uint8Array;
              try { bytes = await this.library.readPhoto(photo.info.id); } catch (error) { if (!this.library.catalog.photos[photo.info.id]) continue; throw error; }
              const key = `${config.generation}:${photo.info.id}`;
              await exportWithoutOverwriting(config.handle, photo.info, new Blob([Uint8Array.from(bytes)], { type: photo.info.mimeType }), {
                pendingName: await db.get('pending', key), claim: async name => { await db.put('pending', name, key); },
              });
              const tx = db.transaction(['saved', 'pending'], 'readwrite'); await tx.objectStore('saved').put(true, key); await tx.objectStore('pending').delete(key); await tx.done;
            }
            saved++;
          }
          if (this.config?.generation === config.generation) this.update({ phase: 'ready', message: `Folder up to date · ${saved} originals saved`, saved, total: photos.length });
        };
        if (navigator.locks) await navigator.locks.request('peerphotos-folder-writer', save); else await save();
        if (this.state.phase === 'permission') this.pending = false;
      }
    } catch (error) {
      this.pending = false;
      if (this.config) this.update({ phase: error instanceof DOMException && ['NotAllowedError', 'SecurityError'].includes(error.name) ? 'permission' : 'error', message: `Folder saving paused: ${error instanceof Error ? error.message : String(error)}. Originals remain in PeerPhotos.` });
    } finally { this.draining = false; }
  }
}
