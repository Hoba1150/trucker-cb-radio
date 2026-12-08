const http = require('http');
const https = require('https');
const crypto = require('crypto');
const fs = require('fs');
const path = require('path');

const PORT = process.env.PORT || 8080;
const MAX_PEERS_PER_ROOM = 16;

// Cloudflare Calls TURN (optional free/metered credentials minted server-side)
const CF_TURN_TOKEN_ID = process.env.CF_TURN_TOKEN_ID || '';
const CF_TURN_API_TOKEN = process.env.CF_TURN_API_TOKEN || '';

// Optional Coturn static or shared-secret REST credentials
const COTURN_URLS = process.env.COTURN_URLS || ''; // comma-separated, e.g. turn:turn.example.com:3478?transport=udp,turns:turn.example.com:5349?transport=tcp
const COTURN_SECRET = process.env.COTURN_SECRET || '';
const COTURN_USER = process.env.COTURN_USER || '';
const COTURN_PASS = process.env.COTURN_PASS || '';

// rooms: Map<roomCode, Map<peerId, { id, name, socket }>>
const rooms = new Map();

let cachedCfIce = null;
let cachedCfExpiry = 0;

function baseStunServers() {
  return [
    { urls: 'stun:stun.l.google.com:19302' },
    { urls: 'stun:stun1.l.google.com:19302' },
    { urls: 'stun:stun.cloudflare.com:3478' },
    { urls: 'stun:global.stun.twilio.com:3478' },
  ];
}

function fetchCloudflareTurn() {
  return new Promise((resolve) => {
    if (!CF_TURN_TOKEN_ID || !CF_TURN_API_TOKEN) {
      resolve(null);
      return;
    }
    const now = Date.now();
    if (cachedCfIce && now < cachedCfExpiry) {
      resolve(cachedCfIce);
      return;
    }

    const body = JSON.stringify({ ttl: 86400 });
    const req = https.request(
      `https://rtc.live.cloudflare.com/v1/turn/keys/${encodeURIComponent(CF_TURN_TOKEN_ID)}/credentials/generate`,
      {
        method: 'POST',
        headers: {
          Authorization: `Bearer ${CF_TURN_API_TOKEN}`,
          'Content-Type': 'application/json',
          'Content-Length': Buffer.byteLength(body),
        },
        timeout: 4500,
      },
      (res) => {
        let raw = '';
        res.on('data', (chunk) => {
          raw += chunk;
        });
        res.on('end', () => {
          try {
            const parsed = JSON.parse(raw);
            if (parsed && parsed.iceServers) {
              const list = Array.isArray(parsed.iceServers) ? parsed.iceServers : [parsed.iceServers];
              cachedCfIce = list;
              cachedCfExpiry = Date.now() + 30 * 60 * 1000;
              resolve(list);
              return;
            }
          } catch {}
          resolve(null);
        });
      }
    );
    req.on('error', () => resolve(null));
    req.on('timeout', () => {
      req.destroy();
      resolve(null);
    });
    req.write(body);
    req.end();
  });
}

function buildCoturnServers(peerId) {
  if (!COTURN_URLS) return [];
  const urlList = COTURN_URLS.split(',').map((s) => s.trim()).filter(Boolean);
  if (urlList.length === 0) return [];

  if (COTURN_SECRET) {
    const unixExpiry = Math.floor(Date.now() / 1000) + 43200;
    const username = `${unixExpiry}:${peerId || 'micgame'}`;
    const credential = crypto.createHmac('sha1', COTURN_SECRET).update(username).digest('base64');
    return urlList.map((u) => ({ urls: u, username, credential }));
  }

  if (COTURN_USER && COTURN_PASS) {
    return urlList.map((u) => ({ urls: u, username: COTURN_USER, credential: COTURN_PASS }));
  }

  return urlList.map((u) => ({ urls: u }));
}

async function resolveIceServers(peerId) {
  const servers = [...baseStunServers()];
  const coturn = buildCoturnServers(peerId);
  if (coturn.length > 0) {
    servers.push(...coturn);
  }
  const cfTurn = await fetchCloudflareTurn();
  if (cfTurn && cfTurn.length > 0) {
    servers.push(...cfTurn);
  }
  return servers;
}

function encodeWsFrame(payloadBuffer, opcode = 0x81) {
  const len = payloadBuffer.length;
  let header;
  if (len < 126) {
    header = Buffer.alloc(2);
    header[0] = opcode;
    header[1] = len;
  } else if (len < 65536) {
    header = Buffer.alloc(4);
    header[0] = opcode;
    header[1] = 126;
    header.writeUInt16BE(len, 2);
  } else {
    header = Buffer.alloc(10);
    header[0] = opcode;
    header[1] = 127;
    header.writeBigUInt64BE(BigInt(len), 2);
  }
  return Buffer.concat([header, payloadBuffer]);
}

function encodeControlFrame(opcode, payload = Buffer.alloc(0)) {
  const header = Buffer.alloc(2);
  header[0] = 0x80 | opcode;
  header[1] = payload.length & 0x7f;
  return Buffer.concat([header, payload.subarray(0, 125)]);
}

function sendJson(socket, obj) {
  if (!socket.destroyed && socket.writable) {
    socket.write(encodeWsFrame(Buffer.from(JSON.stringify(obj), 'utf8'), 0x81));
  }
}

function broadcastRoomJson(roomCode, excludePeerId, obj) {
  const room = rooms.get(roomCode);
  if (!room) return;
  const frame = encodeWsFrame(Buffer.from(JSON.stringify(obj), 'utf8'), 0x81);
  for (const [id, peer] of room.entries()) {
    if (id !== excludePeerId && !peer.socket.destroyed && peer.socket.writable) {
      peer.socket.write(frame);
    }
  }
}

function broadcastRoomBinary(roomCode, excludePeerId, payloadBuf) {
  const room = rooms.get(roomCode);
  if (!room) return;
  const frame = encodeWsFrame(payloadBuf, 0x82);
  for (const [id, peer] of room.entries()) {
    if (id !== excludePeerId && !peer.socket.destroyed && peer.socket.writable) {
      peer.socket.write(frame);
    }
  }
}

function removePeer(peerState) {
  const { id, roomCode } = peerState;
  if (!roomCode) return;
  const room = rooms.get(roomCode);
  if (!room) return;
  room.delete(id);
  broadcastRoomJson(roomCode, id, { type: 'bye', from: id, peerId: id });
  if (room.size === 0) {
    rooms.delete(roomCode);
  }
  peerState.roomCode = null;
}

async function handleMessage(peerState, raw) {
  let msg;
  try {
    msg = JSON.parse(raw);
  } catch {
    return;
  }

  switch (msg.type) {
    case 'join': {
      const roomCode = String(msg.room || '').trim().toUpperCase().replace(/[^0-9A-Z_-]/g, '').slice(0, 16);
      const customPeerId = String(msg.peerId || '').trim().replace(/[^0-9A-Za-z_-]/g, '').slice(0, 16);
      const name = String(msg.name || 'لاعب').trim().slice(0, 24) || 'لاعب';
      if (!roomCode) {
        sendJson(peerState.socket, { type: 'error', message: 'Invalid room code' });
        return;
      }

      if (peerState.roomCode) {
        removePeer(peerState);
      }

      if (customPeerId) {
        peerState.id = customPeerId;
      }

      let room = rooms.get(roomCode);
      if (!room) {
        room = new Map();
        rooms.set(roomCode, room);
      }
      if (room.size >= MAX_PEERS_PER_ROOM) {
        sendJson(peerState.socket, { type: 'error', message: 'الغرفة ممتلئة (الحد الأقصى 16 لاعب)' });
        return;
      }

      const existingPeers = Array.from(room.values()).map((p) => ({
        peerId: p.id,
        name: p.name,
      }));

      peerState.roomCode = roomCode;
      peerState.name = name;
      room.set(peerState.id, { id: peerState.id, name, socket: peerState.socket });

      const iceServers = await resolveIceServers(peerState.id);

      sendJson(peerState.socket, {
        type: 'joined',
        peerId: peerState.id,
        room: roomCode,
        peers: existingPeers,
        iceServers,
      });

      broadcastRoomJson(roomCode, peerState.id, {
        type: 'hello',
        from: peerState.id,
        peerId: peerState.id,
        name,
      });
      break;
    }

    case 'hello':
    case 'ptt':
    case 'ptt_hb':
    case 'reaction':
    case 'ping_alert': {
      if (!peerState.roomCode) return;
      msg.from = peerState.id;
      if (msg.type === 'hello' && msg.name) {
        peerState.name = String(msg.name).trim().slice(0, 24) || peerState.name;
      }
      broadcastRoomJson(peerState.roomCode, peerState.id, msg);
      break;
    }

    case 'welcome':
    case 'signal': {
      const room = rooms.get(peerState.roomCode);
      if (!room) return;
      const target = room.get(msg.to);
      if (!target) return;
      sendJson(target.socket, {
        type: msg.type,
        from: peerState.id,
        to: msg.to,
        name: peerState.name,
        data: msg.data,
      });
      break;
    }

    case 'bye': {
      removePeer(peerState);
      break;
    }

    case 'ping': {
      sendJson(peerState.socket, { type: 'pong', ts: Date.now() });
      break;
    }
  }
}

const UPDATES_DIR = path.join(__dirname, 'updates');

function renderJoinHtml(roomCode) {
  const safeRoom = String(roomCode || '').replace(/\D/g, '').slice(0, 4);
  const apkUrl = 'https://raw.githubusercontent.com/Hoba1150/trucker-cb-radio/main/server/updates/MicGame.apk';
  const intentUrl = safeRoom.length === 4
    ? `intent://join?room=${safeRoom}#Intent;scheme=micgame;package=com.truckercb.radio;S.browser_fallback_url=${encodeURIComponent(apkUrl)};end`
    : 'micgame://join';
  return `<!DOCTYPE html><html lang="ar" dir="rtl"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Mic Game • ${safeRoom || 'Join'}</title><style>body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#0E1117;color:#fff;font-family:sans-serif;padding:20px}.c{width:100%;max-width:400px;background:#1A1F28;border:1.5px solid #FF9800;border-radius:20px;padding:24px;text-align:center}.b{display:block;padding:13px;border-radius:12px;text-decoration:none;font-weight:700;margin-top:10px}.p{background:#FF9800;color:#111}.s{background:#252C38;color:#00E5FF}</style></head><body><div class="c"><h2 style="color:#FF9800">🎙 Mic Game</h2><div style="font-size:28px;font-weight:800;color:#00E676;letter-spacing:4px">${safeRoom || '----'}</div><p style="color:#B0BEC5">اضغط لفتح القناة مباشرة داخل Mic Game</p><a class="b p" href="${intentUrl}">🚀 فتح التطبيق والانضمام</a><a class="b s" href="${apkUrl}">⬇ تحميل MicGame.apk</a></div><script>setTimeout(function(){window.location.href=${JSON.stringify(intentUrl)};},150);</script></body></html>`;
}

const server = http.createServer(async (req, res) => {
  const parsedUrl = new URL(req.url || '/', `http://${req.headers.host || 'localhost'}`);

  if (parsedUrl.pathname === '/health') {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ ok: true, rooms: rooms.size, hasTurn: Boolean((CF_TURN_TOKEN_ID && CF_TURN_API_TOKEN) || COTURN_URLS) }));
    return;
  }

  if (parsedUrl.pathname === '/ice-config') {
    const iceServers = await resolveIceServers('guest');
    res.writeHead(200, { 'Content-Type': 'application/json', 'Cache-Control': 'no-cache' });
    res.end(JSON.stringify({ iceServers }));
    return;
  }

  if (parsedUrl.pathname === '/join') {
    res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
    res.end(renderJoinHtml(parsedUrl.searchParams.get('room')));
    return;
  }

  if (parsedUrl.pathname === '/version.json') {
    const versionFile = path.join(UPDATES_DIR, 'version.json');
    if (!fs.existsSync(versionFile)) {
      res.writeHead(404, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ error: 'No version info' }));
      return;
    }
    res.writeHead(200, { 'Content-Type': 'application/json', 'Cache-Control': 'no-cache' });
    fs.createReadStream(versionFile).pipe(res);
    return;
  }

  if (parsedUrl.pathname === '/download/MicGame.apk') {
    const apkFile = path.join(UPDATES_DIR, 'MicGame.apk');
    if (!fs.existsSync(apkFile)) {
      res.writeHead(404, { 'Content-Type': 'text/plain' });
      res.end('APK not found');
      return;
    }
    const stat = fs.statSync(apkFile);
    res.writeHead(200, {
      'Content-Type': 'application/vnd.android.package-archive',
      'Content-Length': stat.size,
      'Content-Disposition': 'attachment; filename="MicGame.apk"',
    });
    fs.createReadStream(apkFile).pipe(res);
    return;
  }

  res.writeHead(200, { 'Content-Type': 'text/plain; charset=utf-8' });
  res.end('Mic Game Private Signaling & TURN Broker\n');
});

server.on('upgrade', (req, socket) => {
  const key = req.headers['sec-websocket-key'];
  if (!key) {
    socket.destroy();
    return;
  }

  const accept = crypto
    .createHash('sha1')
    .update(key + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11')
    .digest('base64');

  socket.write(
    [
      'HTTP/1.1 101 Switching Protocols',
      'Upgrade: websocket',
      'Connection: Upgrade',
      `Sec-WebSocket-Accept: ${accept}`,
      '\r\n',
    ].join('\r\n')
  );

  const peerState = {
    id: crypto.randomBytes(5).toString('hex'),
    name: 'لاعب',
    roomCode: null,
    socket,
  };

  let buffer = Buffer.alloc(0);

  socket.on('data', (chunk) => {
    buffer = Buffer.concat([buffer, chunk]);

    while (buffer.length >= 2) {
      const byte0 = buffer[0];
      const byte1 = buffer[1];
      const opcode = byte0 & 0x0f;
      const masked = (byte1 & 0x80) !== 0;
      let payloadLen = byte1 & 0x7f;
      let offset = 2;

      if (payloadLen === 126) {
        if (buffer.length < 4) return;
        payloadLen = buffer.readUInt16BE(2);
        offset = 4;
      } else if (payloadLen === 127) {
        if (buffer.length < 10) return;
        payloadLen = Number(buffer.readBigUInt64BE(2));
        offset = 10;
      }

      const maskLen = masked ? 4 : 0;
      if (buffer.length < offset + maskLen + payloadLen) return;

      let payload = buffer.subarray(offset + maskLen, offset + maskLen + payloadLen);
      if (masked) {
        const mask = buffer.subarray(offset, offset + 4);
        const unmasked = Buffer.alloc(payloadLen);
        for (let i = 0; i < payloadLen; i++) {
          unmasked[i] = payload[i] ^ mask[i % 4];
        }
        payload = unmasked;
      }

      buffer = buffer.subarray(offset + maskLen + payloadLen);

      if (opcode === 0x8) {
        socket.write(encodeControlFrame(0x8));
        socket.end();
        return;
      } else if (opcode === 0x9) {
        socket.write(encodeControlFrame(0xA, payload));
      } else if (opcode === 0x1) {
        handleMessage(peerState, payload.toString('utf8'));
      } else if (opcode === 0x2) {
        if (peerState.roomCode && payload.length > 10) {
          broadcastRoomBinary(peerState.roomCode, peerState.id, payload);
        }
      }
    }
  });

  socket.on('close', () => removePeer(peerState));
  socket.on('error', () => removePeer(peerState));
});

server.listen(PORT, () => {
  console.log(`Mic Game Signaling & TURN Broker listening on port ${PORT}`);
});
