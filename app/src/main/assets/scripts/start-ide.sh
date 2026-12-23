#!/bin/bash
# Runs INSIDE Debian. Starts the one Code-OSS server. Bound to loopback only, token-protected.
set -euo pipefail
export HOME=/root SHELL=/bin/bash LANG=C.UTF-8
E=/opt/vscoderoid/engine
D=/root/.vscoderoid
mkdir -p "$D/data" "$D/extensions" /workspace
[ -x "$E/node" ] || { echo "engine node missing: $E/node" >&2; exit 1; }

# VS Code logo instead of the Code-OSS one (code-icon.svg: title bar, Welcome tab). Never blocks the start.
find "$E/out" -type f -name 'code-icon.svg' -exec cp /opt/vscoderoid/scripts/vscode-logo.svg {} \; 2>/dev/null || true

# JavaScript debugger: the engine build does not bundle it. Fetched from Open VSX in the background.
# The log is created on EVERY start (even when nothing needs installing) so the state can always be inspected:
#   cat /root/.vscoderoid/js-debug-install.log
JDL="$D/js-debug-install.log"
jsdebug_ok() {
  [ -f "$E/extensions/ms-vscode.js-debug/package.json" ] && return 0
  for x in "$D/extensions"/ms-vscode.js-debug-[0-9]*; do [ -f "$x/package.json" ] && [ -d "$x/src" -o -d "$x/dist" -o -f "$x/src/extension.js" ] && return 0; done
  return 1
}
{
  echo "=== $(date '+%F %T') js-debug check ==="
  echo "engine node : $E/node ($("$E/node" --version 2>&1))"
  echo "extensions  : $(ls "$D/extensions" 2>/dev/null | grep -i js-debug | tr '\n' ' ')"
} >"$JDL" 2>&1
if jsdebug_ok; then
  echo "status: js-debug already installed" >>"$JDL"
else
  echo "status: js-debug missing -> installing from Open VSX in background" >>"$JDL"
  (
    n=0
    while [ $n -lt 4 ] && ! jsdebug_ok; do
      n=$((n+1)); echo "--- attempt $n $(date '+%T') ---" >>"$JDL"
      [ $n -gt 1 ] && rm -rf "$D/extensions"/ms-vscode.js-debug-[0-9]* 2>/dev/null
      timeout 600 "$E/node" "$E/out/server-main.js" --accept-server-license-terms --server-data-dir "$D/data" \
        --extensions-dir "$D/extensions" --install-extension ms-vscode.js-debug --force >>"$JDL" 2>&1
      echo "exit code: $?" >>"$JDL"
      jsdebug_ok || { echo "not installed yet (offline? will retry)" >>"$JDL"; sleep $((n*30)); }
    done
    if jsdebug_ok; then echo "RESULT: OK installed" >>"$JDL"; else echo "RESULT: FAILED - see messages above; it is retried at every IDE start" >>"$JDL"; fi
  ) >/dev/null 2>&1 &
fi
# Debugging needs a Node runtime: if none is on PATH, point the debugger at the engine's own node. Only this one key is touched:
# it is added when node is missing and removed again (only if it is still our value) once a system node exists. A settings file the
# script cannot parse (e.g. with comments) is never rewritten.
mkdir -p "$D/data/Machine"
HAVE_NODE=0; command -v node >/dev/null 2>&1 && HAVE_NODE=1
"$E/node" -e '
  const fs=require("fs"),[f,eng,have]=process.argv.slice(1),k="debug.javascript.defaultRuntimeExecutable";
  let raw=null;try{raw=fs.readFileSync(f,"utf8")}catch(e){}
  let j={};if(raw!==null&&raw.trim()){try{j=JSON.parse(raw)}catch(e){console.log("settings.json not plain JSON: left untouched");process.exit(0)}}
  const mine=j[k]&&j[k]["pwa-node"]===eng;
  if(have==="1"){if(mine){delete j[k]["pwa-node"];if(!Object.keys(j[k]).length)delete j[k];fs.writeFileSync(f,JSON.stringify(j,null,2))}}
  else if(!j[k]||!j[k]["pwa-node"]){j[k]=Object.assign({},j[k],{"pwa-node":eng});fs.writeFileSync(f,JSON.stringify(j,null,2))}
' "$D/data/Machine/settings.json" "$E/node" "$HAVE_NODE" >>"$JDL" 2>&1 || true

# shared environment: the server (and therefore every terminal and extension) gets the same PATH as Tools & Runtimes
bash /opt/vscoderoid/scripts/prepare-env.sh || true
. "$D/env.sh"

# Box64 (part of the engine): installed/verified in the background, only what is missing. x86_64 programs use it on demand.
bash /opt/vscoderoid/scripts/setup-box64.sh >"$D/box64.log" 2>&1 &

# The engine's own node is NOT on PATH: users install their own Node/Python/etc. with apt/nvm like on desktop.
exec "$E/node" "$E/out/server-main.js" \
  --host 127.0.0.1 --port "${VSC_PORT:?VSC_PORT not set}" \
  --connection-token-file "$D/token" \
  --accept-server-license-terms \
  --server-data-dir "$D/data" --extensions-dir "$D/extensions" \
  --telemetry-level off
