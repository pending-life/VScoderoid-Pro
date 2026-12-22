#!/usr/bin/env node
// Writes the brand logos used by Tools & Runtimes into the built-in extension (icons.json).
// usage: node tools/gen-tool-icons.js <dir containing node_modules/simple-icons> <out.json>
// Optional: if the package is missing the UI shows coloured initials instead of logos.
const path = require('path'), fs = require('fs');
const [, , dir, out] = process.argv;
const catalog = require(path.join(__dirname, '..', 'app/src/main/assets/builtin/vscoderoid-tools/catalog.js'));
let si;
try { si = require(path.join(dir, 'node_modules', 'simple-icons')); }
catch (e) { console.error('simple-icons not available, keeping initials:', e.message); process.exit(0); }
const bySlug = {};
for (const v of Object.values(si)) if (v && v.slug && v.path) bySlug[v.slug] = v;
const res = {}, missing = [];
let keepFile = {}; try { keepFile = JSON.parse(fs.readFileSync(out, 'utf8')); } catch (e) {}
const keepNow = (k) => !!keepFile[k];   // logos already stored in icons.json (committed) are not replaced
for (const slug of new Set(catalog.map((t) => t.icon).filter(Boolean))) {
  if (bySlug[slug] && !keepNow(slug)) res[slug] = { path: bySlug[slug].path, hex: bySlug[slug].hex }; else missing.push(slug);
}
let keep = {}; try { keep = JSON.parse(fs.readFileSync(out, 'utf8')); } catch (e) {}
for (const k of Object.keys(keep)) if (keep[k].paths || keep[k].svg || keep[k].path) res[k] = keep[k];   // hand-curated multi-colour marks win
fs.writeFileSync(out, JSON.stringify(res));
console.log('logos written:', Object.keys(res).length, '| no logo available for:', missing.join(', ') || 'none');
