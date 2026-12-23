import './polyfills';
import { joinRoom as joinNostr, type Room, type MessageAction } from 'trystero';
import { joinRoom as joinRelay } from '@trystero-p2p/ws-relay';

export type DiscoveryConfig = { strategy: 'nostr' | 'ws-relay'; relayUrls: string[]; iceServers: RTCIceServer[]; forceRelay: boolean; localOnly: boolean };
export type TrysteroOptions = { albumId: string; secret: string; deviceId: string; config: DiscoveryConfig };
type Control = { type: 'offer' | 'accept' | 'busy' | 'finish' | 'finished'; session: string; deviceId: string };
const maximumChunk = 65536;
const maximumQueue = 58 * 1024 * 1024 + maximumChunk;
const departingRooms = new Map<string, Promise<void>>();

/** Trystero introduces peers; PeerPhotos still authenticates albums and commits original-file ACKs. */
export class TrysteroTransport {
  readonly path = 'Trystero WebRTC';
  private room?: Room;
  private topic?: string;
  private controls?: MessageAction<Control>;
  private data?: MessageAction<Uint8Array>;
  private peer?: string; private session?: string; private self = '';
  private offered = false; private closed = false; private connected = false;
  private failure?: Error;
  private selfReadyResolve!: () => void;
  private selfReady = new Promise<void>(resolve => { this.selfReadyResolve = resolve; });
  private stoppedResolve!: () => void;
  private stopped = new Promise<void>(resolve => { this.stoppedResolve = resolve; });
  private departed = new Set<string>();
  private readyResolve!: (caller: boolean) => void; private readyReject!: (error: Error) => void;
  private ready = new Promise<boolean>((resolve, reject) => { this.readyResolve = resolve; this.readyReject = reject; });
  private queue: Uint8Array[] = []; private queued = 0; private offset = 0;
  private wake?: () => void;
  private finished?: () => void; private gotFinish = false;
  private timers = new Set<ReturnType<typeof setTimeout>>();
  constructor(private options: TrysteroOptions, private reserve: () => boolean | Promise<boolean>, private progress: (message: string) => void,
    private incoming?: (bytes: Uint8Array) => void, private disconnected?: (error: Error) => void) { void this.ready.catch(() => {}); }

  async connect(): Promise<boolean> {
    const { config, albumId, secret } = this.options;
    if (!/^[a-zA-Z0-9_-]{8,80}$/.test(albumId) || !/^[a-f0-9]{64}$/.test(secret)) throw new Error('Invalid Trystero album');
    if (this.closed) throw new Error('Sync cancelled');
    const topicBytes = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(`peerphotos-trystero-v1|${albumId}|${secret}`));
    const topic = Array.from(new Uint8Array(topicBytes), byte => byte.toString(16).padStart(2, '0')).join('');
    await departingRooms.get(topic);
    if (this.closed) throw new Error('Sync cancelled');
    this.topic = topic;
    const common = { appId: 'harrisong/peer-photos/v1', password: secret, identity: 'none' as const, maxUsers: 64,
      maxReceiveBytes: 256 * 1024, rtcConfig: { iceServers: config.iceServers, iceTransportPolicy: config.forceRelay ? 'relay' : 'all' } as RTCConfiguration };
    const room = config.strategy === 'ws-relay'
      ? joinRelay({ ...common, relayConfig: { urls: config.relayUrls, warnOnRelayFailure: false } }, topic)
      : joinNostr({ ...common, relayConfig: { ...(config.relayUrls.length ? { urls: config.relayUrls } : {}), redundancy: 3, warnOnRelayFailure: false } }, topic);
    this.room = room;
    this.controls = room.makeAction<Control>('peerphotos-link-v1');
    this.data = room.makeAction<Uint8Array>('peerphotos-bytes-v1');
    this.controls.onReceive(({ byteLength }) => byteLength <= 4096);
    this.controls.onMessage((message, { peerId }) => { void this.control(peerId, message).catch(error => this.fail(error)); });
    this.data.onReceive(({ byteLength, peerId, metadata }) => byteLength > 0 && byteLength <= maximumChunk && peerId === this.peer && metadata === this.session && this.connected && !this.closed && !this.failure);
    this.data.onMessage((bytes, { peerId, metadata }) => {
      if (peerId !== this.peer || metadata !== this.session || !this.connected || this.closed || this.failure) return;
      if (!(bytes instanceof Uint8Array) || !bytes.length || bytes.length > maximumChunk) return this.fail(new Error('Invalid Trystero data'));
      if (this.incoming) { this.incoming(bytes); return; }
      if (this.queued + bytes.length > maximumQueue) return this.fail(new Error('Peer exceeded the receive buffer limit'));
      this.queue.push(bytes); this.queued += bytes.length; this.wake?.();
    });
    room.onPeerJoin(({ peerId }) => { this.departed.delete(peerId); this.progress('Trystero peer connected; preparing album sync'); void this.offer(peerId).catch(error => this.fail(error)); });
    room.onPeerLeave(({ peerId }) => { this.departed.add(peerId); if (peerId === this.peer) this.fail(new Error('The other device disconnected')); });
    room.onError(error => {
      if (error.code === 'identity-failed' || (error.code === 'relay-failed' && !this.connected)) this.fail(new Error(error.message));
      else if (!this.connected && ['peer-connect-failed', 'handshake-failed'].includes(error.code)) {
        this.progress(`Trystero connection attempt: ${error.message}`);
        this.after(3000, () => { if (!this.connected && !Object.keys(room.getPeers()).length) this.fail(new Error(error.message)); });
      }
    });
    this.after(330000, () => { if (!this.connected) this.fail(new Error('No album member is available yet. Keep the other app open.')); });
    const selfId = await Promise.race([
      room.getSelf().then(value => value.peerId),
      this.stopped.then(() => undefined),
    ]);
    if (selfId === undefined || this.closed || this.failure) throw this.failure ?? new Error('Sync cancelled');
    this.self = selfId;
    this.selfReadyResolve();
    this.progress(config.localOnly ? 'Waiting for an album member on local Wi-Fi' : 'Waiting for an album member through Trystero');
    for (const peerId of Object.keys(room.getPeers())) void this.offer(peerId).catch(error => this.fail(error));
    return this.ready;
  }
  private after(ms: number, action: () => void): ReturnType<typeof setTimeout> {
    const timer = setTimeout(() => { this.timers.delete(timer); if (!this.closed) action(); }, ms); this.timers.add(timer); return timer;
  }
  private async offer(peer: string): Promise<void> {
    if (this.closed || this.failure || !this.self || this.self >= peer || this.offered) return;
    this.offered = true;
    if (!await this.reserve()) throw new Error('Another album is syncing; queued for retry');
    if (this.closed || this.failure) return;
    if (this.departed.has(peer)) throw new Error('The other device disconnected');
    this.peer = peer; this.session = crypto.randomUUID();
    await this.sendControl('offer');
    this.after(15000, () => { if (!this.connected) this.fail(new Error('The other device did not accept this sync')); });
  }
  private async sendBusy(peer: string, session: string): Promise<void> {
    if (this.closed || this.failure || !this.controls) return;
    await this.controls.send({ type: 'busy', session, deviceId: this.options.deviceId }, { target: peer });
  }
  private async control(peer: string, message: Control): Promise<void> {
    if (this.closed || this.failure || !message || !['offer', 'accept', 'busy', 'finish', 'finished'].includes(message.type) ||
      !/^[a-f0-9-]{36}$/.test(message.session) || !/^[a-zA-Z0-9_-]{8,80}$/.test(message.deviceId) || message.deviceId === this.options.deviceId) return;
    if (message.type === 'offer') {
      if (!this.self) await this.selfReady;
      if (this.closed || this.failure) return;
      if (this.departed.has(peer)) return;
      if (this.offered || !this.self || peer >= this.self) { await this.sendBusy(peer, message.session); return; }
      this.offered = true;
      if (!await this.reserve()) {
        if (!this.closed && !this.failure) await this.sendBusy(peer, message.session);
        throw new Error('Another album is syncing; queued for retry');
      }
      if (this.closed || this.failure) return;
      if (this.departed.has(peer)) throw new Error('The other device disconnected');
      this.peer = peer; this.session = message.session; this.connected = true;
      await this.sendControl('accept'); this.readyResolve(false); return;
    }
    if (peer !== this.peer || message.session !== this.session) return;
    if (message.type === 'accept' && !this.connected) { this.connected = true; this.readyResolve(true); }
    else if (message.type === 'busy' && !this.connected) throw new Error('The other device is syncing another album; queued for retry');
    else if (message.type === 'finish') { await this.sendControl('finished'); this.gotFinish = true; this.finished?.(); }
    else if (message.type === 'finished') { this.gotFinish = true; this.finished?.(); }
  }
  private async sendControl(type: Control['type']): Promise<void> {
    if (this.closed || !this.controls || !this.peer || !this.session) throw new Error('Trystero connection closed');
    await this.controls.send({ type, session: this.session, deviceId: this.options.deviceId }, { target: this.peer });
  }
  async write(bytes: Uint8Array): Promise<void> {
    if (!this.connected || this.closed || this.failure || !this.data) throw this.failure ?? new Error('Trystero connection is not ready');
    for (let offset = 0; offset < bytes.length; offset += maximumChunk) {
      if (this.closed || this.failure) throw this.failure ?? new Error('Sync cancelled');
      await this.data.send(bytes.subarray(offset, offset + maximumChunk), { target: this.peer, metadata: this.session });
    }
  }
  async read(count: number): Promise<Uint8Array> {
    if (!Number.isInteger(count) || count < 1 || count > 8 * 1024 * 1024 || this.incoming) throw new Error('Invalid transport read');
    const result = new Uint8Array(count); let written = 0;
    while (written < count) {
      if (this.closed) throw new Error('Sync cancelled');
      const chunk = this.queue[0];
      if (!chunk) {
        if (this.failure) throw this.failure;
        await new Promise<void>(resolve => { const timer = this.after(60000, () => this.fail(new Error('Peer stopped sending data'))); this.wake = () => { clearTimeout(timer); this.timers.delete(timer); this.wake = undefined; resolve(); }; }); continue;
      }
      const size = Math.min(count - written, chunk.length - this.offset); result.set(chunk.subarray(this.offset, this.offset + size), written);
      written += size; this.offset += size; this.queued -= size;
      if (this.offset === chunk.length) { this.queue.shift(); this.offset = 0; }
    }
    return result;
  }
  async finish(): Promise<void> {
    if (this.gotFinish || this.closed) return;
    await new Promise<void>(resolve => { const timer = this.after(3000, resolve); this.finished = () => { clearTimeout(timer); this.timers.delete(timer); resolve(); }; void this.sendControl('finish').catch(() => resolve()); });
  }
  private fail(error: unknown): void {
    const first = !this.failure;
    this.failure ??= error instanceof Error ? error : new Error(String(error));
    this.selfReadyResolve(); this.stoppedResolve();
    this.readyReject(this.failure); this.wake?.(); this.finished?.();
    if (first) this.disconnected?.(this.failure);
  }
  close(): void {
    if (this.closed) return; this.closed = true; this.fail(new Error('Sync cancelled'));
    for (const timer of this.timers) clearTimeout(timer); this.timers.clear();
    this.queue = []; this.queued = 0;
    if (this.room && this.topic) {
      const topic = this.topic;
      const leaving = this.room.leave().catch(() => {}).finally(() => { if (departingRooms.get(topic) === leaving) departingRooms.delete(topic); });
      departingRooms.set(topic, leaving);
    }
    this.room = undefined;
  }
}
