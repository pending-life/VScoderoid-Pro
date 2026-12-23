# Workspace Access Modes — SAF / FSA

## Implemented

- Added an explicit persisted workspace access mode: `SAF` or `FSA`.
- Added a two-card mode selector to the existing native setup/status screen:
  - **SAF** — Storage Access Framework SyncMirror
  - **FSA** — Full Storage Access No SyncMirror
- SAF selection always uses the persisted SAF tree URI and private mirror, even when Android All Files Access is also granted.
- FSA selection is rejected until `Environment.isExternalStorageManager()` is true. The app opens the per-app All Files Access settings page, with Android settings fallbacks, then rechecks permission on resume.
- FSA resolves a previously selected SAF tree to a direct filesystem path when the provider exposes one. Otherwise it uses the saved direct workspace or the app's configured public default; a folder picked in FSA mode must resolve to a real filesystem path.
- Direct and SAF workspace paths are kept separate. Switching modes no longer clears the saved SAF grant or mirror.
- `WorkspaceStore.syncSafWorkspace()` is now a no-op outside SAF mode. The foreground service guard can continue running without causing mirror scans or copies in FSA mode.
- The notification Stop action now enters an explicit STOPPING state, terminates the IDE process, waits for the supervisor to exit, flushes pending SAF synchronization, persists the user-stopped state, and only then publishes STOPPED/removes the notification.
- Starts arriving while a Stop is still finishing are queued and launched after the old server is fully stopped, avoiding overlapping server processes.
- Minimizing the app or removing its Activity from Recents does not stop the foreground IDE service. Reopening while it is running reconnects to the existing server. After notification Stop completes, the next app opening presents the mode selector.
- If FSA permission is revoked while the IDE is active, the app requests a controlled server stop before offering the two modes again.

## Competitor architecture comparison

The supplied VSCodroid repository has a dedicated All Files Access helper and a much larger event-driven SAF watcher/sync engine with extensive tests. This project keeps its own PRoot/code-server workspace architecture and existing change-based SAF bridge; the mode boundary and service stop lifecycle were adapted to this project's code rather than copying unrelated competitor classes or package structure.

## Static checks performed

- Confirmed the modified source is in the active Android module (`app/src/main`).
- Confirmed SAF sync call sites route through the mode-gated `WorkspaceStore.syncSafWorkspace()` method.
- Confirmed the foreground service has explicit STOPPING and STOPPED states and persists user-initiated Stop only after process termination and final SAF sync.
- Confirmed the original SAF bridge and the prior SAF sync-conflict fix are retained.
- Confirmed no new Gradle dependencies or manifest permissions were added.

## Not yet tested

No Android SDK / emulator is available in this editing environment, so `assembleRelease`, APK installation, and real-device lifecycle tests were not run here. Build and device tests must be run in Termux on the target phone.

## Required device test matrix

1. SAF selected with All Files Access denied: pick a folder, create/edit/delete files, and verify changes reach the selected folder without `.saf-conflict-*` duplicates during normal single-sided edits.
2. SAF selected while All Files Access is granted: verify the workspace still uses SyncMirror and the selected SAF folder receives changes.
3. FSA selected without All Files Access: verify Android settings opens; deny/return and confirm the IDE does not start; grant and confirm FSA starts.
4. FSA selected with permission: create/edit/delete files and verify changes are immediately in the real folder; confirm no SAF mirror sync runs.
5. Minimize and remove the app from Recents: verify the foreground notification and server remain active; reopen and verify the running IDE reconnects without showing mode selection.
6. Press Stop in the IDE notification: verify STOPPING appears, the server process/port exits, SAF final sync completes when in SAF mode, and the notification disappears.
7. Reopen after notification Stop: verify the two mode cards appear; select each mode and verify the correct workspace path is used.
8. Switch SAF → FSA → SAF with a supported local storage provider: verify both direct files and the retained SAF mirror remain intact and no duplicate conflict files are generated for unchanged content.
9. Revoke All Files Access while FSA is active: verify the app stops the server before offering SAF/FSA again.
10. Repeat Stop/Start quickly: verify no overlapping server process and no stuck foreground notification.
