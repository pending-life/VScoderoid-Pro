package com.vscoderoid.pro

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * SAF adapter for Linux tools that require a normal filesystem path.
 * The mirror is kept under app-private files; the selected SAF tree remains the
 * user-visible source of truth. Sync is change-based, not timestamp-only.
 */
class SafWorkspaceBridge(private val context: Context) {
    private val prefs = context.getSharedPreferences("saf_workspace", Context.MODE_PRIVATE)
    private val mirrorRoot = File(context.filesDir, "saf-workspaces")
    private val stateRoot = File(context.filesDir, "saf-sync-state")

    @Volatile private var lastSyncAt = 0L

    fun selectedUri(): Uri? = prefs.getString("tree_uri", null)?.let {
        runCatching { Uri.parse(it) }.getOrNull()
    }

    private fun key(uri: Uri) = uri.toString().hashCode().toUInt().toString(16)
    fun mirrorFor(uri: Uri): File = File(mirrorRoot, key(uri))
    private fun stateFile(uri: Uri) = File(stateRoot, key(uri) + ".json")

    @Synchronized
    fun select(uri: Uri): File {
        context.contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
        val root = DocumentFile.fromTreeUri(context, uri)
            ?: error("This folder provider is unavailable")
        require(root.isDirectory) { "Selected item is not a folder" }
        val mirror = mirrorFor(uri)
        if (!mirror.exists() && !mirror.mkdirs()) error("Cannot create SAF workspace mirror")
        importMissingTree(root, mirror)
        prefs.edit().putString("tree_uri", uri.toString())
            .putString("mirror", mirror.absolutePath).apply()
        // Establish a baseline without declaring pre-existing differences to be conflicts.
        if (!stateFile(uri).exists()) saveBaseline(uri, root, mirror)
        return mirror
    }

    fun currentMirror(): File? = prefs.getString("mirror", null)?.let(::File)
        ?.takeIf { it.isDirectory && selectedUri() != null }

    fun clearSelection() {
        val uri = selectedUri()
        if (uri != null) runCatching {
            context.contentResolver.releasePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        prefs.edit().clear().apply()
    }

    /** Called by the service guard; throttled so a large project is not walked every 2 seconds. */
    @Synchronized
    fun sync(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastSyncAt < SYNC_INTERVAL_MS) return
        val uri = selectedUri() ?: return
        val local = currentMirror() ?: return
        val root = DocumentFile.fromTreeUri(context, uri) ?: return
        if (!root.isDirectory || !local.isDirectory) return
        // Throttle even failed provider passes; a broken SAF provider must not create a hot loop.
        lastSyncAt = now
        if (!stateFile(uri).exists()) saveBaseline(uri, root, local)
        reconcile(root, local, uri)
    }

    private data class LocalEntry(val file: File, val meta: String)
    private data class RemoteEntry(val file: DocumentFile, val meta: String)

    private fun reconcile(root: DocumentFile, localRoot: File, uri: Uri) {
        val state = readState(uri)
        val locals = linkedMapOf<String, LocalEntry>()
        val remotes = linkedMapOf<String, RemoteEntry>()
        collectLocal(localRoot, localRoot, locals)
        collectRemote(root, "", remotes)
        val all = (locals.keys + remotes.keys + state.keys().asSequence().toList()).toSortedSet()

        for (rel in all) {
            if (rel.startsWith(".saf-conflict-")) continue
            val l = locals[rel]
            val r = remotes[rel]
            val old = state.optJSONObject(rel)
            if (l == null && r == null) { state.remove(rel); continue }

            // A path absent from the baseline is a new file. Copy it once to the other side.
            if (old == null) {
                when {
                    l != null && r == null -> writeRemote(root, rel, l.file)
                    l == null && r != null -> copyRemoteToLocal(r.file, File(localRoot, rel))
                    l != null && r != null -> {
                        val lh = hashLocal(l.file); val rh = hashRemote(r.file)
                        if (lh != rh) {
                            // Existing trees can predate this sync state. Keep both versions safely.
                            preserveRemoteConflict(l.file, r.file)
                            writeRemote(root, rel, l.file)
                        }
                    }
                }
                refreshRecord(state, rel, File(localRoot, rel), findRemote(root, rel), null, true)
                continue
            }

            // If a file disappears on one side, do not infer a deletion from a transient SAF
            // listing/provider failure. Restore the missing copy; explicit deletion journalling
            // is required before propagating destructive deletes.
            if (l == null && r != null) {
                copyRemoteToLocal(r.file, File(localRoot, rel))
                refreshRecord(state, rel, File(localRoot, rel), r.file, old, true)
                continue
            }
            if (l != null && r == null) {
                writeRemote(root, rel, l.file)
                refreshRecord(state, rel, l.file, findRemote(root, rel), old, true)
                continue
            }
            if (l == null || r == null) continue

            val oldLocalMeta = old.optString("lm", "")
            val oldRemoteMeta = old.optString("rm", "")
            val oldLocalHash = old.optString("lh", "")
            val oldRemoteHash = old.optString("rh", "")
            val localHash = if (l.meta == oldLocalMeta) oldLocalHash else hashLocal(l.file)
            val remoteHash = if (r.meta == oldRemoteMeta) oldRemoteHash else hashRemote(r.file)
            val localChanged = localHash.isNotEmpty() && localHash != oldLocalHash
            val remoteChanged = remoteHash.isNotEmpty() && remoteHash != oldRemoteHash

            when {
                localChanged && remoteChanged && localHash != remoteHash -> {
                    // Only a genuine two-sided content change gets a conflict copy. The previous
                    // implementation created one on every polling pass from timestamp skew.
                    preserveRemoteConflict(l.file, r.file)
                    writeRemote(root, rel, l.file)
                }
                localChanged && remoteHash != localHash -> writeRemote(root, rel, l.file)
                remoteChanged && localHash != remoteHash -> copyRemoteToLocal(r.file, l.file)
                // Same content on both sides: just advance the receipt; no copy and no conflict.
            }
            refreshRecord(state, rel, File(localRoot, rel), findRemote(root, rel), old, localChanged || remoteChanged)
        }
        writeState(uri, state)
    }

    private fun collectLocal(root: File, dir: File, out: MutableMap<String, LocalEntry>) {
        dir.listFiles()?.forEach { f ->
            if (f.name == SYNC_STATE_NAME || f.name.startsWith(".saf-conflict-")) return@forEach
            val rel = f.relativeTo(root).invariantSeparatorsPath
            if (f.isDirectory) collectLocal(root, f, out)
            else if (f.isFile) out[rel] = LocalEntry(f, "${f.length()}:${f.lastModified()}")
        }
    }

    private fun collectRemote(dir: DocumentFile, prefix: String, out: MutableMap<String, RemoteEntry>) {
        dir.listFiles().forEach { child ->
            val name = safeName(child.name ?: return@forEach)
            if (name.startsWith(".saf-conflict-") || name == SYNC_STATE_NAME) return@forEach
            val rel = if (prefix.isEmpty()) name else "$prefix/$name"
            if (child.isDirectory) collectRemote(child, rel, out)
            else if (child.isFile) out[rel] = RemoteEntry(child, "${child.length()}:${child.lastModified()}")
        }
    }

    private fun importMissingTree(remote: DocumentFile, local: File) {
        remote.listFiles().forEach { child ->
            val name = safeName(child.name ?: return@forEach)
            if (name.startsWith(".saf-conflict-") || name == SYNC_STATE_NAME) return@forEach
            val target = File(local, name)
            if (child.isDirectory) {
                if (!target.exists()) target.mkdirs()
                if (target.isDirectory) importMissingTree(child, target)
            } else if (child.isFile && !target.exists()) copyRemoteToLocal(child, target)
        }
    }

    private fun saveBaseline(uri: Uri, root: DocumentFile, local: File) {
        val locals = linkedMapOf<String, LocalEntry>()
        val remotes = linkedMapOf<String, RemoteEntry>()
        collectLocal(local, local, locals); collectRemote(root, "", remotes)
        val state = JSONObject()
        (locals.keys + remotes.keys).toSortedSet().forEach { rel ->
            val l = locals[rel]?.file; val r = remotes[rel]?.file
            val item = JSONObject()
            if (l != null) { item.put("lm", "${l.length()}:${l.lastModified()}"); item.put("lh", hashLocal(l)) }
            if (r != null) { item.put("rm", "${r.length()}:${r.lastModified()}"); item.put("rh", hashRemote(r)) }
            state.put(rel, item)
        }
        writeState(uri, state)
    }

    private fun readState(uri: Uri): JSONObject = runCatching {
        val f = stateFile(uri); if (f.isFile) JSONObject(f.readText()) else JSONObject()
    }.getOrDefault(JSONObject())

    private fun writeState(uri: Uri, state: JSONObject) {
        runCatching {
            stateRoot.mkdirs()
            val f = stateFile(uri); val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(state.toString())
            if (f.exists()) f.delete()
            tmp.renameTo(f)
        }
    }

    private fun refreshRecord(state: JSONObject, rel: String, local: File?, remote: DocumentFile?, old: JSONObject?, forceHash: Boolean) {
        val item = JSONObject()
        if (local?.isFile == true) {
            val meta = "${local.length()}:${local.lastModified()}"
            item.put("lm", meta)
            item.put("lh", if (!forceHash && old?.optString("lm") == meta) old.optString("lh") else hashLocal(local))
        }
        if (remote?.isFile == true) {
            val meta = "${remote.length()}:${remote.lastModified()}"
            item.put("rm", meta)
            item.put("rh", if (!forceHash && old?.optString("rm") == meta) old.optString("rh") else hashRemote(remote))
        }
        state.put(rel, item)
    }

    private fun findRemote(root: DocumentFile, relative: String): DocumentFile? {
        var current = root
        val parts = relative.split('/')
        for (i in parts.indices) {
            current = current.findFile(parts[i]) ?: return null
            if (i < parts.lastIndex && !current.isDirectory) return null
        }
        return current
    }

    private fun writeRemote(root: DocumentFile, relative: String, file: File) {
        val parts = relative.split('/')
        var dir = root
        for (part in parts.dropLast(1)) {
            dir = dir.findFile(part)?.takeIf { it.isDirectory } ?: dir.createDirectory(part) ?: return
        }
        val name = parts.last()
        val existing = dir.findFile(name)
        val target = existing?.takeIf { it.isFile } ?: dir.createFile("application/octet-stream", name) ?: return
        context.contentResolver.openOutputStream(target.uri, "wt")?.use { out -> file.inputStream().use { it.copyTo(out) } }
    }

    private fun copyRemoteToLocal(remote: DocumentFile, target: File) {
        runCatching {
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, target.name + ".saf-sync-tmp")
            context.contentResolver.openInputStream(remote.uri)?.use { input -> tmp.outputStream().use { output -> input.copyTo(output) } }
                ?: return
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
            remote.lastModified().takeIf { it > 0L }?.let(target::setLastModified)
        }
    }

    private fun preserveRemoteConflict(local: File, remote: DocumentFile) {
        runCatching {
            val conflict = File(local.parentFile, ".saf-conflict-${local.name}-${System.currentTimeMillis()}")
            context.contentResolver.openInputStream(remote.uri)?.use { input -> conflict.outputStream().use { output -> input.copyTo(output) } }
        }
    }

    private fun hashLocal(file: File): String = runCatching {
        file.inputStream().use { hashStream(it) }
    }.getOrDefault("")

    private fun hashRemote(file: DocumentFile): String = runCatching {
        context.contentResolver.openInputStream(file.uri)?.use { hashStream(it) } ?: ""
    }.getOrDefault("")

    private fun hashStream(input: java.io.InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun safeName(name: String): String = name.replace('/', '_').replace('\\', '_').take(240).ifBlank { "unnamed" }

    companion object {
        private const val SYNC_INTERVAL_MS = 10_000L
        private const val SYNC_STATE_NAME = ".vscoderoid-saf-state"
    }
}
