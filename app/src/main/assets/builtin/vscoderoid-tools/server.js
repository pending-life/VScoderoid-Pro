'use strict';
// Local server for the full-screen Toolchain. It only listens on 127.0.0.1 and every request needs the random token that
// is written (together with the port) to /root/.vscoderoid/toolchain.json, which only the app can read. No internet is involved.
const http = require('http');
const crypto = require('crypto');
const fs = require('fs');

const PORTS = [8767, 8768, 8769, 0];
const INFO = '/root/.vscoderoid/toolchain.json';
let server = null, token = '', port = 0;
const clients = new Set();

function broadcast(msg) {
  const data = 'data: ' + JSON.stringify(msg) + '\n\n';
  for (const c of clients) { try { c.write(data); } catch (e) { clients.delete(c); } }
}
function start(opts) {          // opts: { page(): string, onMessage(m), onClients(n) }
  if (server) return Promise.resolve({ port, token });
  token = crypto.randomBytes(18).toString('hex');
  return new Promise((resolve) => {
    let i = 0;
    const tryNext = () => {
      if (i >= PORTS.length) return resolve(null);
      const s = http.createServer((req, res) => {
        const u = new URL(req.url, 'http://127.0.0.1');
        if (u.searchParams.get('t') !== token) { res.writeHead(403); return res.end('forbidden'); }
        res.setHeader('Cache-Control', 'no-store');
        if (u.pathname === '/') {
          res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
          return res.end(opts.page());
        }
        if (u.pathname === '/events') {
          res.writeHead(200, { 'Content-Type': 'text/event-stream', Connection: 'keep-alive' });
          res.write('retry: 1500\n\n');
          clients.add(res); opts.onClients(clients.size);
          const ka = setInterval(() => { try { res.write(': k\n\n'); } catch (e) { /* closed */ } }, 20000);
          req.on('close', () => { clearInterval(ka); clients.delete(res); opts.onClients(clients.size); });
          return;
        }
        if (u.pathname === '/msg' && req.method === 'POST') {
          let body = '';
          req.on('data', (d) => { body += d; if (body.length > 200000) req.destroy(); });
          req.on('end', () => {
            try { opts.onMessage(JSON.parse(body)); res.writeHead(204); } catch (e) { res.writeHead(400); }
            res.end();
          });
          return;
        }
        res.writeHead(404); res.end();
      });
      s.once('error', () => { i++; tryNext(); });
      s.listen(PORTS[i], '127.0.0.1', () => {
        server = s; port = s.address().port;
        try { fs.mkdirSync('/root/.vscoderoid', { recursive: true }); fs.writeFileSync(INFO, JSON.stringify({ port, token }), { mode: 0o600 }); } catch (e) { /* app falls back to the editor panel */ }
        resolve({ port, token });
      });
    };
    tryNext();
  });
}
function stop() { try { if (server) server.close(); } catch (e) { /* ignore */ } server = null; try { fs.unlinkSync(INFO); } catch (e) { /* ignore */ } }
module.exports = { start, stop, broadcast, count: () => clients.size };
