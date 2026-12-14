import type { BrowserLibrary } from '../storage/library';
import { PeerSession, type Progress } from './session';
import { RelayTransport } from './transport';
import { errorMessage } from './models';

export type SyncState = Progress & { phase: 'idle' | 'connecting' | 'waiting' | 'syncing' | 'complete' | 'error'; albumId?: string };
export class SyncController {
  private state: SyncState = { phase: 'idle', message: 'Ready when your people are', sent: 0, received: 0, bytesSent: 0, bytesReceived: 0 };
  private listeners = new Set<() => void>();
  private transport?: RelayTransport;
  private cancelled = false;
  constructor(private library: BrowserLibrary) {}
  getSnapshot = (): SyncState => this.state;
  subscribe = (callback: () => void): (() => void) => { this.listeners.add(callback); return () => { this.listeners.delete(callback); }; };
  get busy(): boolean { return ['connecting', 'waiting', 'syncing'].includes(this.state.phase); }
  private update(patch: Partial<SyncState>): void { this.state = { ...this.state, ...patch }; this.listeners.forEach(callback => callback()); }
  cancel(): void { this.cancelled = true; this.transport?.close(); }
  async start(albumId: string): Promise<void> {
    if (this.busy) return;
    const album = this.library.album(albumId);
    if (!album?.relay) { this.update({ phase: 'error', message: 'Add a relay to this album or join an invitation containing its settings.' }); return; }
    this.cancelled = false;
    this.update({ phase: 'connecting', albumId, message: 'Connecting securely to the relay…', sent: 0, received: 0, bytesSent: 0, bytesReceived: 0 });
    const run = async (): Promise<void> => {
      let wakeLock: WakeLockSentinel | undefined;
      try {
        if (this.cancelled) throw new Error('Sync cancelled');
        this.transport = new RelayTransport(album.relay!.url);
        if ('wakeLock' in navigator) wakeLock = await navigator.wakeLock.request('screen').catch(() => undefined);
        const client = await this.transport.join(album, this.library.device, () => this.update({ phase: 'waiting', message: 'Waiting for your other device. Tap Internet sync there too.' }));
        this.update({ phase: 'syncing', message: 'Authenticating and comparing albums…' });
        const session = new PeerSession(this.transport, this.library, progress => this.update(progress));
        if (client) await session.connect(albumId); else await session.accept(albumId);
        this.update({ phase: 'complete' });
      } finally { this.transport?.close(); this.transport = undefined; await wakeLock?.release().catch(() => {}); }
    };
    try {
      if (navigator.locks) await navigator.locks.request('peerphotos-active-sync', { ifAvailable: true }, async lock => { if (!lock) throw new Error('Another PeerPhotos tab is already syncing'); await run(); });
      else await run();
    } catch (error) { this.update({ phase: 'error', message: this.cancelled ? 'Sync cancelled. Completed photos are saved.' : errorMessage(error) }); }
  }
}
