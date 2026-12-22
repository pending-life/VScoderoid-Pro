package com.vscoderoid.pro

import android.content.Context
import android.system.Os
import java.io.File

/** Copies the shell scripts and the built-in extension from assets into the (private) rootfs. Re-run on every IDE start so app updates apply. */
object Scripts {
    fun install(ctx: Context, paths: Paths) {
        val dir = paths.inRootfs(Config.SCRIPTS_DIR)
        dir.mkdirs()
        for (name in ctx.assets.list("scripts").orEmpty()) {
            val out = File(dir, name)
            ctx.assets.open("scripts/$name").use { ins -> out.outputStream().use { ins.copyTo(it) } }
            Os.chmod(out.path, 493) // 0755
        }
    }

    /**
     * Built-in extensions (the Tools & Runtimes manager) live in the engine's own extensions folder, which Code-OSS scans at
     * server start. They are replaced on every start, so an APK update also updates them. Nothing is installed twice.
     */
    fun installBuiltinExtensions(ctx: Context, paths: Paths) {
        val extDir = paths.inRootfs(Config.ENGINE_DIR + "/extensions")
        if (!extDir.isDirectory) return                       // engine not installed yet
        for (name in ctx.assets.list("builtin").orEmpty()) {
            val dest = File(extDir, name)
            FileUtil.deleteTree(dest)
            copyAsset(ctx, "builtin/$name", dest)
        }
    }

    private fun copyAsset(ctx: Context, asset: String, dest: File) {
        val children = ctx.assets.list(asset).orEmpty()
        if (children.isEmpty()) {
            dest.parentFile?.mkdirs()
            ctx.assets.open(asset).use { ins -> dest.outputStream().use { ins.copyTo(it) } }
        } else {
            dest.mkdirs()
            for (c in children) copyAsset(ctx, "$asset/$c", File(dest, c))
        }
    }
}
