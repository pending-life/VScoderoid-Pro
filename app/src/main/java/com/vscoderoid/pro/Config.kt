package com.vscoderoid.pro

/** Single source of truth for versions/URLs. tools/check-urls.sh parses this file in CI. */
object Config {
    const val ROOTFS_BASE =
        "https://github.com/Amixuai/VScoderoid-beta/releases/download/rootfs-trixie/"
    const val ROOTFS_ARCHIVE = "rootfs.tar.xz"
    const val IDE_PORT = 8765
    const val STATUSBAR_PX = 33     // VS Code default is 22; +50%. Read by the engine via the ?sbh= URL parameter
    const val PREVIEW_PORT = 8766   // built-in static preview server (fallback when a dev server is unreachable)
    const val DEFAULT_WORKSPACE = "/storage/emulated/0/.Vscoderoid-Pro"   // hidden (leading dot) + .nomedia; recreated by the app if deleted
    const val ENGINE_DIR = "/opt/vscoderoid/engine"
    const val SCRIPTS_DIR = "/opt/vscoderoid/scripts"
    const val MIN_FREE_BYTES = 4L * 1024 * 1024 * 1024
}
