const http = require('http');
const crypto = require('crypto');
const fs = require('fs');
const path = require('path');

const PORT = process.env.PORT || 8080;
const MAX_PEERS_PER_ROOM = 8;

// rooms: Map<roomCode, Map<peerId, { id, name, socket }>>
const rooms = new Map();

function encodeWsFrame(text) {
  const payload = Buffer.from(text, 'utf8');
  const len = payload.length;
  let header;
  if (len < 126) {
    header = Buffer.alloc(2);
    header[0] = 0x81; // FIN + text
    header[1] = len;
  } else if (len < 65536) {
    header = Buffer.alloc(4);
    header[0] = 0x81;
    header[1] = 126;
    header.writeUInt16BE(len, 2);
  } else {
    header = Buffer.alloc(10);
    header[0] = 0x81;
    header[1] = 127;
    header.writeBigUInt64BE(BigInt(len), 2);
  }
  return Buffer.concat([header, payload]);
}

function encodeControlFrame(opcode, payload = Buffer.alloc(0)) {
  const header = Buffer.alloc(2);
  header[0] = 0x80 | opcode;
  header[1] = payload.length & 0x7f;
  return Buffer.concat([header, payload.subarray(0, 125)]);
}

function sendJson(socket, obj) {
  if (!socket.destroyed && socket.writable) {
    socket.write(encodeWsFrame(JSON.stringify(obj)));
  }
}

function broadcastRoom(roomCode, excludePeerId, obj) {
  const room = rooms.get(roomCode);
  if (!room) return;
  for (const [id, peer] of room.entries()) {
    if (id !== excludePeerId) {
      sendJson(peer.socket, obj);
    }
  }
}

function removePeer(peerState) {
  const { id, roomCode } = peerState;
  if (!roomCode) return;
  const room = rooms.get(roomCode);
  if (!room) return;
  room.delete(id);
  broadcastRoom(roomCode, id, { type: 'peer_left', peerId: id });
  if (room.size === 0) {
    rooms.delete(roomCode);
  }
  peerState.roomCode = null;
}

function handleMessage(peerState, raw) {
  let msg;
  try {
    msg = JSON.parse(raw);
  } catch {
    return;
  }

  switch (msg.type) {
    case 'join': {
      const roomCode = String(msg.room || '').trim().toUpperCase().slice(0, 12);
      const name = String(msg.name || 'Trucker').trim().slice(0, 20) || 'Trucker';
      if (!roomCode) {
        sendJson(peerState.socket, { type: 'error', message: 'Invalid room code' });
        return;
      }

      if (peerState.roomCode) {
        removePeer(peerState);
      }

      let room = rooms.get(roomCode);
      if (!room) {
        room = new Map();
        rooms.set(roomCode, room);
      }
      if (room.size >= MAX_PEERS_PER_ROOM) {
        sendJson(peerState.socket, { type: 'error', message: 'Room is full (max 8)' });
        return;
      }

      const existingPeers = Array.from(room.values()).map((p) => ({
        peerId: p.id,
        name: p.name,
      }));

      peerState.roomCode = roomCode;
      peerState.name = name;
      room.set(peerState.id, { id: peerState.id, name, socket: peerState.socket });

      sendJson(peerState.socket, {
        type: 'joined',
        peerId: peerState.id,
        room: roomCode,
        peers: existingPeers,
      });

      broadcastRoom(roomCode, peerState.id, {
        type: 'peer_joined',
        peerId: peerState.id,
        name,
      });
      break;
    }

    case 'signal': {
      const room = rooms.get(peerState.roomCode);
      if (!room) return;
      const target = room.get(msg.to);
      if (!target) return;
      sendJson(target.socket, {
        type: 'signal',
        from: peerState.id,
        data: msg.data,
      });
      break;
    }

    case 'ptt': {
      if (!peerState.roomCode) return;
      broadcastRoom(peerState.roomCode, peerState.id, {
        type: 'ptt',
        peerId: peerState.id,
        name: peerState.name,
        talking: Boolean(msg.talking),
      });
      break;
    }

    case 'ping': {
      sendJson(peerState.socket, { type: 'pong' });
      break;
    }
  }
}

const UPDATES_DIR = path.join(__dirname, 'updates');

const server = http.createServer((req, res) => {
  if (req.url === '/health') {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ ok: true, rooms: rooms.size }));
    return;
  }

  if (req.url === '/version.json') {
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

  if (req.url === '/download/TruckerCB.apk') {
    const apkFile = path.join(UPDATES_DIR, 'TruckerCB.apk');
    if (!fs.existsSync(apkFile)) {
      res.writeHead(404, { 'Content-Type': 'text/plain' });
      res.end('APK not found');
      return;
    }
    const stat = fs.statSync(apkFile);
    res.writeHead(200, {
      'Content-Type': 'application/vnd.android.package-archive',
      'Content-Length': stat.size,
      'Content-Disposition': 'attachment; filename="TruckerCB.apk"',
    });
    fs.createReadStream(apkFile).pipe(res);
    return;
  }

  res.writeHead(200, { 'Content-Type': 'text/plain' });
  res.end('Trucker CB Radio Signaling Server\n');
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
    id: crypto.randomBytes(6).toString('hex'),
    name: 'Trucker',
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
      }
    }
  });

  socket.on('close', () => removePeer(peerState));
  socket.on('error', () => removePeer(peerState));
});

server.listen(PORT, () => {
  console.log(`Trucker CB Signaling Server listening on port ${PORT}`);
});
