# Test status (Round 2)

Nothing below has been executed on a device. CI compiles the APK; the rest needs a phone.

| # | Test | Status |
|---|------|--------|
| 1 | Fresh APK install | UNTESTED |
| 2 | Automatic Debian setup | UNTESTED |
| 3 | Automatic PRoot setup | UNTESTED (PRoot comes from Termux packages, repo checksum verified in CI) |
| 4 | Automatic IDE installation | UNTESTED: needs `build-engine` to succeed once (workflow written, never run) |
| 5 | IDE startup | UNTESTED (depends on 4) |
| 6 | Terminal | UNTESTED (depends on 4) |
| 7 | Project create/save | UNTESTED |
| 8 | Public/private separation | UNTESTED (by design in code) |
| 9 | Folder picker | UNTESTED |
| 10-13 | Extensions, npm, pip, compilers | UNTESTED (depends on 4) |
| 14 | Local HTML preview | UNTESTED |
| 15 | Git | UNTESTED (git is installed in base step) |
| 16 | Offline startup / Airplane mode | UNTESTED |
| 17 | Restart / crash recovery | UNTESTED (supervisor retries 3x) |
| 18-20 | Storage, CPU/RAM, background service | UNTESTED |

Logs on device: filesDir/logs/setup.log and ide.log.

| 21 | Signed update installs over old APK | UNTESTED |
| 22 | Key bar (Esc/Tab/Ctrl/arrows/symbols) | UNTESTED |
| 23 | Preview overlay opens from Live Server / window.open, Back returns to IDE | UNTESTED |
| 24 | Built-in preview fallback when port 5500 resets | UNTESTED |
| 25 | Notification actions Folder / Restart / Stop | UNTESTED |

Known open question: why Live Server on 127.0.0.1:5500 resets inside PRoot is not diagnosed (no server log available). The fallback makes previews work regardless.
| 26 | Status bar swipes left/right and shows all items | UNTESTED |
| 27 | Taller status bar (needs a new build-engine run with statusbar_height) | UNTESTED |
| 28 | Status bar shows ALL items again and swipes (CSS reproduced and verified in headless Chromium on a mock DOM, not on the real VS Code) | PARTLY CHECKED |
| 29 | Status bar height 33 via ?sbh= (needs one more build-engine run) | UNTESTED |
| 30 | Status bar swipe (touch swipe + tap verified in headless Chromium on a mock page that blocks touches like VS Code; not yet on the real app) | PARTLY CHECKED |
| 31 | Volume-down toggles keyboard | UNTESTED |

## Tools & Runtimes (this round)
Done on a development machine only (x86-64 Ubuntu sandbox, NOT Android): detection engine run against a real dpkg/apt system, parsers,
dependency prompt (`yarn` -> Node.js), uninstall guards (`bash` refused, `build-essential/g++/gcc` preview), x86 binaries correctly flagged as not arm64,
extension loaded with a fake VS Code API, webview rendered and clicked in headless Chromium, env script idempotence and sudo shim.

NOT done (needs the phone): everything below.

| # | Test (run on the phone) | Status |
|---|------|--------|
| T1 | Terminal `sudo apt install python3` -> manager shows Installed/Ready + version, no second Python | UNTESTED |
| T2 | Manager Install Node.js -> terminal `node --version`, `npm --version` | UNTESTED |
| T3 | Terminal `sudo apt remove python3` -> manager returns to Not Installed | UNTESTED |
| T4 | Terminal `sudo apt upgrade` / manager Update -> new version shown | UNTESTED |
| T5 | Close and reopen app -> status still correct | UNTESTED |
| T6 | Remove Node.js, Install TypeScript -> dependency prompt -> both work | UNTESTED |
| T7 | Install the same tool via terminal and manager -> no duplicate download | UNTESTED |
| T8 | `npm i -g typescript`, `cargo install`, `go install` in terminal -> detected | UNTESTED |
| T9 | Built-in extension is picked up by the engine (toolbox icon appears) | UNTESTED - biggest risk |
| T10 | PostgreSQL/MariaDB install under PRoot | UNTESTED |

## Installer fix round (dpkg interrupted / queue / progress)
Run on a development machine against a MOCK apt/dpkg (x86 sandbox, NOT the phone). Verified there:
interrupted dpkg is recovered before the first install (`dpkg --configure -a`, then `apt-get -f install`), two installs started together run one after the other
(second shows Waiting, zero lock collisions, never two running), a duplicate tap is ignored, a failed install ends with the real error and no stuck "Installing",
a foreign apt/dpkg process is waited for and never killed, download progress reports MB / total / speed / percent / ETA, UI shows one primary button.
NOT verified on the phone: the real apt on Debian 13 under PRoot, the real cause of the original interrupted state, any real download.

| # | Test on the phone | Status |
|---|------|--------|
| I1 | Install Java: recovery log appears, then install succeeds | UNTESTED |
| I2 | Install Node.js right after Java: no dpkg error | UNTESTED |
| I3 | Tap Install on two tools quickly: second shows Waiting | UNTESTED |
| I4 | Python, Java, Node.js, TypeScript, GCC, G++, Go, PHP, Ruby, Rust, Git, CMake, Ninja each installed and run in terminal | UNTESTED |
| I5 | Dart, PowerShell, .NET (C#), Julia, Kotlin official installers | UNTESTED (never run against the real servers) |
| I6 | Kill the app during an install, reopen, install again: recovers | UNTESTED |

## Store redesign round (parallel downloads, cancel, sizes)
Mock-apt and headless-browser tests only (see REPORT_store_redesign.md). Phone tests S1-S12 in that report: UNTESTED.

## Dependency architecture round
Mock-apt tests A-F and headless-browser checks: see REPORT_dependency_architecture.md. Phone tests (all UNTESTED):
P1 install Node.js only -> TypeScript card unchanged - P2 uninstall Node.js with TypeScript installed -> dialog lists dependents - P3 `sudo apt install default-jdk` in the terminal -> Java card shows Downloading/Installing (terminal) - P4 same install from the card while the terminal one runs -> refused - P5 cancel the terminal download from the card - P6 install C then C++, uninstall C -> gcc stays - P7 uninstall shows red bar - P8 compile+run hello world in C and C++ - P9 check Details > "Installed automatically ... of: " after a terminal Java install.

## Box64 round
Logic tests only (see REPORT_box64.md). Phone tests B1-B8: UNTESTED.

## Box64 fixes round
See REPORT_box64_fixes.md. DEV tests only; phone re-tests: B8, B15, B19, B20, B23.

## Inventory audit round
See REPORT_inventory_audit.md. DEV mock tests only; phone tests: install Codex, Android SDK (sdkmanager --version), a few new apt tools; uninstall via the Cargo / F# card; check kinds on the Databases tab.

## Box64 engine integration round
Box64 is now part of the engine (assets/scripts/setup-box64.sh); the Box64 and x86_64 libraries cards are removed. The B1/B3/B7 store-card steps above no longer apply.
DEV only (x86 sandbox, fake apt/box64/mirror): offline, fresh install, second start, existing install, bad checksum. Phone: NOT TESTED.
