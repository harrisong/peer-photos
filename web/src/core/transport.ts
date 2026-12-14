import { concat, decode, encode, room } from './crypto';
import { MAX_FRAME, MAX_PHOTO_BYTES, relaySchema, type Album, type Device } from './models';

export interface Transport { read(count: number): Promise<Uint8Array>; write(data: Uint8Array): Promise<void> }
export function frame(data: Uint8Array): Uint8Array { const header = new Uint8Array(4); new DataView(header.buffer).setUint32(0, data.length); return concat(header, data); }
export async function readFrame(transport: Transport, max = MAX_FRAME): Promise<Uint8Array> {
  const header = await transport.read(4);
  const count = new DataView(header.buffer, header.byteOffset, 4).getUint32(0);
  if (count < 1 || count > max) throw new Error('Peer sent an invalid frame length');
  return transport.read(count);
}
export async function writeFrame(transport: Transport, data: Uint8Array): Promise<void> { if (!data.length || data.length > MAX_FRAME) throw new Error('Frame size limit exceeded'); await transport.write(frame(data)); }

export class RelayTransport implements Transport {
  private socket: WebSocket;
  private queue: Uint8Array[] = [];
  private queued = 0;
  private offset = 0;
  private wake?: () => void;
  private failure?: Error;
  private closed = false;
  private opened: Promise<void>;
  readTimeout = 330_000;
  constructor(url: string) {
    this.socket = new WebSocket(url, 'peerphotos.browser.v1');
    this.socket.binaryType = 'arraybuffer';
    this.opened = new Promise((resolve, reject) => {
      const timer = setTimeout(() => { this.fail(new Error('Could not reach the relay. Check its address and HTTPS certificate.')); }, 20_000);
      const onError = () => { clearTimeout(timer); reject(this.failure ?? new Error('Could not reach the relay. Its browser support may need updating.')); };
      this.socket.addEventListener('open', () => { clearTimeout(timer); resolve(); }, { once: true });
      this.socket.addEventListener('error', onError, { once: true });
      this.socket.addEventListener('close', onError, { once: true });
    });
    // Attach a rejection handler immediately; callers still receive the error.
    void this.opened.catch(() => {});
    this.socket.addEventListener('message', event => {
      if (!(event.data instanceof ArrayBuffer) || !event.data.byteLength || event.data.byteLength > MAX_FRAME + 4) return this.fail(new Error('Invalid relay message'));
      this.queued += event.data.byteLength;
      // A browser WebSocket cannot pause reads. Allow one maximum-sized
      // in-flight original plus its inventory while keeping a hard bound.
      if (this.queued > MAX_PHOTO_BYTES + MAX_FRAME + 65536) return this.fail(new Error('The peer exceeded the receive buffer limit'));
      this.queue.push(new Uint8Array(event.data)); this.wake?.();
    });
    this.socket.addEventListener('close', event => { this.failure ??= new Error(event.reason || 'The peer disconnected. Reconnect to finish syncing.'); this.wake?.(); });
    this.socket.addEventListener('error', () => { this.failure ??= new Error('Relay connection failed. Check the address, access token, and connection.'); this.wake?.(); });
  }
  async join(album: Album, device: Device, waiting: () => void): Promise<boolean> {
    const relay = relaySchema.parse(album.relay);
    await this.opened;
    await writeFrame(this, encode(JSON.stringify({ type: 'join', version: 1, room: await room(album.secret, album.state.id), deviceId: device.id, accessToken: relay.accessToken })));
    const reply = async (): Promise<{ type?: string; role?: string }> => JSON.parse(decode(await readFrame(this, 4096)));
    let message = await reply();
    if (message.type === 'waiting') { waiting(); message = await reply(); }
    if (message.type !== 'paired' || !['client', 'server'].includes(message.role ?? '')) throw new Error('The relay could not pair this album');
    this.readTimeout = 60_000;
    return message.role === 'client';
  }
  async read(count: number): Promise<Uint8Array> {
    if (count < 1 || count > MAX_FRAME) throw new Error('Invalid read length');
    const result = new Uint8Array(count); let written = 0;
    while (written < count) {
      if (this.closed) throw new Error('Sync cancelled');
      const current = this.queue[0];
      if (!current) {
        if (this.failure) throw this.failure;
        await new Promise<void>((resolve, reject) => {
          const timer = setTimeout(() => { this.wake = undefined; this.fail(new Error('Sync timed out. Open PeerPhotos on the other device and reconnect.')); reject(this.failure); }, this.readTimeout);
          this.wake = () => { clearTimeout(timer); this.wake = undefined; resolve(); };
        });
        continue;
      }
      const size = Math.min(count - written, current.length - this.offset);
      result.set(current.subarray(this.offset, this.offset + size), written);
      written += size; this.offset += size; this.queued -= size;
      if (this.offset === current.length) { this.queue.shift(); this.offset = 0; }
    }
    return result;
  }
  async write(data: Uint8Array): Promise<void> {
    await this.opened;
    const deadline = Date.now() + 60_000;
    while (this.socket.bufferedAmount > 512 * 1024) {
      this.ensureOpen();
      if (Date.now() > deadline) throw new Error('The relay stopped receiving data');
      await new Promise(resolve => setTimeout(resolve, 15));
    }
    this.ensureOpen(); this.socket.send(Uint8Array.from(data));
  }
  private ensureOpen(): void { if (this.closed || this.failure || this.socket.readyState !== WebSocket.OPEN) throw this.failure ?? new Error('Sync connection closed'); }
  private fail(error: Error): void { this.failure = error; this.socket.close(); this.wake?.(); }
  close(): void { this.closed = true; this.socket.close(1000, 'Sync finished'); this.queue = []; this.queued = 0; this.offset = 0; this.wake?.(); }
}
