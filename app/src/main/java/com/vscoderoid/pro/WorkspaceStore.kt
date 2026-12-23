package com.vscoderoid.pro

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import java.io.File

/**
 * The folder that appears as /workspace in the IDE.
 *  - Default (All-files access granted): /storage/emulated/0/.Vscoderoid-Pro with a .nomedia file. The app recreates both if the user deletes them.
 *  - Before that permission exists (it is only requested at the first "Open Folder"): a private folder inside the app, so setup and the IDE work without it.
 *  - "In the app's storage" folders live in filesDir/projects. The Debian system and the engine are in filesDir/debian and are never offered.
 */
enum class WorkspaceAccessMode { SAF, FSA }

class WorkspaceStore(private val ctx: Context) {
    private val prefs = ctx.getSharedPreferences("workspace", Context.MODE_PRIVATE)
    private val modePrefs = ctx.getSharedPreferences("workspace_mode", Context.MODE_PRIVATE)
    private val saf = SafWorkspaceBridge(ctx)

    fun hasAccessMode(): Boolean = modePrefs.contains("mode")
    fun accessMode(): WorkspaceAccessMode? = modePrefs.getString("mode", null)?.let {
        runCatching { WorkspaceAccessMode.valueOf(it) }.getOrNull()
    }
    fun setAccessMode(mode: WorkspaceAccessMode) {
        if (mode == WorkspaceAccessMode.FSA && !hasAllFiles())
            throw SecurityException("Full Storage Access requires All Files Access permission")
        modePrefs.edit().putString("mode", mode.name).commit()
    }
    fun selectedSafUri(): Uri? = saf.selectedUri()
    fun directPathForSelectedSaf(): String? = selectedSafUri()?.let { uriToPath(it) }
    fun savedDirectPath(): String? = prefs.getString("direct_path", null)
        ?: prefs.getString("path", null)?.takeUnless { it.startsWith(File(ctx.filesDir, "saf-workspaces").path) }

    fun selectSafWorkspace(uri: Uri): File = saf.select(uri)
    fun ensureSafWorkspace(): File? = saf.selectedUri()?.let { runCatching { saf.select(it) }.getOrNull() }
    fun syncSafWorkspace(force: Boolean = false) {
        if (accessMode() == WorkspaceAccessMode.SAF) runCatching { saf.sync(force) }
    }
    fun hasSafWorkspace(): Boolean = saf.selectedUri() != null
    fun clearSafWorkspace() { saf.clearSelection() }

    /** The old location (internal private storage). Never deleted by the app; its projects are only COPIED to the new place. */
    private val oldProjects = File(ctx.filesDir, "projects")

    /**
     * "In the app's storage" = the app-specific EXTERNAL storage: /storage/emulated/0/Android/data/<package>/files/projects.
     * Taken from the Android API (never hard-coded). null when that storage is not available (e.g. media not mounted).
     * The Debian system, Box64, the engine and the downloads stay in filesDir (internal) and are never offered here.
     */
    val appProjects: File get() = (ctx.getExternalFilesDir(null) ?: error("The app's storage is not available on this device right now"))
        .let { File(it, "projects") }
    fun appStorageAvailable() = ctx.getExternalFilesDir(null) != null
    private val privateDefault get() = File(if (appStorageAvailable()) appProjects else oldProjects, "Workspace")

    fun hasAllFiles() = Environment.isExternalStorageManager()
    /** True for shared storage that needs All-files access. The app's own external folder (Android/data/<package>) does not. */
    private fun isPublic(p: String): Boolean {
        val own = ctx.getExternalFilesDir(null)?.path
        if (own != null && p.startsWith(own)) return false
        return p.startsWith("/storage/") || p.startsWith("/sdcard")
    }

    var path: String
        get() {
            return when (accessMode()) {
                WorkspaceAccessMode.SAF -> saf.currentMirror()?.absolutePath ?: privateDefault.path
                WorkspaceAccessMode.FSA -> {
                    check(hasAllFiles()) { "Full Storage Access is not available. Grant All Files Access or choose SAF." }
                    var saved = savedDirectPath()
                    // Migrate old private project paths without ever treating a SAF mirror as a direct workspace.
                    if (saved != null && appStorageAvailable() && prefs.getBoolean("migrated", false) && saved.startsWith(oldProjects.path + "/")) {
                        val moved = File(appProjects, saved.removePrefix(oldProjects.path + "/"))
                        if (moved.isDirectory) { saved = moved.path; prefs.edit().putString("direct_path", saved).apply() }
                    }
                    saved?.takeIf { !it.startsWith(File(ctx.filesDir, "saf-workspaces").path) }
                        ?: Config.DEFAULT_WORKSPACE
                }
                null -> if (hasAllFiles()) Config.DEFAULT_WORKSPACE else privateDefault.path
            }
        }
        set(v) {
            if (accessMode() == WorkspaceAccessMode.SAF) {
                // SAF paths are derived from the selected tree URI; do not overwrite the direct path.
                prefs.edit().putString("saf_last_mirror", v).apply()
            } else {
                prefs.edit().putString("path", v).putString("direct_path", v).apply()
            }
        }

    val isDefaultPublic get() = path == Config.DEFAULT_WORKSPACE

    /** Creates the folder (and for the public default also its .nomedia file) when missing. Cheap; safe to call every few seconds. */
    fun ensure(): Result<File> = runCatching {
        val dir = File(path)
        if (!dir.isDirectory && !dir.mkdirs()) error("Cannot create workspace folder: ${dir.path}")
        if (dir.path == Config.DEFAULT_WORKSPACE) ensureDefaultPublic()
        dir
    }

    /** The public default folder + .nomedia, independent of which workspace is open (so it is always there once access exists). */
    fun ensureDefaultPublic() {
        if (!hasAllFiles() || accessMode() == WorkspaceAccessMode.SAF) return
        try {
            val d = File(Config.DEFAULT_WORKSPACE)
            if (!d.isDirectory) d.mkdirs()
            val m = File(d, ".nomedia")                 // marker FILE inside the folder
            if (d.isDirectory && !m.exists()) m.createNewFile()
        } catch (_: Exception) {}
    }

    /**
     * Copies projects from filesDir/projects into the new location, once. Existing folders at the new place are never overwritten,
     * the copy is verified (file count and size) and the old files are LEFT in place: deleting them needs the user's permission.
     */
    fun migrateOldProjects() {
        if (prefs.getBoolean("migrated", false) || !appStorageAvailable()) return
        if (!oldProjects.isDirectory) { prefs.edit().putBoolean("migrated", true).apply(); return }
        val dst = appProjects; dst.mkdirs()
        var ok = true
        for (d in oldProjects.listFiles().orEmpty()) {
            val target = File(dst, d.name)
            if (target.exists()) continue                          // never overwrite what is already there
            try {
                d.copyRecursively(target, overwrite = false)
                if (!sameTree(d, target)) { target.deleteRecursively(); ok = false }
            } catch (_: Exception) { try { target.deleteRecursively() } catch (_: Exception) {}; ok = false }
        }
        if (ok) prefs.edit().putBoolean("migrated", true).apply()
    }
    private fun sameTree(a: File, b: File): Boolean {
        fun stat(f: File): Pair<Int, Long> { var n = 0; var sz = 0L; f.walkTopDown().filter { it.isFile }.forEach { n++; sz += it.length() }; return n to sz }
        return stat(a) == stat(b)
    }

    fun privateFolders(): List<File> {
        appProjects.mkdirs()
        privateDefault.mkdirs()
        return appProjects.listFiles(java.io.FileFilter { f -> f.isDirectory && !f.name.startsWith(".") }).orEmpty().toList().sortedBy { it.name.lowercase() }
    }

    fun renamePrivateFolder(dir: File, newName: String): Result<File> = runCatching {
        val n = newName.trim()
        require(n.isNotEmpty() && n.length <= 64 && Regex("[\\p{L}\\p{N} ._-]+").matches(n) && !n.startsWith(".")) { "Use letters, digits, space . _ - only" }
        require(dir.parentFile?.path == appProjects.path) { "Only folders in the app's storage can be renamed" }
        val t = File(appProjects, n)
        require(!t.exists()) { "A folder with this name already exists" }
        if (!dir.renameTo(t)) error("Could not rename the folder")
        if (path == dir.path) path = t.path
        t
    }

    fun deletePrivateFolder(dir: File): Result<Unit> = runCatching {
        require(dir.parentFile?.path == appProjects.path) { "Only folders in the app's storage can be deleted" }
        require(path != dir.path && !path.startsWith(dir.path + "/")) { "This folder is open. Open another folder first." }
        if (!dir.deleteRecursively()) error("Could not delete everything in the folder")
    }

    fun newPrivateFolder(name: String): Result<File> = runCatching {
        val n = name.trim()
        require(n.isNotEmpty() && n.length <= 64 && Regex("[\\p{L}\\p{N} ._-]+").matches(n) && !n.startsWith(".")) { "Use letters, digits, space . _ - only" }
        val f = File(appProjects, n)
        if (!f.isDirectory && !f.mkdirs()) error("Cannot create folder")
        f
    }

    companion object {
        /** SAF tree URI -> real path (needs All-files access). Handles the external-storage and Downloads providers. */
        fun uriToPath(uri: Uri): String? {
            val id = try { DocumentsContract.getTreeDocumentId(uri) } catch (_: Exception) { return null }
            val full: String = when (uri.authority) {
                "com.android.externalstorage.documents" -> {
                    val parts = id.split(":", limit = 2)
                    val vol = parts[0]; val rel = parts.getOrElse(1) { "" }
                    val base = if (vol == "primary") "/storage/emulated/0" else "/storage/$vol"
                    if (rel.isEmpty()) base else "$base/$rel"
                }
                "com.android.providers.downloads.documents" -> when {
                    id.startsWith("raw:") -> id.removePrefix("raw:")
                    id == "downloads" -> "/storage/emulated/0/Download"
                    else -> return null
                }
                else -> return null
            }
            return if (File(full).isDirectory) full else null
        }
    }
}
