#!/bin/bash
# Android SDK / NDK for a Debian ARM64 phone. Called by the Toolchain card (not by hand):  setup-android.sh sdk | ndk
# Google only ships x86-64 programs for the SDK platform-tools / build-tools and for the NDK host toolchain. What is arch-independent
# (Java tools, android.jar, the NDK sysroot, compiler-rt for Android) is taken from Google through sdkmanager, which verifies every
# download itself. The x86-64 programs are replaced by Debian's native ARM64 builds (adb, aapt, zipalign, clang, lld, llvm tools, make);
# only if no native build exists the original runs through run-x86 (Box64, optional).
set -u
SDK="${ANDROID_HOME:-/usr/local/lib/vscoderoid/androidsdk}"
NDKDIR=/usr/local/lib/vscoderoid/androidndk
SM="$SDK/cmdline-tools/latest/bin/sdkmanager"
export ANDROID_HOME="$SDK" ANDROID_SDK_ROOT="$SDK" DEBIAN_FRONTEND=noninteractive
say() { echo "[android] $*"; }
fail() { echo "[android] ERROR: $*" >&2; exit 1; }
apt_try() { for p in "$@"; do
  if dpkg -s "$p" >/dev/null 2>&1; then continue; fi
  if apt-get install -y --no-install-recommends "$p" >/dev/null 2>&1; then say "installed $p"; else say "package $p is not available on this system"; fi
done; }
is_elf() { [ -f "$1" ] && [ ! -L "$1" ] && [ "$(head -c4 "$1" 2>/dev/null | tail -c3)" = "ELF" ]; }
is_x86() { is_elf "$1" && [ "$(od -An -tx1 -j18 -N1 "$1" | tr -d ' ')" = "3e" ]; }     # e_machine 0x3e = x86-64
# replace one x86-64 program by a native one (or by a Box64 launcher if there is no native build)
swap() { # swap <path-in-sdk> <native program or empty>
  local f="$1" nat="$2"
  is_x86 "$f" || return 0
  if [ -n "$nat" ] && [ -x "$nat" ]; then rm -f "$f"; ln -s "$nat" "$f"; return 0; fi
  if command -v run-x86 >/dev/null 2>&1; then
    mv "$f" "$f.x86"; printf '#!/bin/sh\nexec run-x86 "%s.x86" "$@"\n' "$f" > "$f"; chmod +x "$f"; say "no native $(basename "$f"): runs through Box64 (slow, unverified)"
  else say "no native $(basename "$f") and no Box64: left as it is (will not run)"; fi
}

case "${1:-}" in
sdk)
  [ -x "$SM" ] || fail "sdkmanager not found in $SDK. The command-line tools were not installed."
  say "native ARM64 tools from Debian"; apt-get update >/dev/null 2>&1 || true
  apt_try adb fastboot aapt zipalign apksigner aidl
  say "accepting the Android SDK licence (installing the SDK means you accept it: https://developer.android.com/studio/terms)"
  yes 2>/dev/null | "$SM" --sdk_root="$SDK" --licenses >/dev/null 2>&1 || true
  BT="build-tools;34.0.0"; PL="platforms;android-34"
  say "downloading platform-tools, $BT, $PL from Google (verified by sdkmanager)"
  "$SM" --sdk_root="$SDK" "platform-tools" "$BT" "$PL" || fail "sdkmanager could not install the packages (internet needed). See the log above."
  swap "$SDK/platform-tools/adb" "$(command -v adb || true)"
  swap "$SDK/platform-tools/fastboot" "$(command -v fastboot || true)"
  for d in "$SDK"/platform-tools/*; do is_x86 "$d" && swap "$d" "$(command -v "$(basename "$d")" || true)"; done
  for d in "$SDK"/build-tools/*/; do
    for b in "$d"*; do is_x86 "$b" && swap "$b" "$(command -v "$(basename "$b")" || true)"; done
  done
  # Gradle's Android plugin downloads its own x86-64 aapt2: point it to the native one when there is one
  if command -v aapt2 >/dev/null 2>&1; then
    mkdir -p /root/.gradle; grep -q 'android.aapt2FromMavenOverride' /root/.gradle/gradle.properties 2>/dev/null || echo "android.aapt2FromMavenOverride=$(command -v aapt2)" >> /root/.gradle/gradle.properties
  else say "Debian has no native aapt2: Gradle builds may need it (aapt2 runs through Box64 if configured)"; fi
  mkdir -p /usr/local/bin; ln -sf "$SDK/platform-tools/adb" /usr/local/bin/adb
  "$SDK/platform-tools/adb" version >/dev/null 2>&1 && say "adb works" || say "adb did not start (see above)"
  say "Android SDK ready: $SDK"
  ;;
ndk)
  [ -x "$SM" ] || fail "Install the Android SDK first (it provides sdkmanager)."
  apt-get update >/dev/null 2>&1 || true
  apt_try clang lld llvm make
  LLVM="$(ls -d /usr/lib/llvm-[0-9]* 2>/dev/null | sort -V | tail -n1)"
  [ -n "$LLVM" ] && [ -x "$LLVM/bin/clang" ] || fail "No native clang/LLVM from Debian is available, so the NDK cannot run on this device."
  LV="$(basename "$LLVM")"; LV="${LV#llvm-}"
  say "host toolchain: $LLVM (LLVM $LV)"
  PKG="$("$SM" --sdk_root="$SDK" --list 2>/dev/null | grep -o 'ndk;[0-9][0-9.]*' | sort -V | uniq | awk -F'[;.]' -v lv="$LV" '{ if ($2 <= 28) a=$0 } END { print a }')"
  [ -n "$PKG" ] || fail "sdkmanager did not list an NDK (internet needed)."
  say "downloading $PKG from Google (verified by sdkmanager, about 600 MB)"
  "$SM" --sdk_root="$SDK" "$PKG" || fail "sdkmanager could not install $PKG."
  SRC="$SDK/ndk/${PKG#ndk;}"; [ -d "$SRC" ] || fail "NDK folder $SRC missing after install."
  rm -rf "$NDKDIR"; mv "$SRC" "$NDKDIR" || fail "could not move the NDK."
  ln -sfn "$NDKDIR" "$SRC"                                  # Gradle looks for $ANDROID_HOME/ndk/<version>
  PRE="$NDKDIR/toolchains/llvm/prebuilt/linux-x86_64"; [ -d "$PRE" ] || fail "unexpected NDK layout (no $PRE)."
  # 1. every x86-64 program becomes a native one with the same name
  conv=0; gone=0
  for f in "$PRE"/bin/* "$NDKDIR"/prebuilt/linux-x86_64/bin/*; do
    [ -e "$f" ] || [ -L "$f" ] || continue
    n="$(basename "$f")"
    case "$n" in clang|clang++|clang-[0-9]*|clang-cpp) continue ;; esac
    if is_x86 "$f"; then
      nat="$LLVM/bin/$n"; [ -x "$nat" ] || nat="$(command -v "$n" || true)"
      if [ -n "$nat" ] && [ -x "$nat" ]; then rm -f "$f"; ln -s "$nat" "$f"; conv=$((conv+1)); else rm -f "$f"; gone=$((gone+1)); fi
    fi
  done
  say "native replacements: $conv, no native version (removed): $gone"
  # 2. clang must live INSIDE the NDK folder so that it finds the NDK sysroot / libc++ next to it: a copy of Debian's clang plus a launcher
  RCLANG="$(readlink -f "$LLVM/bin/clang")"
  for f in "$PRE"/bin/clang "$PRE"/bin/clang++ "$PRE"/bin/clang-[0-9]* "$PRE"/bin/clang-cpp; do [ -e "$f" ] || [ -L "$f" ] && rm -f "$f"; done
  cp "$RCLANG" "$PRE/bin/clang.native" && chmod +x "$PRE/bin/clang.native" || fail "could not copy clang."
  mk() { printf '#!/bin/bash\nexport LD_LIBRARY_PATH="%s/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"\nexec -a %s "$(dirname "$0")/clang.native" %s"$@"\n' "$LLVM" "$1" "$2" > "$PRE/bin/$1"; chmod +x "$PRE/bin/$1"; }
  mk clang ""; mk clang++ "--driver-mode=g++ "; mk clang-cpp "--driver-mode=cpp "; mk "clang-$LV" ""
  # 3. compiler resource dir: Debian's clang looks in lib/clang/<its major version>; headers from Debian, Android runtime libs from the NDK
  RD="$PRE/lib/clang/$LV"; NDKRD="$(ls -d "$PRE"/lib/clang/[0-9]* 2>/dev/null | grep -v "/$LV\$" | head -n1)"
  if [ ! -d "$RD" ] && [ -n "$NDKRD" ]; then
    mkdir -p "$RD"; cp -a "$LLVM/lib/clang/$LV/include" "$RD/include" 2>/dev/null || cp -a "$NDKRD/include" "$RD/include"
    [ -d "$NDKRD/lib" ] && ln -s "$NDKRD/lib" "$RD/lib"
  fi
  # 4. ndk-build & co. pick the host by 'uname -m': let them see the x86_64 folder that now holds native programs
  mkdir -p "$NDKDIR/.vscoderoid-bin"
  printf '#!/bin/sh\n[ "$1" = "-m" ] && { echo x86_64; exit 0; }\nexec /usr/bin/uname "$@"\n' > "$NDKDIR/.vscoderoid-bin/uname"; chmod +x "$NDKDIR/.vscoderoid-bin/uname"
  for s in ndk-build ndk-gdb ndk-which; do
    [ -f "$NDKDIR/$s" ] && [ ! -f "$NDKDIR/$s.orig" ] && mv "$NDKDIR/$s" "$NDKDIR/$s.orig" && \
      printf '#!/bin/sh\nD="$(cd "$(dirname "$0")" && pwd)"\nPATH="$D/.vscoderoid-bin:$PATH" exec "$D/%s.orig" "$@"\n' "$s" > "$NDKDIR/$s" && chmod +x "$NDKDIR/$s"
  done
  # 5. real test: compile C and C++ for Android (ARM64) with the NDK's own driver and check the result
  T="$(mktemp -d)"; printf '#include <stdio.h>\nint main(void){puts("ok");return 0;}\n' > "$T/a.c"
  printf '#include <string>\n#include <vector>\nint main(){std::vector<std::string> v{"ok"};return (int)v.size()-1;}\n' > "$T/b.cpp"
  C="$PRE/bin/aarch64-linux-android24-clang"; CX="$PRE/bin/aarch64-linux-android24-clang++"
  "$C" "$T/a.c" -o "$T/a" 2>"$T/err.txt" || { cat "$T/err.txt" >&2; fail "the NDK C compiler test failed (see the compiler message above)."; }
  "$CX" "$T/b.cpp" -o "$T/b" 2>>"$T/err.txt" || { cat "$T/err.txt" >&2; fail "the NDK C++ compiler test failed (see the compiler message above)."; }
  m="$(od -An -tx1 -j18 -N1 "$T/a" | tr -d ' ')"; [ "$m" = "b7" ] || fail "test program is not an ARM64 Android binary (machine $m)."
  rm -rf "$T"
  mkdir -p /usr/local/bin; ln -sf "$NDKDIR/ndk-build" /usr/local/bin/ndk-build
  say "Android NDK ready: $NDKDIR  (compiled C and C++ for aarch64-linux-android24)"
  ;;
*) echo "usage: setup-android.sh sdk|ndk" >&2; exit 2 ;;
esac
