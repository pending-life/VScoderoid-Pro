'use strict';
/**
 * Detection + ONE shared installation service (all inside the same Debian/PRoot environment as the terminal).
 *
 * Truth sources: dpkg-query, apt-cache policy, dpkg --audit, PATH lookup, a version command and an execution check.
 * Nothing is read from install history, and every operation ends with a fresh check of the real state.
 *
 * Service rules
 *  - one job per tool (an install can never overlap an uninstall of the same tool)
 *  - up to 3 jobs download at the same time (own HTTP downloads, real byte progress, safe to cancel)
 *  - dpkg/apt-write steps (recover, install, remove, update lists) run one at a time in a single lane
 *  - Cancel works while waiting/preparing/downloading; once dpkg runs it is NOT cancellable (and the UI says so)
 *  - before every apt-write step an interrupted dpkg is recovered safely (never by deleting locks)
 */
const cp = require('child_process');
const fs = require('fs');
const path = require('path');
const CATALOG = require('./catalog');
const vendors = require('./vendors');
const updates = require('./updates');

const E = {
  arch: process.env.VSC_APT_ARCHIVES || '/var/cache/vscoderoid/archives',
  dpkgUpdates: process.env.VSC_DPKG_UPDATES || '/var/lib/dpkg/updates',
  proc: process.env.VSC_PROC || '/proc',
  state: process.env.VSC_STATE_DIR || '/root/.vscoderoid',
  waitMs: parseInt(process.env.VSC_WAIT_MS || '180000', 10)
};
const byId = (id) => CATALOG.find((t) => t.id === id);
const uniq = (a) => Array.from(new Set(a));
const q = (s) => "'" + String(s).replace(/'/g, "'\\''") + "'";
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const SHARED_PKGS = ['libc6-dev'];
const ARCH_OPT = '-o Dir::Cache::Archives=' + q(E.arch);
const APT = 'apt-get -o DPkg::Lock::Timeout=180 -o APT::Sandbox::User=root -o Dpkg::Options::=--force-confold -y';
const APT_PROCS = ['apt', 'apt-get', 'aptitude', 'dpkg', 'unattended-upgr'];
const MAX_ACTIVE = 3;
try { fs.mkdirSync(path.join(E.arch, 'partial'), { recursive: true }); } catch (e) { /* created again before every apt step */ }

function sh(cmd, opts) {
  opts = opts || {};
  return new Promise((resolve) => {
    let out = '', done = false, timer = null, p;
    try {
      p = cp.spawn('/bin/bash', ['-c', cmd], {
        env: Object.assign({}, process.env, { DEBIAN_FRONTEND: 'noninteractive', LANG: 'C.UTF-8' }),
        stdio: ['ignore', 'pipe', 'pipe', opts.fd3 ? 'pipe' : 'ignore']
      });
    } catch (e) { return resolve({ code: 127, out: String(e) }); }
    if (opts.timeout) timer = setTimeout(() => { out += '\n[timed out]'; try { p.kill('SIGKILL'); } catch (e) {} }, opts.timeout);
    const add = (d) => { const s = d.toString(); out += s; if (opts.onData) opts.onData(s); };
    p.stdout.on('data', add); p.stderr.on('data', add);
    if (opts.fd3 && p.stdio[3]) p.stdio[3].on('data', (d) => opts.fd3(d.toString()));
    p.on('error', (e) => { if (!done) { done = true; clearTimeout(timer); resolve({ code: 127, out: String(e) }); } });
    p.on('close', (code) => { if (!done) { done = true; clearTimeout(timer); resolve({ code: code === null ? 124 : code, out }); } });
  });
}
const timed = (cmd, secs) => sh('timeout -k 2 ' + secs + ' bash -c ' + q(cmd), { timeout: (secs + 5) * 1000 });

// ======================================================================= detection ======================================
const WATCH = ['/var/lib/dpkg/status', '/var/lib/apt/lists', '/usr/bin', '/usr/local/bin', '/usr/sbin', '/root/.cargo/bin', '/root/go/bin',
  '/usr/local/go/bin', '/usr/lib/node_modules', '/usr/local/lib/node_modules', '/usr/local/lib/vscoderoid', '/root/.local/bin',
  '/root/.config/composer/vendor/bin', '/root/.composer/vendor/bin'];
function fingerprint() {
  return WATCH.map((p) => { try { const s = fs.statSync(p); return p + ':' + s.mtimeMs + ':' + s.size; } catch (e) { return p + ':-'; } }).join('|');
}
function parseDpkg(out) {
  const m = new Map();
  for (const line of out.split('\n')) { const f = line.split('\t'); if (f.length >= 3 && f[0]) m.set(f[0], { installed: /^ii/.test(f[1]), version: f[2], kib: parseInt(f[3] || '0', 10) || 0 }); }
  return m;
}
function parsePolicy(out) {
  const m = new Map(); let cur = null;
  for (const line of out.split('\n')) {
    let r = /^([^\s:]+):\s*$/.exec(line);
    if (r) { cur = { installed: null, candidate: null }; m.set(r[1], cur); continue; }
    if (!cur) continue;
    r = /^\s+Installed:\s*(\S+)/.exec(line); if (r) cur.installed = r[1] === '(none)' ? null : r[1];
    r = /^\s+Candidate:\s*(\S+)/.exec(line); if (r) cur.candidate = r[1] === '(none)' ? null : r[1];
  }
  return m;
}
function parseBins(out) { const m = new Map(); for (const l of out.split('\n')) { const f = l.split('\t'); if (f.length === 2 && f[1]) m.set(f[0], f[1]); } return m; }
function parseVersion(t, out) { const re = t.verRe ? new RegExp(t.verRe) : /(\d+(?:\.\d+)+)/; const m = re.exec(out); return m ? m[1] : null; }
function parseAudit(out) { const s = new Set(); for (const l of out.split('\n')) { const m = /^ (\S+?)(?::\w+)?\s{2,}/.exec(l); if (m) s.add(m[1]); } return s; }
function elfArch(p) {
  try {
    const real = fs.realpathSync(p);
    const fd = fs.openSync(real, 'r'); const b = Buffer.alloc(20); fs.readSync(fd, b, 0, 20, 0); fs.closeSync(fd);
    if (b[0] === 0x7f && b[1] === 0x45 && b[2] === 0x4c && b[3] === 0x46) return { 183: 'arm64', 62: 'x86-64', 40: 'arm', 3: 'x86' }[b.readUInt16LE(18)] || 'unknown';
    return b[0] === 0x23 && b[1] === 0x21 ? 'script' : 'unknown';
  } catch (e) { return null; }
}
const realOf = (p) => { try { return fs.realpathSync(p); } catch (e) { return p; } };
async function pool(items, n, fn) {
  let i = 0;
  await Promise.all(Array.from({ length: Math.min(n, items.length) }, async () => { while (i < items.length) { const k = i++; await fn(items[k]); } }));
}
const vcache = new Map();
const statSig = (p) => { try { const s = fs.statSync(realOf(p)); return realOf(p) + ':' + s.mtimeMs + ':' + s.size; } catch (e) { return 'missing'; } };
const allPkgs = (t) => uniq(t.apt.concat((t.aptAny || []).flat()));

async function duKiB(p) { const r = await sh('du -sk ' + q(p) + ' 2>/dev/null | cut -f1'); return (parseInt(r.out.trim(), 10) || 0) * 1024; }
function ownDir(t, real) {
  if (t.vendor) return vendors.dirOf(t.vendor);
  if (t.managed === 'npm') { const m = new RegExp('^(.*/node_modules/' + t.npm + ')/').exec(real); return m ? m[1] : null; }
  return null;
}

async function scan(list, onPartial) {
  const arch = (await sh('dpkg --print-architecture 2>/dev/null')).out.trim();
  const archOk = arch === 'arm64';
  const pkgs = uniq(list.flatMap(allPkgs));
  const needBins = uniq(list.flatMap((t) => t.bins.concat((t.alt || []).flatMap((a) => a.bins), t.requires.flatMap((d) => byId(d).bins))));
  const [dpR, polR, binR, listsR, audR] = await Promise.all([
    pkgs.length ? sh("dpkg-query -W -f='${Package}\\t${db:Status-Abbrev}\\t${Version}\\t${Installed-Size}\\n' " + pkgs.map(q).join(' ') + ' 2>/dev/null') : { out: '' },
    pkgs.length ? sh('apt-cache policy ' + pkgs.map(q).join(' ') + ' 2>/dev/null') : { out: '' },
    sh('for b in ' + needBins.map(q).join(' ') + '; do p=$(command -v "$b" 2>/dev/null) && printf "%s\\t%s\\n" "$b" "$p"; done'),
    sh("ls /var/lib/apt/lists/ 2>/dev/null | grep -q Packages && echo y"),
    sh('dpkg --audit 2>&1')
  ]);
  const dp = parseDpkg(dpR.out), pol = parsePolicy(polR.out), bn = parseBins(binR.out), audit = parseAudit(audR.out);
  const listsOk = listsR.out.trim() === 'y';

  const base = list.map((t) => {
    // effective package set: the alternative that is installed, else the first one the repository really has
    let apt = t.apt;
    if (t.aptAny) apt = t.aptAny.find((s) => dp.get(s[0]) && dp.get(s[0]).installed) || t.aptAny.find((s) => s.every((p) => pol.get(p) && pol.get(p).candidate)) || t.aptAny[0];
    const main = apt[0];
    const aptMain = !!(main && dp.get(main) && dp.get(main).installed);
    let altUsed = null;
    let found = t.bins.length > 0 && t.bins.every((b) => bn.has(b));
    const probes = [].concat(t.probe || []); const probeHit = probes.find((p) => fs.existsSync(p));
    if (probes.length) found = !!probeHit;
    if (!found && t.alt) { altUsed = t.alt.find((a) => a.bins.every((b) => bn.has(b))) || null; if (altUsed) found = true; }
    const spec = altUsed || t;
    const p0 = main ? pol.get(main) : null;
    const allCand = apt.length > 0 && apt.every((p) => pol.get(p) && pol.get(p).candidate);
    const path = found ? (probeHit || bn.get(spec.bins[0])) : null;
    const r = {
      id: t.id, group: t.group, name: t.name, desc: t.desc, icon: t.icon, note: t.note || '', base: !!t.base, kind: t.kind || null,
      requires: t.requires, method: t.vendor ? 'official' : t.managed === 'npm' ? 'npm' : 'apt',
      pkgs: t.vendor ? [] : t.managed === 'npm' ? [t.npm] : apt, status: 'not_installed', version: null, arch: null, path, source: null,
      reason: '', update: null, verifyOut: '', archOk, listsOk, installedBytes: null,
      via: altUsed ? altUsed.via : (t.toolchain || null), toolchain: t.toolchain || null,
      usedBy: t.id === 'c' ? CATALOG.filter((x) => x.toolchain === 'GCC' && x.id !== 'c').map((x) => x.name)
        : t.id === 'clang' ? CATALOG.filter((x) => (x.alt || []).some((a) => a.via === 'Clang')).map((x) => x.name) : []
    };
    r.viaAlt = !!altUsed; r._alt = altUsed; r._missing = (t.vendor || t.managed === 'npm') ? [] : apt.filter((p) => !(dp.get(p) && dp.get(p).installed));
    if (t.unsupported) { r.status = 'unsupported'; r.reason = t.unsupported; return r; }
    if (found) {
      r.status = 'installed'; r.arch = elfArch(path); const real = realOf(path);
      r.source = real.startsWith(vendors.ROOT) ? 'official' : t.managed === 'npm' ? 'npm' : aptMain ? 'apt'
        : /^\/root\/\.cargo\//.test(real) ? 'cargo' : /^\/root\/go\/|^\/usr\/local\/go\//.test(real) ? 'go' : /node_modules/.test(real) ? 'npm' : t.base ? 'base' : 'external';
      if (!altUsed && aptMain && p0 && p0.installed && p0.candidate && p0.installed !== p0.candidate) r.update = { installed: p0.installed, candidate: p0.candidate };
      if (!altUsed && !t.vendor && t.managed !== 'npm') { const kib = apt.filter((p) => !SHARED_PKGS.includes(p) && dp.get(p) && dp.get(p).installed).reduce((a, p) => a + dp.get(p).kib, 0); r.installedBytes = kib * 1024 || null; }
      r._dir = ownDir(t, real);
      r._sig = (probeHit ? statSig(probeHit) : spec.bins.map((b) => statSig(bn.get(b))).join('|')) + '#' + (main && dp.get(main) ? dp.get(main).version : '') +
        '#' + t.requires.map((d) => byId(d).bins.map((b) => (bn.has(b) ? statSig(bn.get(b)) : 'none')).join(',')).join(';');
      return r;
    }
    const half = apt.filter((p) => audit.has(p));
    if (half.length) { r.status = 'repair'; r.reason = 'dpkg reports ' + half.join(', ') + ' as not fully configured.'; r.source = 'apt'; return r; }
    if (aptMain) { r.status = 'partial'; r.reason = 'The package is installed but its program (' + t.bins.join(', ') + ') was not found.'; r.source = 'apt'; return r; }
    if (t.vendor || t.managed === 'npm') return r;
    if (!archOk) { r.status = 'unsupported'; r.reason = 'This environment is not ARM64 (' + (arch || 'unknown') + ').'; return r; }
    if (!listsOk) { r.status = 'unknown'; r.reason = 'Package lists are not downloaded yet.'; return r; }
    if (!allCand) { r.status = 'unsupported'; r.reason = t.unsupportedReason || 'Not available in the Debian 13 arm64 repositories.'; return r; }
    return r;
  });
  if (onPartial) onPartial(withDeps(base));

  const failStatus = (r) => {
    // A missing declared package is a partial install; Repair only when everything is there but it still does not work.
    if (r._missing && r._missing.length && !r._alt) { r.status = 'partial'; r.reason = 'Incomplete: ' + r._missing.join(', ') + ' not installed.'; }
    else { r.status = 'repair'; r.reason = 'The program exists but did not run correctly.'; }
  };
  await pool(base.filter((r) => r.status === 'installed'), 5, async (r) => {
    const t = byId(r.id); const spec = r._alt || t; const c = vcache.get(r.id);
    if (c && c.sig === r._sig) {
      r.version = c.version; r.verifyOut = c.out; if (c.bytes != null) r.installedBytes = c.bytes;
      if (c.ok) r.status = r.update ? 'update' : 'ready'; else failStatus(r);
      return;
    }
    const v = await timed(spec.ver || (spec.bins[0] + ' --version'), 25);
    r.version = parseVersion(r._alt ? {} : t, v.out);
    r.verifyOut = v.out.trim().split('\n').slice(0, 4).join('\n');
    let ok = v.code === 0 && !!r.version;
    if (ok && spec.verify) { const e = await timed(spec.verify, 40); ok = e.code === 0; if (!ok) r.verifyOut = e.out.trim().split('\n').slice(-4).join('\n'); }
    if (r.arch === 'x86-64' || r.arch === 'x86') { ok = false; r.verifyOut = 'x86 program on an ARM64 system.'; }
    if (r._dir) r.installedBytes = (await duKiB(r._dir)) || null;
    vcache.set(r.id, { sig: r._sig, version: r.version, ok, out: r.verifyOut, bytes: r.installedBytes });
    if (ok) r.status = r.update ? 'update' : 'ready'; else failStatus(r);
  });
  // A program that cannot run because the runtime it needs is missing is "blocked", not "broken" (e.g. TypeScript without Node.js).
  withDeps(base);
  for (const r of base) if (r.status === 'repair' && r.path && r.missingDeps.length) { r.status = 'blocked'; r.reason = 'Needs ' + r.missingDeps.map((d) => d.name).join(', ') + '.'; }
  attachUpdates(base);
  base.forEach((r) => { delete r._sig; delete r._dir; delete r._alt; delete r._missing; });
  return withDeps(base);
}
/**
 * Update information for the cards. apt: installed vs candidate from the Debian 13 lists (already in r.update).
 * vendor / npm: the discovery cache (updates.js) compared with the VERSION THAT IS INSTALLED NOW, so after an update, or a
 * reinstall of the latest version, the Update button disappears by itself. An unreadable version never produces an update.
 */
function attachUpdates(list) {
  const cache = updates.load(); const listsAt = updates.listsDate();
  for (const r of list) {
    const t = byId(r.id); if (!t || t.alias) continue;
    if (r.status !== 'ready' && r.status !== 'update') continue;
    if (r.method === 'apt') {
      r.updateCheck = r.update ? { state: 'available', latest: r.update.candidate, checkedAt: listsAt, source: 'Debian 13 repository (not always the newest upstream version)' }
        : { state: 'none', checkedAt: listsAt, source: 'Debian 13 repository (not always the newest upstream version)' };
      continue;
    }
    const u = cache.items[r.id];
    if (!u) { r.updateCheck = { state: updates.sourceOf(t).kind === 'none' ? 'no_auto' : 'not_checked' }; continue; }
    r.updateCheck = { state: u.state, latest: u.latest, checkedAt: u.checkedAt, reason: u.reason, source: u.source };
    if (u.state !== 'found') continue;
    const d = updates.cmp(u.latest, r.version);
    if (d > 0) { r.update = { installed: r.version, candidate: u.latest }; r.status = 'update'; r.updateCheck.state = 'available'; }
    else if (d <= 0) r.updateCheck.state = 'none';
    else r.updateCheck.state = 'failed', r.updateCheck.reason = 'The installed version could not be compared with ' + u.latest + '.';
  }
}
const lastStates = new Map();
function withDeps(list) {
  const known = new Map(lastStates); list.forEach((r) => known.set(r.id, r));
  const ok = (id) => { const r = known.get(id); return r && (r.status === 'ready' || r.status === 'update'); };
  for (const r of list) r.missingDeps = r.requires.filter((d) => !ok(d)).map((d) => ({ id: d, name: byId(d).name }));
  return list;
}
function remember(list) { list.forEach((r) => lastStates.set(r.id, r)); return list; }
/** A card that is only another name for the SAME installation (Cargo = Rust, F# / VB.NET = .NET SDK): it mirrors the owner's real state. */
const aliasState = (t, b) => Object.assign({}, b, { id: t.id, group: t.group, name: t.name, desc: t.desc, icon: t.icon, kind: t.kind || null, aliasOf: byId(t.alias).name, note: 'Same installation as ' + byId(t.alias).name + '; nothing extra is installed.' });
const rid = (id) => { const t = byId(id); return t && t.alias ? t.alias : id; };
async function detectAll(onPartial) {
  const full = await scan(CATALOG.filter((t) => !t.alias), onPartial ? (p) => { remember(p); onPartial(p); } : null);
  for (const t of CATALOG.filter((x) => x.alias)) { const b = full.find((x) => x.id === t.alias); if (b) full.push(aliasState(t, b)); }
  remember(full); withDeps(full); return full;
}
function closure(t, seen) { seen = seen || new Set(); const out = [t]; seen.add(t.id); for (const d of t.requires) if (!seen.has(d)) out.push(...closure(byId(d), seen)); return out; }
async function detectOne(id) {
  const al = byId(id); if (al && al.alias) { const b = await detectOne(al.alias); const r = aliasState(al, b); lastStates.set(id, r); return r; }
  vcache.delete(id); const list = remember(await scan(closure(byId(id)))); return list.find((x) => x.id === id); }
function depChain(t, st, seen) {
  seen = seen || new Set(); const out = [];
  for (const d of t.requires) { const s = st(d); if (s && s.status !== 'ready' && s.status !== 'update' && !seen.has(d)) { seen.add(d); out.push(...depChain(byId(d), st, seen), byId(d)); } }
  return out;
}
const isPresent = (s) => s && ['ready', 'update', 'repair', 'partial', 'installed', 'blocked'].includes(s.status);

// ======================================================================= package manager health =========================
function aptProcs() {
  const res = [];
  try {
    for (const d of fs.readdirSync(E.proc)) {
      if (!/^\d+$/.test(d) || +d === process.pid) continue;
      try { const comm = fs.readFileSync(path.join(E.proc, d, 'comm'), 'utf8').trim(); if (APT_PROCS.includes(comm)) res.push({ pid: +d, comm }); } catch (e) {}
    }
  } catch (e) {}
  return res;
}
async function dpkgState() {
  const audit = (await sh('dpkg --audit 2>&1')).out.trim();
  let updates = [];
  try { updates = fs.readdirSync(E.dpkgUpdates).filter((f) => /^\d+$/.test(f) || f.startsWith('tmp.i')); } catch (e) {}
  return { ok: !audit && updates.length === 0, audit, updates, summary: [audit, updates.length ? 'Unfinished dpkg updates: ' + updates.join(', ') : ''].filter(Boolean).join('\n') };
}
/** Called ONLY while holding the dpkg lane. */
async function ensureAptHealthy(job) {
  let st = await dpkgState();
  if (st.ok) return { ok: true };
  job.log('Package manager is in an interrupted state:\n' + st.summary);
  job.progress({ phase: 'recovering', stage: 'Repairing package manager', percent: null });
  let procs = aptProcs();
  if (procs.length) {
    job.log('Another apt/dpkg process is running (' + procs.map((p) => p.comm + ' ' + p.pid).join(', ') + '). Waiting for it; it is not stopped.');
    const end = Date.now() + E.waitMs;
    while (aptProcs().length && Date.now() < end) await sleep(1000);
    procs = aptProcs();
    if (procs.length) return { ok: false, message: 'Another package operation is still running (' + procs.map((p) => p.comm + ' ' + p.pid).join(', ') + '). Wait until it finishes, then retry.' };
    st = await dpkgState(); if (st.ok) return { ok: true };
  }
  job.log('No other apt/dpkg process is running. Safe recovery: dpkg --configure -a');
  const r1 = await runLogged('dpkg --configure -a --force-confold', job, 15 * 60 * 1000);
  job.log('Checking dependencies: apt-get -f install');
  const r2 = await runLogged(APT + ' -f install', job, 15 * 60 * 1000);
  st = await dpkgState();
  if (st.ok) { job.log('Package manager recovered.'); return { ok: true, recovered: true }; }
  return { ok: false, message: 'The package manager could not be repaired.\n' + explain(r1.out + '\n' + r2.out) + (st.summary ? '\n' + st.summary : '') };
}

// ======================================================================= operations started in the terminal ============
const ppidOf = (pid) => { try { const st = fs.readFileSync(path.join(E.proc, String(pid), 'stat'), 'utf8'); return parseInt(st.slice(st.lastIndexOf(')') + 2).split(' ')[1], 10); } catch (e) { return 0; } };
const isOurs = (pid) => { for (let p = pid, i = 0; p > 1 && i < 12; p = ppidOf(p), i++) if (p === process.pid) return true; return false; };
const cmdlineOf = (pid) => { try { return fs.readFileSync(path.join(E.proc, String(pid), 'cmdline'), 'utf8').split('\0').filter(Boolean); } catch (e) { return []; } };
function partialBytes() {
  let n = 0;
  for (const d of ['/var/cache/apt/archives/partial', path.join(E.arch, 'partial')]) { try { for (const f of fs.readdirSync(d)) { try { n += fs.statSync(path.join(d, f)).size; } catch (e) {} } } catch (e) {} }
  return n;
}
/** apt/apt-get/aptitude processes that the USER started (not ours), mapped to catalogue tools by the packages on their command line. */
function externalOps() {
  const out = {};
  let procs = [];
  try { procs = fs.readdirSync(E.proc).filter((d) => /^\d+$/.test(d)).map(Number); } catch (e) { return out; }
  const dpkgRunning = procs.some((pid) => { try { return fs.readFileSync(path.join(E.proc, String(pid), 'comm'), 'utf8').trim() === 'dpkg' && !isOurs(pid); } catch (e) { return false; } });
  for (const pid of procs) {
    let comm; try { comm = fs.readFileSync(path.join(E.proc, String(pid), 'comm'), 'utf8').trim(); } catch (e) { continue; }
    if (!['apt', 'apt-get', 'aptitude'].includes(comm) || pid === process.pid || isOurs(pid)) continue;
    const args = cmdlineOf(pid).slice(1); let verb = null; const pk = [];
    for (let i = 0; i < args.length; i++) {
      const a = args[i];
      if (a === '-o' || a === '-c' || a === '-t' || a === '-a' || a === '-r') { i++; continue; }
      if (a.startsWith('-')) continue;
      if (!verb) { verb = a; continue; }
      pk.push(a.replace(/[:=\/].*$/, ''));
    }
    if (!verb || !['install', 'reinstall', 'remove', 'purge', 'autoremove', 'upgrade'].includes(verb)) continue;
    const kind = ['remove', 'purge', 'autoremove'].includes(verb) ? 'uninstall' : 'install';
    for (const t of CATALOG) {
      if (t.vendor || t.managed === 'npm') continue;
      if (!allPkgs(t).filter((p) => !SHARED_PKGS.includes(p)).some((p) => pk.includes(p))) continue;
      const base = { state: 'running', kind, external: true, pid, percent: null, speed: null, eta: null, total: null };
      out[t.id] = kind === 'uninstall'
        ? Object.assign(base, { phase: 'uninstalling', stage: 'Uninstalling (terminal)', cancelable: false })
        : dpkgRunning ? Object.assign(base, { phase: 'installing', stage: 'Installing (terminal)', cancelable: false })
        : Object.assign(base, { phase: 'downloading', stage: 'Downloading (terminal)', done: partialBytes(), cancelable: true, pkgs: pk });
    }
  }
  return out;
}
function cancelExternal(id) {
  const x = externalOps()[id];
  if (!x) return { ok: false, message: 'Nothing to cancel.' };
  if (!x.cancelable) return { ok: false, message: 'The terminal installation is already writing packages. It cannot be cancelled safely; it will finish.' };
  try { process.kill(x.pid, 'SIGINT'); } catch (e) { return { ok: false, message: 'Could not signal the terminal command: ' + e.message }; }
  // remove only the partial files of THIS operation (named after its packages); valid cached packages are left alone
  setTimeout(() => { if (!aptProcs().length) for (const d of ['/var/cache/apt/archives/partial']) { try { for (const f of fs.readdirSync(d)) if ((x.pkgs || []).some((p) => f.startsWith(p + '_'))) fs.unlinkSync(path.join(d, f)); } catch (e) {} } }, 2500);
  return { ok: true, external: true };
}

// ======================================================================= job queue =======================================
const jobs = []; let active = 0; const listeners = { state: new Set(), log: new Set() }; const lastLogs = new Map(); let emitTimer = null;
const lane = { busy: false, q: [] };
function emitState(now) {
  if (now) { clearTimeout(emitTimer); emitTimer = null; listeners.state.forEach((f) => f()); return; }
  if (!emitTimer) emitTimer = setTimeout(() => { emitTimer = null; listeners.state.forEach((f) => f()); }, 300);
}
function jobsView() {
  const o = externalOps(); let pos = 0;
  for (const j of jobs) o[j.id] = Object.assign({ state: j.state, kind: j.kind, cancelable: j.state === 'waiting' || !!j.cancelable }, j.prog, j.state === 'waiting' ? { position: ++pos } : {});
  for (const t of CATALOG) if (t.alias && o[t.alias]) o[t.id] = o[t.alias];      // alias cards show the owner's operation
  return o;
}
function writeOpFile() {
  try { fs.mkdirSync(E.state, { recursive: true }); const run = jobs.filter((j) => j.state === 'running').map((j) => ({ id: j.id, kind: j.kind }));
    if (run.length) fs.writeFileSync(path.join(E.state, 'operation.json'), JSON.stringify(run)); else fs.unlinkSync(path.join(E.state, 'operation.json')); } catch (e) {}
}
function submit(kind, id, opts, onDone) {
  const key = id ? rid(id) : '*';
  const ex = jobs.find((j) => j.id === key);
  if (ex) return { duplicate: true, kind: ex.kind };
  const xt = externalOps()[key];
  if (xt) return { duplicate: true, kind: xt.kind, external: true };
  const job = {
    kind, id: key, opts: opts || {}, onDone, state: 'waiting', prog: { phase: 'waiting', stage: 'Waiting' }, logs: [], cancelable: false, cancelled: false,
    log(l) { this.logs.push(l); if (this.logs.length > 600) this.logs.shift(); listeners.log.forEach((f) => f(this.id, l)); },
    progress(p) {
      if (p.phase) this.cancelable = ['preparing', 'downloading', 'waiting'].includes(p.phase) && !this.noCancel;
      Object.assign(this.prog, p); emitState(false);
    }
  };
  jobs.push(job); emitState(true); pump();
  return { queued: true };
}
function cancel(id) {
  id = rid(id);
  const j = jobs.find((x) => x.id === id);
  if (!j) return cancelExternal(id);
  if (j.state === 'waiting') { jobs.splice(jobs.indexOf(j), 1); emitState(true); return { ok: true }; }
  if (!j.cancelable) return { ok: false, message: 'This step cannot be cancelled safely (the package manager is writing). It will finish in a moment.' };
  j.cancelled = true;
  if (j.abort) j.abort();
  const w = lane.q.findIndex((x) => x.job === j); if (w >= 0) { const [x] = lane.q.splice(w, 1); x.resolve(null); }
  return { ok: true };
}
function pump() {
  while (active < MAX_ACTIVE) { const j = jobs.find((x) => x.state === 'waiting'); if (!j) break; start(j); }
}
async function start(job) {
  active++; job.state = 'running'; job.prog = { phase: 'preparing', stage: 'Preparing', percent: null }; job.cancelable = true; writeOpFile(); emitState(true);
  let res;
  try { res = await ops[job.kind](job.id === '*' ? null : job.id, job.opts, job); }
  catch (e) { res = { ok: false, message: String((e && e.message) || e) }; }
  if (job.cancelled && (!res || !res.ok)) res = { ok: false, cancelled: true, message: 'Cancelled' };
  job.result = res; lastLogs.set(job.id, job.logs.slice());
  const i = jobs.indexOf(job); if (i >= 0) jobs.splice(i, 1);
  active--; writeOpFile(); listeners.state.forEach((f) => f());
  if (job.onDone) job.onDone(res);
  pump();
}
function acquireLane(job) {
  return new Promise((resolve) => {
    const grant = () => { lane.busy = true; resolve(() => { lane.busy = false; const n = lane.q.shift(); if (n) n.grant(); }); };
    if (!lane.busy) return grant();
    job.progress({ phase: 'waiting', stage: 'Waiting', percent: null });
    lane.q.push({ job, grant, resolve });
  });
}
async function inLane(job, fn) {
  const rel = await acquireLane(job);
  if (!rel) return { cancelled: true };
  try { return await fn(); } finally { rel(); }
}
function interruptedOperation() { try { const a = JSON.parse(fs.readFileSync(path.join(E.state, 'operation.json'), 'utf8')); return Array.isArray(a) && a.length ? a[0] : null; } catch (e) { return null; } }

// ======================================================================= progress helpers ===============================
class Meter {
  constructor(job, phase, stage) { this.job = job; this.phase = phase; this.stage = stage; this.s = []; }
  update(done, total) {
    const now = Date.now(); this.s.push([now, done]);
    while (this.s.length > 1 && now - this.s[0][0] > 4000) this.s.shift();
    let speed = null;
    if (this.s.length > 1) { const dt = (now - this.s[0][0]) / 1000; if (dt >= 1) speed = Math.max(0, (done - this.s[0][1]) / dt); }
    const percent = total > 0 ? Math.min(100, (done / total) * 100) : null;
    const eta = speed && speed > 1000 && total > 0 && done <= total ? (total - done) / speed : null;
    this.job.progress({ phase: this.phase, stage: this.stage, done, total: total > 0 ? total : null, speed, eta, percent });
  }
}
function toBytes(n, u) { const v = parseFloat(String(n).replace(/,/g, '')); return Math.round(v * ({ B: 1, kB: 1e3, MB: 1e6, GB: 1e9, TB: 1e12 }[u] || 1)); }
function parseSim(out) {
  const inst = (out.match(/^Inst /gm) || []).length;
  const m = /Need to get ([\d.,]+)\s*([kMGT]?B)(?:\/([\d.,]+)\s*([kMGT]?B))? of archives/.exec(out);
  const d = /After this operation, ([\d.,]+)\s*([kMGT]?B) of additional disk space will be used/.exec(out);
  return { inst, need: m ? toBytes(m[1], m[2]) : 0, total: m ? (m[3] ? toBytes(m[3], m[4]) : toBytes(m[1], m[2])) : 0, installed: d ? toBytes(d[1], d[2]) : null };
}
function parseUris(out) {
  const items = [];
  for (const l of out.split('\n')) {
    const m = /^'([^']+)'\s+(\S+)\s+(\d+)\s*(\S*)/.exec(l); if (!m) continue;
    const h = /^SHA256:([0-9a-f]{64})$/i.exec(m[4]);
    items.push({ url: m[1], name: m[2], size: +m[3], sha: h ? h[1].toLowerCase() : null });
  }
  return items;
}
function explain(out) {
  const lines = out.split('\n').map((l) => l.trim()).filter(Boolean);
  const errs = lines.filter((l) => /^E: |^dpkg: error|^dpkg: dependency problems|^Errors were encountered/.test(l));
  return (errs.length ? errs : lines).slice(-5).join('\n');
}
async function runLogged(cmd, job, ms, extra) {
  job.log('$ ' + cmd.replace(/ -o [A-Za-z:]+=\S+/g, ''));
  let buf = '';
  return sh(cmd, Object.assign({ timeout: ms || 30 * 60 * 1000, onData: (c) => {
    buf += c.replace(/\r/g, '\n'); const parts = buf.split('\n'); buf = parts.pop(); parts.forEach((l) => l.trim() && job.log(l));
  } }, extra || {}));
}

// ======================================================================= apt flow ========================================
async function refreshLists(job, force) {
  if (!force) { const fresh = await sh("find /var/lib/apt/lists -maxdepth 1 -name '*Packages*' -mmin -1440 2>/dev/null | head -n1"); if (fresh.out.trim()) return true; }
  job.progress({ phase: 'installing', stage: 'Updating package lists', percent: null, done: null, total: null });
  job.noCancel = true; job.cancelable = false;
  job.log('Updating package lists...');
  const r = await runLogged(APT + ' update', job, 10 * 60 * 1000);
  job.noCancel = false;
  if (r.code === 0) return true;
  const have = await sh('ls /var/lib/apt/lists 2>/dev/null | grep -q Packages && echo y');
  if (have.out.trim() === 'y') { job.log('Could not update package lists (offline?). Using the existing lists.'); return true; }
  return false;
}
/** Phase timing (resolve / download / install ...): one line in the job log and in /root/.vscoderoid/toolchain-timing.log, so real speeds can be compared later. */
function timing(job, phase, t0, extra) {
  const sec = ((Date.now() - t0) / 1000).toFixed(1);
  try { job.log('[time] ' + phase + ': ' + sec + ' s' + (extra ? ' (' + extra + ')' : '')); } catch (e) {}
  try { fs.appendFileSync('/root/.vscoderoid/toolchain-timing.log', new Date().toISOString() + ' ' + phase + ' ' + sec + 's' + (extra ? ' ' + extra : '') + '\n'); } catch (e) {}
}
const inflight = new Map();
function fetchDeb(it, signal, onBytes, onWait) {
  const dest = path.join(E.arch, it.name);
  try { if (fs.statSync(dest).size === it.size) return Promise.resolve(); } catch (e) {}
  if (inflight.has(it.name)) return inflight.get(it.name);
  const part = path.join(E.arch, 'partial', it.name);
  const p = (async () => {
    try {
      const r = await vendors.download(it.url, part, onBytes, signal, { onWait: (m) => { if (onWait) onWait(m); } });
      if (r.bytes !== it.size || (it.sha && r.sha256 !== it.sha)) {   // a complete file that is wrong: never keep it, start clean
        try { fs.unlinkSync(part); } catch (x) {}
        throw new Error((r.bytes !== it.size ? 'size' : 'checksum') + ' mismatch for ' + it.name);
      }
      fs.renameSync(part, dest);
    } catch (e) { throw e; }                                          // network problems / cancel: the partial stays, the next try resumes it
    finally { inflight.delete(it.name); }
  })();
  inflight.set(it.name, p); return p;
}
/** Real parallel download of the .deb files apt would need. Returns null | {cancelled} | {err}. */
async function downloadDebs(job, items, stage) {
  fs.mkdirSync(path.join(E.arch, 'partial'), { recursive: true });
  const ctl = new AbortController(); job.abort = () => ctl.abort();
  const total = items.reduce((a, i) => a + i.size, 0); const got = new Map(); const meter = new Meter(job, 'downloading', stage);
  const report = () => meter.update(Array.from(got.values()).reduce((a, b) => a + b, 0), total);
  report();
  let idx = 0, failure = null;
  let lastWait = 0;
  const waitMsg = (m) => { if (Date.now() - lastWait > 30000) { lastWait = Date.now(); job.log(m); } };   // one line per 30 s, not one per retry
  const worker = async () => {
    while (!failure && !ctl.signal.aborted) {
      const it = items[idx++]; if (!it) break;
      for (let tries = 0; tries < 2; tries++) {
        try { await fetchDeb(it, ctl.signal, (b) => { got.set(it.name, b); report(); }, waitMsg); got.set(it.name, it.size); report(); break; }
        catch (e) { if (/cancelled/.test(e.message) && !ctl.signal.aborted && tries === 0) continue; failure = failure || e; ctl.abort(); break; }
      }
    }
  };
  await Promise.all([worker(), worker(), worker()]);
  job.abort = null;
  if (job.cancelled || (failure && /cancelled/.test(failure.message) && ctl.signal.aborted && !failure._real)) return { cancelled: true };   // partial .deb files are kept: a later install resumes them
  if (failure) return { err: isNet(failure.message) ? OFFLINE_MSG : 'Download failed: ' + failure.message };
  job.log('Download complete (' + items.length + ' file' + (items.length > 1 ? 's' : '') + ').');
  return null;
}
async function cleanupPartials(items) { for (const it of items) { try { fs.unlinkSync(path.join(E.arch, 'partial', it.name)); } catch (e) {} } }
function cleanupDebs(items) { for (const it of items) { try { fs.unlinkSync(path.join(E.arch, it.name)); } catch (e) {} } }
function stageOf(msg, fallback) { return /Unpack|Preparing/i.test(msg) ? 'Installing' : /Setting up|Configur|Processing triggers/i.test(msg) ? 'Configuring' : fallback; }

async function aptInstall(pkgs, job, mode, label, dep) {
  try { fs.mkdirSync(path.join(E.arch, 'partial'), { recursive: true }); } catch (e) {}
  const flag = mode === 'reinstall' ? '--reinstall ' : mode === 'upgrade' ? '--only-upgrade ' : '';
  const list = pkgs.map(q).join(' ');
  for (let attempt = 0; attempt < 2; attempt++) {
    // 1) health + lists (needs the dpkg lane, quick)
    const pre = await inLane(job, async () => {
      const h = await ensureAptHealthy(job); if (!h.ok) return { err: h.message };
      job.progress({ phase: 'preparing', stage: 'Preparing', percent: null });
      if (!(await refreshLists(job, false))) return { err: 'Internet connection required to download and install this package.' };
      return {};
    });
    if (pre.cancelled || job.cancelled) return { cancelled: true };
    if (pre.err) return { err: pre.err };
    job.progress({ phase: 'preparing', stage: 'Preparing', percent: null });
    // 2) what does apt need? (read-only, can run next to another job's install)
    const tResolve = Date.now();
    const uris = await sh(APT + ' ' + ARCH_OPT + ' install --print-uris --no-install-recommends ' + flag + list + ' 2>&1');
    if (uris.code !== 0) return { err: explain(uris.out) };
    const items = parseUris(uris.out);
    const sim = await sh(APT + ' ' + ARCH_OPT + ' -s install --no-install-recommends ' + flag + list + ' 2>&1');
    const { inst } = parseSim(sim.out);
    if (mode === 'upgrade') {                                   // an update may add what the new version needs, but never removes anything
      const rm = (sim.out.match(/^Remv (\S+)/gm) || []).map((l) => l.slice(5));
      if (rm.length) return { err: 'This update would remove other packages (' + rm.slice(0, 6).join(', ') + '), so it was not started. Nothing was changed.' };
    }
    timing(job, 'dependency-resolution', tResolve, items.length + ' files');
    if (inst === 0 && mode !== 'reinstall' && !items.length) { job.log('Nothing to install: already satisfied.'); return null; }
    // 3) parallel download, cancellable
    if (items.length) {
      const tDl = Date.now();
      const d = await downloadDebs(job, items, dep ? 'Downloading dependencies' : 'Downloading');
      const mb = items.reduce((a, i) => a + i.size, 0) / 1048576;
      timing(job, 'download', tDl, mb.toFixed(1) + ' MB, ' + (mb / Math.max(1, (Date.now() - tDl) / 1000)).toFixed(2) + ' MB/s avg');
      if (d) return d;
    }
    if (job.cancelled) return { cancelled: true };
    // 4) install: exclusive lane, NOT cancellable
    const tInst = Date.now();
    const res = await inLane(job, async () => {
      job.noCancel = true;
      const h = await ensureAptHealthy(job); if (!h.ok) return { err: h.message };
      job.progress({ phase: 'installing', stage: dep ? 'Installing dependencies' : 'Installing', percent: 0, speed: null, eta: null, done: null, total: null });
      const r = await runLogged('exec ' + APT + ' ' + ARCH_OPT + ' -o APT::Status-Fd=3 install --no-install-recommends ' + flag + list, job, 45 * 60 * 1000, {
        fd3: (chunk) => { for (const l of chunk.split('\n')) {
          const m = /^pmstatus:([^:]*):([\d.]+):(.*)$/.exec(l); if (m) job.progress({ phase: 'installing', stage: dep ? 'Installing dependencies' : stageOf(m[3], job.prog.stage || 'Installing'), percent: parseFloat(m[2]) });
          const d = /^dlstatus:[^:]*:([\d.]+):/.exec(l); if (d) job.progress({ phase: 'downloading', stage: 'Downloading', percent: parseFloat(d[1]) });
        } }
      });
      return r.code === 0 ? {} : { err: explain(r.out) };
    });
    job.noCancel = false;
    timing(job, 'unpack-install-configure', tInst);
    if (res.cancelled) return { cancelled: true };
    if (!res.err) { cleanupDebs(items); return null; }
    if (/dpkg was interrupted/.test(res.err) && attempt === 0) continue;
    return { err: res.err };
  }
  return { err: 'The package manager stayed interrupted after recovery.' };
}
const failText = (r) => (r && r.err) || null;

// ======================================================================= vendor / npm ====================================
async function aptEnsure(pkgs, job, label) { const e = await aptInstall(pkgs, job, 'install', label, true); return e && (e.err || (e.cancelled ? 'cancelled' : null)); }
async function ensureLibs(job) {
  const pick = async (re) => { const r = await sh("apt-cache search --names-only '" + re + "' | awk '{print $1}' | sort -V | tail -n1"); return r.out.trim(); };
  const want = ['ca-certificates', 'zlib1g', await pick('^libicu[0-9]+$'), (await pick('^libssl3t64$')) || (await pick('^libssl3$'))].filter(Boolean);
  const missing = [];
  for (const p of want) if ((await sh('dpkg -s ' + q(p) + ' >/dev/null 2>&1 && echo y')).out.trim() !== 'y') missing.push(p);
  return missing.length ? aptEnsure(missing, job, 'Runtime libraries') : null;
}
async function ensureCmd(cmd, pkg, job) { return (await sh('command -v ' + cmd)).out.trim() ? null : aptEnsure([pkg], job, pkg); }
const OFFLINE_MSG = 'Internet connection required to download and install this package.'; const isNet = (m) => /ENOTFOUND|EAI_AGAIN|ECONN|ENETUNREACH|EHOSTUNREACH|Timeout|socket hang up|getaddrinfo/i.test(String(m));
async function vendorInstall(t, job) {
  const v = vendors.V[t.vendor]; const dir = vendors.dirOf(t.vendor);
  for (const n of v.needs || []) { const e = await ensureCmd(n, n, job); if (e) return { err: e }; }
  if (v.libs) { const e = await ensureLibs(job); if (e) return { err: e }; }
  if (job.cancelled) return { cancelled: true };
  fs.mkdirSync(vendors.ROOT, { recursive: true });
  if (v.installer) {                                   // our own installer script (Android NDK): the old copy is kept until the new one passed its test
    job.progress({ phase: 'preparing', stage: 'Preparing', percent: null });
    job.noCancel = true; job.cancelable = false;
    job.progress({ phase: 'installing', stage: 'Installing', percent: null, done: null, total: null, speed: null, eta: null });
    await sh('rm -rf ' + q(dir + '.old') + '; [ ! -d ' + q(dir) + ' ] || mv ' + q(dir) + ' ' + q(dir + '.old'));
    const r = await runLogged('bash /opt/vscoderoid/scripts/' + v.installer, job, 120 * 60 * 1000);
    job.noCancel = false;
    if (r.code !== 0) { await sh('rm -rf ' + q(dir) + '; if [ -d ' + q(dir + '.old') + ' ]; then mv ' + q(dir + '.old') + ' ' + q(dir) + '; fi'); return { err: explain(r.out) + '\nNothing was changed.' }; }
  } else if (v.script) {
    const file = path.join(vendors.DL, 'dotnet-install.sh');
    job.progress({ phase: 'preparing', stage: 'Preparing', percent: null });
    try { await vendors.download('https://dot.net/v1/dotnet-install.sh', file); } catch (e) { return { err: 'Cannot fetch the Microsoft installer: ' + e.message }; }
    job.noCancel = true; job.cancelable = false;
    job.progress({ phase: 'installing', stage: 'Installing', percent: null, done: null, total: null, speed: null, eta: null });
    await sh('rm -rf ' + q(dir + '.old') + '; [ ! -d ' + q(dir) + ' ] || mv ' + q(dir) + ' ' + q(dir + '.old'));          // previous version kept until the new one is verified
    const r = await runLogged('bash ' + q(file) + ' --channel LTS --architecture arm64 --install-dir ' + q(dir) + ' --no-path', job, 45 * 60 * 1000);
    job.noCancel = false;
    if (r.code !== 0) { await sh('if [ -d ' + q(dir + '.old') + ' ]; then rm -rf ' + q(dir) + ' && mv ' + q(dir + '.old') + ' ' + q(dir) + '; fi'); return { err: explain(r.out) + '\nThe previous version was kept.' }; }
  } else {
    job.progress({ phase: 'preparing', stage: 'Preparing', percent: null });
    let rel; try { rel = await v.resolve(); } catch (e) { return { err: isNet(e.message) ? OFFLINE_MSG : 'Cannot find the official release: ' + e.message }; }
    try { updates.validateRelease(t, rel); } catch (e) { return { err: 'Release rejected: ' + e.message }; }
    job.log('Official release: ' + t.name + ' ' + rel.version + '\n' + rel.url);
    const need = ((await vendors.headSize(rel.url)) || 300e6) * 3;                  // archive + unpacked copy + the previous version kept for rollback
    const free = parseInt((await sh('df -Pk ' + q(vendors.ROOT.replace(/\/[^/]*$/, '') || '/') + ' 2>/dev/null | tail -n1 | awk \'{print $4}\'')).out.trim(), 10) * 1024;
    if (free && free < need) return { err: 'Not enough free storage: about ' + Math.ceil(need / 1048576) + ' MB are needed, ' + Math.floor(free / 1048576) + ' MB are free. Nothing was changed.' };
    const file = path.join(vendors.DL, path.basename(new URL(rel.url).pathname));
    const ctl = new AbortController(); job.abort = () => ctl.abort();
    const meter = new Meter(job, 'downloading', 'Downloading');
    let got; const tVd = Date.now();
    try { got = await vendors.download(rel.url, file, (d, tot) => meter.update(d, tot), ctl.signal, { onWait: (m) => job.log(m) }); }
    catch (e) { job.abort = null; return job.cancelled ? { cancelled: true } : { err: isNet(e.message) ? OFFLINE_MSG : 'Download failed: ' + e.message }; }
    job.abort = null;
    timing(job, 'download+hash', tVd, (got.bytes / 1048576).toFixed(1) + ' MB, ' + (got.bytes / 1048576 / Math.max(1, (Date.now() - tVd) / 1000)).toFixed(2) + ' MB/s avg');
    if (rel.sha256 ? got.sha256 !== rel.sha256 : got.sha1 !== rel.sha1) { try { fs.unlinkSync(file); } catch (e) {} return { err: 'Checksum mismatch: expected ' + (rel.sha256 || rel.sha1) + ', got ' + (rel.sha256 ? got.sha256 : got.sha1) + '. The file was deleted and nothing was installed.' }; }
    job.log('Checksum verified (sha256).');
    job.noCancel = true; job.cancelable = false;
    job.progress({ phase: 'installing', stage: 'Installing', percent: null, speed: null, eta: null, done: null, total: null });
    const xt = dir + '.extract', old = dir + '.old';
    const unpack = rel.kind === 'zip' ? 'unzip -q ' + q(file) + ' -d ' + q(xt) : 'tar -xzf ' + q(file) + ' -C ' + q(xt);
    const script = ['set -e', 'rm -rf ' + q(xt) + ' ' + q(old), 'mkdir -p ' + q(xt), unpack,
      rel.strip ? 'top=$(ls -A ' + q(xt) + '); [ "$(printf "%s\\n" "$top" | wc -l)" = 1 ] && [ -d ' + q(xt) + '/"$top" ] || { echo "unexpected archive layout" >&2; exit 1; }; src=' + q(xt) + '/"$top"' : 'src=' + q(xt),
      '[ ! -d ' + q(dir) + ' ] || mv ' + q(dir) + ' ' + q(old),
      rel.nest ? 'mkdir -p ' + q(dir + '/' + rel.nest.split('/').slice(0, -1).join('/')) + ' && mv "$src" ' + q(dir + '/' + rel.nest) : 'mv "$src" ' + q(dir), 'rm -rf ' + q(xt)].join('\n');
    const r = await sh(script); job.noCancel = false;
    if (r.code !== 0) { await sh('rm -rf ' + q(xt) + '; if [ ! -d ' + q(dir) + ' ] && [ -d ' + q(old) + ' ]; then mv ' + q(old) + ' ' + q(dir) + '; fi'); return { err: 'Extraction failed, the previous version was kept: ' + r.out.trim().split('\n').slice(-3).join('\n') }; }
    for (const c of rel.chmod || []) await sh('chmod +x ' + q(path.join(dir, c)));
    try { fs.unlinkSync(file); } catch (e) {}
    if (v.post) {                                       // extra components that belong to this tool (Android SDK platform-tools etc.)
      job.progress({ phase: 'installing', stage: 'Installing components', percent: null, done: null, total: null, speed: null, eta: null });
      job.noCancel = true; job.cancelable = false;
      const r2 = await runLogged('ANDROID_HOME=' + q(dir) + ' VSC_TOOL_DIR=' + q(dir) + ' bash /opt/vscoderoid/scripts/' + v.post, job, 90 * 60 * 1000);
      job.noCancel = false;
      if (r2.code !== 0) { await sh('rm -rf ' + q(dir) + '; if [ -d ' + q(dir + '.old') + ' ]; then mv ' + q(dir + '.old') + ' ' + q(dir) + '; fi'); return { err: explain(r2.out) + '\nNothing was changed.' }; }
    }
  }
  fs.mkdirSync(vendors.BIN, { recursive: true });
  const rb = []; const roll = async (msg) => { for (const l of rb) await sh('rm -f ' + q(l)); await sh('rm -rf ' + q(dir) + '; if [ -d ' + q(dir + '.old') + ' ]; then mv ' + q(dir + '.old') + ' ' + q(dir) + '; fi'); return { err: msg + '\nNothing was changed.' }; };
  for (const b of v.bins) {                            // ARM64 -> native link, x86-64 -> the existing run-x86 (Box64) wrapper, anything else -> fail safely
    const f = path.join(dir, b.rel), kind = launchKind(f), link = path.join(vendors.BIN, b.name);
    if (kind === 'native') { await sh('ln -sf ' + q(f) + ' ' + q(link)); rb.push(link); }
    else if (kind === 'x86') {
      if ((await sh('command -v run-x86 >/dev/null 2>&1 && command -v box64 >/dev/null 2>&1')).code !== 0) return roll(b.name + ' is an x86-64 program and Box64 is not ready yet (see /root/.vscoderoid/box64.log).');
      fs.writeFileSync(link, '#!/bin/sh\nexec run-x86 ' + q(f) + ' "$@"\n', { mode: 0o755 }); rb.push(link);
    } else return roll(b.name + ': ' + (kind === 'missing' ? 'program not found in the download' : 'unsupported program type (' + kind + ')') + '.');
  }
  return null;
}
/** Which way a program has to be launched: 'native' (ARM64 or script), 'x86' (through run-x86/Box64), or why it cannot be run. */
function launchKind(f) {
  try {
    const fd = fs.openSync(f, 'r'); const b = Buffer.alloc(20); fs.readSync(fd, b, 0, 20, 0); fs.closeSync(fd);
    if (b[0] === 0x23 && b[1] === 0x21) return 'native';
    if (!(b[0] === 0x7f && b[1] === 0x45 && b[2] === 0x4c && b[3] === 0x46)) return 'unknown file';
    const m = b.readUInt16LE(18); return m === 183 ? 'native' : m === 62 ? 'x86' : 'CPU type ' + m;
  } catch (e) { return 'missing'; }
}
async function installOne(t, st, job, dep, mode) {
  if (t.vendor) return vendorInstall(t, job);
  if (t.managed === 'npm') {
    job.noCancel = true; job.cancelable = false;
    job.progress({ phase: 'installing', stage: dep ? 'Installing dependencies' : 'Installing', percent: null, speed: null, eta: null, done: null, total: null });
    const r = await runLogged('npm install -g --no-audit --no-fund --fetch-retries=5 --fetch-retry-mintimeout=2000 --fetch-retry-maxtimeout=30000 ' + q(t.npm), job); job.noCancel = false;
    return r.code === 0 ? null : { err: explain(r.out) };
  }
  return aptInstall(st.pkgs, job, mode || (st && ['repair', 'partial'].includes(st.status) ? 'reinstall' : 'install'), t.name, dep);
}
/** After install/update of an official-release tool: the previous copy is deleted only once the new one passed its check, otherwise it is put back. */
async function settleVendor(t, res, fresh) {
  if (!t.vendor) return res;
  const dir = vendors.dirOf(t.vendor), old = dir + '.old';
  if (!fs.existsSync(old)) {
    if (fresh && !(res && res.ok)) {                     // a new install that did not pass: remove what it left, report honestly
      await sh('rm -rf ' + q(dir) + ' ' + vendors.linksOf(t.vendor).map(q).join(' '));
      return Object.assign({}, res, { ok: false, message: ((res && res.message) || 'verification failed') + '\nThe incomplete installation was removed.' });
    }
    return res;
  }
  if (res && res.ok) { await sh('rm -rf ' + q(old)); return res; }
  await sh('rm -rf ' + q(dir) + ' && mv ' + q(old) + ' ' + q(dir));
  return Object.assign({}, res, { ok: false, message: ((res && res.message) || 'verification failed') + '\nThe previous working version was restored.' });
}
async function verifyTool(t, job, okMsg) {
  job.noCancel = true; job.cancelable = false;
  job.progress({ phase: 'verifying', stage: 'Verifying', percent: null, speed: null, eta: null, done: null, total: null });
  const st = await detectOne(t.id);
  if (st && (st.status === 'ready' || st.status === 'update') && t.selftest && !t.vendor) {      // apt-installed databases: real start + query + stop test
    job.progress({ phase: 'verifying', stage: 'Testing the database server', percent: null });
    const r = await runLogged('bash /opt/vscoderoid/scripts/dbtest.sh ' + t.selftest, job, 20 * 60 * 1000);
    if (r.code !== 0) { try { await removeTool(t, st, job); } catch (e) {} vcache.delete(t.id); return { ok: false, message: explain(r.out) + '\nThe incomplete installation was removed.', status: 'failed' }; }
  }
  if (st && (st.status === 'ready' || st.status === 'update')) return { ok: true, message: okMsg + (st.version ? ' (v' + st.version + ')' : ''), status: st.status };
  return { ok: false, message: (st && (st.verifyOut || st.reason)) || ('Verification found no usable ' + t.name + ' (status: ' + (st ? st.status : 'unknown') + (st && !st.path ? ', program not found at the expected location' : '') + ').'), status: st && st.status };
}
function outcome(r, t, what) {
  if (!r) return null;
  if (r.cancelled) return { ok: false, cancelled: true, message: 'Cancelled' };
  if (r.err) return { ok: false, message: r.err };
  return null;
}

// ======================================================================= operations ======================================
async function planInstall(id) {
  id = rid(id);
  const t = byId(id); const st = await detectOne(id);
  if (st.status === 'ready' || st.status === 'update') return { already: true, message: t.name + ' is already installed (v' + st.version + '). Nothing was downloaded.' };
  if (st.status === 'unsupported') return { unsupported: true, message: st.reason };
  if (st.status === 'unknown') return { unsupported: true, message: 'The package catalogue is still being prepared. Try again in a moment.' };
  const deps = depChain(t, (d) => lastStates.get(d));
  if (deps.length) return { needsDeps: deps.map((d) => ({ id: d.id, name: d.name })) };
  return { proceed: true };
}
const ops = {
  async install(id, opts, job) {
    const t = byId(id); const st = await detectOne(id);
    if (st.status === 'ready' || st.status === 'update') return { ok: true, message: t.name + ' is already installed (v' + st.version + '). Nothing was downloaded.' };
    if (st.status === 'unsupported' || st.status === 'unknown') return { ok: false, message: st.reason };
    const deps = depChain(t, (d) => lastStates.get(d));
    if (deps.length && !opts.withDeps) return { needsDeps: deps.map((d) => ({ id: d.id, name: d.name })) };
    for (const d of deps) {
      job.log('Installing dependency: ' + d.name);
      const e = outcome(await installOne(d, lastStates.get(d.id), job, true), d); if (e) return Object.assign(e, { message: e.cancelled ? 'Cancelled' : d.name + ' failed:\n' + e.message });
      const f = await verifyTool(d, job, d.name + ' ready'); if (!f.ok) return { ok: false, message: d.name + ' did not verify: ' + f.message };
    }
    if (st.status === 'blocked') return verifyTool(t, job, t.name + ' is ready');          // its files were already there; only the runtime was missing
    const e = outcome(await installOne(t, st, job, false), t); if (e) return e;
    return settleVendor(t, await verifyTool(t, job, t.name + ' is ready'), true);
  },
  async repair(id, opts, job) {
    const t = byId(id); vcache.delete(id); const st = await detectOne(id);
    const e = outcome(await installOne(t, Object.assign({}, st, { status: 'repair' }), job, false, 'reinstall'), t);
    return e || settleVendor(t, await verifyTool(t, job, t.name + ' repaired'));
  },
  async update(id, opts, job) {
    const t = byId(id); vcache.delete(id); const st = await detectOne(id);
    if (t.vendor) {
      if (!vendors.V[t.vendor].script) {
        job.progress({ phase: 'preparing', stage: 'Checking for updates', percent: null });
        let rel; try { rel = await vendors.V[t.vendor].resolve(); } catch (e) { return { ok: false, message: 'Cannot check for updates: ' + e.message }; }
        if (st.version && !(updates.cmp(rel.version, st.version) > 0)) return { ok: true, message: t.name + ' is already the latest (v' + st.version + ').' };
      }
      const e = outcome(await vendorInstall(t, job), t); return e || settleVendor(t, await verifyTool(t, job, t.name + ' updated'));
    }
    if (t.managed === 'npm') {
      job.noCancel = true; job.progress({ phase: 'installing', stage: 'Installing', percent: null });
      const r = await runLogged('npm install -g --no-audit --no-fund --fetch-retries=5 --fetch-retry-mintimeout=2000 --fetch-retry-maxtimeout=30000 ' + q(t.npm + '@latest'), job); job.noCancel = false;
      return r.code === 0 ? verifyTool(t, job, t.name + ' updated') : { ok: false, message: explain(r.out) };
    }
    const e = outcome(await aptInstall(st.pkgs, job, 'upgrade', t.name, false), t);
    return e || verifyTool(t, job, t.name + ' updated');
  },
  async uninstall(id, opts, job) {
    const t = byId(id); const st = await detectOne(id);
    if (!isPresent(st)) return { ok: true, message: t.name + ' is not installed. Nothing was removed.', noop: true };
    job.noCancel = true; job.cancelable = false;
    const deps = presentDependents(id);
    const chosen = new Set(opts.alsoRemove || []);
    const left = deps.filter((d) => !chosen.has(d.id));
    if (left.length) return { ok: false, message: t.name + ' is still needed by ' + left.map((d) => d.name).join(', ') + '. Uninstall those first, or choose to remove them together.' };
    const ignore = new Set([id, ...chosen]);
    for (const d of deps) {                                   // deepest dependents first (they may need the runtime to uninstall)
      const ds = await detectOne(d.id); if (!isPresent(ds)) continue;
      job.log('Removing dependent tool first: ' + d.name);
      const r = await removeTool(byId(d.id), ds, job, ignore); if (!r.ok) return { ok: false, message: d.name + ': ' + r.message };
    }
    return removeTool(t, st, job, ignore);
  },
  async updateLists(id, opts, job) {
    const r = await inLane(job, async () => {
      const h = await ensureAptHealthy(job); if (!h.ok) return { err: h.message };
      return (await refreshLists(job, true)) ? {} : { err: 'Could not download the package lists. Check your internet connection.' };
    });
    if (r.cancelled) return { ok: false, cancelled: true, message: 'Cancelled' };
    return r.err ? { ok: false, message: r.err } : { ok: true, message: 'Package lists updated.' };
  }
};
/** Installed catalogue tools that need `id` to run (transitively), deepest first. */
function presentDependents(id) {
  const out = []; const depth = new Map();
  if (id === 'c') return CATALOG.filter((x) => x.toolchain === 'GCC' && x.id !== 'c' && isPresent(lastStates.get(x.id))).map((x) => ({ id: x.id, name: x.name }));
  const walk = (cur, d) => { for (const x of CATALOG) if (!x.alias && x.requires.includes(cur) && isPresent(lastStates.get(x.id)) && !(depth.has(x.id) && depth.get(x.id) >= d)) { depth.set(x.id, d); out.push(x); walk(x.id, d + 1); } };
  walk(id, 1);
  return uniq(out).sort((a, b) => depth.get(b.id) - depth.get(a.id)).map((x) => ({ id: x.id, name: x.name }));
}
async function removeTool(t, st, job, ignore) {
  if (t.vendor) {
    job.progress({ phase: 'uninstalling', stage: 'Uninstalling', percent: null, speed: null, eta: null, done: null, total: null });
    await sh('rm -rf ' + q(vendors.dirOf(t.vendor)) + ' ' + vendors.linksOf(t.vendor).map(q).join(' '));
    return afterRemove(t, job);
  }
  if (t.managed === 'npm') {
    job.progress({ phase: 'uninstalling', stage: 'Uninstalling', percent: null, speed: null, eta: null, done: null, total: null });
    const r = await runLogged('npm uninstall -g ' + q(t.npm), job);
    if (r.code !== 0) return { ok: false, message: explain(r.out) };
    return afterRemove(t, job);
  }
  const plan = await removalTargets(t, st, ignore);
  if (!plan.targets.length) {
    return { ok: true, kept: true, message: t.name + ' shares its compiler/runtime packages with ' + (plan.sharedWith.join(', ') || 'another installed tool') + ', so they stay installed until nothing needs them.' };
  }
  job.log('Removing packages: ' + plan.targets.join(' ') + (plan.kept.length ? '\nKept (still needed): ' + plan.kept.join(' ') : ''));
  const res = await inLane(job, async () => {
    const h = await ensureAptHealthy(job); if (!h.ok) return { err: h.message };
    job.progress({ phase: 'uninstalling', stage: 'Uninstalling', percent: 0, speed: null, eta: null, done: null, total: null });
    const r = await runLogged('exec ' + APT + ' -o APT::Status-Fd=3 remove --autoremove ' + plan.targets.map(q).join(' '), job, 45 * 60 * 1000, {
      fd3: (chunk) => { for (const l of chunk.split('\n')) { const m = /^pmstatus:([^:]*):([\d.]+):/.exec(l); if (m) job.progress({ phase: 'uninstalling', stage: 'Uninstalling', percent: parseFloat(m[2]) }); } }
    });
    return r.code === 0 ? {} : { err: explain(r.out) };
  });
  if (res.err) return { ok: false, message: res.err };
  for (const x of t.extraRemove || []) await sh('rm -rf ' + q(x));
  return afterRemove(t, job);
}
/** After removal: re-check the REAL state. Success only if the program is really gone. */
async function afterRemove(t, job) {
  job.progress({ phase: 'verifying', stage: 'Verifying', percent: null });
  const st = await detectOne(t.id);
  if (!st || !st.path) return { ok: true, message: t.name + ' removed' };
  const own = await sh('dpkg -S ' + q(st.path) + ' 2>/dev/null | head -n1');
  return { ok: false, message: t.name + ' is still present at ' + st.path + (own.out.trim() ? ' (owned by ' + own.out.trim().split(':')[0] + ')' : '') + '. It may be provided by another installed tool or package.' };
}
/** Packages that must stay because ANOTHER installed catalogue tool still needs them (dependency closure of the others). */
async function keepSet(id, ignore) {
  ignore = ignore || new Set([id]);
  const others = CATALOG.filter((x) => !ignore.has(x.id) && !x.alias && !x.aggregate && !x.vendor && x.managed === 'apt' && isPresent(lastStates.get(x.id)) && !lastStates.get(x.id).viaAlt);
  const pk = uniq(others.flatMap((x) => lastStates.get(x.id).pkgs));
  if (!pk.length) return new Set();
  const inst = await sh("dpkg-query -W -f='${Package} ${db:Status-Abbrev}\\n' " + pk.map(q).join(' ') + ' 2>/dev/null');
  const have = inst.out.split('\n').filter((l) => / ii/.test(l)).map((l) => l.split(' ')[0]);
  if (!have.length) return new Set();
  const r = await sh('apt-cache depends --installed --recurse --no-recommends --no-suggests --no-conflicts --no-breaks --no-replaces --no-enhances ' + have.map(q).join(' ') + ' 2>/dev/null');
  return new Set(r.out.split('\n').filter((l) => l && !/^\s/.test(l) && !/^</.test(l)).map((l) => l.trim().replace(/:\w+$/, '')));
}
/** Real removal targets: the tool's own packages PLUS the packages that own its programs (e.g. openjdk-*-jre-headless for Java),
 *  MINUS anything another installed tool still needs (e.g. gcc while C++ is installed). */
async function removalTargets(t, st, ignore) {
  const pk = st.pkgs.filter((p) => !SHARED_PKGS.includes(p));
  const paths = []; for (const b of t.bins) { const r = await sh('command -v ' + q(b)); const p = r.out.trim(); if (p) { paths.push(p); paths.push(realOf(p)); } }
  const owners = [];
  if (paths.length) {
    const r = await sh('dpkg -S ' + uniq(paths).map(q).join(' ') + ' 2>/dev/null');
    for (const l of r.out.split('\n')) { const m = /^(.+?): \//.exec(l); if (m) m[1].split(', ').forEach((n) => owners.push(n.replace(/:\w+$/, ''))); }
  }
  const want = uniq(pk.concat(owners));
  const dpq = await sh("dpkg-query -W -f='${Package} ${db:Status-Abbrev}\\n' " + want.map(q).join(' ') + ' 2>/dev/null');
  const inst = new Set(dpq.out.split('\n').filter((l) => / ii/.test(l)).map((l) => l.split(' ')[0]));
  const own = want.filter((p) => inst.has(p) && !SHARED_PKGS.includes(p));
  const keep = await keepSet(t.id, ignore);
  const targets = own.filter((p) => !keep.has(p)); const kept = own.filter((p) => keep.has(p));
  let sharedWith = [];
  if (kept.length) {
    const rd = await sh('apt-cache rdepends --installed --no-recommends --no-suggests ' + kept.map(q).join(' ') + ' 2>/dev/null');
    const names = new Set(rd.out.split('\n').filter((l) => /^\s+\S/.test(l)).map((l) => l.trim().replace(/^\|/, '')));
    sharedWith = CATALOG.filter((x) => x.id !== t.id && !x.alias && !x.aggregate && !(ignore && ignore.has(x.id)) && isPresent(lastStates.get(x.id)) && lastStates.get(x.id).pkgs.some((p) => names.has(p) || kept.includes(p))).map((x) => x.name);
  }
  return { targets, kept, sharedWith };
}
async function previewUninstall(id) {
  id = rid(id);
  const t = byId(id); const st = await detectOne(id);
  if (!isPresent(st)) return { notInstalled: t.name + ' is not installed. Nothing to remove.' };
  if (t.base) return { blocked: t.name + ' is part of the base system and is not removed here.' };
  const dependents = presentDependents(id);
  if (t.vendor) return { confirm: { id, name: t.name, packages: [vendors.dirOf(t.vendor), ...vendors.linksOf(t.vendor)], affected: [], dependents, sharedWith: [] } };
  if (t.managed === 'npm') return { confirm: { id, name: t.name, packages: [t.npm + ' (npm global package)'], affected: [], dependents, sharedWith: [] } };
  const plan = await removalTargets(t, st);
  if (!plan.targets.length && !plan.kept.length) return { blocked: t.name + ' was not installed by a package; nothing the manager can safely remove (found at ' + st.path + ').' };
  let all = plan.targets;
  if (plan.targets.length) {
    const sim = await sh(APT + ' -s remove --autoremove ' + plan.targets.map(q).join(' ') + ' 2>/dev/null');
    const removed = uniq((sim.out.match(/^Remv (\S+)/gm) || []).map((l) => l.split(' ')[1]));
    all = removed.length ? removed : plan.targets;
    const ess = await sh("dpkg-query -W -f='${Package} ${Essential}\\n' " + all.map(q).join(' ') + ' 2>/dev/null | grep " yes$"');
    if (ess.out.trim()) return { blocked: 'Removing this would also remove essential system packages (' + ess.out.trim().replace(/ yes/g, '') + '). Cancelled.' };
  }
  return { confirm: { id, name: t.name, packages: all, affected: affectedBy(id, all), dependents, sharedWith: plan.sharedWith, kept: plan.kept } };
}
function affectedBy(id, removed) {
  return CATALOG.filter((x) => x.id !== id && !x.alias && lastStates.get(x.id) && ['ready', 'update'].includes(lastStates.get(x.id).status) &&
    ((x.apt[0] && removed.includes(x.apt[0])) || x.requires.includes(id))).map((x) => x.name);
}

// ======================================================================= sizes (before install) =========================
const sizeCache = new Map();
async function sizeOf(id) {
  id = rid(id);
  try { fs.mkdirSync(path.join(E.arch, 'partial'), { recursive: true }); } catch (e) {}
  const t = byId(id); const st = lastStates.get(id) || await detectOne(id);
  const key = fingerprint();
  const c = sizeCache.get(id); if (c && c.key === key) return c.data;
  let data;
  if (t.vendor && vendors.V[t.vendor].script) data = { download: null, installed: null, note: 'Size is not published before installation.' };
  else if (t.vendor) {
    try { const rel = await vendors.V[t.vendor].resolve(); data = { download: await vendors.headSize(rel.url), installed: null, latest: rel.version }; }
    catch (e) { data = { download: null, installed: null, note: 'Unavailable (offline or release not reachable).' }; }
  } else if (t.managed === 'npm') data = { download: null, installed: null, note: 'Size is shown after installation.' };
  else {
    const list = st.pkgs.map(q).join(' ');
    const sim = await sh(APT + ' ' + ARCH_OPT + ' -s install --no-install-recommends ' + list + ' 2>&1');
    const uris = await sh(APT + ' ' + ARCH_OPT + ' install --print-uris --no-install-recommends ' + list + ' 2>&1');
    const p = parseSim(sim.out); const items = parseUris(uris.out);
    if (!(sim.code === 0 && uris.code === 0 && st.listsOk)) data = { download: null, installed: null, note: 'Unavailable until package lists are downloaded.' };
    else if (items.length) data = { download: items.reduce((a, i) => a + i.size, 0), installed: p.installed, estimate: true };       // exact sizes of the files to fetch
    else if (p.inst > 0 && p.need > 0) data = { download: p.need, installed: p.installed, estimate: true };                           // fallback: apt's own summary
    else if (p.inst > 0) data = { download: 0, cached: true, installed: p.installed, estimate: true };                                // everything already downloaded
    else data = { download: null, installed: null, note: 'Size could not be determined.' };
  }
  const deps = depChain(t, (d) => lastStates.get(d)); data.deps = [];
  for (const d of deps) { const ds = await sizeOf(d.id); data.deps.push({ id: d.id, name: d.name, download: ds.download, installed: ds.installed }); }
  sizeCache.set(id, { key, data });
  return data;
}
async function sizes(ids, cb) { await pool(ids, 2, async (id) => { try { const d = await sizeOf(id); cb(id, d); } catch (e) {} }); }

async function details(id) {
  const asked = id; id = rid(id);
  const t = byId(id); const st = await detectOne(id);
  const equiv = t.vendor ? 'official ' + t.name + ' release -> ' + vendors.dirOf(t.vendor) : t.managed === 'npm' ? 'npm install -g ' + t.npm : 'apt install ' + st.pkgs.join(' ');
  let autoInstalled = null, requiredBy = [];
  if (st.method === 'apt' && st.pkgs.length && (st.status !== 'not_installed' && st.status !== 'unsupported' && st.status !== 'unknown')) {
    const au = await sh('apt-mark showauto ' + st.pkgs.map(q).join(' ') + ' 2>/dev/null');
    autoInstalled = au.out.split('\n').filter(Boolean).includes(st.pkgs[0]);
    const rd = await sh('apt-cache rdepends --installed --no-recommends --no-suggests ' + q(st.pkgs[0]) + ' 2>/dev/null');
    requiredBy = uniq(rd.out.split('\n').filter((l) => /^\s+\S/.test(l)).map((l) => l.trim().replace(/^\|/, '')).filter((n) => !st.pkgs.includes(n))).slice(0, 12);
  }
  return Object.assign({}, st, { realpath: st.path ? realOf(st.path) : null, terminalEquivalent: equiv, autoInstalled, requiredBy, log: (lastLogs.get(id) || []).slice(-80) });
}

module.exports = {
  CATALOG, detectAll, detectOne, fingerprint, submit, cancel, jobsView, planInstall, previewUninstall, details, sizes, interruptedOperation,
  checkUpdates: async (force) => { const r = await updates.run({ force: !!force }); if (r.changed) vcache.clear(); return r; },
  externalOps, onState: (f) => listeners.state.add(f), onLog: (f) => listeners.log.add(f), dpkgState, aptProcs, lastStates,
  _t: { parseDpkg, parsePolicy, parseBins, parseVersion, parseAudit, elfArch, parseSim, parseUris, explain, toBytes }
};
