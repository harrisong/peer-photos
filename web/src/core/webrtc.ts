import { z } from 'zod';
import { encode } from './crypto';
import { MAX_FRAME, MAX_PHOTO_BYTES, idSchema, isLocalIce, managedSchema, parseIceServers, type Album, type Device, type ManagedConfig } from './models';
import type { Transport } from './transport';
import { managedChannel, signSignal, verifySignal, type Signal } from './signaling';

const FINISH = 'peerphotos-finish-v1'; const FINISH_ACK = 'peerphotos-finish-ack-v1';
export const localSignalingUnavailable = 'Offline Wi-Fi unavailable. Keep the host open on the same Wi-Fi and allow local-network access in Chrome or Edge.';
const candidateSchema = z.object({ candidate: z.string().min(1).max(4096), sdpMid: z.string().max(64).nullable().optional(), sdpMLineIndex: z.number().int().min(0).max(64).default(0) });
function deferred<T>() {
  let resolve!: (value: T) => void; let reject!: (error: Error) => void;
  const promise = new Promise<T>((yes, no) => { resolve = yes; reject = no; }); void promise.catch(() => {});
  return { promise, resolve, reject };
}

/** Managed signaling carries authenticated SDP/ICE only; originals use SCTP/DTLS. */
export class WebRtcTransport implements Transport {
  private config: ManagedConfig;
  private ws?: WebSocket;
  private pc?: RTCPeerConnection;
  private data?: RTCDataChannel;
  private peerId = ''; private remoteId?: string; private session?: string; private channel = '';
  private instance = crypto.randomUUID(); private sequence = 0;
  private receivedSequence = new Map<string, number>();
  private roster = new Set<string>(); private subscribed = false; private initiator = false;
  private incoming = Promise.resolve(); private outgoing = Promise.resolve();
  private localSdpSent = false; private remoteSdpSet = false;
  private localIce: RTCIceCandidateInit[] = []; private remoteIce: RTCIceCandidateInit[] = [];
  private servers: RTCIceServer[] = [];
  private ready = deferred<boolean>(); private finishAck = deferred<void>();
  private queue: Uint8Array[] = []; private queued = 0; private offset = 0; private wake?: () => void;
  private failure?: Error; private closed = false; private dataOpen = false;
  private timers = new Set<ReturnType<typeof setTimeout>>();
  path = 'WebRTC';
  constructor(private album: Album, private device: Device, private progress: (message: string) => void, private reserve: () => boolean = () => true) { this.config = managedSchema.parse(album.webrtc); }
  async connect(): Promise<boolean> {
    this.channel = await managedChannel(this.album, this.config.channelPrefix);
    if (this.closed) throw new Error('Sync cancelled');
    const url = new URL(this.config.signalingUrl); if (!this.config.localOnly) url.searchParams.set('key', this.config.publishableKey);
    try { this.ws = new WebSocket(url); } catch (error) { if (this.config.localOnly) throw new Error(localSignalingUnavailable); throw error; }
    this.after(20_000, () => { if (!this.peerId) this.fail(new Error(this.config.localOnly ? localSignalingUnavailable : 'Signaling timed out. Check the Metered publishable key and network.')); });
    this.after(330_000, () => { if (!this.dataOpen) this.fail(new Error('No album member is available yet. Keep the other app open.')); });
    this.ws.addEventListener('message', event => {
      this.incoming = this.incoming.then(async () => {
        if (this.closed) return;
        if (typeof event.data !== 'string' || encode(event.data).length > 65536) throw new Error('Invalid signaling message');
        await this.handle(JSON.parse(event.data) as Record<string, unknown>);
      }).catch(error => this.fail(error instanceof Error ? error : new Error('Invalid signaling message')));
    });
    this.ws.addEventListener('error', () => { if (!this.dataOpen) this.fail(new Error(this.config.localOnly ? localSignalingUnavailable : 'Managed signaling failed. Check the publishable key and network.')); });
    this.ws.addEventListener('close', () => { if (!this.dataOpen) this.fail(new Error(this.config.localOnly ? localSignalingUnavailable : 'Signaling closed before WebRTC connected. Check key permissions and quota.')); });
    return this.ready.promise;
  }
  private after(delay: number, action: () => void): void { const timer = setTimeout(() => { this.timers.delete(timer); if (!this.closed) action(); }, delay); this.timers.add(timer); }
  private send(value: unknown): void {
    const text = JSON.stringify(value);
    if (encode(text).length > 65536) throw new Error('Signaling message exceeds the provider limit');
    if (this.ws?.readyState !== WebSocket.OPEN) throw new Error('Signaling connection is closed');
    this.ws.send(text);
  }
  private signal(kind: Signal['kind'], to: string, session: string, payload: unknown): Promise<void> {
    const task = this.outgoing.then(async () => {
      if (this.closed) return;
      const data = await signSignal({ version: 1, channel: this.channel, from: this.peerId, to, session, kind, sequence: ++this.sequence, payload: JSON.stringify(payload) }, this.album.secret);
      this.send({ type: to === '*' ? 'publish' : 'send', ...(to === '*' ? { channel: this.channel } : { to }), data, requestId: `sig-${this.sequence}` });
    });
    this.outgoing = task.catch(error => this.fail(error instanceof Error ? error : new Error('Signaling failed')));
    return task;
  }
  private async hello(): Promise<void> { if (this.subscribed) await this.signal('hello', '*', this.instance, { deviceId: this.device.id }); }
  private async handle(message: Record<string, unknown>): Promise<void> {
    if (message.type === 'welcome') {
      if (this.peerId) throw new Error('Unexpected signaling welcome');
      this.peerId = z.string().regex(/^[!-~]{1,128}$/).parse(message.peerId);
      const fromWelcome = (message.metadata as { iceServers?: unknown } | undefined)?.iceServers;
      const servers = this.config.localOnly ? [] : this.config.iceServers.length ? this.config.iceServers : parseIceServers(fromWelcome);
      if (this.config.forceRelay && !servers.some(server => server.urls.some(url => /^turns?:/.test(url)))) throw new Error('Force TURN needs TURN credentials');
      this.servers = servers.map(server => ({ urls: server.urls, username: server.username ?? undefined, credential: server.credential ?? undefined }));
      this.send({ type: 'subscribe', channel: this.channel, requestId: 'subscribe' });
      this.progress(this.config.localOnly ? 'Waiting for an album member on local Wi-Fi' : 'Waiting for an album member on Metered. Keep the other app open.');
    } else if (message.type === 'ack' && message.requestId === 'subscribe') { this.subscribed = true; await this.hello(); }
    else if (message.type === 'error') {
      if (this.dataOpen) return;
      throw new Error(message.code === 'channel_not_authorized' ? `Allow ${this.config.channelPrefix}* in the Metered key’s channel patterns` : message.code === 'action_not_permitted' ? 'Enable Publish, Subscribe, Presence and Send on the Metered publishable key' : message.code === 'peer_not_found' ? 'The other device went offline. Reconnect on both devices.' : 'Metered rejected the request. Check key permissions and usage limits.');
    } else if (message.type === 'presence' && message.channel === this.channel) {
      const list = z.array(z.object({ peerId: z.string().regex(/^[!-~]{1,128}$/) })).max(64);
      const joined = list.parse(message.joined ?? []); const left = list.parse(message.left ?? []);
      for (const peer of joined) if (peer.peerId !== this.peerId) this.roster.add(peer.peerId);
      if (this.roster.size > 64) throw new Error('Too many members are trying to sync this album');
      for (const peer of left) { this.roster.delete(peer.peerId); if (peer.peerId === this.remoteId && !this.dataOpen) throw new Error('The other device left. Reconnect on both devices.'); }
      if (joined.length) await this.hello();
    } else if (message.type === 'direct' || (message.type === 'message' && message.channel === this.channel)) {
      if (!this.peerId || typeof message.from !== 'string' || message.from === this.peerId) return;
      const signal = await verifySignal(message.data, this.album.secret, this.channel, message.from, this.peerId);
      if (!signal || (signal.kind === 'hello') !== (message.type === 'message') || signal.sequence <= (this.receivedSequence.get(signal.from) ?? 0)) return;
      if (this.receivedSequence.size >= 64 && !this.receivedSequence.has(signal.from)) return;
      this.receivedSequence.set(signal.from, signal.sequence);
      await this.receiveSignal(signal);
    } else if (message.type === 'going_away' && !this.dataOpen) throw new Error('Signaling is restarting. Try again in a moment.');
  }
  private async receiveSignal(signal: Signal): Promise<void> {
    const payload: unknown = JSON.parse(signal.payload);
    if (signal.kind === 'hello') {
      const { deviceId } = z.object({ deviceId: idSchema }).parse(payload);
      if (deviceId === this.device.id || this.remoteId || this.peerId >= signal.from) return;
      this.setup(signal.from, crypto.randomUUID(), true);
      const offer = await this.pc!.createOffer(); await this.pc!.setLocalDescription(offer); await this.sendSdp('offer', offer.sdp!);
    } else if (signal.kind === 'offer') {
      if (signal.from >= this.peerId) return;
      if (this.remoteId) { if (this.remoteId !== signal.from || this.session !== signal.session) await this.signal('busy', signal.from, signal.session, {}); return; }
      this.setup(signal.from, signal.session, false);
      await this.pc!.setRemoteDescription({ type: 'offer', sdp: this.sdp(payload) }); this.remoteSdpSet = true; await this.flushRemoteIce();
      const answer = await this.pc!.createAnswer(); await this.pc!.setLocalDescription(answer); await this.sendSdp('answer', answer.sdp!);
    } else if (signal.kind === 'answer') {
      if (signal.from !== this.remoteId || signal.session !== this.session || !this.initiator || this.remoteSdpSet) return;
      await this.pc!.setRemoteDescription({ type: 'answer', sdp: this.sdp(payload) }); this.remoteSdpSet = true; await this.flushRemoteIce();
    } else if (signal.kind === 'ice') {
      if (signal.from !== this.remoteId || signal.session !== this.session) return;
      const candidate = candidateSchema.parse(payload);
      if (this.config.localOnly && !isLocalIce(candidate.candidate)) return;
      if (this.remoteSdpSet) await this.pc!.addIceCandidate(candidate);
      else { if (this.remoteIce.length >= 256) throw new Error('Too many ICE candidates'); this.remoteIce.push(candidate); }
    } else if (signal.kind === 'busy' && signal.from === this.remoteId && signal.session === this.session && !this.dataOpen) throw new Error('That member is already syncing. Try again when their sync finishes.');
  }
  private sdp(value: unknown): string { const sdp = z.object({ sdp: z.string().min(10).max(48000) }).parse(value).sdp; if (this.config.localOnly && sdp.split(/\r?\n/).some(line => line.startsWith('a=candidate:') && !isLocalIce(line.slice(2)))) throw new Error('Offline Wi-Fi requires local ICE candidates'); return sdp; }
  private async sendSdp(kind: 'offer' | 'answer', sdp: string): Promise<void> {
    await this.signal(kind, this.remoteId!, this.session!, { sdp }); this.localSdpSent = true;
    for (const candidate of this.localIce) await this.signal('ice', this.remoteId!, this.session!, candidate);
    this.localIce = [];
  }
  private async flushRemoteIce(): Promise<void> { for (const candidate of this.remoteIce) await this.pc!.addIceCandidate(candidate); this.remoteIce = []; }
  private setup(remote: string, session: string, initiator: boolean): void {
    if (!this.reserve()) throw new Error('Another album is syncing; queued for retry');
    this.remoteId = remote; this.session = session; this.initiator = initiator;
    this.progress(this.config.localOnly ? 'Connecting directly over local Wi-Fi…' : this.config.forceRelay ? 'Connecting through TURN…' : 'Finding a direct WebRTC path, with TURN fallback…');
    this.pc = new RTCPeerConnection({ iceServers: this.servers, iceTransportPolicy: this.config.forceRelay ? 'relay' : 'all' });
    this.pc.onicecandidate = event => {
      if (!event.candidate || this.closed) return;
      if (this.config.localOnly && !isLocalIce(event.candidate.candidate)) return;
      const candidate = { candidate: event.candidate.candidate, sdpMid: event.candidate.sdpMid, sdpMLineIndex: event.candidate.sdpMLineIndex ?? 0 };
      if (this.localSdpSent) void this.signal('ice', this.remoteId!, this.session!, candidate).catch(() => {});
      else if (this.localIce.length < 256) this.localIce.push(candidate); else this.fail(new Error('Too many ICE candidates'));
    };
    this.pc.onconnectionstatechange = () => { if (this.pc?.connectionState === 'failed') this.fail(new Error('WebRTC ICE failed. Check TURN credentials and retry.')); };
    this.pc.ondatachannel = event => this.attach(event.channel);
    if (initiator) this.attach(this.pc.createDataChannel('peerphotos-v1', { ordered: true }));
    this.after(60_000, () => { if (!this.dataOpen) this.fail(new Error('WebRTC could not connect. Check TURN URLs, username, credential and network, then retry.')); });
  }
  private attach(channel: RTCDataChannel): void {
    if (this.data || channel.label !== 'peerphotos-v1' || !channel.ordered || channel.maxRetransmits !== null || channel.maxPacketLifeTime !== null || this.closed) { channel.close(); return; }
    this.data = channel; channel.binaryType = 'arraybuffer';
    channel.onopen = () => {
      this.dataOpen = true;
      this.path = this.config.forceRelay ? 'TURN relay' : 'WebRTC'; this.ready.resolve(this.initiator);
      void this.connectionPath().then(path => { this.path = path; });
    };
    channel.onmessage = event => {
      if (typeof event.data === 'string') {
        if (event.data === FINISH) { if (channel.readyState === 'open') channel.send(FINISH_ACK); }
        else if (event.data === FINISH_ACK) this.finishAck.resolve();
        else this.fail(new Error('Unexpected WebRTC control message'));
        return;
      }
      if (!(event.data instanceof ArrayBuffer) || !event.data.byteLength || event.data.byteLength > 65536) return this.fail(new Error('Invalid WebRTC data fragment'));
      this.queued += event.data.byteLength;
      if (this.queued > MAX_PHOTO_BYTES + MAX_FRAME + 65536) return this.fail(new Error('Peer exceeded the receive buffer limit'));
      this.queue.push(new Uint8Array(event.data)); this.wake?.();
    };
    channel.onclose = () => { this.failure ??= new Error('WebRTC data channel closed'); if (!this.dataOpen) this.ready.reject(this.failure); this.wake?.(); };
    channel.onerror = () => this.fail(new Error('WebRTC data channel failed'));
  }
  private async connectionPath(): Promise<string> {
    try {
      const stats = await this.pc!.getStats(); const values = [...stats.values()];
      const pairId = values.find(value => value.type === 'transport' && value.selectedCandidatePairId)?.selectedCandidatePairId;
      const pair = pairId ? stats.get(pairId) : values.find(value => value.type === 'candidate-pair' && value.state === 'succeeded' && value.nominated);
      if (pair) return stats.get(pair.localCandidateId)?.candidateType === 'relay' || stats.get(pair.remoteCandidateId)?.candidateType === 'relay' ? 'TURN relay' : 'Direct WebRTC';
    } catch { /* The data channel can be usable before a stats report is ready. */ }
    return this.config.forceRelay ? 'TURN relay' : 'WebRTC';
  }
  async read(count: number): Promise<Uint8Array> {
    if (count < 1 || count > MAX_FRAME) throw new Error('Invalid read length');
    const result = new Uint8Array(count); let written = 0;
    while (written < count) {
      if (this.closed) throw this.failure ?? new Error('Sync cancelled');
      const current = this.queue[0];
      if (!current) {
        if (this.failure) throw this.failure;
        await new Promise<void>((resolve, reject) => { const timer = setTimeout(() => { this.wake = undefined; reject(new Error('Peer stopped sending data. Reconnect to finish.')); }, 60_000); this.wake = () => { clearTimeout(timer); this.wake = undefined; resolve(); }; });
        continue;
      }
      const size = Math.min(count - written, current.length - this.offset); result.set(current.subarray(this.offset, this.offset + size), written);
      written += size; this.offset += size; this.queued -= size;
      if (this.offset === current.length) { this.queue.shift(); this.offset = 0; }
    }
    return result;
  }
  async write(bytes: Uint8Array): Promise<void> {
    for (let offset = 0; offset < bytes.length; offset += 12000) {
      const deadline = Date.now() + 60_000;
      while (this.data && this.data.bufferedAmount > 256 * 1024 && !this.closed) { if (Date.now() > deadline) throw new Error('Peer stopped receiving WebRTC data'); await new Promise(resolve => setTimeout(resolve, 10)); }
      if (this.closed || this.failure || this.data?.readyState !== 'open') throw this.failure ?? new Error('WebRTC data channel closed');
      this.data.send(Uint8Array.from(bytes.subarray(offset, offset + 12000)));
    }
  }
  async finish(): Promise<void> {
    if (this.data?.readyState !== 'open') return;
    try { this.data.send(FINISH); await Promise.race([this.finishAck.promise, new Promise(resolve => setTimeout(resolve, 3000))]); } catch { /* All photo ACKs have already completed. */ }
  }
  private fail(error: Error): void { if (this.closed) return; this.closed = true; this.failure = error; this.queue = []; this.ready.reject(error); this.finishAck.resolve(); this.wake?.(); this.dispose(); }
  private dispose(): void { this.ws?.close(); this.data?.close(); this.pc?.close(); this.timers.forEach(clearTimeout); this.timers.clear(); }
  close(): void { if (this.closed) return; this.closed = true; this.ready.reject(new Error('Sync cancelled')); this.finishAck.resolve(); this.queue = []; this.wake?.(); this.dispose(); }
}
