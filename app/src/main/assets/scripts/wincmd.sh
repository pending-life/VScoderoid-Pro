#!/bin/bash
# Windows-style command names for people who know CMD. Every command is a thin wrapper around the normal Linux tool
# (no emulation, no new language). Linux commands are never replaced: these names sit at the END of PATH.
# Safety: nothing here is more destructive than the Windows command - no recursive delete, nothing outside what was named.
# usage (normally through the shims): wincmd <command> [arguments]
set -u
cmd="${1:-}"; [ $# -gt 0 ] && shift
err() { echo "$cmd: $*" >&2; }
# a Windows switch looks like /w or /s; a real path such as /s that exists is NOT a switch
is_sw() { case "$1" in /[A-Za-z?]|/[A-Za-z]:*|/-[A-Za-z]) [ ! -e "$1" ] ;; *) return 1 ;; esac; }
# Windows path: backslashes become / only if that makes the name exist (or its parent exist); drive paths have no mapping here
wp() {
  local p="$1"
  if [[ "$p" =~ ^[A-Za-z]:[\\/] ]]; then err "'$p' is a Windows drive path. This is a Linux system and has no drive letters; use a path like /root/project or ./project."; return 2; fi
  if [ ! -e "$p" ] && [[ "$p" == *\\* ]]; then
    local q="${p//\\//}"; if [ -e "$q" ] || [ -d "$(dirname -- "$q")" ]; then p="$q"; fi
  fi
  printf '%s\n' "$p"
}
# overwrite policy of copy/move: ask on a terminal, refuse otherwise (unless /y)
can_replace() { # <dest> <yes>
  [ ! -e "$2" ] && return 0
  [ "$3" = 1 ] && return 0
  if [ -t 0 ]; then local a; read -r -p "Overwrite $2? (Yes/No): " a; case "$a" in [Yy]*) return 0 ;; esac; return 1; fi
  err "'$2' already exists; add /y to overwrite."; return 1
}
parse() { # sets: SW (switch letters, lower case), ARGS (array) ; unknown switches are an error
  SW=""; ARGS=(); local allowed="$1"; shift; local a
  for a in "$@"; do
    if is_sw "$a"; then
      local l="${a:1}"; l="${l,,}"
      case " $allowed " in *" $l "*) SW="$SW $l " ;; *) err "switch $a is not supported (supported: $(for x in $allowed; do printf '/%s ' "$x"; done))"; return 2 ;; esac
    else ARGS+=("$a"); fi
  done
}
has() { case "$SW" in *" $1 "*) return 0 ;; esac; return 1; }
conv_args() { local i; for i in "${!ARGS[@]}"; do ARGS[$i]="$(wp "${ARGS[$i]}")" || return 2; done; }

case "$cmd" in
dir)
  parse "b w s a" "$@" || exit 2; conv_args || exit 2; [ ${#ARGS[@]} -gt 0 ] || ARGS=(.)
  o=(); has a && o+=(-A); has s && o+=(-R)
  if has b; then ls -1 "${o[@]}" -- "${ARGS[@]}"; elif has w; then ls -C "${o[@]}" -- "${ARGS[@]}"; else ls -l --time-style=long-iso "${o[@]}" -- "${ARGS[@]}"; fi ;;
cls) clear ;;
copy)
  parse "y -y" "$@" || exit 2; conv_args || exit 2
  [ ${#ARGS[@]} -eq 2 ] || { err "usage: copy <file> <destination> [/y]"; exit 2; }
  src="${ARGS[0]}"; dst="${ARGS[1]}"
  [ -f "$src" ] || { [ -d "$src" ] && err "'$src' is a folder; use xcopy /e for folders" || err "cannot find '$src'"; exit 1; }
  [ -d "$dst" ] && dst="${dst%/}/$(basename -- "$src")"
  y=0; has y && y=1; can_replace x "$dst" $y || exit 1
  cp -- "$src" "$dst" ;;
xcopy)
  parse "s e i y h q t" "$@" || exit 2; conv_args || exit 2
  [ ${#ARGS[@]} -eq 2 ] || { err "usage: xcopy <source> <destination> [/s /e /i /y /h /q]"; exit 2; }
  src="${ARGS[0]}"; dst="${ARGS[1]}"; [ -e "$src" ] || { err "cannot find '$src'"; exit 1; }
  nc=(--update=none); has y && nc=()
  if [ -d "$src" ]; then mkdir -p -- "$dst" && cp -r "${nc[@]}" -- "${src%/}/." "$dst/"; else [ -d "$dst" ] || [ "${dst%/}" != "$dst" ] && mkdir -p -- "$dst"; cp "${nc[@]}" -- "$src" "$dst"; fi ;;
move)
  parse "y -y" "$@" || exit 2; conv_args || exit 2
  [ ${#ARGS[@]} -ge 2 ] || { err "usage: move <source> <destination> [/y]"; exit 2; }
  dst="${ARGS[-1]}"; unset 'ARGS[-1]'; y=0; has y && y=1
  for s in "${ARGS[@]}"; do
    [ -e "$s" ] || { err "cannot find '$s'"; exit 1; }
    t="$dst"; [ -d "$dst" ] && t="${dst%/}/$(basename -- "$s")"
    can_replace x "$t" $y || exit 1
    mv -- "$s" "$t" || exit 1
  done ;;
ren)
  parse "" "$@" || exit 2; conv_args || exit 2
  [ ${#ARGS[@]} -eq 2 ] || { err "usage: ren <file or folder> <new name>"; exit 2; }
  case "${ARGS[1]}" in */*) err "the new name must be a name only (no folder)"; exit 2 ;; esac
  [ -e "${ARGS[0]}" ] || { err "cannot find '${ARGS[0]}'"; exit 1; }
  t="$(dirname -- "${ARGS[0]}")/${ARGS[1]}"; [ ! -e "$t" ] || { err "'${ARGS[1]}' already exists"; exit 1; }
  mv -- "${ARGS[0]}" "$t" ;;
del|erase)
  parse "q f" "$@" || exit 2; conv_args || exit 2
  [ ${#ARGS[@]} -gt 0 ] || { err "usage: $cmd <file> [file ...] [/q] (files only; recursive delete is not supported - use rm -r yourself)"; exit 2; }
  rc=0; for f in "${ARGS[@]}"; do
    if [ -d "$f" ]; then err "'$f' is a folder; not deleted. Use rd for an empty folder."; rc=1
    elif [ -e "$f" ] || [ -L "$f" ]; then rm -- "$f" || rc=1
    else err "cannot find '$f'"; rc=1; fi
  done; exit $rc ;;
md)
  parse "" "$@" || exit 2; [ ${#ARGS[@]} -gt 0 ] || { err "usage: md <folder> ..."; exit 2; }
  for i in "${!ARGS[@]}"; do case "${ARGS[$i]}" in [A-Za-z]:[\\/]*) err "'${ARGS[$i]}' is a Windows drive path; Linux has no drive letters"; exit 2 ;; esac; ARGS[$i]="${ARGS[$i]//\\//}"; done
  mkdir -p -- "${ARGS[@]}" ;;
rd)
  parse "q" "$@" || exit 2; conv_args || exit 2; [ ${#ARGS[@]} -gt 0 ] || { err "usage: rd <empty folder> ... (/s is not supported; use rm -r yourself)"; exit 2; }
  rmdir -- "${ARGS[@]}" ;;
where)
  [ $# -gt 0 ] || { err "usage: where <program> ..."; exit 2; }
  rc=0; for n in "$@"; do r="$(type -ap -- "$n" 2>/dev/null)"; if [ -n "$r" ]; then printf '%s\n' "$r"; else echo "INFO: Could not find '$n'" >&2; rc=1; fi; done; exit $rc ;;
ver)
  . /etc/os-release 2>/dev/null; echo "$(uname -s) $(uname -r) ${PRETTY_NAME:+- $PRETTY_NAME }($(uname -m))" ;;
ipconfig)
  parse "all" "$@" || exit 2
  if command -v ip >/dev/null 2>&1 && ip -brief addr 2>/dev/null | grep -q .; then ip -brief addr
  elif command -v ifconfig >/dev/null 2>&1; then ifconfig
  elif command -v hostname >/dev/null 2>&1 && [ -n "$(hostname -I 2>/dev/null)" ]; then hostname -I
  else err "this environment does not expose network interface details (Android restricts it inside PRoot)"; exit 1; fi ;;
tasklist)
  command -v ps >/dev/null 2>&1 || { err "ps is not installed (apt install procps)"; exit 1; }
  ps -eo pid,rss,comm --sort=pid | awk 'NR==1{print "PID     MEM(KB)  IMAGE"; next}{printf "%-7s %-8s %s\n",$1,$2,$3}' ;;
taskkill)
  pid=""; im=""; sig=TERM
  while [ $# -gt 0 ]; do
    case "${1,,}" in
      /pid) pid="${2:-}"; shift 2 ;; /im) im="${2:-}"; shift 2 ;; /f) sig=KILL; shift ;;
      *) err "unsupported argument '$1' (supported: /PID <n> | /IM <name>, /F)"; exit 2 ;;
    esac
  done
  if [ -n "$pid" ]; then
    [[ "$pid" =~ ^[0-9]+$ ]] || { err "invalid PID '$pid'"; exit 2; }
    [ "$pid" != 1 ] && [ "$pid" != "$$" ] && [ "$pid" != "$PPID" ] || { err "refusing to stop PID $pid (init or this shell)"; exit 1; }
    kill -s "$sig" "$pid" && echo "SUCCESS: sent $sig to PID $pid"
  elif [ -n "$im" ]; then
    command -v pkill >/dev/null 2>&1 || { err "pkill not installed (apt install procps)"; exit 1; }
    pkill -x -"$sig" -- "$im" && echo "SUCCESS: sent $sig to $im" || { err "no process named '$im'"; exit 1; }
  else err "usage: taskkill /PID <n> | /IM <name> [/F]"; exit 2; fi ;;
findstr)
  mode=-F; ic=(); nn=(); rr=(); lit=""
  ARGS=(); for a in "$@"; do
    case "${a,,}" in /i) ic=(-i) ;; /n) nn=(-n) ;; /s) rr=(-r) ;; /r) mode=-E ;; /c:*) lit="${a:3}" ;;
      /[a-z]|/[a-z]:*) [ -e "$a" ] && ARGS+=("$a") || { err "switch $a is not supported (supported: /i /n /s /r /c:\"text\")"; exit 2; } ;;
      *) ARGS+=("$a") ;; esac
  done
  if [ -n "$lit" ]; then pats=(-e "$lit"); else [ ${#ARGS[@]} -gt 0 ] || { err "usage: findstr [/i /n /s /r] <text> <files>"; exit 2; }
    pats=(); for w in ${ARGS[0]}; do pats+=(-e "$w"); done; ARGS=("${ARGS[@]:1}"); fi
  if [ ${#ARGS[@]} -gt 0 ]; then grep "$mode" "${ic[@]}" "${nn[@]}" "${rr[@]}" "${pats[@]}" -- "${ARGS[@]}"; else grep "$mode" "${ic[@]}" "${nn[@]}" "${pats[@]}"; fi ;;
fc)
  parse "c w b" "$@" || exit 2; conv_args || exit 2
  [ ${#ARGS[@]} -eq 2 ] || { err "usage: fc [/c /w /b] <file1> <file2>"; exit 2; }
  if has b; then cmp -- "${ARGS[0]}" "${ARGS[1]}" && echo "FC: no differences encountered"; exit $?; fi
  o=(); has c && o+=(-i); has w && o+=(-w)
  diff "${o[@]}" -u -- "${ARGS[0]}" "${ARGS[1]}" && echo "FC: no differences encountered" ;;
*) echo "wincmd: unknown command '$cmd'" >&2; exit 127 ;;
esac
