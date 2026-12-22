'use strict';
const vscode = require('vscode');
const crypto = require('crypto');
const fs = require('fs');
const path = require('path');
const engine = require('./engine');
const ui = require('./ui');
const server = require('./server');
const dbg = require('./debugger');

let panel = null, ctxRef = null, poller = null;
let tools = [], icons = {}, checking = true, cached = false, ts = 0;
let refreshing = false, pending = false, lastFp = '', debounce = null, banner = '';
const failures = new Map();            // id -> {kind, message}

function loadIcons(ctx) { try { icons = JSON.parse(fs.readFileSync(path.join(ctx.extensionPath, 'icons.json'), 'utf8')); } catch (e) { icons = {}; } }
let overlays = 0;       // connected full-screen Toolchain clients
function post(msg) { if (panel) panel.webview.postMessage(msg); if (overlays) server.broadcast(msg); }
const visible = () => (panel && panel.visible) || overlays > 0;
function view() {
  const jobs = engine.jobsView();
  return tools.map((t) => {
    const f = failures.get(t.id);
    const live = t.status === 'ready' || t.status === 'update';
    return Object.assign({}, t, { failed: f && !live && !jobs[t.id] ? f : null });
  });
}
function pushState(withIcons) {
  if (withIcons) loadIcons(ctxRef);
  post({ type: 'state', theme: vscode.window.activeColorTheme && vscode.window.activeColorTheme.kind, tools: view(), checking, jobs: engine.jobsView(), ts, cached, banner, icons: withIcons ? icons : undefined });
}

// A refresh always inspects the real system. The cache only paints the first frame and is replaced as soon as detection answers.
async function refresh(force) {
  const fp = engine.fingerprint();
  if (!force && ts && !cached && fp === lastFp) { pushState(); return; }
  if (refreshing) { pending = true; pushState(); return; }
  refreshing = true; checking = true; lastFp = fp; pushState();
  try {
    const list = await engine.detectAll((partial) => { tools = partial; cached = false; pushState(); });
    tools = list; cached = false; ts = Date.now();
    for (const t of tools) if (t.status === 'ready' || t.status === 'update') failures.delete(t.id);
    if (ctxRef) ctxRef.globalState.update('tools.cache', tools.map((t) => ({ id: t.id, group: t.group, name: t.name, desc: t.desc, icon: t.icon, status: t.status, version: t.version, arch: t.arch, requires: t.requires, missingDeps: t.missingDeps, pkgs: t.pkgs, base: t.base, reason: t.reason, note: t.note, method: t.method })));
  } catch (e) { post({ type: 'toast', text: 'Detection failed: ' + (e && e.message), kind: 'err' }); }
  checking = false; refreshing = false; pushState();
  if (pending) { pending = false; refresh(true); }
}
function scheduleRefresh(ms) { clearTimeout(debounce); debounce = setTimeout(() => refresh(true), ms || 1200); }
let lastExt = '', tick = 0;
function startPolling() {
  stopPolling();
  // Only while the manager is visible. Every 1.5 s: look for apt operations started in the terminal (cheap /proc read) so the card
  // shows them live; every ~4.5 s: one stat() round, and a full check only when something on disk changed.
  poller = setInterval(() => {
    const ext = engine.externalOps(); const sig = JSON.stringify(ext);
    if (sig !== lastExt) {
      const ended = lastExt && Object.keys(JSON.parse(lastExt)).some((k) => !ext[k]);
      lastExt = sig; pushState(); if (ended) scheduleRefresh(800);
    }
    if (++tick % 3 === 0 && !Object.keys(engine.jobsView()).length && engine.fingerprint() !== lastFp) refresh(true);
  }, 1500);
}
function stopPolling() { if (poller) clearInterval(poller); poller = null; }

async function checkHealth() {
  const op = engine.interruptedOperation();
  const st = await engine.dpkgState();
  banner = '';
  if (op && !engine.aptProcs().length) banner = 'An earlier installation (' + op.kind + ' ' + op.id + ') was interrupted. The package manager is checked and repaired automatically before the next install.';
  else if (!st.ok) banner = 'The package manager reports an unfinished installation. It is repaired automatically (safely) before the next install.';
  pushState();
}

const VERB = { install: 'installed', repair: 'repaired', update: 'updated', uninstall: 'uninstalled', updateLists: 'updated' };
function submit(kind, id, opts) {
  const t = engine.CATALOG.find((x) => x.id === id);
  const name = t ? t.name : 'Package lists';
  const r = engine.submit(kind, id, opts, async (res) => {
    banner = '';
    if (res && res.needsDeps) { post({ type: 'confirm', kind: 'deps', id, name, deps: res.needsDeps }); }
    else if (res && res.cancelled) {
      failures.delete(id);
      const st = id ? await engine.detectOne(id) : null;
      const word = { ready: 'Installed', update: 'Installed', partial: 'Partially installed', repair: 'Needs repair', not_installed: 'Not installed' }[st && st.status] || 'Not installed';
      post({ type: 'toast', text: kind + ' cancelled. ' + name + ' is now: ' + word + '.', kind: 'warn' });
    }
    else if (res && res.ok) { failures.delete(id); post({ type: 'toast', text: res.message, kind: 'ok' }); }
    else {
      const msg = (res && res.message) || 'failed';
      failures.set(id, { kind, message: msg });
      post({ type: 'toast', text: name + ': ' + msg.split('\n').slice(-2).join(' '), kind: 'err' });
    }
    refresh(true);
  });
  if (r.duplicate && r.external) {
    post({ type: 'toast', text: name + ' is already being ' + (r.kind === 'uninstall' ? 'uninstalled' : 'installed') + ' from the terminal. Wait for it to finish or cancel it here.', kind: 'warn' });
  } else if (r.duplicate) {
    const now = { install: 'being installed', repair: 'being repaired', update: 'being updated', uninstall: 'being uninstalled', updateLists: 'busy' }[r.kind] || 'busy';
    post({ type: 'toast', text: name + ' is ' + now + ' right now. Wait until it finishes.', kind: 'warn' });
  }
  pushState();
}
function sendSizes(ids) {
  const want = ids.filter((id) => { const t = tools.find((x) => x.id === id); return t && t.status === 'not_installed'; });
  engine.sizes(want, (id, data) => post({ type: 'sizes', id, data }));
}

/** Looks for newer official versions (throttled to once per 6 h unless the user refreshes). Never blocks the screen; a network error changes nothing. */
let checkingUpdates = false;
async function checkForUpdates(force) {
  if (checkingUpdates) return; checkingUpdates = true;
  try { const r = await engine.checkUpdates(force); if (r && r.changed) refresh(true); else if (force && r && r.offline) post({ type: 'toast', text: 'No internet connection. Update information is from the last successful check.', kind: 'warn' }); }
  catch (e) { /* discovery problems are shown per package, never as a crash */ }
  checkingUpdates = false;
}
async function handle(m) {
  switch (m.type) {
    case 'ready': pushState(true); await refresh(false); checkHealth(); checkForUpdates(false);
      if (tools.some((t) => t.status === 'unknown') && !engine.jobsView()['*']) submit('updateLists', null, {}); break;
    case 'refresh': refresh(true); checkHealth(); checkForUpdates(true); break;
    case 'terminal': vscode.window.createTerminal().show(); break;
    case 'cancel': { const r = engine.cancel(m.id); if (!r.ok) post({ type: 'toast', text: r.message, kind: 'warn' }); pushState(); break; }
    case 'sizes': sendSizes(m.ids || []); break;
    case 'details': { const d = await engine.details(m.id); post({ type: 'details', d }); break; }
    case 'install': {
      if (!m.withDeps) {
        const plan = await engine.planInstall(m.id);
        if (plan.already) { post({ type: 'toast', text: plan.message, kind: 'ok' }); refresh(true); return; }
        if (plan.unsupported) { post({ type: 'toast', text: plan.message, kind: 'warn' }); return; }
        if (plan.needsDeps) { const t = engine.CATALOG.find((x) => x.id === m.id); post({ type: 'confirm', kind: 'deps', id: m.id, name: t.name, deps: plan.needsDeps }); return; }
      }
      failures.delete(m.id); submit('install', m.id, { withDeps: !!m.withDeps }); break;
    }
    case 'repair': case 'update': failures.delete(m.id); submit(m.type, m.id, {}); break;
    case 'uninstall': {
      if (!m.confirmed) {
        const p = await engine.previewUninstall(m.id);
        if (p.notInstalled) { post({ type: 'toast', text: p.notInstalled, kind: 'warn' }); refresh(true); return; }
        if (p.blocked) post({ type: 'toast', text: p.blocked, kind: 'warn' });
        else post({ type: 'confirm', kind: 'remove', id: m.id, name: p.confirm.name, packages: p.confirm.packages, affected: p.confirm.affected, dependents: p.confirm.dependents || [], sharedWith: p.confirm.sharedWith || [], kept: p.confirm.kept || [] });
        return;
      }
      submit('uninstall', m.id, { confirmed: true, alsoRemove: m.alsoRemove || [] }); break;
    }
    case 'updateLists': submit('updateLists', null, {}); break;
  }
}

function startServer(ctx) {
  return server.start({
    page: () => ui.html('', '', true),
    onMessage: (m) => { handle(m).catch((e) => post({ type: 'toast', text: String((e && e.message) || e), kind: 'err' })); },
    onClients: (n) => { overlays = n; if (n) startPolling(); else if (!(panel && panel.visible)) stopPolling(); }
  });
}
function resolve(webview, ctx) {
  loadIcons(ctx);
  webview.options = { enableScripts: true };
  webview.html = ui.html(crypto.randomBytes(16).toString('hex'), webview.cspSource);
  webview.onDidReceiveMessage((m) => { handle(m).catch((e) => post({ type: 'toast', text: String((e && e.message) || e), kind: 'err' })); });
}
function openPanel(ctx) {
  if (panel) { panel.reveal(); return; }
  panel = vscode.window.createWebviewPanel('vscoderoid.tools', 'Tools & Runtimes', vscode.ViewColumn.Active, { enableScripts: true, retainContextWhenHidden: true });
  panel.iconPath = vscode.Uri.file(path.join(ctx.extensionPath, 'media', 'toolbox.svg'));
  resolve(panel.webview, ctx);
  startPolling();
  panel.onDidChangeViewState((e) => { if (e.webviewPanel.visible) { startPolling(); refresh(false); } else if (!overlays) stopPolling(); });
  panel.onDidDispose(() => { panel = null; if (!overlays) stopPolling(); });
}

// Menu button (hamburger) stays at the top of the Activity Bar. Applied once, so a later change by the user is kept.
function placeMenu(ctx) {
  if (ctx.globalState.get('menu.placed')) return;
  const c = vscode.workspace.getConfiguration('window');
  Promise.resolve(c.update('menuBarVisibility', 'compact', vscode.ConfigurationTarget.Global))
    .then(() => ctx.globalState.update('menu.placed', true), () => {});
}

function activate(ctx) {
  ctxRef = ctx; loadIcons(ctx); placeMenu(ctx); startServer(ctx);
  try { dbg.register(ctx); } catch (e) { /* F5 then behaves as in plain VS Code */ }
  const cache = ctx.globalState.get('tools.cache');
  if (Array.isArray(cache)) { tools = cache.filter((c) => engine.CATALOG.some((t) => t.id === c.id)); cached = true; }   // drop cards that no longer exist
  engine.onState(() => pushState());
  engine.onLog((id, line) => post({ type: 'log', id, line }));
  ctx.subscriptions.push(
    vscode.commands.registerCommand('vscoderoid.tools.open', () => openPanel(ctx)),
    vscode.commands.registerCommand('vscoderoid.tools.refresh', () => refresh(true)),
    vscode.window.registerWebviewViewProvider('vscoderoid.tools.sidebar', {
      resolveWebviewView(v) {
        v.webview.options = { enableScripts: true };
        v.webview.html = '<!DOCTYPE html><html><body style="font-family:sans-serif;padding:12px;color:var(--vscode-foreground)"><p>Tools &amp; Runtimes opens in the editor.</p></body></html>';
        const open = () => { if (v.visible) vscode.commands.executeCommand('vscoderoid.tools.open'); };
        v.onDidChangeVisibility(open); open();
      }
    }),
    // terminal -> manager: any finished terminal command may have installed/removed/upgraded something
    typeof vscode.window.onDidEndTerminalShellExecution === 'function' ? vscode.window.onDidEndTerminalShellExecution(() => scheduleRefresh(1500)) : { dispose() {} },
    vscode.window.onDidCloseTerminal(() => scheduleRefresh(1500)),
    vscode.window.onDidChangeWindowState((s) => { if (s.focused && visible()) refresh(false); })
  );
}
function deactivate() { stopPolling(); server.stop(); }
module.exports = { activate, deactivate };
