package com.vscoderoid.pro

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Downloads that survive a bad network.
 *  - Bytes are only ever APPENDED to "<name>.part" and only the bytes that really arrived are counted, so a slow or dropped
 *    connection can never leave garbage in the file.
 *  - Any network error (timeout, reset, no route, connection closed early) is not a failure: the download waits for the network
 *    and continues from the exact byte where it stopped (HTTP Range + If-Range), also after the app was closed and reopened.
 *  - A slow connection just keeps going; only a connection that delivers nothing at all for [READ_TIMEOUT_MS] is re-opened.
 *  - The finished file is accepted only when its SHA-256 matches. A mismatch deletes the part file and starts clean (max 3 times).
 */
object Downloader {
    private const val CONNECT_TIMEOUT_MS = 20_000
    private const val READ_TIMEOUT_MS = 45_000

    class Cancelled : IOException("Cancelled")

    /** Set by the app: "is there a network at all?" (ConnectivityManager). Default: assume yes and let the connection attempt decide. */
    @Volatile var online: () -> Boolean = { true }

    data class Stat(
        val done: Long, val total: Long,
        val bytesPerSec: Long,           // smoothed over the last few seconds
        val etaSec: Long,                // -1 when unknown
        val waitingForNetwork: Boolean
    )

    private fun pause(ms: Long, cancelled: () -> Boolean) {
        var left = ms
        while (left > 0) {
            if (cancelled()) throw Cancelled()
            val s = minOf(left, 250L); Thread.sleep(s); left -= s
        }
    }

    /** Waits until the device reports a network (polling), then returns. Calls [onWait] once per second while waiting. */
    private fun waitForNetwork(cancelled: () -> Boolean, onWait: () -> Unit) {
        while (!online()) { onWait(); pause(1000, cancelled) }
    }

    /** True for errors that will not fix themselves (the file is not there / not allowed). */
    private fun permanent(code: Int) = code in 400..499 && code != 408 && code != 429

    fun fetchText(url: String): String {
        var last: Exception? = null
        repeat(3) { attempt ->
            try {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 20000; c.readTimeout = 30000
                if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode} for $url")
                return c.inputStream.bufferedReader().use { it.readText() }
            } catch (e: Exception) { last = e; Thread.sleep(1000L * (attempt + 1)) }
        }
        throw IOException("Cannot fetch $url: ${last?.message}", last)
    }

    /** Like [fetchText] but never gives up because of the network: waits and retries. Only a definite HTTP 4xx stops it. */
    fun fetchTextPatient(url: String, cancelled: () -> Boolean = { false }, onWait: () -> Unit = {}): String {
        var delay = 1500L
        var notFound = 0
        while (true) {
            if (cancelled()) throw Cancelled()
            waitForNetwork(cancelled, onWait)
            try {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = CONNECT_TIMEOUT_MS; c.readTimeout = READ_TIMEOUT_MS
                c.setRequestProperty("Accept-Encoding", "identity")
                val code = c.responseCode
                if (code in 200..299) return c.inputStream.bufferedReader().use { it.readText() }
                if (permanent(code) && ++notFound >= 3) throw IOException("HTTP $code for $url")
            } catch (e: Cancelled) { throw e
            } catch (e: IOException) { if (e.message?.startsWith("HTTP ") == true) throw e }
            onWait()
            pause(delay, cancelled); delay = minOf(delay * 2, 10_000L)
        }
    }

    /** Old signature (used by the app updater): [onProgress] gets (done, total). */
    fun download(url: String, dest: File, sha: String?, onProgress: (Long, Long) -> Unit) {
        downloadWith(url, dest, sha) { onProgress(it.done, it.total) }
    }

    fun downloadWith(
        url: String, dest: File, sha: String?,
        cancelled: () -> Boolean = { false },
        onStat: (Stat) -> Unit
    ) {
        if (dest.exists() && sha != null && FileUtil.sha256(dest).equals(sha, true)) return
        val part = File(dest.path + ".part")
        val meta = File(dest.path + ".part.etag")
        val meter = Meter()
        var delay = 1500L
        var shaFailures = 0
        var httpFailures = 0
        var total = -1L
        fun emit(waiting: Boolean) {
            val done = if (part.exists()) part.length() else 0L
            onStat(meter.stat(done, total, waiting))
        }

        while (true) {
            if (cancelled()) throw Cancelled()
            waitForNetwork(cancelled) { emit(true) }
            var finished = false
            try {
                val r = fetchInto(url, part, meta, meter, cancelled) { d, t -> total = t; onStat(meter.stat(d, t, false)) }
                total = if (r.total > 0) r.total else total
                finished = r.complete
                httpFailures = 0; delay = 1500L
            } catch (e: Cancelled) { throw e
            } catch (e: HttpFail) {
                if (permanent(e.code) && ++httpFailures >= 3) throw IOException("HTTP ${e.code} for $url")
                if (!permanent(e.code) && ++httpFailures >= 40) throw IOException("HTTP ${e.code} for $url (server keeps failing)")
            } catch (e: IOException) {
                // Network trouble of any kind: not an error. The next round continues from part.length().
            }
            if (!finished) {
                emit(true)
                pause(delay, cancelled); delay = minOf(delay * 2, 10_000L)
                continue
            }
            if (sha != null) {
                val got = FileUtil.sha256(part)
                if (!got.equals(sha, true)) {
                    part.delete(); meta.delete()
                    if (++shaFailures >= 3) throw IOException("Checksum mismatch for ${dest.name}: expected $sha, got $got")
                    continue
                }
            }
            if (dest.exists()) dest.delete()
            if (!part.renameTo(dest)) throw IOException("Could not finalize ${dest.name}")
            meta.delete()
            onStat(Stat(dest.length(), dest.length(), 0, 0, false))
            return
        }
    }

    private class HttpFail(val code: Int) : IOException("HTTP $code")
    private class Result(val complete: Boolean, val total: Long)

    /** One connection. Returns complete=true only when every byte of the file is in the part file. */
    private fun fetchInto(
        url: String, part: File, meta: File, meter: Meter, cancelled: () -> Boolean,
        onBytes: (Long, Long) -> Unit
    ): Result {
        val existing = if (part.exists()) part.length() else 0L
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = CONNECT_TIMEOUT_MS; c.readTimeout = READ_TIMEOUT_MS; c.instanceFollowRedirects = true
            c.setRequestProperty("Accept-Encoding", "identity")      // byte offsets must match the real file, not a gzip stream
            if (existing > 0) {
                c.setRequestProperty("Range", "bytes=$existing-")
                val tag = try { meta.readText().trim() } catch (_: Exception) { "" }
                if (tag.isNotEmpty()) c.setRequestProperty("If-Range", tag)   // file changed on the server -> full 200, we restart cleanly
            }
            c.connect()
            val code = c.responseCode
            if (code == 416) {                       // our offset is at/after the end
                val size = c.getHeaderField("Content-Range")?.substringAfter("/", "")?.toLongOrNull() ?: -1L
                if (size == existing) return Result(true, size)
                part.delete(); meta.delete()         // part is longer than the file: start over
                return Result(false, size)
            }
            if (code !in 200..299) throw HttpFail(code)

            var append = false
            var base = 0L
            var total = -1L
            if (code == 206) {
                // "bytes START-END/TOTAL": START must be exactly what we have, otherwise the bytes would be misplaced
                val cr = c.getHeaderField("Content-Range") ?: ""
                val start = cr.substringAfter("bytes ", "").substringBefore("-").trim().toLongOrNull()
                total = cr.substringAfter("/", "").trim().toLongOrNull() ?: -1L
                if (start != existing) { part.delete(); meta.delete(); return Result(false, total) }
                append = true; base = existing
            } else {
                val len = c.contentLengthLong
                total = if (len > 0) len else -1L
                if (existing > 0) { part.delete() }   // server ignored Range (or file changed): the whole file comes again
            }
            if (!append) {
                val tag = c.getHeaderField("ETag") ?: ""
                try { if (tag.isNotEmpty() && !tag.startsWith("W/")) meta.writeText(tag) else meta.delete() } catch (_: Exception) {}
            }

            var done = base
            meter.reset(done)
            onBytes(done, total)
            FileOutputStream(part, append).use { out ->
                c.inputStream.use { ins ->
                    val buf = ByteArray(1 shl 16)
                    var lastEmit = 0L
                    try {
                        while (true) {
                            if (cancelled()) throw Cancelled()
                            val n = ins.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n); done += n
                            meter.add(done)
                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 200) { lastEmit = now; onBytes(done, total) }
                        }
                    } finally {
                        try { out.flush(); out.fd.sync() } catch (_: Exception) {}
                    }
                }
            }
            onBytes(done, total)
            // A connection that ends early looks like a normal end for some servers: compare with the announced size.
            return Result(total <= 0 || done >= total, total)
        } finally { c.disconnect() }
    }

    /** Speed over a sliding window of ~6 seconds, so the number is steady and the remaining time does not jump. */
    private class Meter {
        private val t = LongArray(64); private val b = LongArray(64)
        private var n = 0
        @Synchronized fun reset(done: Long) { n = 0; add(done) }
        @Synchronized fun add(done: Long) {
            val now = System.currentTimeMillis()
            if (n > 0 && now - t[(n - 1) % 64] < 250) { b[(n - 1) % 64] = done; return }
            t[n % 64] = now; b[n % 64] = done; n++
        }
        @Synchronized fun stat(done: Long, total: Long, waiting: Boolean): Stat {
            var bps = 0L
            if (!waiting && n >= 2) {
                val now = System.currentTimeMillis()
                val newest = (n - 1) % 64
                var i = n - 1
                var oldest = newest
                while (i > maxOf(0, n - 64)) {
                    val j = (i - 1) % 64
                    if (now - t[j] > 6000) break
                    oldest = j; i--
                }
                val dt = t[newest] - t[oldest]
                if (dt > 400 && now - t[newest] < 4000) bps = ((b[newest] - b[oldest]) * 1000 / dt).coerceAtLeast(0)
            }
            val eta = if (bps > 0 && total > 0 && total >= done) (total - done) / bps else -1L
            return Stat(done, total, bps, eta, waiting)
        }
    }
}
