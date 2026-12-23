# Workspace SAF/FSA — source-level audit (not device-tested)

- [x] SAF bridge source exists in uploaded archive.
- [x] SAF and FSA branches are present in MainActivity.
- [x] SAF bridge has a throttled sync interval (10 seconds), not a 2-second full-tree polling loop.
- [x] SHA-256 hashes are stored to distinguish content changes from timestamp skew.
- [x] Conflict copies are created only in the two-sided-content-change branch.
- [x] Folder selection passes the previous workspace path into applyWorkspace; workspace change clears loaded token and restarts the IDE service.
- [x] Notification stop path leads back to workspace mode selection on next launch (source flow).
- [ ] NOT TESTED: Android SAF provider behaviour on device (DocumentsUI, Downloads, third-party file providers).
- [ ] NOT TESTED: actual FSA permission grant/revoke and direct filesystem access.
- [ ] NOT TESTED: active terminal write + simultaneous external edit conflict.
- [ ] NOT TESTED: switching folders while server READY, then verifying Explorer and terminal cwd after restart.
- [ ] NOT TESTED: GitHub Actions build, APK installation and signature continuity.

Do not treat source-level checks as proof of runtime success. The GitHub workflow includes source gates, build and APK signature verification.
