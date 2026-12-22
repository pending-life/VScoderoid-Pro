# Tools & Runtimes - dependency architecture, sync and cancellation report

Legend: **Verified (mock)** = ran against a mock apt/dpkg on a development machine (x86 sandbox) or a headless browser. **Not verified on a phone** = nothing here has run on Android yet.

## 1. TypeScript changed state while Node.js was installing
Finding (reproduced, mock): TypeScript is NOT a dependency of Node.js in the catalogue (it is the other way round: TypeScript requires Node.js) and the Node.js install command never installs it.
What really happens: `tsc` is an npm package that stays on disk when Node.js is uninstalled. With Node gone, `tsc` exists but cannot run, and the old detector called that "Repair". When Node.js is installed again `tsc` runs and the card turns Ready - nothing was installed for TypeScript (checked: no typescript command ran).
Fix: new status **Needs Node.js** (neutral, button "Install Node.js") instead of Repair; uninstalling Node.js now lists the tools that need it (TypeScript, npm, Yarn, pnpm...) and removes them together with it or refuses to remove Node.js.
Design decision: TypeScript stays a separate npm package that runs on Node.js (not a separate runtime, no separate Node download). It is not auto-installed with Node.js.
Caveat: I could not see your phone's state; if files for TypeScript really appeared on disk, Details now shows whether a tool was installed directly or automatically (and by which package).

## 2. Java (terminal) -> C and C++ showed Repair
Finding: NOT reproduced; root cause NOT confirmed. This sandbox has no Debian Java package data. What is proven: the store installs Java with `--no-install-recommends` (mock: only `apt install default-jdk-headless` ran, C/C++/GCC/Clang untouched). A terminal `apt install` pulls "Recommends" by default, which may pull compiler packages.
Why they showed Repair: a compiler that exists but fails the compile test (for example gcc without libc6-dev) was labelled Repair.
Changes: (a) incomplete toolchains are now **Partially installed - "Incomplete: libc6-dev not installed"** (button Finish install), Repair only when all packages are present but it still fails (mock verified); (b) `/etc/apt/apt.conf.d/02-vscoderoid-lean` makes terminal apt skip Recommends/Suggests like the store does (so installing one tool stops dragging in others); (c) Details shows "Installed automatically, as a dependency of: ..." so the next occurrence names the exact package that pulled it in.

## 3-5. Corrected architecture
Shared toolchains (one install, many language cards):
| Toolchain | Languages / tools using it |
|---|---|
| GCC Toolchain (gcc, g++, libc6-dev) | C, C++, Objective-C, Fortran |
| Clang / LLVM | C and C++ can run on it (alternative provider; if only Clang exists C/C++ show Ready "via Clang") |
| OpenJDK | Java itself; Kotlin, Scala, Groovy, Clojure, Maven, Gradle require it |
| Node.js | TypeScript (npm package), Yarn, pnpm, npm |
| PHP / Python | Composer / pipx |
Independent: Go, Rust, Ruby, Perl, Lua, Julia, Dart, R, Haskell, Elixir/Erlang, Zig, Nim, D, OCaml, Racket, COBOL, Deno, Bun, uv, PowerShell, .NET and all databases.
Language cards keep their own name and logo; the compiler behind them is named ("Uses the shared GCC toolchain", "via Clang"); the GCC Toolchain card says "Used by C, C++, Objective-C, Fortran".
Not done: Objective-C on Clang (needs the GNUstep/libobjc runtime, not verified); it uses GCC's gobjc.

## 6. Dependency-aware install/uninstall (no separate ownership database)
Ownership is derived from real dpkg dependencies, so the terminal and the store always agree. Install: apt installs a shared package once. Uninstall: removal targets are the tool's packages plus the owners of its programs, minus everything in the dependency closure of other installed tools. Verified (mock): uninstall C while C++ is installed removes nothing and says why; uninstalling C++ later removes g++ and keeps gcc because C still needs it; uninstalling the GCC Toolchain card removes the languages that use it together (after confirmation).

## 7. Status rules now used
Not installed / Installing / Uninstalling (own job) - Ready (program runs + compile/execute check) - Partially installed (declared package missing) - Needs repair (all packages present but check fails, or dpkg --audit lists it) - Needs <runtime> (blocked) - Update available (candidate newer) - Not available (static or checked live).

## 8. Uninstall colour
Install/download bar blue, uninstall bar red (headless check: rgb(229,57,53) vs rgb(66,165,245)); percent is apt's own removal progress; Not installed appears only after the program is verified gone.

## 9. Terminal <-> UI synchronisation
Terminal -> UI (verified mock): an `apt install/remove` started by the user is found from /proc and mapped to catalogue tools; the card shows "Downloading (terminal)" with bytes so far (total unknown, so no percent), "Installing (terminal)" while dpkg writes (not cancellable), and Cancel only in the download stage (SIGINT to that apt only; verified the process stops).
UI -> terminal: the UI never opens or writes to the terminal; it runs its own processes. A second UI install of a tool already being installed in the terminal is refused with a message.
Not implemented / limits: npm or vendor installs done in the terminal are only detected after they finish; if the user starts the same apt install in the terminal while the UI is still downloading, apt will download it again (the dpkg lock only protects the install step) - safe, not duplicated installs.

## 10. Cancellation cleanup
Verified (mock): cancel while downloading aborts our own downloads, removes this operation's partial files, runs no `apt install`, re-checks state; cancel while dpkg writes is refused honestly. Shared package cache and other jobs' files are untouched. For a cancelled terminal install only that operation's partial files are removed, and the next apt operation runs the safe dpkg recovery first. Not verified on a phone: cancelling during unpack/configure (not offered), extraction temp folders of official installers (removed on failure, not separately tested).

## 11. Real compile/execute checks
Ready for gcc/g++/clang/clang++ = compile and run a program; Python, Node, PHP, Ruby, Perl, Lua, SQLite, Julia, PowerShell, Dart, Deno, Bun, uv execute a command. Verified here: the GCC toolchain check (C and C++ compile+run) on this machine's real gcc/g++. Other languages' checks were not run here.

## Status summary
Fixed and verified (mock/headless): Blocked vs Repair, Partial vs Repair, dependents dialog, shared-toolchain uninstall, red bar, terminal operation detection and cancel, UI refuses duplicates, cancellation cleanup.
Implemented, not verified on a phone: everything above on real Debian 13 + PRoot; the lean apt config; Clang alternative provider; official installers.
Not implemented: Objective-C via Clang; live detection of npm/vendor installs started in the terminal; progress percent for terminal installs.
Known limitation: root cause of the C/C++ appearance is unconfirmed (see section 2).
