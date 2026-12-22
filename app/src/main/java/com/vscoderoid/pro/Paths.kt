package com.vscoderoid.pro

import android.content.Context
import java.io.File

/** Everything critical lives in private app storage (filesDir). Nothing here is under the public workspace. */
class Paths(ctx: Context) {
    val root: File = ctx.filesDir
    val rootfs = File(root, "debian")
    val rootfsTmp = File(root, "debian.partial")
    val downloads = File(root, "downloads")
    val tmp = File(root, "tmp")
    val logs = File(root, "logs")
    val stateFile = File(root, "setup-state.properties")
    val nativeDir = File(ctx.applicationInfo.nativeLibraryDir)

    init { listOf(downloads, tmp, logs).forEach { it.mkdirs() } }

    fun inRootfs(path: String) = File(rootfs, path.trimStart('/'))
}
