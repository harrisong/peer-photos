import https from 'node:https';
import dgram from 'node:dgram';
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { execFileSync, spawn } from 'node:child_process';
import { once } from 'node:events';
import { WebSocketServer, WebSocket } from '../../../relay/node_modules/ws/wrapper.mjs';

export const publishableKey = 'pk_live_peerphotos_test_fixture';
export async function startManagedFixture({ useTurn = true } = {}) {
  const directory = mkdtempSync(join(tmpdir(), 'peerphotos-managed-'));
  const udp = dgram.createSocket('udp4'); udp.bind(0, '127.0.0.1'); await once(udp, 'listening'); const port = udp.address().port; await new Promise(resolve => udp.close(resolve));
  const turn = useTurn ? spawn(process.env.COTURN_BIN || 'turnserver', ['-n', '--listening-ip=127.0.0.1', '--relay-ip=127.0.0.1', `--listening-port=${port}`, '--min-port=49300', '--max-port=49400', '--relay-threads=1', '--realm=peerphotos.test', '--user=test-user:test-password', '--lt-cred-mech', '--fingerprint', '--no-tls', '--no-dtls', '--no-cli', '--allow-loopback-peers', '--no-multicast-peers', '--simple-log', '--log-file=stdout'], { stdio: ['ignore', 'pipe', 'pipe'] }) : null;
  if (turn) {
  let log = ''; turn.stdout.on('data', bytes => { log += bytes; }); turn.stderr.on('data', bytes => { log += bytes; });
  await new Promise((resolve, reject) => {
    const timeout = setTimeout(() => { turn.kill(); reject(new Error(`Coturn did not start: ${log}`)); }, 15000);
    turn.on('error', error => { clearTimeout(timeout); reject(error); });
    turn.on('exit', code => { clearTimeout(timeout); reject(new Error(`Coturn exited ${code}: ${log}`)); });
    turn.stdout.on('data', () => { if (log.includes('Total General servers') || log.includes('UDP listener opened')) { clearTimeout(timeout); resolve(); } });
  });
  }
  const key = join(directory, 'key.pem'); const cert = join(directory, 'cert.pem');
  execFileSync('openssl', ['req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-keyout', key, '-out', cert, '-days', '1', '-subj', '/CN=localhost', '-addext', 'subjectAltName=DNS:localhost,IP:127.0.0.1'], { stdio: 'ignore' });
  const servers = useTurn ? [{ urls: [`turn:127.0.0.1:${port}?transport=udp`, `turn:127.0.0.1:${port}?transport=tcp`], username: 'test-user', credential: 'test-password' }] : [];
  const server = https.createServer({ key: readFileSync(key), cert: readFileSync(cert) });
  const wss = new WebSocketServer({ server, path: '/v1', verifyClient: ({ req }) => new URL(req.url, 'https://localhost').searchParams.get('key') === publishableKey });
  const peers = new Map(); const messages = []; let nextId = 0;
  const send = (ws, value) => { if (ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify(value)); };
  wss.on('connection', ws => {
    const id = `peer-${String(++nextId).padStart(4, '0')}`; const peer = { ws, channel: null }; peers.set(id, peer);
    send(ws, { type: 'welcome', peerId: id, expiresAt: null, serverTime: Math.floor(Date.now()/1000), maxMessageSize: 65536, metadata: { iceServers: servers } });
    ws.on('message', bytes => {
      const message = JSON.parse(bytes.toString()); messages.push(message);
      if (message.type === 'subscribe') {
        peer.channel = message.channel;
        send(ws, { type: 'ack', requestId: message.requestId, ok: true });
        send(ws, { type: 'presence', channel: peer.channel, joined: [...peers].filter(([key, value]) => key !== id && value.channel === peer.channel).map(([peerId]) => ({ peerId })), left: [] });
        for (const [key, value] of peers) if (key !== id && value.channel === peer.channel) send(value.ws, { type: 'presence', channel: peer.channel, joined: [{ peerId: id }], left: [] });
      } else if (message.type === 'publish') {
        for (const [key, value] of peers) if (key !== id && value.channel === message.channel) send(value.ws, { type: 'message', channel: message.channel, from: id, data: message.data });
        send(ws, { type: 'ack', requestId: message.requestId, ok: true });
      } else if (message.type === 'send') {
        const remote = peers.get(message.to);
        if (remote) { send(remote.ws, { type: 'direct', from: id, data: message.data }); send(ws, { type: 'ack', requestId: message.requestId, ok: true }); }
        else send(ws, { type: 'error', requestId: message.requestId, code: 'peer_not_found' });
      }
    });
    ws.on('close', () => { peers.delete(id); for (const remote of peers.values()) if (remote.channel === peer.channel) send(remote.ws, { type: 'presence', channel: peer.channel, joined: [], left: [{ peerId: id }] }); });
  });
  server.listen(0, '127.0.0.1'); await once(server, 'listening');
  return {
    url: `wss://127.0.0.1:${server.address().port}/v1`, certificate: cert, servers, messages,
    async close() { for (const ws of wss.clients) ws.terminate(); await new Promise(resolve => wss.close(resolve)); await new Promise(resolve => server.close(resolve)); turn?.kill(); rmSync(directory, { recursive: true, force: true }); },
  };
}
