'use strict';
/**
 * Official ARM64 install routes for software that Debian's archive does not (or only very old) provide.
 * Every route: official URL -> published sha256 (or the vendor installer that verifies it) -> /usr/local/lib/vscoderoid/<id>
 * -> symlinks in /usr/local/bin (so the terminal sees it at once). Nothing is installed if the checksum is missing or wrong.
 */
const https = require('https');
const http = require('http');
const fs = require('fs');
const crypto = require('crypto');
const path = require('path');

const ROOT = process.env.VSC_VENDOR_ROOT || '/usr/local/lib/vscoderoid';
const BIN = process.env.VSC_BIN_DIR || '/usr/local/bin';
const DL = process.env.VSC_DL_DIR || '/root/.vscoderoid/downloads';
const UA = { 'User-Agent': 'vscoderoid-tools', Accept: '*/*' };

function get(url, opts, depth) {
  opts = opts || {}; depth = depth || 0;
  return new Promise((resolve, reject) => {
    if (depth > 6) return reject(new Error('Too many redirects: ' + url));
    if (opts.signal && opts.signal.aborted) return reject(new Error('cancelled'));
    const mod = url.startsWith('http://') ? http : https;
    const req = mod.get(url, { headers: Object.assign({}, UA, opts.headers || {}), method: opts.method || 'GET' }, (res) => {
      if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
        res.resume(); return resolve(get(new URL(res.headers.location, url).toString(), opts, depth + 1));
      }
      if (res.statusCode !== 200) { res.resume(); return reject(new Error('HTTP ' + res.statusCode + ' for ' + url)); }
      resolve(res);
    });
    if (opts.signal) opts.signal.addEventListener('abort', () => req.destroy(new Error('cancelled')), { once: true });
    req.setTimeout(30000, () => req.destroy(new Error('Timeout: ' + url)));
    req.on('error', reject);
  });
}
/** Size in bytes from the server, without downloading (null if the server does not say). */
async function headSize(url) {
  try { const res = await get(url, { headers: { Range: 'bytes=0-0' } }); const cr = /\/(\d+)$/.exec(res.headers['content-range'] || ''); const n = cr ? +cr[1] : parseInt(res.headers['content-length'] || '0', 10); res.destroy(); return n > 1 ? n : null; }
  catch (e) { return null; }
}
async function text(url, opts) {
  let last;
  for (let i = 0; i < 3; i++) {                           // release lists / checksum files: a short hiccup must not fail the whole install
    try {
      const res = await get(url, opts);
      return await new Promise((ok, bad) => { let s = ''; res.on('data', (d) => (s += d)); res.on('end', () => ok(s)); res.on('error', bad); res.setTimeout(30000, () => res.destroy(new Error('Timeout: ' + url))); });
    } catch (e) { last = e; if (/^HTTP 4\d\d/.test(e.message) && !/HTTP (408|429)/.test(e.message)) throw e; if (i < 2) await new Promise((r) => setTimeout(r, 1000 * (i + 1))); }
  }
  throw last;
}
async function json(url, opts) { return JSON.parse(await text(url, opts)); }

/**
 * The ONE download routine of the Toolchain Store (apt .deb files and official vendor archives).
 *  - Resumable: the bytes that arrived stay in <dest>; every new connection asks for "Range: bytes=<size>-" (+ If-Range with the ETag, so a file that
 *    changed on the server is fetched again from the start instead of being glued together wrongly).
 *  - A dropped or stalled connection (reset, timeout, connection closed early) is not a failure: wait with a growing pause (1.5 s .. 10 s) and
 *    continue from the same byte. It only gives up when NOTHING arrived for [stallMs] (default 15 min), as a "Timeout" (= offline) error.
 *  - A server error (5xx/429) is retried; a definite 4xx (not found / forbidden) stops after 2 tries.
 *  - Never accepts a short file: when the server announced N bytes, fewer than N is "closed early" and resumes.
 *  - The checksum is computed over the finished file (the caller compares it); a mismatch is the caller's decision (delete + start clean).
 * onProgress(done, total|0); opts.onWait(text) is called while waiting for the network.
 */
async function download(url, dest, onProgress, signal, opts) {
  opts = opts || {};
  fs.mkdirSync(path.dirname(dest), { recursive: true });
  const etagFile = dest + '.etag';
  const stallMs = opts.stallMs || 15 * 60 * 1000;
  let lastData = Date.now(), delay = 1500, httpFail = 0, total = 0;
  const size = () => { try { return fs.statSync(dest).size; } catch (e) { return 0; } };
  const sleep = (ms) => new Promise((ok, bad) => {
    const t = setTimeout(ok, ms);
    if (signal) signal.addEventListener('abort', () => { clearTimeout(t); bad(new Error('cancelled')); }, { once: true });
  });
  for (;;) {
    if (signal && signal.aborted) throw new Error('cancelled');
    try {
      const res = await attempt();
      if (res) break;                                          // complete
    } catch (e) {
      if (/^cancelled$/.test(e.message) || (signal && signal.aborted)) throw new Error('cancelled');
      if (e.httpStatus) {
        const perm = e.httpStatus >= 400 && e.httpStatus < 500 && e.httpStatus !== 408 && e.httpStatus !== 429;
        if (perm && ++httpFail >= 2) throw e;
        if (!perm && ++httpFail >= 25) throw e;
      }
      if (Date.now() - lastData > stallMs) throw new Error('Timeout: no data for ' + Math.round(stallMs / 60000) + ' minutes (' + e.message + ')');
      if (opts.onWait) opts.onWait('Waiting for the network. ' + Math.round(size() / 1048576) + ' MB are saved, the download continues from there.');
      await sleep(delay); delay = Math.min(delay * 2, 10000);
    }
  }
  try { fs.unlinkSync(etagFile); } catch (e) {}
  return hashFile(dest);

  async function attempt() {
    const have = size();
    const headers = { 'Accept-Encoding': 'identity' };
    if (have > 0) {
      headers.Range = 'bytes=' + have + '-';
      try { const t = fs.readFileSync(etagFile, 'utf8').trim(); if (t) headers['If-Range'] = t; } catch (e) {}
    }
    const res = await getRaw(url, headers, signal);
    const code = res.statusCode;
    if (code === 416) {                                       // our offset is at or after the end
      res.resume();
      const sz = parseInt((/\/(\d+)$/.exec(res.headers['content-range'] || '') || [])[1] || '-1', 10);
      if (sz === have) return true;
      try { fs.unlinkSync(dest); } catch (e) {}               // the part is longer than the file: start again
      return false;
    }
    let append = false;
    if (code === 206) {
      const m = /^bytes (\d+)-\d*\/(\d+|\*)/.exec(res.headers['content-range'] || '');
      if (!m || +m[1] !== have) { res.resume(); try { fs.unlinkSync(dest); } catch (e) {} return false; }
      append = true; total = m[2] === '*' ? 0 : +m[2];
    } else {                                                  // 200: the whole file (server ignored Range, or the file changed)
      total = parseInt(res.headers['content-length'] || '0', 10);
      const tag = res.headers.etag || '';
      try { if (tag && !tag.startsWith('W/')) fs.writeFileSync(etagFile, tag); else fs.unlinkSync(etagFile); } catch (e) {}
    }
    let done = append ? have : 0;
    onProgress && onProgress(done, total);
    await new Promise((ok, bad) => {
      const out = fs.createWriteStream(dest, { flags: append ? 'a' : 'w' });
      let finished = false;
      const fail = (e) => { if (finished) return; finished = true; res.destroy(); out.end(() => bad(e)); };
      res.setTimeout(30000, () => fail(new Error('Timeout: the connection stalled')));
      res.on('data', (d) => { done += d.length; lastData = Date.now(); delay = 1500; httpFail = 0; onProgress && onProgress(done, total); });
      res.on('error', fail); out.on('error', fail);
      res.on('aborted', () => fail(new Error('ECONNRESET: connection closed early')));
      res.on('end', () => {
        if (finished) return;
        if (!res.complete || (total > 0 && done < total)) return fail(new Error('ECONNRESET: connection closed early at ' + done + ' of ' + total));
        finished = true; out.end(ok);
      });
      if (signal) signal.addEventListener('abort', () => fail(new Error('cancelled')), { once: true });
      res.pipe(out, { end: false });
    });
    return total <= 0 || size() >= total;
  }
}
/** Like get() but accepts 206/416 and keeps the Range headers across redirects. Errors carry .httpStatus. */
function getRaw(url, headers, signal, depth) {
  depth = depth || 0;
  return new Promise((resolve, reject) => {
    if (depth > 6) return reject(new Error('Too many redirects: ' + url));
    if (signal && signal.aborted) return reject(new Error('cancelled'));
    const mod = url.startsWith('http://') ? http : https;
    const req = mod.get(url, { headers: Object.assign({}, UA, headers || {}) }, (res) => {
      if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
        res.resume(); return resolve(getRaw(new URL(res.headers.location, url).toString(), headers, signal, depth + 1));
      }
      if (res.statusCode !== 200 && res.statusCode !== 206 && res.statusCode !== 416) {
        res.resume(); const e = new Error('HTTP ' + res.statusCode + ' for ' + url); e.httpStatus = res.statusCode; return reject(e);
      }
      resolve(res);
    });
    if (signal) signal.addEventListener('abort', () => req.destroy(new Error('cancelled')), { once: true });
    req.setTimeout(30000, () => req.destroy(new Error('Timeout: ' + url)));
    req.on('error', reject);
  });
}
function hashFile(file) {
  return new Promise((ok, bad) => {
    const h256 = crypto.createHash('sha256'), h1 = crypto.createHash('sha1'); let bytes = 0;
    fs.createReadStream(file).on('data', (d) => { h256.update(d); h1.update(d); bytes += d.length; })
      .on('error', bad).on('end', () => ok({ sha256: h256.digest('hex'), sha1: h1.digest('hex'), bytes }));
  });
}

const sha = (s) => { const m = /\b([0-9a-fA-F]{64})\b/.exec(s || ''); return m ? m[1].toLowerCase() : null; };
const shaFor = (s, file) => { for (const l of String(s).split('\n')) if (l.includes(file) && sha(l)) return sha(l); return null; };

// ---- resolvers: return {version, url, sha256, kind: 'zip'|'tgz', strip} ---------------------------------------------------
const V = {
  dart: {
    bins: [{ name: 'dart', rel: 'bin/dart' }], needs: ['unzip'],
    async resolve() {
      const v = (await json('https://storage.googleapis.com/dart-archive/channels/stable/release/latest/VERSION')).version;
      const url = 'https://storage.googleapis.com/dart-archive/channels/stable/release/' + v + '/sdk/dartsdk-linux-arm64-release.zip';
      const s = sha(await text(url + '.sha256sum'));
      if (!s) throw new Error('Dart publishes no checksum for this build');
      return { version: v, url, sha256: s, kind: 'zip', strip: 1 };
    }
  },
  powershell: {
    bins: [{ name: 'pwsh', rel: 'pwsh' }], needs: [], libs: true,
    async resolve() {
      const r = await json('https://api.github.com/repos/PowerShell/PowerShell/releases/latest');
      const ver = r.tag_name.replace(/^v/, ''); const file = 'powershell-' + ver + '-linux-arm64.tar.gz';
      const a = r.assets.find((x) => x.name === file), h = r.assets.find((x) => x.name === 'hashes.sha256');
      if (!a || !h) throw new Error('Release ' + ver + ' has no linux-arm64 archive or checksum file');
      const s = shaFor(await text(h.browser_download_url), file);
      if (!s) throw new Error('No checksum for ' + file);
      return { version: ver, url: a.browser_download_url, sha256: s, kind: 'tgz', strip: 0, chmod: ['pwsh'] };
    }
  },
  julia: {
    bins: [{ name: 'julia', rel: 'bin/julia' }], needs: [],
    async resolve() {
      const all = await json('https://julialang-s3.julialang.org/bin/versions.json');
      const cmp = (a, b) => { const x = a.split('.').map(Number), y = b.split('.').map(Number); for (let i = 0; i < 3; i++) if ((x[i] || 0) !== (y[i] || 0)) return (x[i] || 0) - (y[i] || 0); return 0; };
      const vs = Object.keys(all).filter((k) => all[k].stable && /^\d+\.\d+\.\d+$/.test(k)).sort(cmp).reverse();
      for (const v of vs) {
        const f = (all[v].files || []).find((x) => x.triplet === 'aarch64-linux-gnu' && x.kind === 'archive' && /\.tar\.gz$/.test(x.url));
        if (f && f.sha256) return { version: v, url: f.url, sha256: f.sha256.toLowerCase(), kind: 'tgz', strip: 1 };
      }
      throw new Error('No stable Julia release for aarch64-linux-gnu found');
    }
  },
  kotlin: {
    bins: [{ name: 'kotlinc', rel: 'bin/kotlinc' }, { name: 'kotlin', rel: 'bin/kotlin' }], needs: ['unzip'],
    async resolve() {
      const r = await json('https://api.github.com/repos/JetBrains/kotlin/releases/latest');
      const ver = r.tag_name.replace(/^v/, ''); const file = 'kotlin-compiler-' + ver + '.zip';
      const a = r.assets.find((x) => x.name === file), h = r.assets.find((x) => x.name === file + '.sha256');
      if (!a || !h) throw new Error('Kotlin ' + ver + ' publishes no checksum for the compiler archive');
      const s = sha(await text(h.browser_download_url));
      if (!s) throw new Error('Unreadable checksum for ' + file);
      return { version: ver, url: a.browser_download_url, sha256: s, kind: 'zip', strip: 1 };
    }
  },
  codex: {
    bins: [{ name: 'codex', rel: 'codex-aarch64-unknown-linux-musl' }], needs: [],
    async resolve() {                       // standalone static arm64 binary; checksum = the SHA-256 digest GitHub records for the asset
      const r = await json('https://api.github.com/repos/openai/codex/releases/latest');
      const file = 'codex-aarch64-unknown-linux-musl.tar.gz';
      const a = r.assets.find((x) => x.name === file);
      if (!a) throw new Error('Release ' + r.tag_name + ' has no ' + file);
      const m = /^sha256:([0-9a-f]{64})$/i.exec(a.digest || '');
      if (!m) throw new Error('GitHub published no SHA-256 digest for ' + file + '; refusing to install an unverified binary');
      return { version: r.tag_name.replace(/^(rust-)?v/, ''), url: a.browser_download_url, sha256: m[1].toLowerCase(), kind: 'tgz', strip: 0, chmod: ['codex-aarch64-unknown-linux-musl'] };
    }
  },
  androidsdk: {
    bins: [{ name: 'sdkmanager', rel: 'cmdline-tools/latest/bin/sdkmanager' }, { name: 'avdmanager', rel: 'cmdline-tools/latest/bin/avdmanager' }], needs: ['unzip'],
    post: 'setup-android.sh sdk',          // platform-tools, build-tools, platform: Google's Java parts + Debian's native ARM64 adb/aapt/zipalign
    async resolve() {                       // Google's own repository index; it publishes SHA-1 for each archive
      const xml = await text('https://dl.google.com/android/repository/repository2-3.xml');
      return parseAndroidCmdline(xml);
    }
  },
  // Android NDK: Google's NDK from sdkmanager (verified there) + Debian's native ARM64 clang/lld/llvm instead of the x86-64 host programs.
  androidndk: { bins: [{ name: 'ndk-build', rel: 'ndk-build' }], needs: [], script: true, installer: 'setup-android.sh ndk' },
  // Apache Cassandra: official Java tarball (no CPU-specific build exists, runs on the ARM64 OpenJDK). Checksum from Apache's own .sha256 file.
  cassandra: {
    bins: [{ name: 'cassandra', rel: 'bin/cassandra' }, { name: 'cqlsh', rel: 'bin/cqlsh' }, { name: 'nodetool', rel: 'bin/nodetool' }], needs: [],
    post: 'dbtest.sh cassandra',
    async resolve() {
      const idx = await text('https://downloads.apache.org/cassandra/');
      const vs = [...idx.matchAll(/href="(\d+\.\d+\.\d+)\/"/g)].map((m) => m[1]).filter((v) => +v.split('.')[0] <= 5)   // 5.x runs on Java 17; newer majors need a newer Java
        .sort((a, b) => { const x = a.split('.').map(Number), y = b.split('.').map(Number); for (let i = 0; i < 3; i++) if (x[i] !== y[i]) return y[i] - x[i]; return 0; });
      if (!vs.length) throw new Error('No Cassandra release found at downloads.apache.org');
      const file = 'apache-cassandra-' + vs[0] + '-bin.tar.gz', url = 'https://downloads.apache.org/cassandra/' + vs[0] + '/' + file;
      const s = sha(await text(url + '.sha256'));
      if (!s) throw new Error('Apache publishes no SHA-256 for ' + file);
      return { version: vs[0], url, sha256: s, kind: 'tgz', strip: 1 };
    }
  },
  // MongoDB Community: MongoDB's own ARM64 tarball (Ubuntu build, same glibc family); needs an ARMv8.2-A CPU (checked before anything is installed).
  mongodb: {
    bins: [{ name: 'mongod', rel: 'bin/mongod' }, { name: 'mongos', rel: 'bin/mongos' }], needs: [],
    post: 'dbtest.sh mongodb',
    async resolve() {
      if (process.arch === 'arm64' && !process.env.VSC_SKIP_CPU_CHECK) {          // before downloading ~100 MB: the official build needs ARMv8.2-A
        let f = ''; try { f = (/^Features\s*:\s*(.*)$/m.exec(fs.readFileSync('/proc/cpuinfo', 'utf8')) || [])[1] || ''; } catch (e) {}
        const miss = ['fphp', 'asimdhp', 'atomics'].filter((x) => !f.split(/\s+/).includes(x));
        if (f && miss.length) throw new Error("this phone's CPU lacks " + miss.join(', ') + ' (ARMv8.2-A), which MongoDB\'s official ARM64 build requires');
      }
      const j = await json('https://downloads.mongodb.org/current.json');
      for (const v of j.versions || []) {
        if (!v.production_release || !/^\d+\.\d+\.\d+$/.test(v.version)) continue;
        for (const target of ['ubuntu2204', 'ubuntu2404']) {
          const d = (v.downloads || []).find((x) => x.arch === 'arm64' && x.target === target && x.edition === 'targeted' && x.archive && /\.tgz$/.test(x.archive.url) && x.archive.sha256);
          if (d) return { version: v.version, url: d.archive.url, sha256: d.archive.sha256.toLowerCase(), kind: 'tgz', strip: 1 };
        }
      }
      throw new Error('MongoDB publishes no ARM64 tarball with a checksum for this system');
    }
  },
  deno: {
    bins: [{ name: 'deno', rel: 'deno' }], needs: ['unzip'],
    async resolve() {
      const r = await json('https://api.github.com/repos/denoland/deno/releases/latest');
      const file = 'deno-aarch64-unknown-linux-gnu.zip';
      const a = r.assets.find((x) => x.name === file), h = r.assets.find((x) => x.name === file + '.sha256sum');
      if (!a || !h) throw new Error('Deno ' + r.tag_name + ' has no linux-arm64 archive or checksum');
      const s = sha(await text(h.browser_download_url)); if (!s) throw new Error('Unreadable checksum for ' + file);
      return { version: r.tag_name.replace(/^v/, ''), url: a.browser_download_url, sha256: s, kind: 'zip', strip: 0, chmod: ['deno'] };
    }
  },
  bun: {
    bins: [{ name: 'bun', rel: 'bun' }], needs: ['unzip'],
    async resolve() {
      const r = await json('https://api.github.com/repos/oven-sh/bun/releases/latest');
      const file = 'bun-linux-aarch64.zip';
      const a = r.assets.find((x) => x.name === file), h = r.assets.find((x) => x.name === 'SHASUMS256.txt');
      if (!a || !h) throw new Error('Bun ' + r.tag_name + ' has no linux-aarch64 archive or checksum list');
      const s = shaFor(await text(h.browser_download_url), file); if (!s) throw new Error('No checksum for ' + file);
      return { version: r.tag_name.replace(/^bun-v/, ''), url: a.browser_download_url, sha256: s, kind: 'zip', strip: 1, chmod: ['bun'] };
    }
  },
  uv: {
    bins: [{ name: 'uv', rel: 'uv' }, { name: 'uvx', rel: 'uvx' }], needs: [],
    async resolve() {
      const r = await json('https://api.github.com/repos/astral-sh/uv/releases/latest');
      const file = 'uv-aarch64-unknown-linux-gnu.tar.gz';
      const a = r.assets.find((x) => x.name === file), h = r.assets.find((x) => x.name === file + '.sha256');
      if (!a || !h) throw new Error('uv ' + r.tag_name + ' has no linux-arm64 archive or checksum');
      const s = sha(await text(h.browser_download_url)); if (!s) throw new Error('Unreadable checksum for ' + file);
      return { version: r.tag_name.replace(/^v/, ''), url: a.browser_download_url, sha256: s, kind: 'tgz', strip: 1 };
    }
  },
  // Microsoft's own installer script: downloads from Microsoft's CDN and verifies the archive checksum itself.
  dotnet: { bins: [{ name: 'dotnet', rel: 'dotnet' }], needs: [], libs: true, script: true }
};

function parseAndroidCmdline(xml) {
  const pk = /<remotePackage path="cmdline-tools;latest">([\s\S]*?)<\/remotePackage>/.exec(xml);
  if (!pk) throw new Error('cmdline-tools;latest not found in the Android repository index');
  const rev = /<revision><major>(\d+)<\/major>(?:<minor>(\d+)<\/minor>)?/.exec(pk[1]);
  for (const a of pk[1].split('<archive>').slice(1)) {
    if (!/<host-os>linux<\/host-os>/.test(a)) continue;
    const u = /<url>([^<]+)<\/url>/.exec(a), c = /<checksum type="sha1">([0-9a-f]{40})<\/checksum>/i.exec(a);
    if (!u || !c) continue;
    return { version: rev ? rev[1] + (rev[2] ? '.' + rev[2] : '') : 'latest', url: 'https://dl.google.com/android/repository/' + u[1], sha1: c[1].toLowerCase(), kind: 'zip', strip: 1, nest: 'cmdline-tools/latest', chmod: ['cmdline-tools/latest/bin/sdkmanager', 'cmdline-tools/latest/bin/avdmanager'] };
  }
  throw new Error('No linux archive with a SHA-1 checksum for cmdline-tools');
}
function dirOf(id) { return path.join(ROOT, id); }
function linksOf(id) { return V[id].bins.map((b) => path.join(BIN, b.name)); }
const isVendor = (id) => !!V[id];

module.exports = { parseAndroidCmdline, V, isVendor, get, text, json, download, headSize, dirOf, linksOf, ROOT, BIN, DL };
