#!/bin/bash
# Runs INSIDE Debian before the IDE starts. Idempotent. Makes the terminal, the Code-OSS extension host and
# Tools & Runtimes use ONE shared environment: same PATH, same apt/dpkg setup, same /usr/local, ~/.cargo, ~/go, npm globals.
set -u
D=/root/.vscoderoid
mkdir -p "$D" /etc/apt/apt.conf.d /etc/dpkg/dpkg.cfg.d /usr/local/bin /usr/sbin

cat > "$D/env.sh" <<'ENV'
# VScoderoid shared environment (terminal, Code-OSS and Tools & Runtimes). The directories do not have to exist yet:
# tools installed later (cargo install, go install, npm -g, composer global) are found without restarting anything.
for d in /root/.cargo/bin /root/go/bin /usr/local/go/bin /root/.local/bin /root/.config/composer/vendor/bin; do
  case ":$PATH:" in *":$d:"*) ;; *) PATH="$PATH:$d" ;; esac
done
[ -d /usr/local/lib/vscoderoid/androidsdk ] && export ANDROID_HOME=/usr/local/lib/vscoderoid/androidsdk ANDROID_SDK_ROOT=/usr/local/lib/vscoderoid/androidsdk
[ -d /usr/local/lib/vscoderoid/androidndk ] && export ANDROID_NDK_HOME=/usr/local/lib/vscoderoid/androidndk ANDROID_NDK_ROOT=/usr/local/lib/vscoderoid/androidndk
[ -d /usr/local/lib/vscoderoid/androidsdk/platform-tools ] && PATH="$PATH:/usr/local/lib/vscoderoid/androidsdk/platform-tools"
# Windows-style command names (dir, copy, del, ...): thin wrappers around Linux tools, at the END of PATH so no Linux command is ever replaced.
[ -d /usr/local/lib/vscoderoid/wincmd/bin ] && case ":$PATH:" in *":/usr/local/lib/vscoderoid/wincmd/bin:"*) ;; *) PATH="$PATH:/usr/local/lib/vscoderoid/wincmd/bin" ;; esac
case $- in *i*) [ -f /usr/local/lib/vscoderoid/wincmd/functions.sh ] && . /usr/local/lib/vscoderoid/wincmd/functions.sh ;; esac
export PATH GOPATH=/root/go
ENV

# install the wrappers (our own files, rewritten on every start)
W=/usr/local/lib/vscoderoid/wincmd; mkdir -p "$W/bin"
cp /opt/vscoderoid/scripts/wincmd.sh "$W/wincmd" && chmod +x "$W/wincmd"
cp /opt/vscoderoid/scripts/wincmd-functions.sh "$W/functions.sh"
for n in cls copy xcopy move ren del erase md rd where ver ipconfig tasklist taskkill findstr; do
  printf '#!/bin/sh\nexec /usr/local/lib/vscoderoid/wincmd/wincmd %s "$@"\n' "$n" > "$W/bin/$n"; chmod +x "$W/bin/$n"
done

for f in /root/.bashrc /root/.profile; do
  grep -q 'vscoderoid/env.sh' "$f" 2>/dev/null || \
    printf '\n# VScoderoid shared environment\n[ -f /root/.vscoderoid/env.sh ] && . /root/.vscoderoid/env.sh\n' >> "$f"
done

[ -f /etc/apt/apt.conf.d/01-vscoderoid-proot ] || echo 'APT::Sandbox::User "root";' > /etc/apt/apt.conf.d/01-vscoderoid-proot   # _apt cannot drop privileges under proot
[ -f /etc/dpkg/dpkg.cfg.d/01-vscoderoid ] || echo force-unsafe-io > /etc/dpkg/dpkg.cfg.d/01-vscoderoid
# Same minimal behaviour in the terminal as in Tools & Runtimes: apt does not silently add "recommended" packages
# (this is how installing one tool used to drag in unrelated toolchains). Use --install-recommends if you want them.
[ -f /etc/apt/apt.conf.d/02-vscoderoid-lean ] || printf 'APT::Install-Recommends "false";\nAPT::Install-Suggests "false";\n' > /etc/apt/apt.conf.d/02-vscoderoid-lean
# no systemd inside PRoot: stop package scripts from trying to start services during install
[ -f /usr/sbin/policy-rc.d ] || { printf '#!/bin/sh\nexit 101\n' > /usr/sbin/policy-rc.d; chmod +x /usr/sbin/policy-rc.d; }

# "sudo apt install ..." is what most guides say; we are already (fake) root, so sudo just runs the command.
if ! command -v sudo >/dev/null 2>&1; then
  printf '#!/bin/sh\nwhile [ $# -gt 0 ]; do case "$1" in -u|-g) shift 2 ;; --) shift; break ;; -*) shift ;; *) break ;; esac; done\nexec "$@"\n' > /usr/local/bin/sudo
  chmod +x /usr/local/bin/sudo
fi

# run-x86: picks the right way to run a program by its ELF machine type. ARM64 runs natively (never through Box64),
# x86_64 runs through Box64 (only for that one command, no background service), anything else is reported honestly.
cat > /usr/local/bin/run-x86 <<'RUNX'
#!/bin/sh
f="$1"; [ -n "$f" ] || { echo "usage: run-x86 <program> [args]" >&2; exit 2; }
shift
p=$(command -v -- "$f" 2>/dev/null) || p="$f"
[ -f "$p" ] || { echo "run-x86: '$f' not found" >&2; exit 127; }
magic=$(head -c 4 "$p" | od -An -tx1 | tr -d ' \n')
if [ "$magic" != "7f454c46" ]; then exec "$p" "$@"; fi          # script or other: run as usual
mach=$(od -An -tx1 -j18 -N2 "$p" | tr -d ' \n')
case "$mach" in
  b700) exec "$p" "$@" ;;                                          # AArch64: native
  3e00)                                                            # x86_64: Box64
    command -v box64 >/dev/null 2>&1 || { echo "run-x86: '$f' is an x86_64 program but Box64 is not ready yet. It is set up automatically (needs internet once); see /root/.vscoderoid/box64.log" >&2; exit 126; }
    X=/usr/local/lib/vscoderoid/x86libs
    [ -d "$X/lib/x86_64-linux-gnu" ] && export BOX64_LD_LIBRARY_PATH="$X/lib/x86_64-linux-gnu:$X/usr/lib/x86_64-linux-gnu${BOX64_LD_LIBRARY_PATH:+:$BOX64_LD_LIBRARY_PATH}"
    export BOX64_NOBANNER=1 BOX64_LOG=0
    exec box64 "$p" "$@" ;;
  *) echo "run-x86: '$f' is an ELF program for another CPU (machine 0x$mach); it cannot be run here." >&2; exit 126 ;;
esac
RUNX
chmod +x /usr/local/bin/run-x86
exit 0

# Network resilience for apt itself (terminal "apt install" and the fallback in Tools & Runtimes): retry dropped downloads,
# fail a stalled connection after 30 s instead of hanging, and skip Translation files nobody reads.
[ -f /etc/apt/apt.conf.d/03-vscoderoid-net ] || printf 'Acquire::Retries "5";\nAcquire::http::Timeout "30";\nAcquire::https::Timeout "30";\nAcquire::Languages "none";\n' > /etc/apt/apt.conf.d/03-vscoderoid-net
