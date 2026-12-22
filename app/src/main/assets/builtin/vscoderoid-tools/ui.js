'use strict';
function html(nonce, csp, standalone) {
  const policy = standalone
    ? "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; img-src data:; connect-src 'self';"
    : "default-src 'none'; style-src 'unsafe-inline'; script-src 'nonce-" + nonce + "'; img-src data:;";
  const shim = standalone ? SHIM : 'window.__standalone=false;';
  return '<!DOCTYPE html><html lang="en"><head><meta charset="UTF-8">' +
    '<meta http-equiv="Content-Security-Policy" content="' + policy + '">' +
    '<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">' + (standalone ? THEME : '') + STYLE + '</head><body>' + BODY +
    '<script' + (standalone ? '' : ' nonce="' + nonce + '"') + '>' + shim + CLIENT + '</script></body></html>';
}
// Outside VS Code there are no --vscode-* variables: these are the same colours as the default dark / light themes.
const THEME = `<style>
:root{--vscode-font-family:-apple-system,Roboto,'Segoe UI',sans-serif;--vscode-foreground:#cccccc;--vscode-editor-background:#1e1e1e;--vscode-panel-border:#3c3c3c;--vscode-input-background:#3c3c3c;--vscode-input-foreground:#cccccc;--vscode-input-border:#555;--vscode-button-background:#0e639c;--vscode-button-foreground:#fff;--vscode-textLink-foreground:#3794ff;--vscode-focusBorder:#007fd4;--vscode-editorWidget-background:#252526;--vscode-editor-font-family:monospace}
:root[data-theme=light]{--vscode-foreground:#3b3b3b;--vscode-editor-background:#ffffff;--vscode-panel-border:#d4d4d4;--vscode-input-background:#f3f3f3;--vscode-input-foreground:#3b3b3b;--vscode-input-border:#c8c8c8;--vscode-editorWidget-background:#f3f3f3}
html{background:var(--vscode-editor-background)}
</style>`;
// vscode webview API replaced by the local server: messages go out with POST, state comes in over a server-sent-events stream.
const SHIM = `window.__standalone=true;(function(){
var q=location.search,tk=new URLSearchParams(q).get('t'),open=false,queue=[],first=true;
function send(m){fetch('/msg?t='+tk,{method:'POST',body:JSON.stringify(m)}).catch(function(){})}
window.acquireVsCodeApi=function(){return {postMessage:function(m){if(open)send(m);else queue.push(m)}}};
function connect(){var es=new EventSource('/events?t='+tk);
  es.onopen=function(){open=true;var was=!first;first=false;queue.forEach(send);queue=[];if(was)send({type:'ready'})};
  es.onmessage=function(e){window.dispatchEvent(new MessageEvent('message',{data:JSON.parse(e.data)}))};
  es.onerror=function(){open=false}}
connect();
})();`;
const STYLE = `<style>
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
body{margin:0;font-family:var(--vscode-font-family,sans-serif);color:var(--vscode-foreground);background:var(--vscode-editor-background);padding-bottom:84px}
button{font-family:inherit;font-size:14px;cursor:pointer;border:0;border-radius:18px;padding:0 16px;height:36px;white-space:nowrap}
button:disabled{opacity:.5;cursor:default}
.primary{background:var(--vscode-button-background,#0e639c);color:var(--vscode-button-foreground,#fff);font-weight:600}
.outline{background:transparent;color:var(--vscode-textLink-foreground,#3794ff);border:1px solid var(--vscode-panel-border,#555)}
.danger{background:transparent;color:#ef5350;border:1px solid #ef5350}
.text{background:transparent;color:var(--vscode-textLink-foreground,#3794ff);padding:0 10px}
.ib{background:transparent;color:var(--vscode-foreground);width:40px;height:40px;padding:0;border-radius:20px;display:flex;align-items:center;justify-content:center}
header{position:sticky;top:0;z-index:5;background:var(--vscode-editor-background);padding:6px 8px 0 14px;border-bottom:1px solid var(--vscode-panel-border,#333)}
.bar{display:flex;align-items:center;gap:2px;height:44px}
.title{flex:1;font-size:18px;font-weight:600;text-align:center}
#bar1 #bsearch{margin-left:0}
#foot{display:flex;justify-content:center;gap:10px;padding:18px 0 6px;font-size:13px}
#foot button{height:34px}
header{padding-top:max(6px,env(safe-area-inset-top))}
#sf{display:none;flex:1;height:38px;border-radius:19px;border:1px solid var(--vscode-input-border,#555);background:var(--vscode-input-background);color:var(--vscode-input-foreground);padding:0 14px;font-size:15px;outline:none}
.tabs{display:flex}
.tab{flex:1;background:none;color:var(--vscode-foreground);opacity:.65;border-radius:0;height:42px;padding:0 4px;border-bottom:3px solid transparent;font-size:14px}
.tab.on{opacity:1;font-weight:700;border-bottom-color:var(--vscode-focusBorder,#0e639c)}
#banner{display:none;margin:10px 12px 0;padding:10px 12px;border-radius:8px;background:var(--vscode-editorWidget-background,#2a2d2e);font-size:13px}
.sec{margin:16px 14px 4px;font-size:12px;font-weight:700;opacity:.6;text-transform:uppercase;letter-spacing:.6px}
.card{display:flex;gap:12px;padding:12px 12px;border-bottom:1px solid var(--vscode-panel-border,#2d2d2d);min-height:84px}
.logo{width:52px;height:52px;flex:none;border-radius:12px;background:#f3f3f3;display:flex;align-items:center;justify-content:center}
.logo svg{width:32px;height:32px}
.ini{width:52px;height:52px;border-radius:12px;display:flex;align-items:center;justify-content:center;font-weight:700;color:#fff;font-size:17px}
.main{flex:1;min-width:0}
.name{font-size:16px;font-weight:600;line-height:1.25}
.meta{font-size:12px;opacity:.75;margin-top:2px}
.desc{font-size:13px;opacity:.85;margin-top:3px;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}
.req{font-size:12px;opacity:.7;margin-top:3px}
.prob{font-size:12px;margin-top:4px;color:#ffb74d}
.prob.err{color:#ef9a9a}
.act{flex:none;display:flex;flex-direction:column;align-items:flex-end;justify-content:flex-start;gap:6px;min-width:84px;padding-top:2px}
.chip{font-size:12px;padding:4px 10px;border-radius:12px}
.c-ready{color:#66bb6a}
.c-wait{opacity:.8}
.prog{margin-top:8px;height:46px}
.prow{display:flex;justify-content:space-between;font-size:13px;font-weight:600}
.track{height:5px;border-radius:3px;background:var(--vscode-panel-border,#444);margin:5px 0;overflow:hidden}
.track i{display:block;height:100%;background:#42a5f5;width:0}
.track i.red{background:#e53935}
.nc{max-width:120px;text-align:right;font-size:11px;opacity:.7}
.psub{font-size:12px;opacity:.8;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.spin{display:inline-block;width:11px;height:11px;border:2px solid currentColor;border-top-color:transparent;border-radius:50%;animation:s 1s linear infinite;vertical-align:-1px;margin-right:6px}
@keyframes s{to{transform:rotate(360deg)}}
.more{margin-top:10px;padding:10px;border-radius:8px;background:var(--vscode-editorWidget-background,#2a2d2e);font-size:12px}
.more .kv{display:flex;gap:8px;padding:2px 0}.more .kv b{min-width:92px;opacity:.65;font-weight:500}.more .kv span{word-break:break-all}
.more .row{display:flex;gap:8px;margin-top:10px;flex-wrap:wrap}
details{margin-top:8px}summary{cursor:pointer;opacity:.8}
pre{margin:6px 0 0;max-height:220px;overflow:auto;font-size:11px;white-space:pre-wrap;word-break:break-word;font-family:var(--vscode-editor-font-family,monospace)}
.na{opacity:.8}.na .logo{filter:grayscale(1);opacity:.55}.na .name{font-size:15px}
.empty{padding:40px 20px;text-align:center;opacity:.6}
#modal{display:none;position:fixed;inset:0;background:rgba(0,0,0,.6);z-index:20;align-items:center;justify-content:center;padding:18px}
#modal .box{background:var(--vscode-editorWidget-background,#252526);border:1px solid var(--vscode-panel-border,#555);border-radius:14px;padding:18px;max-width:480px;width:100%;max-height:78vh;overflow:auto}
#modal .btns{display:flex;gap:8px;justify-content:flex-end;margin-top:14px}
#toast{position:fixed;left:12px;right:12px;top:8px;z-index:30;display:none;padding:12px;border-radius:10px;color:#fff;font-size:13px}
#menu{display:none;position:absolute;right:8px;top:46px;background:var(--vscode-editorWidget-background,#252526);border:1px solid var(--vscode-panel-border,#555);border-radius:10px;z-index:9;min-width:200px;overflow:hidden}
#menu button{display:block;width:100%;text-align:left;border-radius:0;height:44px;background:none;color:var(--vscode-foreground)}
</style>`;
const BODY = `
<div id="toast"></div>
<header>
  <div class="bar" id="bar1"><button class="ib" id="bexit" title="Back" style="display:none"><svg viewBox="0 0 24 24" width="24" height="24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M19 12H5M12 19l-7-7 7-7"/></svg></button><span class="title">Toolchain</span>
    <button class="ib" id="bsearch" title="Search"><svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><circle cx="11" cy="11" r="7"/><path d="M20 20l-3.5-3.5"/></svg></button></div>
  <div class="bar" id="bar2" style="display:none"><button class="ib" id="bback"><svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><path d="M15 5l-7 7 7 7"/></svg></button><input id="sf" placeholder="Search tools" autocomplete="off"></div>
  <div class="tabs" id="tabs"><button class="tab on" data-g="lang">Languages</button><button class="tab" data-g="tool">Tools</button></div>
</header>
<div id="banner"></div>
<div id="list"></div>
<div id="foot"><button class="text" data-m="refresh">Refresh</button><button class="text" data-m="lists">Update package lists</button></div>
<div id="modal"><div class="box" id="mbox"></div></div>`;

const CLIENT = `
(function(){
var vs=acquireVsCodeApi();
var S={tools:[],icons:{},checking:true,jobs:{},ts:0,cached:false,banner:'',local:{},sizes:{},asked:{},details:{}};
var group='lang',open={},term='',searching=false,naOpen={};
// Extra search words (other names, compilers, commands) on top of name, description, id and package names.
var ALIAS={c:'c c++ cpp cplusplus gcc g++ clang clang++ cc compiler llvm',nodejs:'node js javascript npm',typescript:'ts tsc',python:'py pip python3',go:'golang',csharp:'c# dotnet .net',fsharp:'f# dotnet',vbnet:'visual basic vb.net dotnet',java:'jdk jre javac',postgresql:'postgres psql pg',mongodb:'mongo mongod',sqlite:'sqlite3',mysql:'mysqld',sqlserver:'mssql microsoft sql',oracle:'oracledb plsql',mosquitto:'mqtt broker',rust:'rustc cargo',kotlin:'kotlinc',clang:'llvm clang++ c c++ compiler',nodejs2:'',dlang:'d dmd',objc:'objective-c',vlang:'v',ocaml:'opam'};
var NAMES={lang:'Programming languages',db:'Databases',tool:'Tools'};
function $(i){return document.getElementById(i)}
function esc(s){return String(s==null?'':s).replace(/[&<>"]/g,function(c){return {'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]})}
function fmtB(n){if(n==null)return null;var u=['B','KB','MB','GB'],i=0;while(n>=1000&&i<3){n/=1000;i++}return (i>=2?n.toFixed(1):Math.round(n))+' '+u[i]}
function fmtEta(s){if(s==null)return 'Calculating time';s=Math.round(s);return s<60?s+' s left':Math.floor(s/60)+' min '+(s%60)+' s left'}
function logo(t){
  var ic=t.icon&&S.icons[t.icon];
  if(ic&&ic.svg)return '<div class="logo"><svg viewBox="'+esc(ic.vb||'0 0 24 24')+'">'+ic.svg+'</svg></div>';
  if(ic&&ic.paths)return '<div class="logo"><svg viewBox="0 0 24 24">'+ic.paths.map(function(p){return '<path fill="'+esc(p.fill)+'" d="'+esc(p.d)+'"/>'}).join('')+'</svg></div>';
  if(ic&&ic.path)return '<div class="logo"><svg viewBox="0 0 24 24"><path fill="#'+esc(ic.hex||'555555')+'" d="'+esc(ic.path)+'"/></svg></div>';
  var c=0;for(var i=0;i<t.name.length;i++)c=(c*31+t.name.charCodeAt(i))%360;
  return '<div class="ini" style="background:hsl('+c+',42%,38%)">'+esc(t.name.slice(0,2))+'</div>';
}
function job(t){return S.jobs&&S.jobs[t.id]}
var STAGE={waiting:'Waiting',preparing:'Preparing',downloading:'Downloading',verifying:'Verifying',recovering:'Repairing package manager',uninstalling:'Uninstalling'};
function stage(j){ if(j.state==='waiting')return 'Waiting'; if(j.phase==='installing')return j.stage||'Installing'; return STAGE[j.phase]||j.stage||'Working'; }
function progress(t,j){
  var st=stage(j), pct=j.percent, right=(pct!=null&&j.state!=='waiting')?Math.floor(pct)+'%':'';
  var sub='';
  if(j.state==='waiting')sub='Waiting for other installations to finish';
  else if(j.phase==='downloading'){
    var d=fmtB(j.done), tt=fmtB(j.total); var parts=[];
    parts.push(tt?(d||'0 B')+' / '+tt:(d||'0 B')+' (size unknown)');
    parts.push(j.speed!=null?fmtB(j.speed)+'/s':'Calculating speed'); parts.push(fmtEta(j.eta)); sub=parts.join(' · ');
  } else if(j.phase==='installing'||j.phase==='uninstalling'){ sub=pct==null?'This can take a while':''; }
  var bar=(pct!=null&&j.state!=='waiting')?'<div class="track"><i class="'+(j.kind==='uninstall'||j.phase==='uninstalling'?'red':'')+'" style="width:'+pct.toFixed(1)+'%"></i></div>':'<div class="track"></div>';
  var sp=(pct==null&&j.state!=='waiting')?'<span class="spin"></span>':'';
  return '<div class="prog"><div class="prow"><span>'+sp+esc(st)+'</span><span>'+right+'</span></div>'+bar+'<div class="psub">'+esc(sub)+'</div></div>';
}
function metaLine(t){
  var bits=[]; if(t.kind&&t.status!=='unsupported')bits.push(t.kind);
  if(t.status==='blocked')return t.reason||'';
  if(t.status==='ready'||t.status==='update'||t.status==='repair'){
    if(t.version)bits.push('v'+t.version); if(t.box64)bits.push('Box64');else if(t.arch==='arm64'||t.arch==='script'&&t.method!=='apt')bits.push('Native ARM64'); if(t.via)bits.push('via '+t.via);
    var ib=fmtB(t.installedBytes); if(ib)bits.push(ib);
    if(t.status==='update'&&t.update)bits.push('update '+t.update.candidate);
    return bits.join(' · ');
  }
  if(t.status==='not_installed'){
    var z=S.sizes[t.id];
    if(!z)return 'Calculating size...';
    if(z.latest)bits.push('Latest v'+z.latest);
    var dl=z.cached?null:(z.download>0?fmtB(z.download):null), ins=fmtB(z.installed);
    var depDl=(z.deps||[]).reduce(function(a,d){return a+(d.download||0)},0);
    if(dl){var tot=(z.download||0)+depDl; bits.push('Download '+fmtB(tot)+(depDl?' (incl. '+z.deps.map(function(d){return d.name}).join(', ')+')':''));}
    else if(z.cached)bits.push('Already downloaded');
    else if(depDl)bits.push('Needs '+z.deps.map(function(d){return d.name}).join(', ')+' ('+fmtB(depDl)+' download)');
    else bits.push('Download size unavailable');
    if(ins)bits.push('Installed ≈ '+ins+' (estimate)');
    return bits.join(' · ');
  }
  return '';
}
function actionHtml(t,j){
  if(j){
    if(j.cancelable)return '<button class="outline" data-a="cancel" data-id="'+t.id+'">Cancel</button>';
    return '<span class="chip c-wait"><span class="spin"></span>'+(j.phase==='uninstalling'?'Uninstalling':'Working')+'</span><div class="nc">Cannot be cancelled now</div>';
  }
  var L=S.local[t.id]?' disabled':'';
  if(t.failed)return '<button class="primary" data-a="'+(t.failed.kind==='uninstall'?'uninstall':'install')+'" data-id="'+t.id+'"'+L+'>Retry</button>';
  if(t.status==='not_installed')return '<button class="primary" data-a="install" data-id="'+t.id+'"'+L+'>Install</button>';
  if(t.status==='blocked'){var nm=(t.missingDeps||[]).map(function(d){return d.name}).join(', ');return '<button class="primary" data-a="install" data-id="'+t.id+'"'+L+'>Install '+esc(nm||'runtime')+'</button>'}
  if(t.status==='partial')return '<button class="primary" data-a="install" data-id="'+t.id+'"'+L+'>Finish install</button>';
  if(t.status==='update')return '<button class="danger" data-a="uninstall" data-id="'+t.id+'"'+L+'>Uninstall</button> <button class="primary" data-a="update" data-id="'+t.id+'"'+L+'>Update</button>';
  if(t.status==='repair')return '<button class="primary" data-a="repair" data-id="'+t.id+'"'+L+'>Repair</button>';
  if(t.status==='ready')return t.base?'<span class="chip c-ready">✓ Installed</span>':'<button class="danger" data-a="uninstall" data-id="'+t.id+'"'+L+'>Uninstall</button>';
  if(t.status==='installed')return '<span class="chip c-wait"><span class="spin"></span>Verifying</span>';
  if(t.status==='unknown')return '<span class="chip c-wait">Checking</span>';
  return '';
}
function more(t,j){
  if(!open[t.id])return '';
  var d=S.details[t.id], kv=[];
  if(d){
    kv.push(['Status',({ready:'Installed',update:'Update available',repair:'Needs repair',partial:'Partially installed',not_installed:'Not installed',unsupported:'Not available',unknown:'Checking',blocked:'Needs another tool'})[d.status]||d.status]);
    if(d.version)kv.push(['Version',d.version]); if(d.arch)kv.push(['Architecture',d.arch]);
    if(d.installedBytes)kv.push(['Installed size',fmtB(d.installedBytes)]);
    if(d.path)kv.push(['Program',d.path+(d.realpath&&d.realpath!==d.path?' → '+d.realpath:'')]);
    if(d.source)kv.push(['Installed by',d.source]);
    if(d.autoInstalled!=null)kv.push(['Installed',d.autoInstalled?'automatically, as a dependency'+(d.requiredBy&&d.requiredBy.length?' of: '+d.requiredBy.join(', '):''):'directly (chosen by you)']);
    kv.push(['Same as terminal',d.terminalEquivalent]);
    if(d.updateCheck){var u=d.updateCheck,tx={available:'New version '+(u.latest||'')+' available',none:'Up to date',incompatible:'A newer release exists but is not compatible with this device ('+(u.reason||'')+')',failed:'Check failed: '+(u.reason||''),unavailable:'Official source not available: '+(u.reason||''),no_auto:'Automatic checking is not available for this package',not_checked:'Not checked yet'}[u.state]||u.state;
      kv.push(['Updates',tx+(u.checkedAt?' (checked '+new Date(u.checkedAt).toLocaleString()+')':'')]);if(u.source)kv.push(['Update source',u.source])}
    if(d.reason)kv.push(['Note',d.reason]); if(d.verifyOut&&d.status!=='ready')kv.push(['Check output',d.verifyOut]);
  }
  var facts=d?kv.map(function(r){return '<div class="kv"><b>'+esc(r[0])+'</b><span>'+esc(r[1])+'</span></div>'}).join(''):'<div class="kv">Loading...</div>';
  var logs=d&&d.log&&d.log.length?'<details><summary>Logs</summary><pre>'+esc(d.log.join('\\n'))+'</pre></details>':'';
  var b=[];
  if(!j&&!t.base&&(t.status==='ready'||t.status==='update'||t.status==='repair'||t.status==='partial'||t.status==='blocked'))b.push('<button class="danger" data-a="uninstall" data-id="'+t.id+'">Uninstall</button>');
  return '<div class="more">'+facts+(t.note?'<div class="kv"><b>Info</b><span>'+esc(t.note)+'</span></div>':'')+logs+(b.length?'<div class="row">'+b.join('')+'</div>':'')+'</div>';
}
function card(t){
  var j=job(t);
  var req=(t.status==='not_installed'&&t.missingDeps&&t.missingDeps.length&&!j)?'<div class="req">Requires '+esc(t.missingDeps.map(function(d){return d.name}).join(', '))+'</div>':'';
  var prob='';
  if(t.failed&&!j)prob='<div class="prob err">Installation failed: '+esc(t.failed.message.split('\\n').slice(-2).join(' '))+'</div>';
  else if(!j&&(t.status==='repair'||t.status==='partial')&&t.reason)prob='<div class="prob">'+esc(t.reason)+'</div>';
  var m=j?'':metaLine(t);
  var uses=(!j&&t.usedBy&&t.usedBy.length)?'<div class="req">Used by '+esc(t.usedBy.join(', '))+'</div>':((!j&&t.toolchain&&t.status==='not_installed')?'<div class="req">Uses the shared '+esc(t.toolchain)+' toolchain</div>':'');
  return '<div class="card" data-open="'+t.id+'">'+logo(t)+'<div class="main"><div class="name">'+esc(t.name)+'</div>'+(m?'<div class="meta">'+esc(m)+'</div>':'')+
    '<div class="desc">'+esc(t.desc)+'</div>'+uses+req+prob+(j?progress(t,j):'')+more(t,j)+'</div><div class="act">'+actionHtml(t,j)+'</div></div>';
}
function naCard(t){
  return '<div class="card na" data-open="'+t.id+'">'+logo(t)+'<div class="main"><div class="name">'+esc(t.name)+'</div><div class="desc">'+esc(t.reason||'Not available on this device.')+'</div></div></div>';
}
function matches(t,q){return !q||(t.name+' '+t.desc+' '+t.id+' '+(t.pkgs||[]).join(' ')+' '+(ALIAS[t.id]||'')).toLowerCase().indexOf(q)>=0}
function section(list,label){
  var ok=list.filter(function(t){return t.status!=='unsupported'}), na=list.filter(function(t){return t.status==='unsupported'});
  var h=ok.map(card).join('');

  return h;
}
function render(){
  var q=term.toLowerCase().trim(), html='';
  if(searching&&q){
    [['lang','Languages'],['db','Languages · Databases'],['tool','Tools']].forEach(function(g){var l=S.tools.filter(function(t){return t.group===g[0]&&matches(t,q)}); if(l.length)html+='<div class="sec">'+g[1]+'</div>'+section(l,'s'+g[0])});
    if(!html)html='<div class="empty">No tools match "'+esc(term)+'"</div>';
  } else {
    var l=S.tools.filter(function(t){return t.group===group});
    html=section(l,group);
    if(group==='lang'){var dbs=S.tools.filter(function(t){return t.group==='db'});if(dbs.length)html+='<div class="sec">Databases</div>'+section(dbs,'db')}
    html=html||'<div class="empty">'+(S.checking?'Checking the installed software...':'Nothing here.')+'</div>';
  }
  var y=window.scrollY; $('list').innerHTML=html; window.scrollTo(0,y);
  var bn=$('banner'), lj=S.jobs['*'], msg=S.banner;
  if(lj){msg='Preparing the catalogue: '+stage(lj)+(lj.percent!=null?' '+Math.floor(lj.percent)+'%':'')}
  else if(S.checking&&!S.tools.length)msg='Checking the installed software...';
  else if(S.tools.some(function(t){return t.status==='unknown'}))msg='Package lists are being prepared. Availability is shown when they are ready.';
  bn.style.display=msg?'block':'none'; bn.textContent=msg||'';
  askSizes();
}
function askSizes(){
  var ids=[]; S.tools.forEach(function(t){
    if(t.status!=='not_installed'||S.sizes[t.id]||S.asked[t.id])return;
    if(!(searching&&term?matches(t,term.toLowerCase()):(t.group===group||(group==='lang'&&t.group==='db'))))return;
    S.asked[t.id]=1; ids.push(t.id);
  }); if(ids.length)vs.postMessage({type:'sizes',ids:ids});
}
function toast(t,k){var e=$('toast');e.textContent=t;e.style.background=k==='err'?'#b71c1c':k==='warn'?'#e65100':'#2e7d32';e.style.display='block';clearTimeout(toast.t);toast.t=setTimeout(function(){e.style.display='none'},k==='err'?9000:4500)}
function modal(inner,onOk,okText,danger){
  $('mbox').innerHTML=inner+'<div class="btns"><button class="outline" id="mno">Cancel</button><button class="'+(danger?'danger':'primary')+'" id="mok">'+esc(okText)+'</button></div>';
  $('modal').style.display='flex';
  $('mno').onclick=function(){$('modal').style.display='none'};
  $('mok').onclick=function(){$('modal').style.display='none';onOk()};
}
$('list').addEventListener('click',function(e){
  var b=e.target.closest('button[data-a]');
  if(b){e.stopPropagation();var a=b.getAttribute('data-a'),id=b.getAttribute('data-id');
    if(a==='install'||a==='repair'||a==='update'||a==='uninstall'){S.local[id]=true;setTimeout(function(){delete S.local[id];render()},3000);render()}
    vs.postMessage({type:a,id:id});return}
  var n=e.target.closest('[data-na]'); if(n){var k=n.getAttribute('data-na');naOpen[k]=!naOpen[k];render();return}
  if(e.target.closest('details,pre,.more'))return;
  var c=e.target.closest('[data-open]'); if(c){var id2=c.getAttribute('data-open');open[id2]=!open[id2];if(open[id2])vs.postMessage({type:'details',id:id2});render()}
});
document.querySelectorAll('.tab').forEach(function(t){t.onclick=function(){document.querySelectorAll('.tab').forEach(function(x){x.classList.remove('on')});t.classList.add('on');group=t.getAttribute('data-g');window.scrollTo(0,0);render()}});
function setSearch(on){searching=on;$('bar1').style.display=on?'none':'flex';$('bar2').style.display=on?'flex':'none';$('sf').style.display=on?'block':'none';$('tabs').style.display=on?'none':'flex';
  if(on){$('sf').value='';term='';setTimeout(function(){$('sf').focus()},50)}else{term=''}render()}
$('bsearch').onclick=function(){setSearch(true)}; $('bback').onclick=function(){setSearch(false)};
$('sf').oninput=function(){term=this.value;render()};
$('foot').addEventListener('click',function(e){var b=e.target.closest('button[data-m]');if(!b)return;var m=b.getAttribute('data-m');
  vs.postMessage({type:m==='refresh'?'refresh':'updateLists'})});
// Back: only in the full-screen Toolchain. Closes it and returns to VS Code (the IDE and the engine keep running).
if(window.__standalone){$('bexit').style.display='flex';$('bexit').onclick=function(){if(window.TCHost)TCHost.close();else history.back()};}
window.__tcBack=function(){if(searching){setSearch(false);return true}return false};
window.addEventListener('message',function(ev){
  var m=ev.data;
  if(m.type==='state'){document.documentElement.setAttribute('data-theme',(m.theme===1||m.theme===4)?'light':'dark');S.tools=m.tools;S.checking=m.checking;S.jobs=m.jobs||{};S.ts=m.ts;S.cached=m.cached;S.banner=m.banner||'';if(m.icons)S.icons=m.icons;S.local={};render()}
  else if(m.type==='sizes'){S.sizes[m.id]=m.data;render()}
  else if(m.type==='toast'){S.local={};toast(m.text,m.kind);render()}
  else if(m.type==='details'){S.details[m.d.id]=m.d;open[m.d.id]=true;render()}
  else if(m.type==='confirm'){
    if(m.kind==='deps'){var names=m.deps.map(function(x){return esc(x.name)}).join(', ');
      modal('<b>'+esc(m.name)+' needs '+names+'</b><p>'+names+' is not installed yet. Install it first, then '+esc(m.name)+'?</p>',function(){vs.postMessage({type:'install',id:m.id,withDeps:true})},'Install both',false)}
    else if(m.kind==='remove'){
      var shown=m.packages.slice(0,6), restN=m.packages.length-shown.length;
      var deps=(m.dependents||[]), body='<b>Uninstall '+esc(m.name)+'?</b>';
      if(m.packages.length)body+='<p style="opacity:.85">This removes:</p><div style="font-size:12px;word-break:break-all">'+shown.map(esc).join('<br>')+(restN>0?'<br>and '+restN+' more':'')+'</div>';
      if(m.kept&&m.kept.length)body+='<p style="font-size:13px">Shared with '+esc((m.sharedWith||[]).join(', ')||'another tool')+': '+esc(m.kept.join(', '))+' stays installed until nothing needs it.</p>';
      if(!m.packages.length)body+='<p>Nothing is removed right now: everything '+esc(m.name)+' uses is still needed by '+esc((m.sharedWith||[]).join(', ')||'another tool')+'.</p>';
      if(deps.length)body+='<label style="display:flex;gap:8px;margin-top:10px;font-size:13px"><input type="checkbox" id="alsoDeps" checked> <span>Also uninstall tools that need '+esc(m.name)+': '+esc(deps.map(function(d){return d.name}).join(', '))+'</span></label>';
      if(m.affected&&m.affected.length&&!deps.length)body+='<p style="color:#ffb74d">These installed tools may stop working: '+esc(m.affected.join(', '))+'</p>';
      body+='<p style="font-size:12px;opacity:.7">Your projects and settings are not touched. No internet is needed.</p>';
      modal(body,function(){var cb=$('alsoDeps');var also=(deps.length&&cb&&cb.checked)?deps.map(function(d){return d.id}):[];vs.postMessage({type:'uninstall',id:m.id,confirmed:true,alsoRemove:also})},m.packages.length||deps.length?'Uninstall':'OK',true)}
  }
});
vs.postMessage({type:'ready'});
})();`;
module.exports = { html };
