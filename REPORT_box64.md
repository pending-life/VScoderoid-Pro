# Box64 integration report

Final architecture: **Debian ARM64 + PRoot (unchanged, primary) + Box64 (additional, optional)**.
**Honest status: written and logic-tested on a development machine only. Box64 itself has NOT been run - this sandbox is x86 and has no PRoot, no network and no Box64. Everything about real x86_64 execution is unverified until you test on the phone.**

## What was added (nothing was removed or replaced)
- Tools & Runtimes > Development tools: **Box64** (Debian's own `box64` package via apt, checksum-verified by apt) and **x86_64 libraries** (official Debian amd64 packages libc6, libgcc-s1, libstdc++6, zlib1g: index downloaded, sha256 verified, unpacked with `dpkg-deb -x` into the private folder `/usr/local/lib/vscoderoid/x86libs`, NOT registered with dpkg, so the arm64 package database is untouched).
- If the `box64` package is not in this device's Debian 13 arm64 package lists, the card shows "Not available" with that reason (no unverified fallback). A source-build route was not implemented.
- `/usr/local/bin/run-x86 <program>` (written by prepare-env.sh on every start): reads the ELF header. AArch64 -> runs natively (never through Box64). x86_64 -> `box64` for that single command (no background service); if Box64 is missing it says so. Another CPU type -> clear error. Scripts run normally.
- Ready means execution: Box64 is Ready only if it ran a bundled **static x86_64 test program** and got its output; x86_64 libraries are Ready only if a bundled **dynamically linked x86_64 program** (needs libc.so.6) ran through Box64 with those libraries. A merely installed package is shown as Needs repair / Partially installed.
- Backup before install: package selections, /etc/apt, env.sh, .bashrc, .profile, /usr/local/bin listing -> `/root/.vscoderoid/backup/box64-<time>/`. (A full copy of the rootfs is not made; the change adds files only.)
- Rollback: Uninstall Box64 (apt remove, removes the test files; the x86_64 libraries card can be removed first or together) - the arm64 system and all user data are untouched.

## Automatic selection
`run-x86 app` picks native or Box64 by ELF machine type (0xB7 / 0x3E). Plain `./app` typed directly is NOT auto-routed: PRoot has no binfmt_misc and I did not enable the unverified `proot -q` route or a shell hook (it could disturb the terminal). So "no manual choice" holds for run-x86 only.

## Tested here (development machine, logic only)
- Test programs built and run on x86: static `hello-x86_64` and dynamic `hello-dyn-x86_64` print their text.
- run-x86 routing: ARM64 header -> native exec path; x86_64 header without Box64 -> clear message; with a stand-in `box64` -> called with the program; other CPU -> clear error; script -> runs normally.
- Debian amd64 index parser (exact package match, no invented entries); catalogue loads (90 entries); syntax checks.
## NOT tested (needs the phone)
Box64 package availability on Debian 13 arm64; Box64 running at all under PRoot (signal handling / DynaRec settings were not tuned - only BOX64_NOBANNER and BOX64_LOG are set); any real x86_64 application; x86_64 library sufficiency for real apps (apps needing more libraries will fail and are not claimed supported); regression of IDE/terminal/toolchains; CPU/RAM/startup comparison before and after (Box64 is not started unless a command uses it, so idle cost should be zero - unmeasured).

## Phone tests B1-B8
B1 install Box64 -> card Ready only after the test program ran - B2 `run-x86 /usr/local/lib/vscoderoid/box64/hello-x86_64` prints hello - B3 install x86_64 libraries -> `run-x86 /usr/local/lib/vscoderoid/box64/hello-dyn-x86_64` - B4 `run-x86 /usr/bin/python3` runs natively (check with `ps`: no box64) - B5 IDE, terminal, Python/Java/GCC/Node still work - B6 idle CPU/RAM before vs after - B7 uninstall Box64 -> nothing else changes - B8 a real small x86_64 app of yours: report what is missing.
