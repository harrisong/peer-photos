import http from 'node:http';
import { timingSafeEqual } from 'node:crypto';
import { pathToFileURL } from 'node:url';
import { WebSocketServer, WebSocket } from 'ws';

const MAX_FRAME = 8 * 1024 * 1024 + 4;
export function frame(value) {
  const body = Buffer.from(JSON.stringify(value));
  const header = Buffer.alloc(4); header.writeUInt32BE(body.length);
  return Buffer.concat([header, body]);
}
export function decodeJoin(data) {
  if (data.length < 5 || data.length > 4096 || data.readUInt32BE(0) !== data.length - 4) throw new Error('Invalid join frame');
  const value = JSON.parse(data.subarray(4).toString('utf8'));
  if (value.type !== 'join' || value.version !== 1 || typeof value.room !== 'string' || typeof value.deviceId !== 'string' || !/^[a-f0-9]{64}$/.test(value.room) || !/^[A-Za-z0-9_-]{8,80}$/.test(value.deviceId)) throw new Error('Invalid room');
  return value;
}

// The relay never receives an album secret or parses the encrypted photo
// protocol. It pairs two outbound connections and forwards bounded frames.
export function createRelay({ accessToken, maxConnections = 64, maxPerIP = 8, maxPendingAuth = 8, waitingMs = 300000, idleMs = 90000, sessionMs = 1800000, maxSessionBytes = 2 * 1024 ** 3 } = {}) {
  if (typeof accessToken !== 'string' || accessToken.length < 16) throw new Error('Set RELAY_ACCESS_TOKEN to at least 16 characters');
  const rooms = new Map();
  const addresses = new Map();
  let pendingAuth = 0;
  const matches = (supplied, expected) => {
    if (typeof supplied !== 'string') return false;
    const a = Buffer.from(supplied); const b = Buffer.from(expected);
    return a.length === b.length && timingSafeEqual(a, b);
  };
  const server = http.createServer((request, response) => {
    if (request.url === '/health') { response.writeHead(200, { 'Content-Type': 'application/json' }); response.end('{"status":"ok"}'); }
    else { response.writeHead(404); response.end(); }
  });
  const wss = new WebSocketServer({ noServer: true, maxPayload: MAX_FRAME, perMessageDeflate: false });
  server.on('upgrade', (request, socket, head) => {
    const authenticated = matches(request.headers.authorization, `Bearer ${accessToken}`);
    // Browsers cannot set Authorization on a WebSocket. An explicit subprotocol
    // opts into first-frame token authentication; no cookie auth is accepted.
    const browser = !request.headers.authorization && request.headers['sec-websocket-protocol'] === 'peerphotos.browser.v1';
    const address = request.socket.remoteAddress ?? 'unknown';
    // Caddy uses one upstream IP. Set a generous maxPerIP behind a proxy; do not
    // trust arbitrary X-Forwarded-For headers for access control.
    const allowed = request.url === '/ws' && (authenticated || browser);
    if (!allowed || (browser && pendingAuth >= maxPendingAuth) || wss.clients.size >= maxConnections || (addresses.get(address) ?? 0) >= maxPerIP) {
      socket.end(`HTTP/1.1 ${allowed ? '503 Service Unavailable' : '401 Unauthorized'}\r\nConnection: close\r\nContent-Length: 0\r\n\r\n`); return;
    }
    wss.handleUpgrade(request, socket, head, ws => {
      addresses.set(address, (addresses.get(address) ?? 0) + 1);
      if (!authenticated) pendingAuth++;
      wss.emit('connection', ws, address, authenticated);
    });
  });
  wss.on('connection', (socket, address, authenticated) => {
    let room;
    let timer;
    let disconnected = false;
    let alive = true;
    const heartbeat = setInterval(() => {
      if (!alive) { socket.terminate(); return; }
      alive = false;
      if (socket.readyState === WebSocket.OPEN) socket.ping();
    }, 25000);
    heartbeat.unref();
    socket.on('pong', () => { alive = true; });
    const expire = ms => { clearTimeout(timer); timer = setTimeout(() => socket.close(1008, 'Session timed out'), ms); timer.unref(); };
    const closeRoom = () => {
      if (disconnected) return;
      disconnected = true; clearTimeout(timer); clearInterval(heartbeat);
      if (!authenticated) pendingAuth--;
      const count = (addresses.get(address) ?? 1) - 1;
      if (count > 0) addresses.set(address, count); else addresses.delete(address);
      if (room) {
        if (rooms.get(room.id) === room) rooms.delete(room.id);
        clearTimeout(room.deadline);
        for (const member of room.members) if (member !== socket && member.readyState === WebSocket.OPEN) member.close(1000, 'Peer disconnected');
      }
    };
    socket.on('error', closeRoom);
    socket.on('close', closeRoom);
    expire(15000);
    socket.on('message', (data, binary) => {
      if (!binary) { socket.close(1008, 'Binary frames required'); return; }
      if (!room) {
        let join;
        try { join = decodeJoin(data); } catch { socket.close(1008, 'Invalid join'); return; }
        if (!authenticated) {
          if (!matches(join.accessToken, accessToken)) { socket.close(1008, 'Relay access token rejected'); return; }
          authenticated = true; pendingAuth--;
        }
        const existing = rooms.get(join.room);
        if (existing && (existing.members.length !== 1 || existing.device === join.deviceId)) { socket.close(1013, 'Room already in use'); return; }
        if (!existing) {
          room = { id: join.room, device: join.deviceId, members: [socket], bytes: 0, deadline: undefined };
          rooms.set(room.id, room);
          socket.send(frame({ type: 'waiting' })); expire(waitingMs);
        } else {
          room = existing; room.members.push(socket);
          room.deadline = setTimeout(() => room.members.forEach(member => member.close(1008, 'Session limit reached')), sessionMs); room.deadline.unref();
          room.members[0].emit('paired'); socket.emit('paired');
          // Role assignment precedes every forwarded handshake on each socket.
          room.members[0].send(frame({ type: 'paired', role: 'server' }));
          socket.send(frame({ type: 'paired', role: 'client' }));
        }
        return;
      }
      if (room.members.length !== 2) { socket.close(1008, 'Wait for a peer'); return; }
      room.bytes += data.length;
      if (room.bytes > maxSessionBytes || data.length > MAX_FRAME) { socket.close(1008, 'Transfer limit reached'); return; }
      const peer = room.members.find(member => member !== socket);
      if (!peer || peer.readyState !== WebSocket.OPEN) { socket.close(1000, 'Peer disconnected'); return; }
      if (peer.bufferedAmount + data.length > MAX_FRAME * 2) { socket.close(1008, 'Peer is not receiving data'); return; }
      // Bounded forwarding: pause this sender until the other socket drains.
      socket.pause(); expire(idleMs); peer.emit('activity');
      peer.send(data, { binary: true }, error => { if (error) socket.close(1011, 'Forwarding failed'); else socket.resume(); });
    });
    socket.on('paired', () => expire(idleMs));
    socket.on('activity', () => expire(idleMs));
  });
  return {
    server,
    async close() {
      for (const client of wss.clients) client.terminate();
      await new Promise(resolve => wss.close(resolve));
      if (server.listening) await new Promise(resolve => server.close(resolve));
    },
  };
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const relay = createRelay({ accessToken: process.env.RELAY_ACCESS_TOKEN, maxConnections: Number(process.env.MAX_CONNECTIONS ?? 64), maxPerIP: Number(process.env.MAX_PER_IP ?? 64) });
  relay.server.listen(Number(process.env.PORT ?? 8080), process.env.HOST ?? '0.0.0.0', () => console.log('PeerPhotos relay ready'));
  const shutdown = () => { void relay.close().then(() => process.exit(0)); };
  process.on('SIGTERM', shutdown); process.on('SIGINT', shutdown);
}
