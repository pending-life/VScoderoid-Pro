# Sourced by interactive shells only. Three Windows names collide with Linux built-ins/tools; the Linux meaning always wins
# unless the arguments clearly follow the Windows form.
dir() { local a w=0; for a in "$@"; do case "$a" in /[A-Za-z?]) [ -e "$a" ] || w=1 ;; esac; done
  if [ $w = 1 ]; then /usr/local/lib/vscoderoid/wincmd/wincmd dir "$@"; else command dir "$@"; fi; }
type() { if [ $# -ge 1 ] && [ "${1#-}" = "$1" ]; then local a all=1
    for a in "$@"; do { [ -f "$a" ] && ! builtin type -t "$a" >/dev/null 2>&1; } || all=0; done
    if [ $all = 1 ]; then cat -- "$@"; return; fi; fi
  builtin type "$@"; }
fc() { if [ $# -ge 2 ] && [ -f "$1" ] && [ -f "$2" ]; then /usr/local/lib/vscoderoid/wincmd/wincmd fc "$@"; else builtin fc "$@"; fi; }
