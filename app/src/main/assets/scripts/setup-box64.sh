#!/bin/bash
# Box64 is part of the engine (Debian ARM64 + PRoot + Box64). Runs INSIDE Debian, from first-time setup and in the
# background at every IDE start. Installs only what is missing, keeps an existing installation, never blocks the IDE.
# Result: /root/.vscoderoid/box64.status (OK or FAILED: reason). Log: /root/.vscoderoid/box64.log
set -u
export DEBIAN_FRONTEND=noninteractive LANG=C.UTF-8

D="${VSC_STATE_DIR:-/root/.vscoderoid}"
P="${VSC_PRIVATE_DIR:-/usr/local/lib/vscoderoid}"
T="${VSC_SCRIPTS_DIR:-/opt/vscoderoid/scripts}"
MIRROR="${VSC_DEBIAN_MIRROR:-https://deb.debian.org/debian/}"
X="$P/x86libs"; TESTS="$P/box64"; STATUS="$D/box64.status"
APT="apt-get -o DPkg::Lock::Timeout=600 -o APT::Sandbox::User=root -o Acquire::Retries=2 -o Acquire::http::Timeout=30 -y"
mkdir -p "$D" "$P"

exec 9>"$D/box64.lock"
flock -n 9 || exit 0                          # another run is already working

have_libs() { [ -f "$X/usr/lib/x86_64-linux-gnu/libc.so.6" ] || [ -f "$X/lib/x86_64-linux-gnu/libc.so.6" ]; }
have_box64() { command -v box64 >/dev/null 2>&1; }

# Fast path: already set up and verified. Nothing is downloaded or executed.
if [ "$(cat "$STATUS" 2>/dev/null)" = OK ] && have_box64 && have_libs; then exit 0; fi

fail() { echo "FAILED: $*" > "$STATUS"; echo "box64 setup: $*" >&2; exit 1; }
echo "PENDING" > "$STATUS"

install_box64() {
  [ -z "$(dpkg --audit 2>/dev/null)" ] || dpkg --configure -a --force-confold || true
  apt-cache policy box64 2>/dev/null | grep -q 'Candidate: [0-9]' || $APT update || fail "package lists not downloaded (check internet)"
  $APT install --no-install-recommends box64 || fail "apt could not install box64"
  have_box64 || fail "box64 program not found after install"
}

# x86_64 libc/libstdc++ for dynamic programs: official Debian amd64 packages (sha256 verified), unpacked into a private
# folder. Not registered with dpkg, so the arm64 system is untouched.
install_libs() (
  W="$D/x86-download"; rm -rf "$W" "$X.new"; mkdir -p "$W" "$X.new"
  trap 'rm -rf "$W" "$X.new"' EXIT
  fetch() { curl -fsSL --retry 3 --connect-timeout 30 --speed-limit 1 --speed-time 120 -o "$2" "$1"; }
  fetch "${MIRROR}dists/trixie/main/binary-amd64/Packages.xz" "$W/Packages.xz" && xz -d "$W/Packages.xz" \
    || fail "cannot download the Debian amd64 package index"
  for p in libc6 libgcc-s1 libstdc++6 zlib1g; do
    info="$(awk -v p="$p" 'BEGIN{RS="";FS="\n"} { n=f=s=v="";
        for(i=1;i<=NF;i++){ if(index($i,"Package: ")==1) n=substr($i,10); if(index($i,"Filename: ")==1) f=substr($i,11);
          if(index($i,"SHA256: ")==1) s=substr($i,9); if(index($i,"Version: ")==1) v=substr($i,10) }
        if(n==p){ print f, s, v; exit } }' "$W/Packages")"
    read -r file sha ver <<< "$info"
    [ -n "${file:-}" ] && [ -n "${sha:-}" ] || fail "$p not found in the Debian amd64 index"
    fetch "$MIRROR$file" "$W/$p.deb" || fail "download failed: $p"
    echo "$sha  $W/$p.deb" | sha256sum -c - >/dev/null 2>&1 || fail "checksum mismatch: $p"
    dpkg-deb -x "$W/$p.deb" "$X.new" || fail "cannot unpack $p"
    [ "$p" != libc6 ] || echo "$ver" > "$X.new/.version"
  done
  rm -rf "$X"; mv "$X.new" "$X" || fail "cannot move the libraries into place"
)

have_box64 || install_box64
have_libs || install_libs || exit 1

# Proof by execution: one static and one dynamic x86_64 program must really run.
mkdir -p "$TESTS"
for f in hello-x86_64 hello-dyn-x86_64; do cp "$T/$f" "$TESTS/$f" && chmod 755 "$TESTS/$f"; done
export BOX64_NOBANNER=1 BOX64_LOG=0
box64 "$TESTS/hello-x86_64" 2>&1 | grep -q "hello from x86_64" || fail "static x86_64 test program did not run"
BOX64_LD_LIBRARY_PATH="$X/usr/lib/x86_64-linux-gnu:$X/lib/x86_64-linux-gnu" box64 "$TESTS/hello-dyn-x86_64" 2>&1 \
  | grep -q "hello from dynamic x86_64" || fail "dynamic x86_64 test program did not run"
echo OK > "$STATUS"
echo "box64 setup: ready"
