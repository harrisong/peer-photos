import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { randomUUID } from 'node:crypto';

type ActionContext = { peerId: string; metadata?: string; byteLength: number };
type Sent = { data: unknown; options: { target?: string; metadata?: string } };

const state = vi.hoisted(() => ({ makeRoom: undefined as undefined | (() => unknown) }));
vi.mock('../../../network/node_modules/trystero/dist/index.mjs', () => ({ joinRoom: () => state.makeRoom!() }));
vi.mock('../../../network/node_modules/@trystero-p2p/ws-relay/dist/index.mjs', () => ({ joinRoom: () => state.makeRoom!() }));

import { TrysteroTransport, type TrysteroOptions } from '../../../network/src/transport';

class FakeAction<T> {
  private gate?: (context: ActionContext) => boolean | Promise<boolean>;
  private receiver?: (data: T, context: ActionContext) => void;
  readonly sent: Sent[] = [];
  onReceive(handler?: ((context: ActionContext) => boolean | Promise<boolean>) | null): void { this.gate = handler ?? undefined; }
  onMessage(handler?: ((data: T, context: ActionContext) => void) | null): void { this.receiver = handler ?? undefined; }
  async send(data: T, options: Sent['options'] = {}): Promise<void> { this.sent.push({ data, options }); }
  async receive(peerId: string, data: T, metadata?: string): Promise<void> {
    const byteLength = data instanceof Uint8Array ? data.byteLength : new TextEncoder().encode(JSON.stringify(data)).byteLength;
    const context = { peerId, metadata, byteLength };
    if (this.gate) {
      const allowed = await this.gate(context);
      if (!allowed) return;
    }
    this.receiver?.(data, context);
  }
  deliver(peerId: string, data: T, metadata?: string): void {
    const byteLength = data instanceof Uint8Array ? data.byteLength : new TextEncoder().encode(JSON.stringify(data)).byteLength;
    this.receiver?.(data, { peerId, metadata, byteLength });
  }
}

class FakeRoom {
  readonly actions = new Map<string, FakeAction<unknown>>();
  readonly peers: Record<string, unknown> = {};
  joinHandler?: (peer: { peerId: string }) => void;
  leaveHandler?: (peer: { peerId: string }) => void;
  errorHandler?: (error: { code: string; message: string }) => void;
  left = false;
  constructor(private readonly selfId: string, private readonly selfDeferred?: Promise<{ peerId: string }>) {}
  makeAction<T>(name: string): FakeAction<T> {
    let action = this.actions.get(name);
    if (!action) { action = new FakeAction<unknown>(); this.actions.set(name, action); }
    return action as FakeAction<T>;
  }
  control(): FakeAction<Record<string, string>> { return this.makeAction<Record<string, string>>('peerphotos-link-v1'); }
  data(): FakeAction<Uint8Array> { return this.makeAction<Uint8Array>('peerphotos-bytes-v1'); }
  getSelf(): Promise<{ peerId: string }> { return this.selfDeferred ?? Promise.resolve({ peerId: this.selfId }); }
  getPeers(): Record<string, unknown> { return this.peers; }
  onPeerJoin(handler: (peer: { peerId: string }) => void): void { this.joinHandler = handler; }
  onPeerLeave(handler: (peer: { peerId: string }) => void): void { this.leaveHandler = handler; }
  onError(handler: (error: { code: string; message: string }) => void): void { this.errorHandler = handler; }
  async leave(): Promise<void> { this.left = true; }
  join(peerId: string): void { this.peers[peerId] = {}; this.joinHandler?.({ peerId }); }
  leavePeer(peerId: string): void { delete this.peers[peerId]; this.leaveHandler?.({ peerId }); }
}

const options: TrysteroOptions = {
  albumId: 'album-fixture-0001', secret: 'a1'.repeat(32), deviceId: 'device-aaaaaaaa',
  config: { strategy: 'ws-relay', relayUrls: ['ws://127.0.0.1:1/relay'], iceServers: [], forceRelay: false, localOnly: false },
};
const remoteDevice = 'device-bbbbbbbb';
const transports: TrysteroTransport[] = [];

function track(transport: TrysteroTransport): TrysteroTransport { transports.push(transport); return transport; }
async function until(check: () => boolean, timeout = 1000): Promise<void> {
  const deadline = Date.now() + timeout;
  while (!check()) {
    if (Date.now() > deadline) throw new Error('Timed out waiting for test condition');
    await new Promise(resolve => setTimeout(resolve, 2));
  }
}
async function flush(): Promise<void> { for (let index = 0; index < 20; index++) await Promise.resolve(); }
function deferred<T>(): { promise: Promise<T>; resolve: (value: T) => void } {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>(yes => { resolve = yes; });
  return { promise, resolve };
}
function offer(session: string): Record<string, string> { return { type: 'offer', session, deviceId: remoteDevice }; }
const reserve = (): boolean => true;

beforeEach(() => { state.makeRoom = undefined; });
afterEach(() => { for (const transport of transports.splice(0)) transport.close(); });

test('accepts a lower-peer offer that arrives before the local identity resolves', async () => {
  const self = deferred<{ peerId: string }>();
  const room = new FakeRoom('', self.promise);
  state.makeRoom = () => room;
  const reserveMock = vi.fn(reserve);
  const transport = track(new TrysteroTransport(options, reserveMock, () => {}));
  const connected = transport.connect();
  await until(() => Boolean(room.actions.get('peerphotos-link-v1') && room.actions.get('peerphotos-bytes-v1')));
  const session = randomUUID();
  const remote = 'peer-0000-client';
  await room.control().receive(remote, offer(session));
  await flush();
  expect(room.control().sent).toEqual([]);
  self.resolve({ peerId: 'peer-zzzz-local' });
  await expect(connected).resolves.toBe(false);
  expect(reserveMock).toHaveBeenCalledTimes(1);
  expect(room.control().sent).toEqual([{ data: { type: 'accept', session, deviceId: options.deviceId }, options: { target: remote } }]);
});

test('answers busy instead of accepting an offer from a higher peer', async () => {
  const self = deferred<{ peerId: string }>();
  const room = new FakeRoom('', self.promise);
  state.makeRoom = () => room;
  const reserveMock = vi.fn(reserve);
  const transport = track(new TrysteroTransport(options, reserveMock, () => {}));
  const connected = transport.connect(); connected.catch(() => {});
  await until(() => Boolean(room.actions.get('peerphotos-link-v1')));
  const session = randomUUID();
  const remote = 'peer-zzzz-other';
  await room.control().receive(remote, offer(session));
  self.resolve({ peerId: 'peer-aaaa-local' });
  await until(() => room.control().sent.length === 1);
  expect(reserveMock).not.toHaveBeenCalled();
  expect(room.control().sent).toEqual([{ data: { type: 'busy', session, deviceId: options.deviceId }, options: { target: remote } }]);
  transport.close();
  await expect(connected).rejects.toThrow('Sync cancelled');
});

test('close unblocks a pending identity lookup and ignores late offers', async () => {
  const self = deferred<{ peerId: string }>();
  const room = new FakeRoom('', self.promise);
  state.makeRoom = () => room;
  const transport = track(new TrysteroTransport(options, reserve, () => {}));
  const connected = transport.connect(); connected.catch(() => {});
  await until(() => Boolean(room.actions.get('peerphotos-link-v1')));
  transport.close();
  await expect(connected).rejects.toThrow('Sync cancelled');
  await room.control().receive('peer-aaaa-other', offer(randomUUID()));
  self.resolve({ peerId: 'peer-zzzz-local' });
  await flush();
  expect(room.control().sent).toEqual([]);
  expect(room.left).toBe(true);
});

test('fails when the peer leaves while an outgoing reservation is pending', async () => {
  const room = new FakeRoom('peer-aaaa-local');
  state.makeRoom = () => room;
  const reservation = deferred<boolean>();
  const reserveMock = vi.fn(() => reservation.promise);
  const progress = vi.fn();
  const disconnected = vi.fn();
  const transport = track(new TrysteroTransport(options, reserveMock, progress, undefined, disconnected));
  const connected = transport.connect(); connected.catch(() => {});
  await until(() => progress.mock.calls.some(call => String(call[0]).includes('Waiting')));
  const remote = 'peer-zzzz-other';
  room.join(remote);
  await until(() => reserveMock.mock.calls.length === 1);
  room.leavePeer(remote);
  reservation.resolve(true);
  await expect(connected).rejects.toThrow('The other device disconnected');
  expect(room.control().sent).toEqual([]);
  expect(disconnected).toHaveBeenCalledTimes(1);
});

test('fails without accepting when the peer leaves during an incoming reservation', async () => {
  const room = new FakeRoom('peer-zzzz-local');
  state.makeRoom = () => room;
  const reservation = deferred<boolean>();
  const reserveMock = vi.fn(() => reservation.promise);
  const transport = track(new TrysteroTransport(options, reserveMock, () => {}));
  const connected = transport.connect(); connected.catch(() => {});
  await until(() => Boolean(room.actions.get('peerphotos-link-v1')));
  const remote = 'peer-aaaa-other';
  const session = randomUUID();
  await room.control().receive(remote, offer(session));
  await until(() => reserveMock.mock.calls.length === 1);
  room.leavePeer(remote);
  reservation.resolve(true);
  await expect(connected).rejects.toThrow('The other device disconnected');
  expect(room.control().sent).toEqual([]);
});

test('rejects outgoing and incoming handshakes when the album reservation is busy', async () => {
  const outgoingRoom = new FakeRoom('peer-aaaa-local');
  state.makeRoom = () => outgoingRoom;
  const progress = vi.fn();
  const outgoing = track(new TrysteroTransport(options, () => false, progress));
  const outgoingConnected = outgoing.connect(); outgoingConnected.catch(() => {});
  await until(() => progress.mock.calls.some(call => String(call[0]).includes('Waiting')));
  outgoingRoom.join('peer-zzzz-other');
  await expect(outgoingConnected).rejects.toThrow('Another album is syncing; queued for retry');
  expect(outgoingRoom.control().sent).toEqual([]);

  const incomingRoom = new FakeRoom('peer-zzzz-local');
  state.makeRoom = () => incomingRoom;
  const incoming = track(new TrysteroTransport(options, () => false, () => {}));
  const incomingConnected = incoming.connect(); incomingConnected.catch(() => {});
  await until(() => Boolean(incomingRoom.actions.get('peerphotos-link-v1')));
  const remote = 'peer-aaaa-other';
  const session = randomUUID();
  await incomingRoom.control().receive(remote, offer(session));
  await expect(incomingConnected).rejects.toThrow('Another album is syncing; queued for retry');
  expect(incomingRoom.control().sent).toEqual([{ data: { type: 'busy', session, deviceId: options.deviceId }, options: { target: remote } }]);
});

test('fails a handshake when the other device answers busy', async () => {
  const room = new FakeRoom('peer-aaaa-local');
  state.makeRoom = () => room;
  const progress = vi.fn();
  const disconnected = vi.fn();
  const transport = track(new TrysteroTransport(options, reserve, progress, undefined, disconnected));
  const connected = transport.connect(); connected.catch(() => {});
  await until(() => progress.mock.calls.some(call => String(call[0]).includes('Waiting')));
  const remote = 'peer-zzzz-other';
  room.join(remote);
  await until(() => room.control().sent.length === 1);
  const session = (room.control().sent[0]!.data as Record<string, string>).session!;
  await room.control().receive(remote, { type: 'busy', session, deviceId: remoteDevice });
  await expect(connected).rejects.toThrow('The other device is syncing another album; queued for retry');
  expect(room.control().sent.map(sent => (sent.data as Record<string, string>).type)).toEqual(['offer']);
  expect(disconnected).toHaveBeenCalledTimes(1);
});

test('completes a handshake, ignores invalid frames, chunks writes and finishes', async () => {
  const room = new FakeRoom('peer-aaaa-local');
  state.makeRoom = () => room;
  const transport = track(new TrysteroTransport(options, reserve, () => {}));
  const connected = transport.connect();
  await until(() => Boolean(room.actions.get('peerphotos-bytes-v1')));
  await until(() => room.joinHandler !== undefined);
  const remote = 'peer-zzzz-other';
  room.join(remote);
  await until(() => room.control().sent.length === 1);
  const session = (room.control().sent[0]!.data as Record<string, string>).session!;
  expect(session).toMatch(/^[a-f0-9-]{36}$/);
  expect(room.control().sent[0]).toEqual({ data: { type: 'offer', session, deviceId: options.deviceId }, options: { target: remote } });

  await room.control().receive(remote, { type: 'accept', session: 'invalid', deviceId: remoteDevice });
  await room.control().receive(remote, { type: 'accept', session, deviceId: options.deviceId });
  await room.control().receive(remote, { type: 'accept', session, deviceId: 'short' });
  await room.control().receive(remote, { type: 'offer', session, deviceId: 'short' });
  await room.control().receive(remote, { type: 'other', session, deviceId: remoteDevice });
  await flush();
  expect(room.control().sent).toHaveLength(1);
  await room.control().receive(remote, { type: 'accept', session, deviceId: remoteDevice });
  await expect(connected).resolves.toBe(true);

  await room.data().receive('peer-other', new Uint8Array([99]), session);
  await room.data().receive(remote, new Uint8Array([98]), 'wrong-session');
  await room.data().receive(remote, new Uint8Array(65537), session);
  await room.data().receive(remote, new Uint8Array(65536).fill(7), session);
  await room.data().receive(remote, new Uint8Array([1, 2, 3]), session);
  const read = await transport.read(65539);
  expect(read[0]).toBe(7);
  expect(read[65535]).toBe(7);
  expect(Array.from(read.subarray(65536))).toEqual([1, 2, 3]);

  const payload = new Uint8Array(65546).fill(9);
  await transport.write(payload);
  expect(room.data().sent).toHaveLength(2);
  expect((room.data().sent[0]!.data as Uint8Array).length).toBe(65536);
  expect((room.data().sent[1]!.data as Uint8Array).length).toBe(10);
  expect(room.data().sent[0]!.options).toEqual({ target: remote, metadata: session });

  const finishing = transport.finish();
  await until(() => room.control().sent.some(sent => (sent.data as Record<string, string>).type === 'finish'));
  await room.control().receive(remote, { type: 'finished', session, deviceId: remoteDevice });
  await finishing;
  await transport.finish();
  expect(room.control().sent.map(sent => (sent.data as Record<string, string>).type)).toEqual(['offer', 'finish']);
});

test('rejects a pending read when the connected peer leaves', async () => {
  const room = new FakeRoom('peer-aaaa-local');
  state.makeRoom = () => room;
  const disconnected = vi.fn();
  const transport = track(new TrysteroTransport(options, reserve, () => {}, undefined, disconnected));
  const connected = transport.connect();
  await until(() => room.joinHandler !== undefined);
  const remote = 'peer-zzzz-other';
  room.join(remote);
  await until(() => room.control().sent.length === 1);
  const session = (room.control().sent[0]!.data as Record<string, string>).session!;
  await room.control().receive(remote, { type: 'accept', session, deviceId: remoteDevice });
  await expect(connected).resolves.toBe(true);
  const read = transport.read(4); read.catch(() => {});
  await flush();
  room.leavePeer(remote);
  await expect(read).rejects.toThrow('The other device disconnected');
  expect(disconnected).toHaveBeenCalledTimes(1);
  await expect(transport.write(new Uint8Array([1]))).rejects.toThrow('The other device disconnected');
});
