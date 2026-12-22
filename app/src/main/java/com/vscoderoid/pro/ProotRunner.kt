package com.vscoderoid.pro

import java.io.File

/** Builds and runs commands inside the Debian rootfs through PRoot (no root needed). */
class ProotRunner(private val paths: Paths, private val ws: WorkspaceStore) {

    fun command(inner: String, extraEnv: Map<String, String> = emptyMap(), bindWorkspace: Boolean = true): ProcessBuilder {
        val proot = File(paths.nativeDir, "libproot.so")
        check(proot.exists()) { "libproot.so missing from APK (build without tools/fetch-proot.sh)" }
        val args = mutableListOf(
            proot.path, "--kill-on-exit", "--link2symlink", "-0",
            "-r", paths.rootfs.path,
            "-b", "/dev", "-b", "/proc", "-b", "/sys",
            "-w", "/root"
        )
        if (bindWorkspace) args += listOf("-b", "${ws.path}:/workspace")
        args += listOf(
            "/usr/bin/env", "-i",
            "HOME=/root", "USER=root", "LANG=C.UTF-8", "TERM=xterm-256color", "TMPDIR=/tmp",
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
        )
        args += extraEnv.map { "${it.key}=${it.value}" }
        args += listOf("/bin/bash", "-c", inner)

        val pb = ProcessBuilder(args)
        pb.directory(paths.root)
        pb.redirectErrorStream(true)
        pb.environment().apply {
            put("LD_LIBRARY_PATH", paths.nativeDir.path)
            put("PROOT_LOADER", File(paths.nativeDir, "libproot-loader.so").path)
            put("PROOT_TMP_DIR", paths.tmp.path)
            put("PROOT_NO_SECCOMP", "1")   // Android's seccomp filter breaks proot's own filter on many devices
        }
        return pb
    }

    /** Runs to completion, streaming output lines; returns the exit code. */
    fun run(inner: String, log: Logger, bindWorkspace: Boolean = false, onLine: (String) -> Unit = {}): Int {
        val p = command(inner, emptyMap(), bindWorkspace).start()
        p.inputStream.bufferedReader().forEachLine { log.i(it); onLine(it) }
        return p.waitFor()
    }
}
