package com.vscoderoid.pro

import android.system.Os
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import org.apache.commons.compress.utils.CountingInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files

/** Extracts .tar.xz keeping symlinks and permissions (needed for a Debian rootfs). */
object TarExtractor {
    fun extract(archive: File, dest: File, strip: Int = 0, onProgress: (Float) -> Unit = {}) {
        dest.mkdirs()
        val base = dest.toPath().toAbsolutePath().normalize()
        val total = archive.length().toFloat().coerceAtLeast(1f)
        val counting = CountingInputStream(BufferedInputStream(FileInputStream(archive), 1 shl 16))
        var lastReported = 0f

        fun rel(n: String) = n.split('/').filter { it.isNotEmpty() && it != "." }.drop(strip).joinToString("/")
        fun chmod(f: File, mode: Int) { try { Os.chmod(f.path, mode and 0xFFF) } catch (_: Exception) {} }

        TarArchiveInputStream(XZCompressorInputStream(counting)).use { tar ->
            var e = tar.nextEntry
            while (e != null) {
                val name = rel(e.name)
                if (name.isNotEmpty()) {
                    val target = base.resolve(name).normalize()
                    if (!target.startsWith(base)) throw IOException("Unsafe path in archive: ${e.name}")
                    val f = target.toFile()
                    when {
                        e.isDirectory -> { f.mkdirs(); chmod(f, e.mode or 0x1C0) }
                        e.isSymbolicLink -> {
                            f.parentFile?.mkdirs()
                            Files.deleteIfExists(f.toPath())
                            Os.symlink(e.linkName, f.path)
                        }
                        e.isLink -> {
                            val src = base.resolve(rel(e.linkName)).normalize().toFile()
                            f.parentFile?.mkdirs()
                            Files.deleteIfExists(f.toPath())
                            src.copyTo(f)
                        }
                        e.isFile -> {
                            f.parentFile?.mkdirs()
                            Files.deleteIfExists(f.toPath())
                            FileOutputStream(f).use { out -> tar.copyTo(out) }
                            chmod(f, e.mode or 0x180)
                        }
                        else -> { /* device nodes / fifos are skipped; proot binds /dev */ }
                    }
                }
                val frac = counting.bytesRead / total
                if (frac - lastReported >= 0.002f) { lastReported = frac; onProgress(frac) }
                e = tar.nextEntry
            }
        }
        onProgress(1f)
    }
}
