'use strict';
/**
 * F5 / Debug button: the language comes from the file that is open (its extension), the matching debugger is chosen, and debugging starts
 * at once when everything it needs is there. If something is missing the user is told exactly what and can install it.
 *
 * What it does NOT touch: the debug adapters themselves, breakpoints, Variables/Watch/Console, F10/F11/Shift+F11/Continue, launch.json.
 * If the workspace (or the user settings) already has launch configurations, F5 does what VS Code always did.
 */
const vscode = require('vscode');
const cp = require('child_process');
const fs = require('fs');
const os = require('os');
const path = require('path');

const BY_EXT = { '.js': 'javascript', '.mjs': 'javascript', '.cjs': 'javascript', '.py': 'python', '.c': 'c', '.cpp': 'cpp', '.cc': 'cpp', '.cxx': 'cpp',
  '.java': 'java', '.cs': 'csharp', '.ts': 'typescript' };
const BY_ID = { javascript: 'javascript', python: 'python', c: 'c', cpp: 'cpp', java: 'java', csharp: 'csharp', typescript: 'typescript' };

/** The language of THIS file (extension first, then the editor's language id). null = not a language we start by ourselves. */
function detect(fileName, languageId) {
  const e = path.extname(fileName || '').toLowerCase();
  return BY_EXT[e] || BY_ID[languageId] || null;
}

const sh = (cmd) => new Promise((res) => cp.exec(cmd, { timeout: 8000 }, (err, out) => res({ code: err ? 1 : 0, out: String(out || '').trim() })));
const which = async (cmds) => { for (const c of cmds) { const r = await sh('command -v ' + c); if (r.code === 0 && r.out) return r.out.split('\n')[0]; } return null; };
const hasExt = (id) => !!vscode.extensions.getExtension(id);
/** Native debuggers (gdb, lldb, netcoredbg) need ptrace. Inside PRoot every process is already traced by proot, so they cannot attach. */
function tracedByProot() { try { return /^TracerPid:\s*([1-9]\d*)/m.test(fs.readFileSync('/proc/self/status', 'utf8')); } catch (e) { return false; } }

const need = (kind, id, label, extra) => Object.assign({ kind, id, label }, extra || {});

/**
 * Decides what is needed for a language. Returns { problems:[...] } when something is missing / impossible, else { config, build? }.
 * env: { which, hasExt, tracedByProot } so the decision can be tested without the editor.
 */
async function resolve(lang, file, cwd, env) {
  const base = path.basename(file, path.extname(file));
  const name = 'VScoderoid: ' + path.basename(file);
  switch (lang) {
    case 'javascript': {
      if (!env.hasExt('ms-vscode.js-debug')) return { problems: [need('ext', 'ms-vscode.js-debug', 'JavaScript debugger')] };
      return { config: { type: 'node', request: 'launch', name, program: file, cwd, console: 'internalConsole', skipFiles: ['<node_internals>/**'] } };
    }
    case 'python': {
      const py = await env.which(['python3', 'python']); const problems = [];
      const type = env.hasExt('ms-python.debugpy') ? 'debugpy' : env.hasExt('ms-python.python') ? 'python' : null;
      if (!type) problems.push(need('ext', 'ms-python.debugpy', 'Python debugger'));
      if (!py) problems.push(need('bin', 'python', 'Python'));
      if (problems.length) return { problems };
      return { config: { type, request: 'launch', name, program: file, cwd, console: 'integratedTerminal', python: py, justMyCode: true } };
    }
    case 'c': case 'cpp': {
      const cc = await env.which(lang === 'c' ? ['gcc', 'clang', 'cc'] : ['g++', 'clang++', 'c++']);
      const gdb = await env.which(['gdb']);
      const type = env.hasExt('webfreak.debug') && gdb ? 'gdb' : env.hasExt('vadimcn.vscode-lldb') ? 'lldb' : null;
      const problems = [];
      if (!cc) problems.push(need('bin', 'c', lang === 'c' ? 'C compiler (gcc)' : 'C++ compiler (g++)'));
      if (env.tracedByProot()) return { problems: problems.concat([need('native', 'ptrace', 'Native debugger (gdb / lldb)')]), runnable: !!cc, build: { cc, file, base } };
      if (!type) { if (!env.hasExt('webfreak.debug')) problems.push(need('ext', 'webfreak.debug', 'C/C++ debugger (Native Debug)')); if (!gdb) problems.push(need('bin', 'gdb', 'GDB')); }
      if (problems.length) return { problems };
      const exe = path.join(os.tmpdir(), 'vscoderoid-debug', base);
      const config = type === 'gdb'
        ? { type: 'gdb', request: 'launch', name, target: exe, cwd, valuesFormatting: 'parseText' }
        : { type: 'lldb', request: 'launch', name, program: exe, cwd };
      return { config, build: { cc, file, base, out: exe } };
    }
    case 'java': {
      const java = await env.which(['java']); const javac = await env.which(['javac']); const problems = [];
      if (!env.hasExt('vscjava.vscode-java-debug')) problems.push(need('ext', 'vscjava.vscode-java-debug', 'Java debugger'));
      if (!env.hasExt('redhat.java')) problems.push(need('ext', 'redhat.java', 'Language Support for Java'));
      if (!java || !javac) problems.push(need('bin', 'java', 'Java JDK'));
      if (problems.length) return { problems };
      return { config: { type: 'java', request: 'launch', name, mainClass: '${file}', cwd } };
    }
    case 'csharp': {
      const dotnet = await env.which(['dotnet']); const problems = [];
      const type = env.hasExt('muhammad-sammy.csharp') || env.hasExt('ms-dotnettools.csharp') ? 'coreclr' : null;
      if (!type) problems.push(need('ext', 'muhammad-sammy.csharp', 'C# debugger'));
      if (!dotnet) problems.push(need('bin', 'dotnet', '.NET SDK'));
      if (env.tracedByProot()) problems.push(need('native', 'ptrace', 'Native debugger (netcoredbg)'));
      if (problems.length) return { problems };
      const proj = findUp(path.dirname(file), /\.csproj$/);
      if (!proj) return { problems: [need('project', 'csproj', 'a C# project (.csproj). Create one with: dotnet new console')] };
      const out = path.join(os.tmpdir(), 'vscoderoid-debug', 'cs-' + path.basename(proj, '.csproj'));
      return { config: { type: 'coreclr', request: 'launch', name, program: path.join(out, path.basename(proj, '.csproj') + '.dll'), cwd: path.dirname(proj), console: 'internalConsole' },
        buildCs: { dotnet, proj, out } };
    }
    case 'typescript':
      return { problems: [need('info', 'ts', 'TypeScript is debugged through its compiled JavaScript. Compile it (tsc) and debug the .js file, or add a launch configuration')] };
    default: return null;
  }
}
function findUp(dir, re) {
  for (let i = 0; i < 6; i++) {
    try { const f = fs.readdirSync(dir).find((n) => re.test(n)); if (f) return path.join(dir, f); } catch (e) { return null; }
    const up = path.dirname(dir); if (up === dir) break; dir = up;
  }
  return null;
}

const run = (cmd, args, opts) => new Promise((res) => cp.execFile(cmd, args, Object.assign({ timeout: 10 * 60 * 1000, maxBuffer: 8 * 1024 * 1024 }, opts || {}), (err, out, errOut) => res({ code: err ? (err.code || 1) : 0, out: String(out || '') + String(errOut || '') })));
let channel = null;
const log = () => channel || (channel = vscode.window.createOutputChannel('VScoderoid Debug'));

async function buildNative(b) {
  fs.mkdirSync(path.dirname(b.out), { recursive: true });
  const r = await run(b.cc, ['-g', '-O0', b.file, '-o', b.out]);
  if (r.code !== 0) { log().clear(); log().appendLine(r.out); log().show(true); throw new Error('The program did not compile. See the "VScoderoid Debug" output.'); }
}
async function buildDotnet(b) {
  const r = await run(b.dotnet, ['build', b.proj, '-c', 'Debug', '-o', b.out]);
  if (r.code !== 0) { log().clear(); log().appendLine(r.out); log().show(true); throw new Error('The project did not build. See the "VScoderoid Debug" output.'); }
}

function explain(lang, problems) {
  const label = { javascript: 'JavaScript', python: 'Python', c: 'C', cpp: 'C++', java: 'Java', csharp: 'C#', typescript: 'TypeScript' }[lang] || lang;
  const lines = problems.map((p) => p.kind === 'native' ? p.label + ' cannot attach here: every program in this environment is already traced by PRoot.'
    : p.kind === 'project' || p.kind === 'info' ? p.label + '.' : p.label + ' is not installed.');
  return 'Cannot debug ' + label + ': ' + lines.join(' ');
}

let busy = false;
/** deps are injectable for tests */
async function startAuto(deps) {
  const d = Object.assign({ vscode, which, hasExt, tracedByProot, resolve, buildNative, buildDotnet }, deps || {});
  const w = d.vscode;
  const ed = w.window.activeTextEditor || (w.window.visibleTextEditors || [])[0];
  const std = () => w.commands.executeCommand('workbench.action.debug.start');
  if (!ed || ed.document.uri.scheme !== 'file') return std();
  const folder = w.workspace.getWorkspaceFolder(ed.document.uri) || (w.workspace.workspaceFolders || [])[0];
  // Launch configurations that the user (or the project) already has are respected: nothing is overridden.
  const cfgs = w.workspace.getConfiguration('launch', folder ? folder.uri : undefined).get('configurations') || [];
  if (Array.isArray(cfgs) && cfgs.length) return std();
  const file = ed.document.uri.fsPath;
  const lang = detect(file, ed.document.languageId);
  if (!lang) return std();
  if (busy) return; busy = true;
  try {
    if (ed.document.isDirty) await ed.document.save();
    const cwd = folder ? folder.uri.fsPath : path.dirname(file);
    const r = await d.resolve(lang, file, cwd, { which: d.which, hasExt: d.hasExt, tracedByProot: d.tracedByProot });
    if (!r) return std();
    if (r.problems) return await report(w, lang, r, file);
    try { if (r.build) await d.buildNative(r.build); if (r.buildCs) await d.buildDotnet(r.buildCs); }
    catch (e) { w.window.showErrorMessage(e.message); return; }
    const ok = await w.debug.startDebugging(folder, r.config);
    if (!ok) w.window.showErrorMessage('Debugging did not start. Check the Debug Console and the debugger extension for ' + lang + '.');
  } finally { busy = false; }
}

async function report(w, lang, r, file) {
  const ext = r.problems.find((p) => p.kind === 'ext');
  const bin = r.problems.find((p) => p.kind === 'bin');
  const buttons = [];
  if (ext) buttons.push('Install ' + ext.label);
  if (bin) buttons.push('Open Toolchain');
  if (r.runnable) buttons.push('Run without debugging');
  const pick = await w.window.showErrorMessage(explain(lang, r.problems), ...buttons);
  if (!pick) return;
  if (pick.startsWith('Install ')) {
    const exts = r.problems.filter((p) => p.kind === 'ext');
    try {
      await w.window.withProgress({ location: w.ProgressLocation.Notification, title: 'Installing ' + exts.map((e) => e.label).join(', ') }, async () => {
        for (const e of exts) await w.commands.executeCommand('workbench.extensions.installExtension', e.id);
      });
      w.window.showInformationMessage('Installed. Press F5 again to start debugging.');
    } catch (e) { w.window.showErrorMessage('Could not install the debugger: ' + (e && e.message)); }
  } else if (pick === 'Open Toolchain') w.commands.executeCommand('vscoderoid.tools.open');
  else if (pick === 'Run without debugging') {
    try {
      const out = path.join(os.tmpdir(), 'vscoderoid-debug', r.build.base);
      await buildNative(Object.assign({ out }, r.build));
      const t = w.window.createTerminal('Run ' + r.build.base); t.show(); t.sendText('"' + out + '"');
    } catch (e) { w.window.showErrorMessage(e.message); }
  }
}

function register(ctx) {
  ctx.subscriptions.push(vscode.commands.registerCommand('vscoderoid.debug.run', () => startAuto().catch((e) => vscode.window.showErrorMessage('Debugging: ' + (e && e.message)))));
}
module.exports = { register, startAuto, resolve, detect };
