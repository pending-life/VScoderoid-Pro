# Tools & Runtimes - implementation report

## Files
New: `app/src/main/assets/builtin/vscoderoid-tools/{package.json,extension.js,engine.js,catalog.js,ui.js,icons.json,media/toolbox.svg}`,
`app/src/main/assets/scripts/prepare-env.sh`, `tools/gen-tool-icons.js`, this report.
Changed: `Scripts.kt` (copies the built-in extension), `IdeService.kt` (calls it before each start), `scripts/start-ide.sh` (shared env),
`.github/workflows/build.yml` (optional logo step), `README.md`, `TESTING.md`.

## Architecture
The manager is a Code-OSS built-in extension (workspace extension host), i.e. a process of the SAME Debian/PRoot environment as the terminal.
It has no database of its own. State = dpkg-query + apt-cache policy + PATH lookup + version command + execution check, in one batched pass.
Install/update/repair/uninstall run `apt-get` / `npm -g` in that environment, so the terminal sees the result immediately (same PATH file).

Sync terminal -> manager: mtime fingerprint of dpkg status, apt lists, /usr/bin, /usr/local/bin, ~/.cargo/bin, ~/go/bin, npm/composer global dirs
(only while the tab is visible, 4 s, no processes); terminal-command-finished event; focus/visibility; after every operation; manual refresh.
Cache only paints the first frame and is always replaced by a real check.

## Supported install methods
apt/dpkg, npm global (TypeScript, Yarn, pnpm), PATH detection of cargo (~/.cargo/bin), go (~/go/bin) and composer-global tools for catalogued software.
Not implemented: official-binary downloads (Dart, .NET, PowerShell are shown Unsupported instead of faked), rustup.

## Limitations
- Catalogue availability is checked live; unavailable items are Unsupported with the reason (SQL Server, Oracle, Android SDK/NDK have no Linux ARM64 build).
- Debian versions are what Debian 13 ships (e.g. Node.js, Gradle is old). Update Available only for apt tools and only against the current package lists.
- Database Ready means the programs run; starting a database server under PRoot is not verified.
- The built-in extension relies on Code-OSS scanning `engine/extensions` at server start. Not yet confirmed on a device.
- No real-device tests were run (see TESTING.md).
