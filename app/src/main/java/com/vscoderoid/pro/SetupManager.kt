package com.vscoderoid.pro

import android.content.Context
import android.os.Build
import android.system.Os
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Properties

/**
 * Automatic installer: Debian rootfs -> config -> base packages -> Node.js (IDE runtime) -> Code-OSS engine.
 * Every step is idempotent, state is persisted, downloads are checksum-verified, any failure stops the run.
 */
class SetupManager(private val ctx: Context, private val paths: Paths, private val proot: ProotRunner) {

    enum class Step(val label: String, val weight: Float) {
        DEVICE("Checking your device", 0.01f),
        ROOTFS_DOWNLOAD("Downloading Debian", 0.22f),
        ROOTFS_EXTRACT("Unpacking Debian", 0.14f),
        ROOTFS_CONFIG("Configuring the system", 0.01f),
        BASE_PACKAGES("Installing core tools", 0.22f),
        ENGINE("Installing the editor engine", 0.30f),
        BOX64("Setting up x86 support", 0.10f)
    }

    /**
     * What the screen shows. [overall] is the whole setup (0..1) and never goes backwards; [title] changes only when a big step
     * changes; [detail] is one calm line (size, speed, time left). Package names and tool output only go to the log file.
     */
    data class Progress(
        val step: Step?, val stepNo: Int, val stepCount: Int,
        val title: String, val detail: String, val overall: Float,
        val waitingForNetwork: Boolean = false,
        val error: String? = null, val done: Boolean = false
    )

    private val visibleSteps = Step.values().filter { it != Step.DEVICE }

    private val log = Logger(File(paths.logs, "setup.log"))
    private val props = Properties().apply {
        if (paths.stateFile.exists()) paths.stateFile.inputStream().use { load(it) }
    }

    private fun flag(s: Step) = props.getProperty(s.name) == "done"
    private fun save() {
        val tmp = File(paths.stateFile.path + ".new")
        tmp.outputStream().use { props.store(it, "vscoderoid setup state") }
        tmp.renameTo(paths.stateFile)
    }
    private fun mark(s: Step) { props.setProperty(s.name, "done"); save() }
    private fun clearFrom(s: Step) { Step.values().filter { it.ordinal >= s.ordinal }.forEach { props.remove(it.name) }; save() }

    private val rootfsArchive get() = File(paths.downloads, Config.ROOTFS_ARCHIVE)
    private fun rootfsOk() = paths.inRootfs("usr/bin/bash").exists()

    private fun isDone(s: Step): Boolean = when (s) {
        Step.DEVICE -> false
        Step.ROOTFS_DOWNLOAD -> (flag(Step.ROOTFS_EXTRACT) && rootfsOk()) || (flag(s) && rootfsArchive.exists())
        Step.ROOTFS_EXTRACT -> flag(s) && rootfsOk()
        Step.ROOTFS_CONFIG -> flag(s) && paths.inRootfs("etc/resolv.conf").exists()
        Step.BASE_PACKAGES -> flag(s) && paths.inRootfs("usr/bin/git").exists()
        Step.ENGINE -> flag(s) && paths.inRootfs("${Config.ENGINE_DIR}/out/server-main.js").exists() &&
            paths.inRootfs("${Config.ENGINE_DIR}/node").exists()
        Step.BOX64 -> flag(s)
    }

    fun isComplete(): Boolean = Step.values().filter { it != Step.DEVICE && it != Step.BOX64 }.all { isDone(it) }

    private var overallMax = 0f
    private var lastEmit = 0L

    /** Returns true on success. Failures are reported through [onProgress] with error set. Network loss is NOT a failure: it waits and resumes. */
    fun run(cancelled: () -> Boolean = { false }, onProgress: (Progress) -> Unit): Boolean {
        var current: Step? = null
        val total = Step.values().sumOf { it.weight.toDouble() }.toFloat()
        fun before(s: Step) = Step.values().filter { it.ordinal < s.ordinal }.sumOf { it.weight.toDouble() }.toFloat()
        fun emit(s: Step, detail: String, frac: Float, waiting: Boolean, force: Boolean) {
            val now = System.currentTimeMillis()
            if (!force && now - lastEmit < 120) return
            lastEmit = now
            val o = ((before(s) + s.weight * frac.coerceIn(0f, 1f)) / total).coerceIn(0f, 1f)
            if (o > overallMax) overallMax = o
            val no = visibleSteps.indexOf(s) + 1
            onProgress(Progress(s, maxOf(no, 1), visibleSteps.size, s.label, detail, overallMax, waiting))
        }
        try {
            for (s in Step.values()) {
                current = s
                if (cancelled()) throw Downloader.Cancelled()
                if (isDone(s)) continue
                log.i("STEP ${s.name} start")
                emit(s, "", 0f, false, true)
                if (s != Step.DEVICE) clearFrom(s)
                execute(s, cancelled) { detail, frac, waiting -> emit(s, detail, frac, waiting, false) }
                if (s != Step.DEVICE) mark(s)
                log.i("STEP ${s.name} done")
            }
            onProgress(Progress(null, visibleSteps.size, visibleSteps.size, "Ready", "", 1f, done = true))
            return true
        } catch (e: Downloader.Cancelled) {
            log.i("setup cancelled at $current")
            return false
        } catch (e: Exception) {
            log.i("FAILED at $current: ${e.stackTraceToString()}")
            onProgress(Progress(current, 1, visibleSteps.size, current?.label ?: "Setup", "", overallMax,
                error = "${current?.label}: ${e.message ?: e}"))
            return false
        }
    }

    private fun dlReporter(what: String, lo: Float, hi: Float, report: (String, Float, Boolean) -> Unit): (Downloader.Stat) -> Unit = { st ->
        val frac = if (st.total > 0) st.done.toFloat() / st.total else 0f
        val f = lo + (hi - lo) * frac
        val sizes = if (st.total > 0) "${Fmt.bytes(st.done)} of ${Fmt.bytes(st.total)}" else Fmt.bytes(st.done)
        val line = if (st.waitingForNetwork)
            "Waiting for network. $sizes saved, it continues from here automatically."
        else buildString {
            append(sizes)
            if (st.bytesPerSec > 0) append(" \u00B7 ").append(Fmt.speed(st.bytesPerSec))
            if (st.etaSec >= 0) append(" \u00B7 ").append(Fmt.eta(st.etaSec))
        }
        report("$what\n$line".trim(), f, st.waitingForNetwork)
    }

    private fun execute(s: Step, cancelled: () -> Boolean, report: (String, Float, Boolean) -> Unit) {
        val wait = { report("Waiting for network...", 0f, true) }
        when (s) {
            Step.DEVICE -> checkDevice()
            Step.ROOTFS_DOWNLOAD -> {
                val shaText = Downloader.fetchTextPatient(Config.ROOTFS_BASE + Config.ROOTFS_ARCHIVE + ".sha256", cancelled, wait)
                val sha = shaText.trim().split(Regex("\\s+"))[0]
                if (!Regex("[0-9a-fA-F]{64}").matches(sha)) throw IOException("Invalid checksum file for rootfs")
                Downloader.downloadWith(Config.ROOTFS_BASE + Config.ROOTFS_ARCHIVE, rootfsArchive, sha, cancelled,
                    dlReporter("Debian 13 (arm64)", 0f, 1f, report))
            }
            Step.ROOTFS_EXTRACT -> {
                FileUtil.deleteTree(paths.rootfsTmp)
                FileUtil.deleteTree(paths.rootfs)
                TarExtractor.extract(rootfsArchive, paths.rootfsTmp, 0) { report("Debian system files", it, false) }
                if (!File(paths.rootfsTmp, "usr/bin/bash").exists())
                    throw IOException("Extraction validation failed: /usr/bin/bash missing")
                if (!paths.rootfsTmp.renameTo(paths.rootfs)) throw IOException("Could not move rootfs into place")
                rootfsArchive.delete()
            }
            Step.ROOTFS_CONFIG -> configureRootfs()
            Step.BASE_PACKAGES -> {
                Scripts.install(ctx, paths)
                var n = 0
                val code = proot.run("bash ${Config.SCRIPTS_DIR}/setup-base.sh", log) {
                    n++; report("Git, build tools and certificates", (1.0 - Math.exp(-n / 140.0)).toFloat().coerceAtMost(0.97f), false)
                }
                if (code != 0) throw IOException("apt setup failed (exit $code). See logs/setup.log")
                if (!paths.inRootfs("usr/bin/git").exists()) throw IOException("git not installed after apt step")
            }
            Step.ENGINE -> installEngine(cancelled, report)
            Step.BOX64 -> {
                // Never fails the setup: if it cannot finish now (e.g. offline) the next IDE start retries.
                Scripts.install(ctx, paths)
                var n = 0
                proot.run("bash ${Config.SCRIPTS_DIR}/setup-box64.sh 2>&1", log) {
                    n++; report("Box64 and x86_64 libraries", (1.0 - Math.exp(-n / 45.0)).toFloat().coerceAtMost(0.97f), false)
                }
            }
        }
    }

    private fun checkDevice() {
        if (!Build.SUPPORTED_ABIS.contains("arm64-v8a")) throw IOException("This device is not arm64-v8a")
        for (f in listOf("libproot.so", "libproot-loader.so"))
            if (!File(paths.nativeDir, f).exists()) throw IOException("$f missing from the APK")
        if (paths.root.usableSpace < Config.MIN_FREE_BYTES)
            throw IOException("Need at least 4 GB free internal storage")
    }

    private fun configureRootfs() {
        fun write(rel: String, text: String) {
            val f = paths.inRootfs(rel)
            f.parentFile?.mkdirs()
            java.nio.file.Files.deleteIfExists(f.toPath())
            f.writeText(text)
        }
        write("etc/resolv.conf", "nameserver 1.1.1.1\nnameserver 8.8.8.8\n")
        write("etc/hosts", "127.0.0.1 localhost\n::1 localhost\n")
        for (d in listOf("root/.vscoderoid", "workspace", "opt/vscoderoid", Config.SCRIPTS_DIR)) paths.inRootfs(d).mkdirs()
        paths.inRootfs("tmp").mkdirs()
        try { Os.chmod(paths.inRootfs("tmp").path, 1023) } catch (_: Exception) {} // 1777
        Scripts.install(ctx, paths)
    }

    private fun installEngine(cancelled: () -> Boolean, report: (String, Float, Boolean) -> Unit) {
        val m = JSONObject(ctx.assets.open("engine.json").bufferedReader().use { it.readText() })
        val url = m.optString("url"); val sha = m.optString("sha256"); val strip = m.optInt("strip", 1)
        if (url.isBlank() || sha.isBlank())
            throw IllegalStateException("Code-OSS engine package is not configured (assets/engine.json is empty). " +
                "It is produced by the engine build workflow.")
        val archive = File(paths.downloads, "engine.tar.xz")
        Downloader.downloadWith(url, archive, sha, cancelled, dlReporter("Editor engine", 0f, 0.65f, report))
        val tmp = paths.inRootfs(Config.ENGINE_DIR + ".partial")
        FileUtil.deleteTree(tmp); FileUtil.deleteTree(paths.inRootfs(Config.ENGINE_DIR))
        TarExtractor.extract(archive, tmp, strip) { report("Editor engine files", 0.65f + 0.33f * it, false) }
        if (!File(tmp, "out/server-main.js").exists()) throw IOException("Engine validation failed: out/server-main.js missing")
        if (!tmp.renameTo(paths.inRootfs(Config.ENGINE_DIR))) throw IOException("Could not move engine into place")
        archive.delete()
        // The engine ships the exact Node.js its native modules (node-pty etc.) were built for: no second Node install.
        val out = StringBuilder()
        val code = proot.run("${Config.ENGINE_DIR}/node --version", log) { out.append(it) }
        if (code != 0 || !out.toString().trim().startsWith("v"))
            throw IOException("Bundled Node.js failed to run (exit $code): ${out.toString().trim()}")
    }
}

object Fmt {
    fun bytes(b: Long): String = when {
        b >= 1L shl 30 -> String.format(java.util.Locale.US, "%.2f GB", b / 1073741824.0)
        b >= 1L shl 20 -> String.format(java.util.Locale.US, "%.1f MB", b / 1048576.0)
        else -> String.format(java.util.Locale.US, "%d KB", b / 1024)
    }
    fun speed(bps: Long): String = if (bps >= 1L shl 20) String.format(java.util.Locale.US, "%.1f MB/s", bps / 1048576.0) else "${bps / 1024} KB/s"
    fun eta(s: Long): String = when {
        s < 5 -> "a few seconds left"
        s < 60 -> "about $s s left"
        s < 3600 -> "about ${s / 60} min ${s % 60} s left"
        else -> "about ${s / 3600} h ${(s % 3600) / 60} min left"
    }
}
