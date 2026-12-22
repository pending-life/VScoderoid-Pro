#!/bin/bash
# Runs INSIDE Debian (via PRoot) during first-time setup. The rootfs already ships the base packages;
# this only repairs/installs them if something is missing.
set -euo pipefail
export DEBIAN_FRONTEND=noninteractive LANG=C.UTF-8
PKGS="ca-certificates curl git procps less locales xz-utils openssh-client bash-completion"
missing=""
for p in $PKGS; do dpkg -s "$p" >/dev/null 2>&1 || missing="$missing $p"; done
if [ -n "$missing" ]; then
  echo 'APT::Sandbox::User "root";' > /etc/apt/apt.conf.d/01-vscoderoid-proot   # _apt cannot drop privileges under proot
  echo 'force-unsafe-io' > /etc/dpkg/dpkg.cfg.d/01-vscoderoid
  apt-get update
  apt-get install -y --no-install-recommends $missing
fi
for p in ca-certificates curl git procps; do
  dpkg -s "$p" >/dev/null 2>&1 || { echo "missing package: $p" >&2; exit 1; }
done
echo "BASE_OK"
