#!/usr/bin/env bash
# Fetches PRoot (+loader) for aarch64 from the Termux repository, verifies the repo's SHA256, then AUTOMATICALLY bundles every
# non-system shared library it (transitively) needs (libtalloc, libandroid-shmem, ...) into jniLibs, so Android extracts them
# to nativeLibraryDir (the only place exec is allowed).
# Needs: curl, ar, tar, awk, sha256sum, patchelf, readelf (apt install patchelf binutils)
set -euo pipefail
BASE="https://packages.termux.dev/apt/termux-main"
OUT="$(cd "$(dirname "$0")/.." && pwd)/app/src/main/jniLibs/arm64-v8a"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT
PFX="data/data/com.termux/files/usr"
SYSTEM_LIBS=" libc.so libdl.so libm.so liblog.so libandroid.so libz.so "
mkdir -p "$OUT"; rm -f "$OUT"/*.so

curl -fsSL "$BASE/dists/stable/main/binary-aarch64/Packages" -o "$WORK/Packages"

field() { # <package> <field>
  awk -v p="$1" -v f="$2" 'BEGIN{RS="";FS="\n"}
    { hit=0; val="";
      for(i=1;i<=NF;i++){ if($i=="Package: " p) hit=1; if(index($i,f": ")==1) val=substr($i,length(f)+3) }
      if(hit){ print val; exit } }' "$WORK/Packages"
}

fetch_deb() {
  local p="$1" file sha
  [ -d "$WORK/$p" ] && return 0
  file="$(field "$p" Filename)"; sha="$(field "$p" SHA256)"
  [ -n "$file" ] && [ -n "$sha" ] || { echo "ERROR: package '$p' not found in Termux index" >&2; exit 1; }
  curl -fsSL "$BASE/$file" -o "$WORK/$p.deb"
  echo "$sha  $WORK/$p.deb" | sha256sum -c -
  mkdir -p "$WORK/$p"
  ( cd "$WORK/$p" && ar x "../$p.deb" && tar -xf data.tar.* )
}

needed_of() { readelf -d "$1" | awk '/NEEDED/{gsub(/[\[\]]/,"",$5); print $5}'; }

declare -A BUNDLED
bundle_deps() { # <elf file>
  local f="$1" n base pkg dest src
  for n in $(needed_of "$f"); do
    case "$SYSTEM_LIBS" in *" $n "*) continue ;; esac
    base="${n%%.so*}"; dest="$base.so"
    pkg="$base"; [ "$base" = "libc++_shared" ] && pkg="libc++"
    if [ -z "${BUNDLED[$base]:-}" ]; then
      BUNDLED[$base]=1
      echo ">> bundling $n (Termux package: $pkg)"
      fetch_deb "$pkg"
      src="$WORK/$pkg/$PFX/lib/$n"
      [ -e "$src" ] || src="$(ls "$WORK/$pkg/$PFX/lib/$base.so"* | head -n1)"
      cp -L "$src" "$OUT/$dest"; chmod 755 "$OUT/$dest"
      patchelf --set-soname "$dest" "$OUT/$dest"
      patchelf --remove-rpath "$OUT/$dest" || true
      bundle_deps "$OUT/$dest"
    fi
    [ "$n" = "$dest" ] || patchelf --replace-needed "$n" "$dest" "$f"
  done
}

fetch_deb proot
cp "$WORK/proot/$PFX/bin/proot" "$OUT/libproot.so"
cp "$WORK/proot/$PFX/libexec/proot/loader" "$OUT/libproot-loader.so"
chmod 755 "$OUT/libproot.so" "$OUT/libproot-loader.so"
patchelf --remove-rpath "$OUT/libproot.so" || true
readelf -h "$OUT/libproot.so" | grep -q AArch64 || { echo "ERROR: proot is not AArch64" >&2; exit 1; }
bundle_deps "$OUT/libproot.so"

# Final proof: every dependency of every shipped binary is either an Android system lib or bundled next to it.
for f in "$OUT"/*.so; do
  for n in $(needed_of "$f"); do
    case "$SYSTEM_LIBS" in *" $n "*) continue ;; esac
    [ -e "$OUT/$n" ] || { echo "ERROR: $(basename "$f") still needs missing '$n'" >&2; exit 1; }
  done
done
echo "proot ready in $OUT"
ls -l "$OUT"
for f in "$OUT"/*.so; do echo "$(basename "$f") needs: $(needed_of "$f" | tr '\n' ' ')"; done
