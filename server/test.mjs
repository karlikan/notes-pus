// Дымовой тест signaling-сервера: авторизация комнаты, ретрансляция, лимит устройств, выдача TURN-данных.
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { WebSocket } from 'ws';

process.env.ALLOW_PLAIN = '1';
process.env.PORT = '0';
process.env.TURN_SECRET = 'test-secret';
process.env.TURN_HOST = 'turn.example.com';
process.env.DATA_DIR = '/tmp/zp-test-' + process.pid;
const { createServer, turnCredentials } = await import('./server.mjs');

const server = createServer();
await new Promise((r) => server.listen(0, r));
const port = server.address().port;
const room = crypto.randomBytes(16).toString('base64url');
const token = crypto.randomBytes(32).toString('base64url');

function client() {
  const ws = new WebSocket(`ws://127.0.0.1:${port}/ws`);
  const queue = [];
  const waiters = [];
  ws.on('message', (d) => { const m = JSON.parse(d.toString()); const w = waiters.shift(); if (w) w(m); else queue.push(m); });
  ws.next = () => new Promise((res, rej) => {
    if (queue.length) return res(queue.shift());
    const t = setTimeout(() => rej(new Error('timeout')), 3000);
    waiters.push((m) => { clearTimeout(t); res(m); });
  });
  return new Promise((res) => ws.on('open', () => res(ws)));
}

const a = await client();
a.send(JSON.stringify({ t: 'join', room, token, dev: 'devA' }));
const ja = await a.next();
assert.equal(ja.t, 'joined'); assert.equal(ja.peers, 0);
assert.ok(ja.ice.turn.some((u) => u.startsWith('turns:turn.example.com:443')), 'TURN/TLS 443 резерв');
const expectedCred = crypto.createHmac('sha1', 'test-secret').update(ja.ice.username).digest('base64');
assert.equal(ja.ice.credential, expectedCred);

const b = await client();
b.send(JSON.stringify({ t: 'join', room, token, dev: 'devB' }));
const jb = await b.next();
assert.equal(jb.peers, 1);
assert.deepEqual(await a.next(), { t: 'peer', state: 'up' });

a.send(JSON.stringify({ t: 'relay', d: 'ciphertext-1' }));
assert.deepEqual(await b.next(), { t: 'relay', d: 'ciphertext-1' });
b.send(JSON.stringify({ t: 'relay', d: 'ciphertext-2' }));
assert.deepEqual(await a.next(), { t: 'relay', d: 'ciphertext-2' });

// Третье устройство не допускается.
const c = await client();
c.send(JSON.stringify({ t: 'join', room, token, dev: 'devC' }));
assert.equal((await c.next()).t, 'err');

// Неверный токен отклоняется.
const d = await client();
d.send(JSON.stringify({ t: 'join', room, token: crypto.randomBytes(32).toString('base64url'), dev: 'devD' }));
assert.equal((await d.next()).t, 'err');

// Некорректные параметры.
const e = await client();
e.send(JSON.stringify({ t: 'join', room: 'x', token: 'y' }));
assert.equal((await e.next()).t, 'err');

// /whoami и /health.
const who = await (await fetch(`http://127.0.0.1:${port}/whoami`)).json();
assert.ok(who.ip);
assert.equal((await (await fetch(`http://127.0.0.1:${port}/health`)).json()).ok, true);
assert.ok(turnCredentials(room));

a.close(); b.close();
server.close();
console.log('Все проверки signaling-сервера пройдены');
setTimeout(() => process.exit(0), 200);
