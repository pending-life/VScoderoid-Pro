# Box64 fixes - report

Legend: **DEV** = tested on a development machine / headless browser (x86), NOT on the phone. **PHONE** = your own Android results (from your B1-B24 report). Nothing marked DEV is claimed as device-verified.

## Root causes
1. **x86_64 libraries "failed" although they worked (B8).** Debian 13 packages are usr-merged: the libraries are unpacked under `usr/lib/x86_64-linux-gnu/`. The card looked for `lib/x86_64-linux-gnu/libc.so.6` (probe) and its verification command only set that one path. So it saw "not installed", and the generic text "did not pass verification" appeared. The terminal `run-x86` worked because it already added both paths. Reproduced on DEV with the real layout: old path missing, new path present; after the fix the card is Ready with version 2.41 (stand-in box64). The failure message now names the actual state instead of a generic sentence.
2. **Retry re-downloading:** with the fix the status is Ready, so the install request answers "already installed, nothing downloaded"; a genuinely failed install still retries.
3. **Backup looked incomplete (B19):** it was taken BEFORE Box64 existed, so there was nothing of Box64 to save. It now also saves, when present: the Box64 binary, the private Box64/x86 library folders, run-x86, package status, a SHA256 manifest and a `restore.sh` that refuses a damaged backup.
4. **Terminal scrolling / keyboard (B23):** same mechanism as the status bar you already got fixed: VS Code's touch gesture handler cancels the touch and focuses the terminal. Fix in `Inject.kt` (existing injection hook): terminal touches skip that handler, a vertical drag becomes wheel scrolling, a drag never focuses the terminal, a real tap still opens the keyboard.

## Files changed
`app/src/main/assets/builtin/vscoderoid-tools/catalog.js` (probe + verify paths), `engine.js` (probe list, clearer failure text, complete backup + restore script), `app/src/main/java/com/vscoderoid/pro/Inject.kt` (terminal touch handling; needs a new APK). Replaces your current Inject.kt - if you changed it since the last upload, merge the `TERM_TOUCH_JS` block and the `+ TERM_TOUCH_JS` at the end of `JS`.

## Test results
| Item | Result |
|---|---|
| x86_64 libraries detected with the real Debian 13 layout and verified | DEV pass (stand-in box64). PHONE: please re-run B8 |
| Backup of private Box64 files, delete them, restore, compare sha256 | DEV pass (5 files identical); a tampered backup is refused |
| run-x86 arguments: single, multiple, spaces/quotes/empty, exit code 7 and 0, SIGTERM -> 143 | DEV pass (stand-in box64; run-x86 uses exec so codes/signals pass straight through) |
| Terminal drag scrolls and does not open the keyboard; tap still opens it | DEV pass on a MOCK terminal that reproduces the bug (without the fix: no scroll, keyboard opens; with it: scrolls, no keyboard). Real VS Code terminal on the phone: UNTESTED |
| Real Box64 uninstall + rollback + reinstall on the phone | NOT TESTED (not possible here). Uninstall removes the package and test files; the x86 library card is removed separately or together with it |

## Updated B1-B24
Your results stay as reported. Changes: B8 -> fix written, re-test needed; B15 -> DEV pass, phone partial; B19 -> backup extended + restore verified on DEV, phone re-check needed; B20 -> still NOT TESTED on phone; B23 -> content PASS, scrolling fix written (DEV mock only), phone re-test needed. B9 (checksum/extraction) is covered by the installer verifying sha256 of each package before unpacking, not independently re-verified here.

## Not done
The 98-language / database / dev-tools inventory audit (second document) is a separate, large task and was NOT started in this round.

## Second pass: audit of the first zip against the prompt (what was missing, now fixed)
| Finding | Status now |
|---|---|
| Install cards showed "Download 0 B" (Make, CMake, Ninja in your screenshot): size came from a text pattern that returned 0 when it did not match | Fixed: exact sizes from apt's `--print-uris`; "Already downloaded" only when truly cached; otherwise "unavailable". DEV mock verified (6 MB each) |
| Uninstalling Box64 / x86_64 libraries took NO backup first ("no destructive operation without a verified backup") | Fixed: backup is made and its SHA256 manifest checked before anything is removed; removal is refused if the check fails. DEV verified: uninstall removed only the private x86_64 folder, project file and run-x86 untouched, status became Not installed, `restore.sh` brought it back Ready |
| Terminal tap might no longer open the keyboard (touch handler skipped VS Code's own tap code) | Fixed: a real tap focuses the terminal itself; a drag scrolls and never focuses. DEV mock verified (drag: scroll, no keyboard; tap: keyboard) |
| Inject.kt in the zip is based on the file you uploaded on Dec 8 | Merge if you changed it since |

## Still NOT done (be clear)
- The software inventory audit (98 languages, databases, dev tools, Codex CLI, KEEP/ADD/MERGE/REMOVE tables): NOT started.
- Everything marked DEV is not device proof. The root cause for the x86_64 libraries failure is inferred from your screenshot and terminal evidence and reproduced with the real Debian 13 layout on a stand-in; the phone has to confirm it.
- Real Box64 uninstall/rollback/reinstall, real terminal scrolling, full B1-B24 re-run: phone only.

## Re-check of this report against the prompt (second pass)
Delivered and dev-verified: libs probe/verify fix; complete backup + checksum manifest + restore.sh (now also /etc/box64.box64rc); backup is taken and VERIFIED before any Box64 / x86_64-libraries uninstall (a broken backup refuses the removal - tested); restore from backup tested; run-x86 arguments/exit codes/signals tested; "Download 0 B" now says "Already downloaded" or "unavailable".
Still NOT done / NOT verified: (1) anything on the real phone (B8 re-test, real uninstall + reinstall, terminal scroll fix on the real VS Code terminal); (2) the whole 98-language / database / dev-tools inventory audit from the second document - not started; (3) run-x86 itself is not removed by Box64 uninstall (it only prints "Install Box64 first").
