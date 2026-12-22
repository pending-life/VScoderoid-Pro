package com.vscoderoid.pro

import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

object FileUtil {
    /** Deletes a tree WITHOUT following symlinks (rootfs contains absolute symlinks). */
    fun deleteTree(f: File) {
        val p = f.toPath()
        if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS)) return
        Files.walkFileTree(p, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file); return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                Files.delete(dir); return FileVisitResult.CONTINUE
            }
        })
    }

    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { ins ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = ins.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}

class Logger(private val file: File) {
    @Synchronized
    fun i(msg: String) {
        try {
            if (file.length() > 2_000_000) file.writeText("")
            file.appendText("${System.currentTimeMillis()} $msg\n")
        } catch (_: Exception) {}
        Log.i("VSCoderoid", msg)
    }
}

object Net {
    /** True when the device has a network that claims internet access (does not prove that a server is reachable). */
    fun online(ctx: android.content.Context): Boolean = try {
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
        val c = cm.getNetworkCapabilities(cm.activeNetwork)
        c != null && c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    } catch (_: Exception) { true }
}

/** Writes every uncaught exception (any thread) with its stack trace to logs/crash.log before Android ends the process. */
object CrashLog {
    fun write(dir: java.io.File, thread: String, e: Throwable) {
        dir.mkdirs()
        java.io.File(dir, "crash.log").appendText("=== ${java.util.Date()} thread=$thread\n${e.stackTraceToString()}\n")
    }
    @Volatile private var installed = false
    fun install(dir: java.io.File) {
        if (installed) return
        installed = true
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try { write(dir, t.name, e) } catch (_: Exception) {}
            prev?.uncaughtException(t, e)
        }
    }
}
