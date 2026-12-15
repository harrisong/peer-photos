// Deterministic test-only pub/sub relays for the real Trystero client strategies.
import http from 'node:http';
import https from 'node:https';
import { createHash } from 'node:crypto';
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { execFileSync } from 'node:child_process';
import { WebSocketServer } from '../relay/node_modules/ws/wrapper.mjs';

export async function startTrysteroFixture({ secure = false, nostr = false } = {}) {
  const directory = mkdtempSync(join(tmpdir(), 'peerphotos-trystero-'));
  const certificate = join(directory, 'cert.pem'); const key = join(directory, 'key.pem');
  if (secure) execFileSync('openssl', ['req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-keyout', key, '-out', certificate, '-days', '1', '-subj', '/CN=localhost', '-addext', 'subjectAltName=DNS:localhost,IP:127.0.0.1'], { stdio: 'ignore' });
  const server = secure ? https.createServer({ key: readFileSync(key), cert: readFileSync(certificate) }) : http.createServer();
  const wss = new WebSocketServer({ server, maxPayload: 256 * 1024 });
  const clients = new Map(); const events = []; const messages = [];
  const send = (socket, value) => { if (socket.readyState === 1) socket.send(JSON.stringify(value)); };
  const matches = (event, filter) => (!filter.kinds || filter.kinds.includes(event.kind)) && (!filter.since || event.created_at >= filter.since) && (!filter['#x'] || event.tags.some(([tag, value]) => tag === 'x' && filter['#x'].includes(value)));
  wss.on('connection', socket => {
    const subscriptions = new Map(); clients.set(socket, subscriptions);
    socket.on('message', data => {
      let message; try { message = JSON.parse(data.toString()); } catch { return socket.close(1008); }
      messages.push(message);
      if (nostr) {
        if (message[0] === 'REQ') {
          const [, id, ...filters] = message; subscriptions.set(id, filters);
          for (const event of events) if (filters.some(filter => matches(event, filter))) send(socket, ['EVENT', id, event]);
          send(socket, ['EOSE', id]);
        } else if (message[0] === 'CLOSE') subscriptions.delete(message[1]);
        else if (message[0] === 'EVENT') {
          const event = message[1]; const digest = createHash('sha256').update(JSON.stringify([0, event.pubkey, event.created_at, event.kind, event.tags, event.content])).digest('hex');
          if (digest !== event.id || !/^[a-f0-9]{128}$/.test(event.sig)) return send(socket, ['OK', event.id, false, 'invalid event']);
          // NIP-01 ephemeral kinds are delivered live, never replayed to a later subscription.
          if (event.kind < 20000 || event.kind >= 30000) { events.push(event); if (events.length > 500) events.shift(); }
          send(socket, ['OK', event.id, true, '']);
          for (const [peer, entries] of clients) for (const [id, filters] of entries) if (filters.some(filter => matches(event, filter))) send(peer, ['EVENT', id, event]);
        }
      } else if (message.type === 'subscribe') subscriptions.set(message.topic, true);
      else if (message.type === 'unsubscribe') subscriptions.delete(message.topic);
      else if (message.type === 'publish') for (const [peer, entries] of clients) if (entries.has(message.topic)) send(peer, { topic: message.topic, payload: message.payload });
    });
    socket.on('close', () => clients.delete(socket));
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  return { url: `${secure ? 'wss' : 'ws'}://127.0.0.1:${server.address().port}/relay`, certificate, messages,
    async close() { for (const socket of wss.clients) socket.terminate(); await new Promise(resolve => wss.close(resolve)); await new Promise(resolve => server.close(resolve)); rmSync(directory, { recursive: true, force: true }); } };
}
