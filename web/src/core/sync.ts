import type { BrowserLibrary } from '../storage/library';
import { PeerSession, type Progress } from './session';
import { RelayTransport } from './transport';
import type { Transport } from './transport';
import { WebRtcTransport } from './webrtc';
import { errorMessage } from './models';

export type SyncState = Progress & { phase: 'idle' | 'connecting' | 'waiting' | 'syncing' | 'complete' | 'error'; albumId?: string };
let transferReserved = false;
export class SyncController {
  private state: SyncState = { phase: 'idle', message: 'Ready when your people are', sent: 0, received: 0, bytesSent: 0, bytesReceived: 0 };
  private listeners = new Set<() => void>();
  private transport?: Transport & { close(): void; finish?(): Promise<void>; path?: string };
  private cancelled = false;
  private cancelWakeWait?: () => void;
  constructor(private library: BrowserLibrary, private automatic = false) {}
  getSnapshot = (): SyncState => this.state;
  subscribe = (callback: () => void): (() => void) => { this.listeners.add(callback); return () => { this.listeners.delete(callback); }; };
  get busy(): boolean { return ['connecting', 'waiting', 'syncing'].includes(this.state.phase); }
  private update(patch: Partial<SyncState>): void { this.state = { ...this.state, ...patch }; this.listeners.forEach(callback => callback()); }
  cancel(): void { this.cancelled = true; this.cancelWakeWait?.(); this.transport?.close(); }
  private async requestWakeLock(): Promise<WakeLockSentinel | undefined> {
    try {
      return await new Promise<WakeLockSentinel | undefined>(resolve => {
        let abandoned = false;
        this.cancelWakeWait = () => { abandoned = true; resolve(undefined); };
        navigator.wakeLock.request('screen').then(lock => {
          if (abandoned) void lock.release().catch(() => {});
          else resolve(lock);
        }, () => resolve(undefined));
      });
    } finally { this.cancelWakeWait = undefined; }
  }
  async start(albumId: string): Promise<void> {
    if (this.busy) return;
    const album = this.library.album(albumId);
    if (!album || (!album.relay && !album.webrtc && !album.trystero)) { this.update({ phase: 'error', message: 'Choose Trystero discovery or join an album invitation to connect.' }); return; }
    this.cancelled = false;
    this.update({ phase: 'connecting', albumId, message: 'Connecting for internet sync…', sent: 0, received: 0, bytesSent: 0, bytesReceived: 0, plannedBytes: undefined });
    const run = async (): Promise<void> => {
      let wakeLock: WakeLockSentinel | undefined;
      let reserved = false;
      const reserve = (): boolean => { if (transferReserved || this.cancelled) return false; transferReserved = true; reserved = true; this.update({ phase: 'syncing' }); return true; };
      try {
        if (this.cancelled) throw new Error('Sync cancelled');
        if (!this.automatic && 'wakeLock' in navigator) wakeLock = await this.requestWakeLock();
        if (this.cancelled) throw new Error('Sync cancelled');
        let client: boolean;
        if (album.trystero) {
          const { TrysteroTransport } = await import('../../../network/src/transport');
          if (this.cancelled) throw new Error('Sync cancelled');
          const config = album.trystero;
          const transport = new TrysteroTransport({ albumId, secret: album.secret, deviceId: this.library.device.id, config: { ...config, iceServers: config.iceServers.map(server => ({ urls: server.urls, username: server.username ?? undefined, credential: server.credential ?? undefined })) } }, reserve,
            message => this.update({ phase: reserved ? 'syncing' : 'waiting', message }));
          this.transport = transport; client = await transport.connect();
        } else if (album.webrtc) {
          const transport = new WebRtcTransport(album, this.library.device, message => this.update({ phase: reserved ? 'syncing' : message.startsWith('Waiting') ? 'waiting' : 'connecting', message }), reserve);
          this.transport = transport; client = await transport.connect();
        } else {
          const transport = new RelayTransport(album.relay!.url); this.transport = transport;
          client = await transport.join(album, this.library.device, () => this.update({ phase: 'waiting', message: 'Waiting for your other device. Tap Internet sync there too.' }));
          if (!reserve()) throw new Error('Another album is syncing; queued for retry');
        }
        this.update({ phase: 'syncing', message: 'Authenticating and comparing albums…' });
        if (this.automatic && 'wakeLock' in navigator) wakeLock = await this.requestWakeLock();
        if (this.cancelled) throw new Error('Sync cancelled');
        const session = new PeerSession(this.transport, this.library, progress => this.update({ ...progress, message: this.transport?.path ? `${this.transport.path} · ${progress.message}` : progress.message }));
        if (client) await session.connect(albumId); else await session.accept(albumId);
        await this.transport.finish?.();
        this.update({ phase: 'complete' });
      } finally { this.transport?.close(); this.transport = undefined; if (reserved) transferReserved = false; await wakeLock?.release().catch(() => {}); }
    };
    try {
      if (navigator.locks) await navigator.locks.request(`peerphotos-active-sync-${albumId}`, { ifAvailable: true }, async lock => { if (!lock) throw new Error('Another PeerPhotos tab is already syncing this album'); await run(); });
      else await run();
    } catch (error) { this.update({ phase: 'error', message: this.cancelled ? 'Sync cancelled. Completed photos are saved.' : errorMessage(error) }); }
  }
}
