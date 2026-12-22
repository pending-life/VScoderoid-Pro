package com.vscoderoid.pro

import android.net.Uri
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Tiny static file server for HTML preview, running natively in the Android app (not inside PRoot).
 * Loopback only, requires a random per-run token (query pt=... once, then a cookie), serves only inside the workspace,
 * and injects a small live-reload script into HTML pages. Used when a dev server such as Live Server is unreachable.
 */
class PreviewServer(private val root: () -> File, private val log: Logger) {

    companion object {
        @Volatile var token: String = ""
        private const val COOKIE = "vsc_pt"
        private val MIME = mapOf(
            "html" to "text/html; charset=utf-8", "htm" to "text/html; charset=utf-8",
            "css" to "text/css; charset=utf-8", "js" to "text/javascript; charset=utf-8", "mjs" to "text/javascript; charset=utf-8",
            "json" to "application/json; charset=utf-8", "txt" to "text/plain; charset=utf-8", "md" to "text/plain; charset=utf-8",
            "svg" to "image/svg+xml", "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "gif" to "image/gif",
            "webp" to "image/webp", "ico" to "image/x-icon", "wasm" to "application/wasm", "woff" to "font/woff", "woff2" to "font/woff2",
            "ttf" to "font/ttf", "mp4" to "video/mp4", "webm" to "video/webm", "mp3" to "audio/mpeg", "pdf" to "application/pdf", "xml" to "application/xml"
        )
        private const val RELOAD_JS = "<script>(function(){var l=null;setInterval(function(){fetch('/__lr',{cache:'no-store'})" +
            ".then(function(r){return r.text()}).then(function(t){if(l!==null&&t!==l)location.reload();l=t})" +
            ".catch(function(){})},1000)})()</script>"
    }

    @Volatile private var running = false
    private var server: ServerSocket? = null

    @Synchronized
    fun start(): Boolean {
        if (running) return true
        return try {
            val b = ByteArray(16); SecureRandom().nextBytes(b)
            token = b.joinToString("") { "%02x".format(it) }
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), Config.PREVIEW_PORT), 32)
            server = ss; running = true
            Thread({
                while (running) {
                    try { val s = ss.accept(); Thread { handle(s) }.start() } catch (_: Exception) { if (!running) break }
                }
            }, "preview-accept").start()
            log.i("preview server on 127.0.0.1:${Config.PREVIEW_PORT}")
            true
        } catch (e: Exception) { log.i("preview server failed: ${e.message}"); false }
    }

    @Synchronized
    fun stop() { running = false; try { server?.close() } catch (_: Exception) {}; server = null }

    private fun readLine(inp: InputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 8192) {
            val c = inp.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
        }
        return null
    }

    private fun eq(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    private fun handle(s: Socket) {
        try {
            s.soTimeout = 10_000
            s.use {
                val inp = BufferedInputStream(s.getInputStream())
                val out = s.getOutputStream()
                val reqLine = readLine(inp) ?: return
                val headers = HashMap<String, String>()
                while (true) {
                    val l = readLine(inp) ?: break
                    if (l.isEmpty()) break
                    val i = l.indexOf(':')
                    if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
                }
                val parts = reqLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0]; val target = parts[1]
                if (method != "GET" && method != "HEAD") { send(out, 405, "text/plain", "Method not allowed".toByteArray(), true, null); return }

                val q = target.indexOf('?')
                val rawPath = if (q >= 0) target.substring(0, q) else target
                val query = if (q >= 0) target.substring(q + 1) else ""
                val qTok = query.split('&').firstOrNull { it.startsWith("pt=") }?.substring(3)
                val cookieOk = headers["cookie"]?.split(';')?.any { it.trim() == "$COOKIE=$token" } == true
                val queryOk = qTok != null && token.isNotEmpty() && eq(qTok, token)
                if (!cookieOk && !queryOk) { send(out, 403, "text/plain", "Forbidden".toByteArray(), method == "HEAD", null); return }
                val setCookie = if (queryOk && !cookieOk) "$COOKIE=$token; Path=/; HttpOnly; SameSite=Strict" else null

                val path = Uri.decode(rawPath)
                if (path == "/__lr") { send(out, 200, "text/plain", latestMtime(root()).toString().toByteArray(), method == "HEAD", setCookie); return }

                val base = root().canonicalFile
                var f = File(base, path.trimStart('/')).canonicalFile
                val inside = f.path == base.path || f.path.startsWith(base.path + File.separator)
                val hidden = path.split('/').any { it.startsWith(".") && it.length > 1 }
                if (!inside || hidden) { send(out, 404, "text/plain", "Not found".toByteArray(), method == "HEAD", setCookie); return }
                if (f.isDirectory) f = File(f, "index.html")
                if (!f.isFile) { send(out, 404, "text/plain", "Not found: $path".toByteArray(), method == "HEAD", setCookie); return }

                val mime = MIME[f.extension.lowercase()] ?: "application/octet-stream"
                if (mime.startsWith("text/html")) {
                    var html = f.readText()
                    val i = html.lastIndexOf("</body>", ignoreCase = true)
                    html = if (i >= 0) html.substring(0, i) + RELOAD_JS + html.substring(i) else html + RELOAD_JS
                    send(out, 200, mime, html.toByteArray(), method == "HEAD", setCookie)
                } else {
                    sendFile(out, f, mime, method == "HEAD", setCookie)
                }
            }
        } catch (_: Exception) {}
    }

    private fun latestMtime(dir: File): Long {
        var latest = 0L; var seen = 0
        val stack = ArrayDeque<File>(); stack.add(dir)
        while (stack.isNotEmpty() && seen < 3000) {
            val d = stack.removeLast()
            for (c in d.listFiles().orEmpty()) {
                if (c.name.startsWith(".") || c.name == "node_modules") continue
                seen++
                if (c.isDirectory) stack.add(c) else if (c.lastModified() > latest) latest = c.lastModified()
            }
        }
        return latest
    }

    private fun head(out: OutputStream, code: Int, mime: String, len: Long, cookie: String?) {
        val reason = when (code) { 200 -> "OK"; 403 -> "Forbidden"; 404 -> "Not Found"; else -> "Error" }
        val sb = StringBuilder("HTTP/1.1 $code $reason\r\nContent-Type: $mime\r\nContent-Length: $len\r\n")
        sb.append("Cache-Control: no-store\r\nConnection: close\r\n")
        if (cookie != null) sb.append("Set-Cookie: $cookie\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray())
    }

    private fun send(out: OutputStream, code: Int, mime: String, body: ByteArray, headOnly: Boolean, cookie: String?) {
        head(out, code, mime, body.size.toLong(), cookie)
        if (!headOnly) out.write(body)
        out.flush()
    }

    private fun sendFile(out: OutputStream, f: File, mime: String, headOnly: Boolean, cookie: String?) {
        head(out, 200, mime, f.length(), cookie)
        if (!headOnly) FileInputStream(f).use { it.copyTo(out) }
        out.flush()
    }
}
