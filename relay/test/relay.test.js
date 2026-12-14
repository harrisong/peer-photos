import test from 'node:test';
import assert from 'node:assert/strict';
import { once } from 'node:events';
import { randomBytes } from 'node:crypto';
import WebSocket from 'ws';
import { createRelay, decodeJoin, frame } from '../src/server.js';

const token = 'test-relay-access-token-123456';
const room = 'ab'.repeat(32);
async function setup(t, options = {}) {
  const relay = createRelay({ accessToken: token, ...options });
  relay.server.listen(0, '127.0.0.1');
  await once(relay.server, 'listening');
  t.after(() => relay.close());
  return `ws://127.0.0.1:${relay.server.address().port}/ws`;
}
async function connect(url, accessToken = token, browser = false) {
  const ws = browser ? new WebSocket(url, 'peerphotos.browser.v1') : new WebSocket(url, { headers: { Authorization: `Bearer ${accessToken}` } });
  const queue = []; let waiting;
  ws.on('message', data => { if (waiting) { const resolve = waiting; waiting = null; resolve(data); } else queue.push(data); });
  const next = () => queue.length ? Promise.resolve(queue.shift()) : new Promise((resolve, reject) => {
    const timeout = setTimeout(() => { waiting = null; reject(new Error('Expected a relay message')); }, 3000);
    waiting = data => { clearTimeout(timeout); resolve(data); };
  });
  await once(ws, 'open');
  return { ws, next, json: async () => JSON.parse((await next()).subarray(4)), join: (deviceId, id = room) => ws.send(frame({ type: 'join', version: 1, room: id, deviceId, ...(browser ? { accessToken } : {}) })) };
}

test('authenticates upgrade and rejects malformed room envelopes', async t => {
  const url = await setup(t);
  await assert.rejects(connect(url, 'incorrect'), /401/);
  assert.throws(() => decodeJoin(Buffer.alloc(4097)));
  assert.throws(() => decodeJoin(frame({ type: 'join', version: 2, room, deviceId: 'device-aaaa' })));
  const peer = await connect(url);
  const closed = once(peer.ws, 'close'); peer.ws.send('text is not the wire protocol');
  assert.equal((await closed)[0], 1008);
});

test('pairs outbound peers and forwards opaque encrypted bytes in both directions', async t => {
  const url = await setup(t);
  const a = await connect(url); a.join('device-aaaaaaaa');
  assert.deepEqual(await a.json(), { type: 'waiting' });
  const b = await connect(url); b.join('device-bbbbbbbb');
  assert.deepEqual(await a.json(), { type: 'paired', role: 'server' });
  assert.deepEqual(await b.json(), { type: 'paired', role: 'client' });
  const encrypted = randomBytes(65553);
  a.ws.send(encrypted); assert.deepEqual(await b.next(), encrypted);
  b.ws.send(encrypted); assert.deepEqual(await a.next(), encrypted);
  const third = await connect(url); const rejected = once(third.ws, 'close'); third.join('device-cccccccc');
  assert.equal((await rejected)[0], 1013);
  const ended = once(b.ws, 'close'); a.ws.close(); await ended;
});

test('does not pair different albums or the same device with itself', async t => {
  const url = await setup(t);
  const a = await connect(url); a.join('device-aaaaaaaa'); await a.json();
  const other = await connect(url); other.join('device-bbbbbbbb', 'cd'.repeat(32));
  assert.equal((await other.json()).type, 'waiting');
  const duplicate = await connect(url); const closed = once(duplicate.ws, 'close'); duplicate.join('device-aaaaaaaa');
  assert.equal((await closed)[0], 1013);
  const b = await connect(url); b.join('device-bbbbbbbb');
  assert.equal((await b.json()).type, 'paired'); assert.equal((await a.json()).type, 'paired');
});

test('waiting rooms expire and disconnected rooms can be reused', async t => {
  const url = await setup(t, { waitingMs: 40 });
  const a = await connect(url); const closed = once(a.ws, 'close'); a.join('device-aaaaaaaa');
  assert.equal((await a.json()).type, 'waiting'); assert.equal((await closed)[0], 1008);
  const b = await connect(url); b.join('device-bbbbbbbb');
  assert.equal((await b.json()).type, 'waiting');
});

test('enforces a session byte budget and connection limits', async t => {
  const url = await setup(t, { maxSessionBytes: 32, maxConnections: 2 });
  const a = await connect(url); a.join('device-aaaaaaaa'); await a.json();
  const b = await connect(url); b.join('device-bbbbbbbb'); await b.json(); await a.json();
  await assert.rejects(connect(url), /503/);
  const closed = once(a.ws, 'close'); a.ws.send(randomBytes(64));
  assert.equal((await closed)[0], 1008);
});

test('browser first-frame auth interoperates with existing native header auth', async t => {
  const url = await setup(t);
  const browser = await connect(url, token, true); browser.join('browser-aaaaaaaa');
  assert.equal((await browser.json()).type, 'waiting');
  const native = await connect(url); native.join('android-bbbbbbbb');
  assert.equal((await browser.json()).role, 'server'); assert.equal((await native.json()).role, 'client');
  const ciphertext = randomBytes(65553); native.ws.send(ciphertext); assert.deepEqual(await browser.next(), ciphertext);
  browser.ws.send(ciphertext); assert.deepEqual(await native.next(), ciphertext);
});

test('unauthenticated browsers cannot enter rooms and pending auth is bounded', async t => {
  const url = await setup(t, { maxPendingAuth: 1 });
  const bad = await connect(url, 'wrong-token', true);
  await assert.rejects(connect(url, token, true), /503/);
  const rejected = once(bad.ws, 'close'); bad.join('browser-aaaaaaaa'); assert.equal((await rejected)[0], 1008);
  const good = await connect(url, token, true); good.join('browser-bbbbbbbb');
  assert.equal((await good.json()).type, 'waiting');
  const native = await connect(url); native.join('android-cccccccc');
  assert.equal((await good.json()).type, 'paired'); assert.equal((await native.json()).type, 'paired');
});
