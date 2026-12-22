#!/usr/bin/env node
// Developer tool (not used by the app build): writes assets/builtin/vscoderoid-tools/icons.json from official logo sets.
//   git clone --depth 1 https://github.com/simple-icons/simple-icons  (CC0)
//   git clone --depth 1 https://github.com/devicons/devicon            (MIT)
//   git clone --depth 1 --sparse https://github.com/material-extensions/vscode-material-icon-theme  (MIT, icons/ only)
// usage: node tools/build-logos.js <simple-icons dir> <devicon dir> <material-icon-theme dir>
// Source of every logo: 'si:slug' brand mark, 'dv:name:variant' coloured brand mark, 'mit:name' language icon.
const fs = require('fs'), path = require('path');
const [, , SI, DV, MIT] = process.argv;
const OUT = path.join(__dirname, '..', 'app/src/main/assets/builtin/vscoderoid-tools/icons.json');
const SRC = {
  // languages
  objc: 'dv:objectivec:plain', cobol: 'dv:cobol:original', prolog: 'dv:prolog:original', ada: 'si:ada', nasm: 'dv:nasm:original', lisp: 'si:commonlisp',
  tcl: 'mit:tcl', pascal: 'mit:pascal', scheme: 'mit:scheme', vala: 'si:vala', crystal: 'si:crystal', coffeescript: 'si:coffeescript', rescript: 'si:rescript',
  gleam: 'si:gleam', haxe: 'si:haxe', idris2: 'mit:idris', gforth: 'mit:forth', pypy: 'si:pypy', luajit: 'si:lua', zsh: 'si:zsh', fish: 'dv:fish:original',
  rexx: 'dv:rexx:original', solc: 'si:solidity', wasmtime: 'si:webassembly', gas: 'si:gnu', iverilog: 'mit:verilog', mojo: 'mit:mojo', delphi: 'si:delphi',
  vlang: 'si:v', odin: 'dv:odin:original', ballerina: 'dv:ballerina:original', elm: 'si:elm', purescript: 'si:purescript', carbon: 'dv:carbon:original',
  red: 'si:red', apex: 'dv:apex:original', abap: 'mit:abap', sas: 'mit:sas', stata: 'dv:stata:original-wordmark', cairo: 'mit:cairo', vyper: 'dv:vyper:original',
  applescript: 'mit:applescript', autohotkey: 'si:autohotkey', matlab: 'dv:matlab:original', msvc: 'dv:visualstudio:plain', codex: 'dv:codex:original',
  powershell: 'dv:powershell:original', godot: 'si:godotengine', bazel: 'si:bazel',
  // databases
  memcached: 'dv:memcached:original', sqlserver: 'dv:microsoftsqlserver:original', oracle: 'dv:oracle:original',
  // tools
  make: 'si:make', pipx: 'si:pipx', nano: 'si:nano', htop: 'si:htop', meson: 'mit:meson', gdb: 'si:gnu', wget: 'si:gnu', sed: 'si:gnu', gawk: 'si:gnu',
  shellcheck: 'mit:shellcheck', zip: 'mit:zip', unzip: 'mit:zip', pip: 'si:pypi', lldb: 'si:llvm'
};
const catalog = require(path.join(__dirname, '..', 'app/src/main/assets/builtin/vscoderoid-tools/catalog.js'));
const keep = JSON.parse(fs.readFileSync(OUT, 'utf8'));
const titles = {}; for (const e of JSON.parse(fs.readFileSync(path.join(SI, 'data/simple-icons.json'), 'utf8')))
  titles[e.title.toLowerCase().replace(/\+/g, 'plus').replace(/\./g, 'dot').replace(/[^a-z0-9]/g, '')] = e.hex;
const lum = (h) => { const n = parseInt(h, 16); return (0.299 * (n >> 16) + 0.587 * ((n >> 8) & 255) + 0.114 * (n & 255)) / 255; };
const d = (svg) => (svg.match(/ d="([^"]+)"/g) || []).length;
function inner(file, key) {
  let s = fs.readFileSync(file, 'utf8').replace(/<\?xml[^>]*>|<!DOCTYPE[^>]*>|<!--[\s\S]*?-->/g, '');
  if (/<script|<style|<foreignObject|<image/i.test(s)) throw new Error('unsafe svg ' + file);
  const vb = (s.match(/viewBox="([^"]+)"/) || [])[1] || '0 0 24 24';
  let body = s.replace(/^[\s\S]*?<svg[^>]*>/, '').replace(/<\/svg>\s*$/, '').replace(/\son\w+="[^"]*"/g, '').trim();
  body = body.replace(/\bid="([^"]+)"/g, (m, id) => 'id="' + key + '-' + id + '"').replace(/url\(#([^)]+)\)/g, 'url(#' + key + '-$1)').replace(/(xlink:)?href="#([^"]+)"/g, (m, x, id) => (x || '') + 'href="#' + key + '-' + id + '"');
  return { vb, svg: body };
}
const res = {}, report = [], none = [];
for (const t of catalog) {
  let src = SRC[t.id] || (t.icon ? 'si:' + t.icon : null);
  if (!src && keep[t.id]) continue;
  let key = t.icon || t.id, out = null;
  if (src) {
    const [k, a, b] = src.split(':');
    try {
      if (k === 'si') { const f = path.join(SI, 'icons', a + '.svg'); if (fs.existsSync(f)) { const p = fs.readFileSync(f, 'utf8').match(/ d="([^"]+)"/)[1]; out = { path: p, hex: ({ fsharp: '378BBA' })[a] || titles[a] || '444444' }; } }   // logo tiles are white: brand colour as is
      else if (k === 'dv') { const f = path.join(DV, 'icons', a, a + '-' + b + '.svg'); if (fs.existsSync(f)) out = inner(f, key); }
      else if (k === 'mit') { const f = path.join(MIT, 'icons', a + '.svg'); if (fs.existsSync(f)) out = inner(f, key); }
    } catch (e) { console.error('skip', t.id, e.message); }
  }
  if (out) { res[key] = out; report.push(t.id + ' <- ' + src); } else if (keep[key]) res[key] = keep[key]; else none.push(t.id);
}
for (const k of Object.keys(keep)) if (!res[k]) res[k] = keep[k];
fs.writeFileSync(OUT, JSON.stringify(res));
fs.writeFileSync(path.join(__dirname, 'logo-sources.txt'), report.join('\n') + '\n\nNo official logo available (initials shown): ' + none.join(', ') + '\n');
console.log('logos:', Object.keys(res).length, '| without logo:', none.length, none.join(' '));
