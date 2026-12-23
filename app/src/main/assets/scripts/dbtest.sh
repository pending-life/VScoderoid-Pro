#!/bin/bash
# Real start / query / stop tests for database servers installed from the Toolchain Store.
# usage: dbtest.sh mariadb|mongodb|cassandra     (VSC_TOOL_DIR = the tool's own folder, used for official tarballs)
# Works in a throw-away data folder, never touches user databases. Exit 0 only if the server really answered.
set -u
ID="${1:-}"; W="/root/.vscoderoid/dbtest/$ID"
rm -rf "$W"; mkdir -p "$W"
PIDS=()
cleanup() { for p in "${PIDS[@]:-}"; do [ -n "$p" ] && kill "$p" 2>/dev/null; done; sleep 1; for p in "${PIDS[@]:-}"; do [ -n "$p" ] && kill -9 "$p" 2>/dev/null; done; rm -rf "$W"; }
trap cleanup EXIT
fail() { echo "dbtest($ID): FAILED: $*" >&2; [ -f "$W/server.log" ] && tail -n 15 "$W/server.log" >&2; exit 1; }
wait_for() { local n=$1; shift; for _ in $(seq 1 "$n"); do "$@" >/dev/null 2>&1 && return 0; sleep 1; done; return 1; }

case "$ID" in
mariadb)
  command -v mariadbd >/dev/null || fail "mariadbd program not found"
  mariadb-install-db --user=root --datadir="$W/data" --auth-root-authentication-method=normal --skip-test-db >"$W/init.log" 2>&1 || { cat "$W/init.log" >&2; fail "cannot create the data directory"; }
  for round in 1 2; do                                  # second round proves stop + restart
    mariadbd --user=root --datadir="$W/data" --socket="$W/s.sock" --pid-file="$W/p.pid" --skip-networking --innodb-use-native-aio=0 >"$W/server.log" 2>&1 &
    PIDS=($!)
    wait_for 90 mariadb-admin --socket="$W/s.sock" ping || fail "server did not start (round $round)"
    if [ "$round" = 1 ]; then
      mariadb --socket="$W/s.sock" -N -e "create database t; create table t.a(i int); insert into t.a values (41),(1); select sum(i) from t.a;" 2>&1 | grep -qx 42 || fail "query returned a wrong result"
    else
      mariadb --socket="$W/s.sock" -N -e "select sum(i) from t.a;" 2>&1 | grep -qx 42 || fail "data was lost after restart"
    fi
    mariadb-admin --socket="$W/s.sock" shutdown >/dev/null 2>&1 || fail "server did not accept shutdown"
    wait_for 30 bash -c "! kill -0 ${PIDS[0]} 2>/dev/null" || fail "server did not stop"
    PIDS=()
  done ;;
mongodb)
  D="${VSC_TOOL_DIR:-/usr/local/lib/vscoderoid/mongodb}"; M="$D/bin/mongod"; [ -x "$M" ] || M="$(command -v mongod)"; [ -x "$M" ] || fail "mongod not found"
  if [ "$(uname -m)" = aarch64 ]; then
    f="$(grep -m1 -i '^Features' /proc/cpuinfo)"
    for need in fphp asimdhp atomics; do echo "$f" | grep -qw "$need" || fail "this phone's CPU lacks '$need' (ARMv8.2-A). MongoDB's official ARM64 build needs it, so it cannot run here. Nothing was installed."; done
  fi
  missing="$(ldd "$M" 2>&1 | grep 'not found' | head -n 3)"; [ -z "$missing" ] || fail "missing libraries: $missing"
  "$M" --version >/dev/null 2>&1 || fail "mongod does not run"
  mkdir -p "$W/data"; PORT=27099
  "$M" --dbpath "$W/data" --bind_ip 127.0.0.1 --port $PORT --nounixsocket >"$W/server.log" 2>&1 &
  PIDS=($!)
  cat >"$W/ping.py" <<'PY'
import socket, struct, sys
port = int(sys.argv[1])
def doc(pairs):
    b = b''
    for k, v in pairs:
        if isinstance(v, int): b += b'\x10' + k.encode() + b'\0' + struct.pack('<i', v)
        else: b += b'\x02' + k.encode() + b'\0' + struct.pack('<i', len(v) + 1) + v.encode() + b'\0'
    return struct.pack('<i', len(b) + 5) + b + b'\0'
body = struct.pack('<I', 0) + b'\x00' + doc([('ping', 1), ('$db', 'admin')])
msg = struct.pack('<iiii', 16 + len(body), 1, 0, 2013) + body
s = socket.create_connection(('127.0.0.1', port), 5); s.sendall(msg); r = s.recv(4096)
sys.exit(0 if b'ok' in r and b'\x01' in r else 1)
PY
  wait_for 120 python3 "$W/ping.py" $PORT || fail "server did not answer the ping command"
  kill "${PIDS[0]}"; wait_for 60 bash -c "! kill -0 ${PIDS[0]} 2>/dev/null" || fail "server did not stop"
  PIDS=() ;;
cassandra)
  D="${VSC_TOOL_DIR:-/usr/local/lib/vscoderoid/cassandra}"; [ -x "$D/bin/cassandra" ] || fail "cassandra program not found"
  command -v java >/dev/null || fail "Java is not installed"
  command -v python3 >/dev/null || fail "Python 3 is not installed (cqlsh needs it)"
  export MAX_HEAP_SIZE=512M HEAP_NEWSIZE=128M JAVA_HOME="${JAVA_HOME:-}"
  "$D/bin/cassandra" -R -p "$W/p.pid" -Dcassandra.storagedir="$W/data" -Dcassandra.logdir="$W/log" >"$W/server.log" 2>&1 &
  PIDS=($!)
  ok=0; for _ in $(seq 1 400); do "$D/bin/cqlsh" 127.0.0.1 -e "select release_version from system.local" >"$W/q.out" 2>&1 && grep -q '[0-9]\.[0-9]' "$W/q.out" && { ok=1; break; }; sleep 2; done
  [ $ok = 1 ] || fail "Cassandra did not accept a CQL query within 13 minutes"
  [ ! -s "$W/p.pid" ] || PIDS+=("$(cat "$W/p.pid")")
  for p in "${PIDS[@]}"; do kill "$p" 2>/dev/null; done
  wait_for 120 bash -c "! kill -0 ${PIDS[-1]} 2>/dev/null" || fail "Cassandra did not stop"
  PIDS=() ;;
*) fail "no test defined for '$ID'" ;;
esac
echo "dbtest($ID): server started, answered a query and stopped"
exit 0
