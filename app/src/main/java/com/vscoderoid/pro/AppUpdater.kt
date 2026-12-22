package com.vscoderoid.pro

import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Update of the VScoderoid Pro APP itself (separate from toolchain packages and from the engine).
 * Source: this project's official GitHub releases. Nothing is installed without (1) a published SHA-256 that matches the download,
 * (2) the same package name, a higher version and the SAME signing certificate as the installed app, and (3) the user's tap in
 * Android's own installer. Offline or any network error = silently nothing (no notice, no error). User data is not touched:
 * Android keeps /data/data of an app that is updated in place with the same signature.
 */
object AppUpdater {
    private const val API = "https://api.github.com/repos/Amixuai/VScoderoid-beta/releases?per_page=20"
    private const val PREFS = "app_update"
    private const val CHANNEL = "app_update"
    private const val MIN_GAP_MS = 6L * 3600_000L

    data class Info(val tag: String, val code: Int, val notes: String, val apkUrl: String, val apkName: String, val sha256: String?, val size: Long)

    fun currentCode(ctx: Context): Int =
        PackageInfoCompat.getLongVersionCode(ctx.packageManager.getPackageInfo(ctx.packageName, 0)).toInt()

    /** Newest stable release with an APK. null when offline, nothing found or anything looks wrong. Never throws. */
    fun fetchLatest(): Info? = try {
        val arr = JSONArray(Downloader.fetchText(API))
        var best: Info? = null
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i)
            if (r.optBoolean("draft") || r.optBoolean("prerelease")) continue
            val tag = r.optString("tag_name")
            val m = Regex("^v\\d+\\.\\d+\\.(\\d+)$").find(tag) ?: continue
            val code = m.groupValues[1].toInt()
            val assets = r.optJSONArray("assets") ?: continue
            var apk: JSONObject? = null; var sumUrl: String? = null
            for (j in 0 until assets.length()) {
                val a = assets.getJSONObject(j); val n = a.optString("name")
                if (n.endsWith(".apk")) apk = a
                if (n.endsWith(".apk.sha256")) sumUrl = a.optString("browser_download_url")
            }
            if (apk == null) continue
            var sha = apk.optString("digest").removePrefix("sha256:").takeIf { it.length == 64 }
            if (sha == null && sumUrl != null) sha = try { Downloader.fetchText(sumUrl).trim().split(Regex("\\s+"))[0].takeIf { it.length == 64 } } catch (_: Exception) { null }
            if (best == null || code > best.code)
                best = Info(tag, code, r.optString("body").take(1500), apk.optString("browser_download_url"), apk.optString("name"), sha, apk.optLong("size"))
        }
        best
    } catch (_: Exception) { null }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Looks for a newer release (at most every 6 h unless [force]) and remembers it. Returns it only if newer than the installed app. */
    fun check(ctx: Context, force: Boolean = false): Info? {
        val p = prefs(ctx); val now = System.currentTimeMillis()
        if (!force && now - p.getLong("checkedAt", 0) < MIN_GAP_MS) return stored(ctx)
        val info = fetchLatest() ?: return stored(ctx)           // offline: keep what was known, say nothing new
        p.edit().putLong("checkedAt", now).putString("tag", info.tag).putInt("code", info.code).putString("notes", info.notes)
            .putString("url", info.apkUrl).putString("name", info.apkName).putString("sha", info.sha256).putLong("size", info.size).apply()
        return stored(ctx)
    }

    fun stored(ctx: Context): Info? {
        val p = prefs(ctx); val code = p.getInt("code", 0)
        if (code <= currentCode(ctx)) return null
        return Info(p.getString("tag", "") ?: "", code, p.getString("notes", "") ?: "", p.getString("url", "") ?: "",
            p.getString("name", "update.apk") ?: "update.apk", p.getString("sha", null), p.getLong("size", 0))
    }

    /** Called by the background worker: a notification once per new version. */
    fun notifyIfNew(ctx: Context) {
        val info = check(ctx, true) ?: return
        val p = prefs(ctx)
        if (p.getInt("notified", 0) >= info.code) return
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_DEFAULT))
        val open = Intent(ctx, MainActivity::class.java).putExtra("app_update", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(ctx, 77, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        nm.notify(77, NotificationCompat.Builder(ctx, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Update App").setContentText("VScoderoid Pro ${info.tag} is available").setContentIntent(pi).setAutoCancel(true).build())
        p.edit().putInt("notified", info.code).apply()
    }

    /** Shows the update dialog (release notes, Download & install / Later) if a newer verified-source release is known. */
    fun showDialog(act: Activity, info: Info) {
        val notes = info.notes.ifBlank { "No release notes." }
        AlertDialog.Builder(act).setTitle("Update App: ${info.tag}")
            .setMessage(notes + "\n\nYour projects, settings, extensions and installed tools are kept.")
            .setPositiveButton("Download & install") { _, _ -> download(act, info) }
            .setNegativeButton("Later", null).show()
    }

    private fun sha256(f: File): String { val d = MessageDigest.getInstance("SHA-256"); f.inputStream().use { s -> val b = ByteArray(65536); while (true) { val n = s.read(b); if (n < 0) break; d.update(b, 0, n) } }; return d.digest().joinToString("") { "%02x".format(it) } }

    private fun signers(pi: android.content.pm.PackageInfo?): Set<String> {
        val si = pi?.signingInfo ?: return emptySet()
        val arr = if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
        return arr.map { s -> MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
    }

    /** Throws with a clear reason when the file must not be installed. */
    fun verify(ctx: Context, apk: File, info: Info) {
        val sha = info.sha256 ?: throw IllegalStateException("The release publishes no checksum, so it is not installed.")
        if (!sha256(apk).equals(sha, true)) throw IllegalStateException("Checksum mismatch: the file is corrupted or was changed.")
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val got = ctx.packageManager.getPackageArchiveInfo(apk.path, flags) ?: throw IllegalStateException("The downloaded file is not a valid APK.")
        if (got.packageName != ctx.packageName) throw IllegalStateException("Wrong package: ${got.packageName}")
        if (PackageInfoCompat.getLongVersionCode(got) <= currentCode(ctx)) throw IllegalStateException("The file is not newer than the installed app.")
        val mine = signers(ctx.packageManager.getPackageInfo(ctx.packageName, flags)); val theirs = signers(got)
        if (mine.isEmpty() || theirs.isEmpty() || mine.intersect(theirs).isEmpty()) throw IllegalStateException("Signature differs from the installed app. Not installed.")
    }

    private fun download(act: Activity, info: Info) {
        if (!act.packageManager.canRequestPackageInstalls()) {
            act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${act.packageName}")))
            android.widget.Toast.makeText(act, "Allow installing from VScoderoid Pro, then tap Update App again.", android.widget.Toast.LENGTH_LONG).show(); return
        }
        val dlg = AlertDialog.Builder(act).setTitle("Downloading ${info.tag}").setMessage("0%").setCancelable(false).show()
        Thread {
            val dir = File(act.filesDir, "app-update").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
            val out = File(dir, info.apkName)
            try {
                if (info.sha256 == null) throw IllegalStateException("The release publishes no checksum, so it is not installed.")
                Downloader.download(info.apkUrl, out, info.sha256) { d, t -> if (t > 0) act.runOnUiThread { dlg.setMessage("${d * 100 / t}%") } }
                act.runOnUiThread { dlg.setMessage("Verifying...") }
                verify(act, out, info)
                act.runOnUiThread {
                    dlg.dismiss()
                    val uri = FileProvider.getUriForFile(act, "${act.packageName}.fileprovider", out)
                    act.startActivity(Intent(Intent.ACTION_INSTALL_PACKAGE).setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true))
                }
            } catch (e: Exception) {
                out.delete()
                act.runOnUiThread { dlg.dismiss(); AlertDialog.Builder(act).setTitle("Update not installed").setMessage(e.message ?: "Download failed. Check the internet connection.").setPositiveButton("OK", null).show() }
            }
        }.start()
    }
}
