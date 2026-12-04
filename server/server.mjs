// Signaling-сервер «Заметки плюс» (внутреннее название проекта: Radio Nanny).
//
// Что делает:
//  * держит «комнаты» по идентификатору пары, в каждой — не более двух устройств;
//  * проверяет, что устройство знает токен комнаты (производный от секрета пары; сам секрет и ключи
//    шифрования серверу неизвестны);
//  * ретранслирует непрозрачные (зашифрованные на устройствах) сообщения между двумя участниками;
//  * выдаёт временные учётные данные coturn (REST-схема: use-auth-secret) для STUN/TURN;
//  * отдаёт /health и /whoami (внешний IP клиента — для диагностики NAT/CGNAT без сторонних сервисов).
// Аудио через этот сервер НЕ передаётся.
import crypto from 'node:crypto';
import fs from 'node:fs';
import http from 'node:http';
import https from 'node:https';
import path from 'node:path';
import { WebSocketServer } from 'ws';

const env = process.env;
export const config = {
  port: Number(env.PORT || 8443),
  certFile: env.TLS_CERT || '',
  keyFile: env.TLS_KEY || '',
  allowPlain: env.ALLOW_PLAIN === '1', // только для тестов или работы за собственным TLS-прокси
  trustProxy: env.TRUST_PROXY === '1',
  turnSecret: env.TURN_SECRET || '',
  turnHost: env.TURN_HOST || '',
  turnTtlSec: Number(env.TURN_TTL_SEC || 86400),
  dataDir: env.DATA_DIR || './data',
  maxRooms: Number(env.MAX_ROOMS || 2000),
  roomTtlDays: Number(env.ROOM_TTL_DAYS || 60),
};

const ROOM_RE = /^[A-Za-z0-9_-]{16,64}$/;
const TOKEN_RE = /^[A-Za-z0-9_-]{32,64}$/;

const sha256 = (s) => crypto.createHash('sha256').update(s).digest();

/** @type {Map<string, {tokenHash: Buffer, peers: Map<string, import('ws').WebSocket>, lastSeen: number}>} */
const rooms = new Map();
const fails = new Map(); // ip -> {count, first, bannedUntil}

function loadRooms() {
  try {
    const raw = JSON.parse(fs.readFileSync(path.join(config.dataDir, 'rooms.json'), 'utf8'));
    for (const [id, r] of Object.entries(raw)) {
      rooms.set(id, { tokenHash: Buffer.from(r.h, 'base64'), peers: new Map(), lastSeen: r.t });
    }
  } catch { /* первый запуск */ }
}

let saveTimer = null;
function saveRoomsSoon() {
  if (saveTimer) return;
  saveTimer = setTimeout(() => {
    saveTimer = null;
    try {
      fs.mkdirSync(config.dataDir, { recursive: true });
      const out = {};
      for (const [id, r] of rooms) out[id] = { h: r.tokenHash.toString('base64'), t: r.lastSeen };
      fs.writeFileSync(path.join(config.dataDir, 'rooms.json'), JSON.stringify(out), { mode: 0o600 });
    } catch (e) { console.error('save failed', e.message); }
  }, 2000);
}

function cleanupRooms() {
  const limit = Date.now() - config.roomTtlDays * 86400_000;
  for (const [id, r] of rooms) if (r.peers.size === 0 && r.lastSeen < limit) rooms.delete(id);
  saveRoomsSoon();
}

function clientIp(req) {
  if (config.trustProxy) {
    const xff = req.headers['x-forwarded-for'];
    if (typeof xff === 'string' && xff) return xff.split(',')[0].trim();
  }
  return (req.socket.remoteAddress || '').replace(/^::ffff:/, '');
}

function isBanned(ip) {
  const f = fails.get(ip);
  return !!f && f.bannedUntil > Date.now();
}

function registerFail(ip) {
  const now = Date.now();
  const f = fails.get(ip) || { count: 0, first: now, bannedUntil: 0 };
  if (now - f.first > 600_000) { f.count = 0; f.first = now; }
  f.count += 1;
  if (f.count >= 10) f.bannedUntil = now + 900_000; // 10 ошибок за 10 минут → бан на 15 минут
  fails.set(ip, f);
}

/** Временные данные для coturn с use-auth-secret: username = «срок:метка», credential = HMAC-SHA1. */
export function turnCredentials(roomId) {
  if (!config.turnSecret || !config.turnHost) return null;
  const expiry = Math.floor(Date.now() / 1000) + config.turnTtlSec;
  const username = `${expiry}:${sha256(roomId).toString('hex').slice(0, 12)}`;
  const credential = crypto.createHmac('sha1', config.turnSecret).update(username).digest('base64');
  const h = config.turnHost;
  return {
    stun: [`stun:${h}:3478`],
    turn: [
      `turn:${h}:3478?transport=udp`,
      `turn:${h}:3478?transport=tcp`,
      `turns:${h}:443?transport=tcp`, // резерв: TURN/TLS на TCP 443
    ],
    username,
    credential,
  };
}

function requestHandler(req, res) {
  const ip = clientIp(req);
  const url = (req.url || '').split('?')[0];
  res.setHeader('Cache-Control', 'no-store');
  if (url === '/health') {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ ok: true, rooms: rooms.size }));
  } else if (url === '/whoami') {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ ip }));
  } else {
    res.writeHead(404);
    res.end();
  }
}

export function createServer() {
  loadRooms();
  let server;
  if (config.certFile && config.keyFile) {
    server = https.createServer(
      { cert: fs.readFileSync(config.certFile), key: fs.readFileSync(config.keyFile), minVersion: 'TLSv1.2' },
      requestHandler,
    );
  } else if (config.allowPlain) {
    console.warn('ВНИМАНИЕ: TLS не настроен, режим ALLOW_PLAIN=1 (только для тестов)');
    server = http.createServer(requestHandler);
  } else {
    throw new Error('Не заданы TLS_CERT и TLS_KEY. Сервер не запускается без TLS.');
  }

  const wss = new WebSocketServer({ server, path: '/ws', maxPayload: 64 * 1024 });

  wss.on('connection', (ws, req) => {
    const ip = clientIp(req);
    if (isBanned(ip)) { ws.close(1008, 'banned'); return; }
    let room = null;
    let devId = '';
    let tokens = 800; // ограничение частоты: ~400 сообщений/с, всплеск до 800
    const refill = setInterval(() => { tokens = Math.min(800, tokens + 400); }, 1000);
    ws.isAlive = true;
    ws.on('pong', () => { ws.isAlive = true; });
    const joinTimer = setTimeout(() => { if (!room) ws.close(1008, 'join timeout'); }, 10_000);
    const fail = (msg) => {
      registerFail(ip);
      try { ws.send(JSON.stringify({ t: 'err', msg })); } catch { /* сокет уже закрыт */ }
      ws.close(1008, msg);
    };

    ws.on('message', (data) => {
      if (--tokens < 0) { ws.close(1008, 'rate limit'); return; }
      let m;
      try { m = JSON.parse(data.toString()); } catch { return; }
      if (!room) {
        if (m.t !== 'join') return fail('Ожидалось join');
        if (!ROOM_RE.test(m.room || '') || !TOKEN_RE.test(m.token || '')) return fail('Неверные параметры комнаты');
        const th = sha256(m.token);
        let r = rooms.get(m.room);
        if (r) {
          if (!crypto.timingSafeEqual(r.tokenHash, th)) return fail('Устройство не авторизовано для этой пары');
        } else {
          if (rooms.size >= config.maxRooms) return fail('Достигнут лимит комнат сервера');
          r = { tokenHash: th, peers: new Map(), lastSeen: Date.now() };
          rooms.set(m.room, r);
        }
        devId = String(m.dev || '').slice(0, 24) || crypto.randomUUID();
        const old = r.peers.get(devId);
        if (old) { r.peers.delete(devId); old.close(1000, 'replaced'); }
        if (r.peers.size >= 2) return fail('В комнате уже два устройства');
        clearTimeout(joinTimer);
        room = { id: m.room, r };
        const others = [...r.peers.values()];
        r.peers.set(devId, ws);
        r.lastSeen = Date.now();
        saveRoomsSoon();
        ws.send(JSON.stringify({ t: 'joined', peers: others.length, ice: turnCredentials(m.room) }));
        for (const o of others) o.send(JSON.stringify({ t: 'peer', state: 'up' }));
        return;
      }
      if (m.t === 'relay' && typeof m.d === 'string') {
        room.r.lastSeen = Date.now();
        const payload = JSON.stringify({ t: 'relay', d: m.d });
        for (const [id, o] of room.r.peers) if (id !== devId && o.readyState === 1) o.send(payload);
      }
    });

    ws.on('close', () => {
      clearInterval(refill);
      clearTimeout(joinTimer);
      if (room && room.r.peers.get(devId) === ws) {
        room.r.peers.delete(devId);
        for (const o of room.r.peers.values()) { try { o.send(JSON.stringify({ t: 'peer', state: 'down' })); } catch { /* ignore */ } }
      }
    });
    ws.on('error', () => {});
  });

  const hb = setInterval(() => {
    for (const ws of wss.clients) {
      if (!ws.isAlive) { ws.terminate(); continue; }
      ws.isAlive = false;
      ws.ping();
    }
  }, 30_000);
  const gc = setInterval(cleanupRooms, 3600_000);
  server.on('close', () => { clearInterval(hb); clearInterval(gc); });
  return server;
}

if (import.meta.url === `file://${process.argv[1]}`) {
  const server = createServer();
  server.listen(config.port, () => console.log(`Signaling-сервер слушает порт ${config.port}`));
}
