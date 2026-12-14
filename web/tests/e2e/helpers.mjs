import https from 'node:https';
import { createHash } from 'node:crypto';
import { crc32, deflateSync } from 'node:zlib';
import { mkdtempSync, readFileSync, writeFileSync, rmSync } from 'node:fs';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { execFileSync } from 'node:child_process';
import { once } from 'node:events';
import { createRelay } from '../../../relay/src/server.js';

export const token = 'test-browser-relay-access-token';
export const secret = '00'.repeat(31) + '01';
export function hash(bytes) { return createHash('sha256').update(bytes).digest('hex'); }
export function png(seed = 1, width = 480, height = 320) {
  const raw = Buffer.alloc(height * (width * 3 + 1));
  let state = seed;
  for (let row = 0; row < height; row++) for (let x = 1; x < width * 3 + 1; x++) { state = (Math.imul(state, 1664525) + 1013904223) >>> 0; raw[row * (width * 3 + 1) + x] = state >>> 24; }
  const chunk = (type, data) => {
    const name = Buffer.from(type); const length = Buffer.alloc(4); length.writeUInt32BE(data.length);
    const crc = Buffer.alloc(4); crc.writeUInt32BE(crc32(Buffer.concat([name, data])));
    return Buffer.concat([length, name, data, crc]);
  };
  const header = Buffer.alloc(13); header.writeUInt32BE(width); header.writeUInt32BE(height, 4); header[8] = 8; header[9] = 2;
  return Buffer.concat([Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]), chunk('IHDR', header), chunk('IDAT', deflateSync(raw)), chunk('IEND', Buffer.alloc(0))]);
}
export async function startRelay() {
  const directory = mkdtempSync(join(tmpdir(), 'peerphotos-browser-'));
  const key = join(directory, 'key.pem'); const certificate = join(directory, 'cert.pem');
  execFileSync('openssl', ['req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-keyout', key, '-out', certificate, '-days', '1', '-subj', '/CN=localhost', '-addext', 'subjectAltName=DNS:localhost,IP:127.0.0.1'], { stdio: 'ignore' });
  const relay = createRelay({ accessToken: token });
  const server = https.createServer({ key: readFileSync(key), cert: readFileSync(certificate) }, (request, response) => relay.server.emit('request', request, response));
  server.on('upgrade', (request, socket, head) => relay.server.emit('upgrade', request, socket, head));
  server.listen(0, '127.0.0.1'); await once(server, 'listening');
  return { directory, certificate, url: `wss://127.0.0.1:${server.address().port}/ws`, async close() { await relay.close(); await new Promise(resolve => server.close(resolve)); rmSync(directory, { recursive: true, force: true }); } };
}
export function nativeFixture(relay) {
  const bytes = png(123); const id = hash(bytes); const original = join(relay.directory, 'native.png'); const output = join(relay.directory, 'native-result.json');
  writeFileSync(original, bytes);
  const album = { state: { id: 'album-fixture-0001', title: 'Phone and laptop', description: '', createdAt: 1700000000000, revision: { counter: 1, actor: 'device-native-0001' }, entries: { [id]: { present: true, revision: { counter: 2, actor: 'device-native-0001' } } } }, secret, peers: {}, relay: { url: relay.url, accessToken: token } };
  const info = { id, fileName: 'Phone-original.png', mimeType: 'image/png', width: 480, height: 320, size: bytes.length, takenAt: 1700000000000, caption: 'From the native Android protocol' };
  const catalog = { version: 1, device: { id: 'device-native-0001', name: 'Android test peer' }, albums: { [album.state.id]: album }, photos: { [id]: { info, importedAt: Date.now(), favorite: false, archived: false, trashedAt: null, copies: {} } } };
  const path = join(relay.directory, 'native-fixture.json');
  writeFileSync(path, JSON.stringify({ catalog, originals: { [id]: original }, certificate: relay.certificate, output }));
  const invitation = { version: 1, album: { ...album.state, entries: {} }, secret, relay: album.relay };
  return { id, bytes, path, output, invitation: 'peerphotos://join?invite=' + Buffer.from(JSON.stringify(invitation)).toString('base64url') };
}
