import type { BrowserLibrary } from '../storage/library';
import { SyncController, type SyncState } from './sync';

type Worker = { config: string; content: string; next: number; running: boolean; stopped: boolean; controller: SyncController; unsubscribe: () => void };
export class AutomaticSync {
  private workers = new Map<string, Worker>();
  private states: Record<string, SyncState> = {};
  private listeners = new Set<() => void>();
  private timer?: ReturnType<typeof setInterval>;
  private backgroundTimer?: ReturnType<typeof setTimeout>;
  private backgroundWindow = false;
  private unsubscribe?: () => void;
  private leader = false; private requesting = false; private releaseLeader?: () => void;
  constructor(private library: BrowserLibrary) {}
  getSnapshot = (): Record<string, SyncState> => this.states;
  subscribe = (callback: () => void): (() => void) => { this.listeners.add(callback); return () => { this.listeners.delete(callback); }; };
  private publish(id: string, state: SyncState): void { this.states = { ...this.states, [id]: state }; this.listeners.forEach(callback => callback()); }
  start(): void {
    if (this.timer) return;
    this.timer = setInterval(this.tick, 1000); this.unsubscribe = this.library.subscribe(this.tick);
    document.addEventListener('visibilitychange', this.visibility); window.addEventListener('pagehide', this.pageHide); window.addEventListener('pageshow', this.visibility);
    this.visibility();
  }
  stop(): void {
    clearInterval(this.timer); this.timer = undefined; this.unsubscribe?.(); this.unsubscribe = undefined; this.pageHide();
    document.removeEventListener('visibilitychange', this.visibility); window.removeEventListener('pagehide', this.pageHide); window.removeEventListener('pageshow', this.visibility);
  }
  private pageHide = (): void => { clearTimeout(this.backgroundTimer); this.backgroundWindow = false; this.pause(); };
  private visibility = (): void => {
    clearTimeout(this.backgroundTimer);
    this.backgroundWindow = false;
    if (document.visibilityState !== 'hidden') { this.tick(); return; }
    this.pause();
    this.backgroundTimer = setTimeout(() => {
      this.backgroundWindow = true;
      this.tick();
      this.backgroundTimer = setTimeout(this.visibility, 2 * 60_000);
    }, 60 * 60_000);
  };
  private pause = (): void => {
    this.leader = false; this.releaseLeader?.(); this.releaseLeader = undefined;
    for (const worker of this.workers.values()) { worker.stopped = true; worker.unsubscribe(); worker.controller.cancel(); }
    this.workers.clear();
    this.states = {}; this.listeners.forEach(callback => callback());
  };
  retry(id: string): void { const worker = this.workers.get(id); if (worker) worker.next = 0; this.tick(); }
  cancel(id: string): void { this.workers.get(id)?.controller.cancel(); }
  private tick = (): void => {
    if (!this.timer || (document.visibilityState === 'hidden' && !this.backgroundWindow)) return;
    if (!this.leader) {
      if (this.requesting) return;
      if (navigator.locks) {
        this.requesting = true;
        void navigator.locks.request('peerphotos-automatic-leader', { ifAvailable: true }, async lock => {
          if (!lock || !this.timer || (document.visibilityState === 'hidden' && !this.backgroundWindow)) return;
          this.leader = true;
          await new Promise<void>(resolve => { this.releaseLeader = resolve; this.tick(); });
        }).finally(() => { this.requesting = false; }).catch(() => {});
        return;
      }
      this.leader = true;
    }
    const albums = Object.values(this.library.catalog.albums).filter(album => album.trystero || album.webrtc || album.relay);
    const configs = new Map(albums.map(album => [album.state.id, JSON.stringify([album.secret, album.webrtc, album.relay, album.trystero])]));
    for (const [id, worker] of this.workers) if (configs.get(id) !== worker.config) { worker.stopped = true; worker.unsubscribe(); worker.controller.cancel(); this.workers.delete(id); }
    for (const album of albums) {
      const id = album.state.id;
      let worker = this.workers.get(id);
      if (!worker) {
        const controller = new SyncController(this.library, true);
        worker = { config: configs.get(id)!, content: '', next: 0, running: false, stopped: false, controller, unsubscribe: () => {} };
        const current = worker;
        worker.unsubscribe = controller.subscribe(() => { if (!current.stopped) this.publish(id, controller.getSnapshot()); });
        this.workers.set(id, worker);
      }
      const content = JSON.stringify([album.state, Object.keys(album.state.entries).sort().map(photoId => [photoId, !!this.library.catalog.photos[photoId], this.library.catalog.photos[photoId]?.trashedAt])]);
      if (content !== worker.content) { worker.content = content; worker.next = 0; }
      if (!worker.running && Date.now() >= worker.next) {
        worker.running = true;
        const current = worker;
        const contentAtStart = worker.content;
        void worker.controller.start(id).finally(() => {
          current.running = false;
          const succeeded = current.controller.getSnapshot().phase === 'complete';
          current.next = succeeded && current.content !== contentAtStart ? 0 : Date.now() + (succeeded ? 18000 + Math.random() * 10000 : 6000 + Math.random() * 10000);
        });
      }
    }
  };
}
