package com.vscoderoid.pro

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Read-only audit of the managed engine parts. It NEVER replaces anything: the result is written to
 * /root/.vscoderoid/engine-audit.json (and a line to update-worker.log) so it can be inspected; the engine only changes with
 * a new app release or with the user's explicit action. Debian packages are updated per tool in the Toolchain.
 */
object EngineAudit {
    fun run(ctx: Context, paths: Paths) {
        val out = JSONObject()
        fun file(p: String) = try { paths.inRootfs(p).readText().trim() } catch (_: Exception) { null }
        out.put("checkedAt", System.currentTimeMillis())
        out.put("debian", file("/etc/debian_version") ?: JSONObject.NULL)
        out.put("box64", file("/root/.vscoderoid/box64.status") ?: "not set up")
        val bundled = try { JSONObject(ctx.assets.open("engine.json").bufferedReader().use { it.readText() }).optString("version") } catch (_: Exception) { "" }
        out.put("engineInApp", bundled.ifBlank { "unknown" })
        out.put("engineInstalled", file("/root/.vscoderoid/engine.json")?.let { try { JSONObject(it).optString("version") } catch (_: Exception) { it.take(60) } } ?: "unknown")
        // newest official engine / rootfs releases (only information; nothing is downloaded)
        try {
            val arr = JSONArray(Downloader.fetchText("https://api.github.com/repos/Amixuai/VScoderoid-beta/releases?per_page=30"))
            var engine: String? = null; var rootfs: String? = null
            for (i in 0 until arr.length()) { val t = arr.getJSONObject(i).optString("tag_name"); if (engine == null && t.startsWith("engine-")) engine = t; if (rootfs == null && t.startsWith("rootfs-")) rootfs = t }
            out.put("engineLatest", engine ?: "none published"); out.put("rootfsLatest", rootfs ?: "none published")
            out.put("engineUpdateAvailable", engine != null && bundled.isNotBlank() && engine != bundled)
        } catch (_: Exception) { out.put("engineLatest", "offline"); }
        out.put("policy", "audit only: engine and Debian are never replaced automatically; engine changes ship with an app release")
        try { val f = paths.inRootfs("/root/.vscoderoid/engine-audit.json"); f.parentFile?.mkdirs(); f.writeText(out.toString(2)) } catch (_: Exception) {}
    }
}
