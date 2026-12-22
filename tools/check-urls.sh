#!/usr/bin/env bash
# CI guard: the Debian URLs hard-coded in Config.kt must exist, otherwise first-run setup would fail on devices.
set -euo pipefail
CFG="$(cd "$(dirname "$0")/.." && pwd)/app/src/main/java/com/vscoderoid/pro/Config.kt"
BASE="$(grep -oP 'https://raw\.githubusercontent\.com/[^"]+' "$CFG" | head -n1)"
[ -n "$BASE" ] || { echo "ERROR: cannot parse Config.kt" >&2; exit 1; }
for u in "${BASE}rootfs.tar.xz" "${BASE}rootfs.tar.xz.sha256"; do
  echo "checking $u"; curl -fsIL "$u" >/dev/null || { echo "ERROR: not reachable: $u" >&2; exit 1; }
done
echo "installer URLs reachable"
