'use strict';
/**
 * Automatic discovery of newer OFFICIAL stable versions. Discovery only: nothing is ever installed from here.
 *
 * One source per kind of package (never one method for everything):
 *   apt     Debian 13 repository metadata (apt-cache policy). "Latest" = newest version Debian 13 ships, NOT always upstream's newest.
 *   vendor  the project's own release API (GitHub Releases, Dart/Julia/Google/Microsoft feeds) through the resolvers in vendors.js:
 *           version AND download URL come from the live metadata, no version-specific link is stored anywhere.
 *   npm     registry.npmjs.org dist-tag "latest"
 *
 * Result per package (kept in /root/.vscoderoid/updates.json, together with the time of the last successful check):
 *   found        a compatible stable release exists (the engine compares it with the installed version)
 *   incompatible a newer release exists but has no verified ARM64 build / checksum -> never offered
 *   unavailable  the official source answered with an error (HTTP 4xx/5xx, rate limit)
 *   failed       the answer could not be understood (API/format changed) -> never offered
 *   no_auto      no reliable automatic source for this package
 * No network = no result is written: the previous result stays, with its own date. A missing connection is never "no update"
 * and never "update available".
 */
const fs = require('fs');
const path = require('path');
const cp = require('child_process');
const vendors = require('./vendors');
const CATALOG = require('./catalog');

const STATE_DIR = process.env.VSC_STATE_DIR || '/root/.vscoderoid';
const FILE = path.join(STATE_DIR, 'updates.json');
const LOCK = path.join(STATE_DIR, 'updates.lock');
const HOUR = 3600e3;
const FRESH_MS = 6 * HOUR;          // a check younger than this is reused (throttle)
const MAX_BACKOFF_MS = 24 * HOUR;   // retry delay after a failed round: 15 min, 30 min, ... up to 24 h
const HOSTS = [/^github\.com$/, /\.githubusercontent\.com$/, /^storage\.googleapis\.com$/, /^julialang-s3\.julialang\.org$/, /^dl\.google\.com$/,
  /^dot\.net$/, /^builds\.dotnet\.microsoft\.com$/, /^downloads\.apache\.org$/, /^dlcdn\.apache\.org$/, /^archive\.apache\.org$/, /^fastdl\.mongodb\.org$/, /^registry\.npmjs\.org$/];
const NOARCH = new Set(['androidsdk', 'kotlin', 'cassandra']);        // Java archives: no CPU-specific build exists, so none is required
const q = (s) => "'" + String(s).replace(/'/g, "'\\''") + "'";

// ---------------------------------------------------------------- versions
const nums = (v) => { const m = /\d+(?:\.\d+)*/.exec(String(v || '')); return m ? m[0].split('.').map(Number) : null; };
/** >0 if a is newer than b, <0 older, 0 equal, NaN if either cannot be read (then nothing is ever offered). */
function cmp(a, b) {
  const x = nums(a), y = nums(b); if (!x || !y) return NaN;
  for (let i = 0; i < Math.max(x.length, y.length); i++) { const d = (x[i] || 0) - (y[i] || 0); if (d) return d; }
  return 0;
}
const isStable = (v) => !/(alpha|beta|rc|preview|nightly|dev|snapshot|canary|~pre)/i.test(String(v || '')) && !!nums(v);

// ---------------------------------------------------------------- which source a package uses
function sourceOf(t) {
  if (t.alias || t.unsupported) return { kind: 'none' };
  if (t.vendor === 'dotnet') return { kind: 'dotnet', where: 'builds.dotnet.microsoft.com (LTS channel, the same one the installer uses)' };
  if (t.vendor) return vendors.V[t.vendor] && vendors.V[t.vendor].resolve ? { kind: 'vendor', where: 'official release metadata (see vendors.js)' } : { kind: 'none' };
  if (t.managed === 'npm') return { kind: 'npm', where: 'registry.npmjs.org dist-tags.latest' };
  if (t.apt && t.apt.length || t.aptAny) return { kind: 'apt', where: 'Debian 13 repository (apt-cache policy)' };
  return { kind: 'none' };
}

// ---------------------------------------------------------------- errors
function classify(e) {
  const m = String((e && e.message) || e);
  if (/ENOTFOUND|EAI_AGAIN|ECONNREFUSED|ECONNRESET|ENETUNREACH|EHOSTUNREACH|ETIMEDOUT|Timeout|socket hang up|cancelled/i.test(m)) return { net: true, reason: 'No connection to the official source.' };
  if (/HTTP (403|429)/.test(m)) return { state: 'unavailable', reason: 'The official source refused the request (rate limit). Will retry later.' };
  if (/HTTP [45]\d\d/.test(m)) return { state: 'unavailable', reason: 'The official source is not available (' + (/HTTP \d+/.exec(m) || [''])[0] + ').' };
  if (/no linux-arm64|has no .*(archive|checksum)|publishes no|No stable|No checksum|Unreadable checksum|no SHA-256|not found in the Android/i.test(m)) return { state: 'incompatible', reason: m.slice(0, 200) };
  return { state: 'failed', reason: 'The release information could not be read (' + m.slice(0, 120) + ').' };
}

/** Throws unless the release is an official, stable, ARM64-compatible, checksummed download. Used for discovery AND before every install. */
function validateRelease(t, rel) {
  const id = t.vendor || t.id;
  let u; try { u = new URL(rel.url); } catch (e) { throw new Error('no valid download URL in the release metadata'); }
  if (u.protocol !== 'https:' || !HOSTS.some((h) => h.test(u.hostname))) throw new Error('download host ' + u.hostname + ' is not an official source; refusing');
  if (!rel.sha256 && !rel.sha1) throw new Error('release has no checksum; refusing an unverified download');
  if (!isStable(rel.version)) throw new Error('release ' + rel.version + ' is not a stable release');
  if (!NOARCH.has(id) && !/(arm64|aarch64)/i.test(rel.url)) throw new Error('release has no linux-arm64 build');
}

// ---------------------------------------------------------------- per-source checks (each returns {state, latest, url?, reason?})
async function checkVendor(t) {
  const rel = await vendors.V[t.vendor].resolve();
  validateRelease(t, rel);
  return { state: 'found', latest: rel.version, url: rel.url };
}
async function checkDotnet() {
  const txt = await vendors.text('https://builds.dotnet.microsoft.com/dotnet/Sdk/LTS/latest.version');
  const v = txt.split('\n').map((s) => s.trim()).filter((s) => /^\d+\.\d+\.\d+$/.test(s)).pop();
  if (!v) throw new Error('Unreadable .NET latest.version');
  return { state: 'found', latest: v };
}
async function checkNpm(t) {
  const j = await vendors.json('https://registry.npmjs.org/' + encodeURIComponent(t.npm).replace('%40', '@') + '/latest');
  if (!j || !isStable(j.version)) throw new Error('registry returned no stable version');
  return { state: 'found', latest: j.version };
}

async function pool(items, n, fn) {
  let i = 0;
  await Promise.all(Array.from({ length: Math.min(n, items.length) }, async () => { while (i < items.length) await fn(items[i++]); }));
}

// ---------------------------------------------------------------- cache
function load() {
  try { const j = JSON.parse(fs.readFileSync(FILE, 'utf8')); if (j && typeof j === 'object' && j.items) return j; } catch (e) {}
  return { checkedAt: 0, attemptAt: 0, fails: 0, nextTry: 0, items: {} };
}
function save(c) {
  fs.mkdirSync(STATE_DIR, { recursive: true });
  const tmp = FILE + '.' + process.pid; fs.writeFileSync(tmp, JSON.stringify(c)); fs.renameSync(tmp, FILE);
}
function lock() {
  try { fs.mkdirSync(STATE_DIR, { recursive: true }); const age = Date.now() - fs.statSync(LOCK).mtimeMs; if (age > 15 * 60e3) fs.unlinkSync(LOCK); } catch (e) {}
  try { fs.closeSync(fs.openSync(LOCK, 'wx')); return () => { try { fs.unlinkSync(LOCK); } catch (e) {} }; } catch (e) { return null; }
}

// ---------------------------------------------------------------- apt lists (background run only; the Store itself never runs apt update)
const busyApt = () => {
  try { if (fs.existsSync(path.join(STATE_DIR, 'operation.json'))) return true; } catch (e) {}
  try { for (const d of fs.readdirSync('/proc')) if (/^\d+$/.test(d)) { try { if (['apt', 'apt-get', 'dpkg', 'aptitude'].includes(fs.readFileSync('/proc/' + d + '/comm', 'utf8').trim())) return true; } catch (e) {} } } catch (e) {}
  return false;
};
function refreshAptLists() {
  if (busyApt()) return Promise.resolve(false);
  return new Promise((res) => cp.exec('timeout 600 apt-get -o DPkg::Lock::Timeout=60 -o APT::Sandbox::User=root -o Acquire::Retries=1 -o Acquire::http::Timeout=20 -y update',
    { env: Object.assign({}, process.env, { DEBIAN_FRONTEND: 'noninteractive' }) }, (err) => res(!err)));
}
function listsDate() {
  try { let n = 0; for (const f of fs.readdirSync('/var/lib/apt/lists')) if (/Packages/.test(f)) n = Math.max(n, fs.statSync('/var/lib/apt/lists/' + f).mtimeMs); return n || null; } catch (e) { return null; }
}

/** Which vendor/npm packages are installed (only those are checked: no needless requests). */
function installedIds(list) {
  const bins = [...new Set(list.map((t) => (t.bins && t.bins[0]) || null).filter(Boolean))];
  let out = ''; try { out = cp.execSync('for b in ' + bins.map(q).join(' ') + '; do command -v "$b" >/dev/null 2>&1 && echo "$b"; done; true', { shell: '/bin/bash', env: Object.assign({}, process.env, { PATH: '/usr/local/bin:' + process.env.PATH + ':/root/.cargo/bin:/root/go/bin:/root/.local/bin' }), timeout: 30000 }).toString(); } catch (e) {}
  const have = new Set(out.split('\n').filter(Boolean));
  return list.filter((t) => (t.bins && t.bins[0] && have.has(t.bins[0])) || (t.vendor && fs.existsSync(vendors.dirOf(t.vendor))));
}

/**
 * Runs one discovery round. opts: {force, apt}. Returns {ran, changed, offline, skipped}.
 * Throttled (6 h) and backed off (15 min .. 24 h) unless forced; one round at a time (lock file).
 */
async function run(opts) {
  opts = opts || {};
  const c = load(); const now = Date.now();
  if (!opts.force && now < c.nextTry) return { ran: false, skipped: 'backoff' };
  if (!opts.force && now - c.checkedAt < FRESH_MS) return { ran: false, skipped: 'fresh' };
  const unlock = lock(); if (!unlock) return { ran: false, skipped: 'busy' };
  try {
    c.attemptAt = now;
    if (opts.apt) await refreshAptLists();
    const targets = installedIds(CATALOG.filter((t) => ['vendor', 'dotnet', 'npm'].includes(sourceOf(t).kind)));
    let okCount = 0, netCount = 0, changed = false;
    await pool(targets, 4, async (t) => {
      const s = sourceOf(t); let r;
      try { r = s.kind === 'dotnet' ? await checkDotnet() : s.kind === 'npm' ? await checkNpm(t) : await checkVendor(t); r.checkedAt = Date.now(); okCount++; }
      catch (e) {
        const k = classify(e);
        if (k.net) { netCount++; return; }                    // keep the previous answer and ITS date; write nothing new
        r = { state: k.state, reason: k.reason, checkedAt: Date.now() }; okCount++;
      }
      r.source = s.where;
      if (JSON.stringify(c.items[t.id] && [c.items[t.id].state, c.items[t.id].latest]) !== JSON.stringify([r.state, r.latest])) changed = true;
      c.items[t.id] = r;
    });
    const offline = targets.length > 0 && okCount === 0 && netCount > 0;
    if (offline) { c.fails = (c.fails || 0) + 1; c.nextTry = Date.now() + Math.min(MAX_BACKOFF_MS, 15 * 60e3 * Math.pow(2, c.fails - 1)); }
    else { c.fails = 0; c.nextTry = 0; c.checkedAt = Date.now(); }
    save(c);
    return { ran: true, changed, offline, checked: okCount };
  } finally { unlock(); }
}

module.exports = { run, load, cmp, isStable, sourceOf, validateRelease, classify, listsDate, FILE, FRESH_MS };

// Command line (used by the Android scheduler): node updates.js --check [--apt] [--force]
if (require.main === module) {
  const a = process.argv.slice(2);
  if (!a.includes('--check')) { console.error('usage: node updates.js --check [--apt] [--force]'); process.exit(2); }
  const LOG = '/root/.vscoderoid/update-check.log';
  const wl = (t) => { try { require('fs').appendFileSync(LOG, new Date().toISOString() + ' [cli] ' + t + '\n'); } catch (e) { /* ignore */ } };
  wl('check start (apt=' + a.includes('--apt') + ')');
  run({ force: a.includes('--force'), apt: a.includes('--apt') }).then((r) => { wl('check done: ' + JSON.stringify(r).slice(0, 300)); console.log(JSON.stringify(r)); process.exit(0); }, (e) => { wl('check FAILED: ' + e); console.error(String(e)); process.exit(1); });
}
