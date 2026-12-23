# Installer fix report

## Why every install failed
The Debian package database was in an interrupted state (dpkg --audit not clean / unfinished dpkg updates). apt then refuses every install with
"dpkg was interrupted, you must manually run dpkg --configure -a". The installer never checked or repaired this, so Java, Node.js, Go, PostgreSQL, CMake... all hit the same wall.
Why the database was left interrupted is NOT proven (no dpkg log was available). The usual causes are an install killed mid-way (app/IDE restart kills everything in PRoot) or a package script failing under PRoot; recovery now prints the real dpkg output so the cause shows up in the log.

## Common installer service (engine.js)
- One queue, one operation at a time. Others show Waiting (position) and can be cancelled. Duplicate requests for the same tool are ignored.
- Before every apt operation: `dpkg --audit` + unfinished updates. If broken: wait (up to 3 min) if another apt/dpkg process runs (never killed), else `dpkg --configure -a`, then `apt-get -f install`, then re-check. Failure reports the real output. Lock files are never deleted.
- Progress: size from `apt-get -s`, then `--download-only` while measuring the real bytes in the apt cache (MB, total, MB/s, percent, ETA or "Calculating"), then install with apt's own percentage (Status-Fd), then Verifying.
- Failure ends the job at once: status Installation failed + real error + Retry + Details (with the last log). Ready only after the verification command runs.
- Detection is cached per program (re-run only if the file changed), so refreshes are fast.

## Unsupported review
Official arm64 routes added (download, published sha256, install under /usr/local/lib/vscoderoid, links in /usr/local/bin): Dart, PowerShell, Julia, Kotlin; C# via Microsoft's official dotnet-install script.
Still shown Unsupported with the reason: SQL Server (x86-64 only), Oracle (Oracle Linux only), Android SDK/NDK (x86-64 host tools only), MySQL (Debian ships MariaDB), and Swift, MongoDB, Cassandra, CouchDB where no verified Debian 13 arm64 route exists yet. These last four may become installable later; not claimed as impossible.

## Files
New: vendors.js, REPORT_installer_fix.md. Changed: engine.js, extension.js, ui.js, catalog.js, TESTING.md.

## Not done
No real-phone test. Vendor installers never ran against the real download servers. Rust uses Debian's rustc/cargo (no rustup).
