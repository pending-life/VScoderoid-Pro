package com.vscoderoid.pro

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.inputmethod.InputMethodManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.view.View
import android.os.Message
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import java.io.File
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts

class MainActivity : ComponentActivity() {

    companion object { const val EXTRA_PICK_FOLDER = "pick_folder" }

    private lateinit var paths: Paths
    private lateinit var ws: WorkspaceStore

    private lateinit var statusPane: SetupScreen
    private lateinit var webPane: LinearLayout
    private lateinit var tcWeb: WebView          // full-screen Toolchain (own page, served by the extension on 127.0.0.1)
    private lateinit var web: IdeWebView
    private lateinit var previewWeb: WebView

    private var userStopped = false
    private var setupError: String? = null
    private var pendingFsaPermission = false
    private var modePickerShown = false
    private var folderDialog: StyledDialog? = null
    private var askedNotifications = false
    private var loadedToken = ""

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) onFolderPicked(uri)
    }
    private val ideListener: (IdeService.Status, String?) -> Unit = { s, m -> runOnUiThread { onIdeStatus(s, m) } }
    private val setupListener: (SetupManager.Progress) -> Unit = { p -> runOnUiThread { onSetupProgress(p) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        paths = Paths(this); ws = WorkspaceStore(this)
        CrashLog.install(paths.logs)
        Thread({ try { ws.migrateOldProjects() } catch (_: Exception) {} }, "projects-migrate").start()
        try { UpdateCheckWorker.schedule(this) } catch (_: Exception) {}      // never blocks the app
        buildUi()
        IdeService.listeners.add(ideListener)
        SetupService.listeners.add(setupListener)
        Downloader.online = { Net.online(applicationContext) }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    tcWeb.visibility == View.VISIBLE ->                 // Android Back and swipe-back: close search first, then return to VS Code
                        tcWeb.evaluateJavascript("(window.__tcBack&&window.__tcBack())||false") { r -> if (r != "true") closeToolchain() }
                    previewWeb.visibility == View.VISIBLE ->            // back from a preview returns to the IDE, never leaves the app
                        if (previewWeb.canGoBack()) previewWeb.goBack() else closePreview()
                    else -> moveTaskToBack(true)                         // keep the IDE server running in background
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        if (pendingFsaPermission) {
            pendingFsaPermission = false
            if (ws.hasAllFiles()) completeFsaSelection() else showWorkspaceModePicker()
        }
        if (ws.accessMode() == WorkspaceAccessMode.FSA && !ws.hasAllFiles() &&
            IdeService.status != IdeService.Status.STOPPED && IdeService.status != IdeService.Status.FAILED &&
            IdeService.status != IdeService.Status.STOPPING) {
            showStatus("Stopping IDE", "Full Storage Access was revoked. Stopping the server before offering SAF or FSA again...", indeterminate = true)
            IdeService.stop(this)
            return
        }
        if (ws.hasAllFiles() && ws.accessMode() == WorkspaceAccessMode.FSA) ws.ensureDefaultPublic()
        proceed(); handleIntent(intent); web.removeCallbacks(themeSync); web.post(themeSync)
    }

    override fun onPause() { web.removeCallbacks(themeSync); super.onPause() }

    /** Native surfaces (what shows while the keyboard slides) follow the VS Code theme. */
    private val themeSync = object : Runnable {
        override fun run() {
            if (webPane.visibility == View.VISIBLE) web.evaluateJavascript(Inject.COLOR_JS) { paintBackground(it.trim('"')) }
            web.postDelayed(this, 1000)
        }
    }

    private fun paintBackground(hex: String) {
        if (hex.length != 7 || hex[0] != '#') return
        val color = try { Color.parseColor(hex) } catch (_: IllegalArgumentException) { return }
        web.setBackgroundColor(color)
        window.decorView.setBackgroundColor(color)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); handleIntent(intent) }

    /** A newer app release is offered once per app start (also when the user taps the "Update App" notification). Offline: nothing. */
    private var updateAsked = false
    private fun offerAppUpdate(fromNotification: Boolean) {
        if (updateAsked && !fromNotification) return
        updateAsked = true
        Thread {
            val info = try { AppUpdater.check(this) } catch (_: Exception) { null } ?: return@Thread
            if (!fromNotification && getSharedPreferences("app_update", MODE_PRIVATE).getInt("dismissed", 0) >= info.code) return@Thread
            runOnUiThread { if (!isFinishing) { getSharedPreferences("app_update", MODE_PRIVATE).edit().putInt("dismissed", info.code).apply(); AppUpdater.showDialog(this, info) } }
        }.start()
    }

    private fun handleIntent(i: Intent?) {
        if (i?.getBooleanExtra("app_update", false) == true) { i.removeExtra("app_update"); offerAppUpdate(true) }
        else if (webPane.visibility == View.VISIBLE) offerAppUpdate(false)
        if (i?.getBooleanExtra(EXTRA_PICK_FOLDER, false) == true) {
            i.removeExtra(EXTRA_PICK_FOLDER)
            chooseFolder()
        }
    }

    override fun onDestroy() {
        IdeService.listeners.remove(ideListener)
        SetupService.listeners.remove(setupListener)
        folderDialog?.dismiss()
        web.destroy(); previewWeb.destroy()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- flow

    private fun setupComplete() = SetupManager(this, paths, ProotRunner(paths, ws)).isComplete()

    /** No permission is needed here: setup and the IDE run from the app's own storage. "All files access" is asked only at the first Open Folder. */
    private fun proceed() {
        if (Build.VERSION.SDK_INT >= 33 && !askedNotifications &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askedNotifications = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        if (!setupComplete()) {
            when {
                SetupService.running -> SetupService.last?.let { onSetupProgress(it) } ?: showProgressWaiting()
                setupError != null -> {}                         // the error screen stays until the user taps Retry
                else -> beginSetup()
            }
            return
        }
        if (IdeService.wasUserStopped(this) || !ws.hasAccessMode() ||
            (ws.accessMode() == WorkspaceAccessMode.FSA && !ws.hasAllFiles())) {
            showWorkspaceModePicker()
            return
        }
        when (IdeService.status) {
            IdeService.Status.READY -> showWeb()
            IdeService.Status.STOPPING -> showStatus("Stopping IDE", "Waiting for the server and pending workspace writes to finish...", indeterminate = true)
            IdeService.Status.STARTING -> showStatus("Starting IDE", "Almost there...", indeterminate = true)
            IdeService.Status.FAILED -> {}
            IdeService.Status.STOPPED -> if (!userStopped) startIde()
        }
    }

    private fun beginSetup() {
        setupError = null
        showProgressWaiting()
        SetupService.start(this)
    }

    private fun showProgressWaiting() = showStatus("Preparing", "Starting the setup...", indeterminate = true)

    private fun showWorkspaceModePicker() {
        if (modePickerShown && statusPane.visibility == View.VISIBLE) return
        modePickerShown = true
        webPane.visibility = View.GONE
        statusPane.visibility = View.VISIBLE
        statusPane.showWorkspaceModes(
            onSaf = {
                modePickerShown = false
                ws.setAccessMode(WorkspaceAccessMode.SAF)
                val mirror = ws.ensureSafWorkspace()
                if (mirror != null) startIde() else pickFolder.launch(null)
            },
            onFsa = {
                modePickerShown = false
                if (!ws.hasAllFiles()) requestFsaPermission() else completeFsaSelection()
            }
        )
    }

    private fun requestFsaPermission() {
        pendingFsaPermission = true
        val candidates = listOf(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")),
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
        )
        var opened = false
        for (candidate in candidates) {
            try { startActivity(candidate); opened = true; break } catch (_: Exception) {}
        }
        if (!opened) {
            pendingFsaPermission = false
            showStatus("Permission unavailable", "Android could not open the All Files Access settings page.", "Back") { showWorkspaceModePicker() }
        }
    }

    private fun completeFsaSelection() {
        if (!ws.hasAllFiles()) { showWorkspaceModePicker(); return }
        try {
            ws.setAccessMode(WorkspaceAccessMode.FSA)
            val direct = ws.directPathForSelectedSaf() ?: ws.savedDirectPath() ?: Config.DEFAULT_WORKSPACE
            ws.path = direct
            ws.ensureDefaultPublic()
            startIde()
        } catch (e: Exception) {
            showStatus("Full Storage Access unavailable", e.message ?: "Cannot use direct storage access.", "Choose another mode") { showWorkspaceModePicker() }
        }
    }

    private fun startIde() {
        modePickerShown = false
        if (!ws.hasAccessMode()) { showWorkspaceModePicker(); return }
        if (ws.accessMode() == WorkspaceAccessMode.FSA && !ws.hasAllFiles()) {
            showStatus("Permission required", "FSA needs All Files Access. Grant it in Android Settings to continue.", "Grant access") { requestFsaPermission() }
            return
        }
        if (ws.accessMode() == WorkspaceAccessMode.SAF && ws.ensureSafWorkspace() == null) {
            showStatus("Choose SAF folder", "Select a folder to create its private SyncMirror.", "Choose folder") { pickFolder.launch(null) }
            return
        }
        ws.ensure().onFailure {
            showStatus("Workspace problem", it.message ?: "Cannot open workspace", "Choose folder") { chooseFolder() }
            return
        }
        userStopped = false
        showStatus("Starting IDE", "Please wait...", indeterminate = true)
        IdeService.start(this)
    }

    private fun onIdeStatus(s: IdeService.Status, msg: String?) {
        when (s) {
            IdeService.Status.READY -> showWeb()
            IdeService.Status.STOPPING -> showStatus("Stopping IDE", "Waiting for the server to stop completely...", indeterminate = true)
            IdeService.Status.STARTING -> showStatus("Starting IDE", "Please wait...", indeterminate = true)
            IdeService.Status.FAILED -> showStatus("IDE failed", msg ?: "Unknown error", "Retry") { startIde() }
            IdeService.Status.STOPPED -> {
                loadedToken = ""
                if (IdeService.wasUserStopped(this)) { userStopped = true; showWorkspaceModePicker() }
                else showStatus("IDE stopped", "The IDE server is not running.", "Start IDE") { userStopped = false; startIde() }
            }
        }
    }

    // ---------------------------------------------------------------- Open Folder

    /** The IDE's own "Open Folder" box is replaced by this choice (see Inject.OPEN_FOLDER_JS). */
    private fun chooseFolder() {
        if (folderDialog?.isShowing == true) return
        // All-files access is the direct-path option, not a prerequisite. SAF remains available
        // on Android versions/devices where the user does not grant MANAGE_EXTERNAL_STORAGE.
        if (ws.hasAllFiles()) ws.ensureDefaultPublic()
        showFolderDialog()
    }

    private fun showFolderDialog() {
        if (folderDialog?.isShowing == true) return
        val dialog = StyledDialog(this)
            .title("Where is the folder?")
            .message(if (ws.accessMode() == WorkspaceAccessMode.SAF) "Choose a folder through Android SAF. VScoderoid will work in a private SyncMirror and synchronize changes." else "Choose a folder on the device. FSA works directly in the selected folder without a SyncMirror.")
        if (ws.accessMode() != WorkspaceAccessMode.SAF) dialog.button("In the app's storage") { showAppStorageDialog() }
        folderDialog = dialog.button("Cancel").button("On the device", primary = true) { pickFolder.launch(null) }.show()
    }

    /** Only the user's own project folders are listed. The Debian system and the engine (filesDir/debian) are never shown here. */
    private fun showAppStorageDialog() {
        if (!ws.appStorageAvailable()) { Toast.makeText(this, "The app's storage is not available right now.", Toast.LENGTH_LONG).show(); return }
        val dirs = mutableListOf<Pair<String, File>>()
        if (ws.hasAllFiles()) dirs += "Default workspace" to File(Config.DEFAULT_WORKSPACE)
        ws.privateFolders().forEach { dirs += it.name to it }
        val labels = dirs.map { it.first } + "New folder..."
        folderDialog = StyledDialog(this)
            .title("In the app's storage")
            .message("Tap a folder to open it. Press and hold to rename or delete.")
            .items(labels, { i ->
                if (i < dirs.size) { ws.ensureDefaultPublic(); applyWorkspace(dirs[i].second.path) } else askNewFolder()
            }, { i -> if (i < dirs.size && dirs[i].second.parentFile?.path == ws.appProjects.path) folderActions(dirs[i].second) })
            .button("Cancel").show()
    }

    private fun folderActions(dir: File) {
        folderDialog = StyledDialog(this).title(dir.name)
            .button("Cancel") { showAppStorageDialog() }
            .button("Rename") { askRename(dir) }
            .button("Delete", primary = true) { confirmDelete(dir) }.show()
    }

    private fun askRename(dir: File) {
        val dlg = StyledDialog(this).title("Rename folder").input("Folder name")
        folderDialog = dlg.button("Cancel") { showAppStorageDialog() }.button("Rename", primary = true) {
            ws.renamePrivateFolder(dir, dlg.text)
                .onSuccess { showAppStorageDialog() }
                .onFailure { Toast.makeText(this, it.message ?: "Cannot rename", Toast.LENGTH_LONG).show(); showAppStorageDialog() }
        }.show()
    }

    private fun confirmDelete(dir: File) {
        folderDialog = StyledDialog(this).title("Delete folder?")
            .message("\"${dir.name}\" and everything inside it will be deleted. This cannot be undone.")
            .button("Cancel") { showAppStorageDialog() }
            .button("Delete", primary = true) {
                ws.deletePrivateFolder(dir).onFailure { Toast.makeText(this, it.message ?: "Cannot delete", Toast.LENGTH_LONG).show() }
                showAppStorageDialog()
            }.show()
    }

    private fun askNewFolder() {
        val dlg = StyledDialog(this).title("New folder").input("Folder name")
        folderDialog = dlg.button("Cancel").button("Create", primary = true) {
            ws.newPrivateFolder(dlg.text)
                .onSuccess { applyWorkspace(it.path) }
                .onFailure { Toast.makeText(this, it.message ?: "Cannot create folder", Toast.LENGTH_LONG).show() }
        }.show()
    }

    private fun onFolderPicked(uri: Uri) {
        modePickerShown = false
        val previousWorkspacePath = runCatching { ws.path }.getOrNull()
        if (ws.accessMode() == WorkspaceAccessMode.SAF) {
            runCatching { ws.selectSafWorkspace(uri) }
                .onSuccess {
                    applyWorkspace(it.absolutePath, previousWorkspacePath)
                    Toast.makeText(this, "SAF folder connected. Changes synchronize through SyncMirror.", Toast.LENGTH_LONG).show()
                }
                .onFailure { Toast.makeText(this, "Could not connect this folder: ${it.message}", Toast.LENGTH_LONG).show(); showWorkspaceModePicker() }
            return
        }
        if (ws.accessMode() == WorkspaceAccessMode.FSA) {
            if (!ws.hasAllFiles()) { requestFsaPermission(); return }
            val directPath = WorkspaceStore.uriToPath(uri)
            if (directPath == null) {
                Toast.makeText(this, "This folder provider has no direct filesystem path. Choose SAF for this folder.", Toast.LENGTH_LONG).show()
                showWorkspaceModePicker(); return
            }
            applyWorkspace(directPath, previousWorkspacePath)
            return
        }
        showWorkspaceModePicker()
    }

    /** Makes [p] the /workspace of the IDE. The IDE server restarts with the new folder; the page reloads when it is ready. */
    private fun applyWorkspace(p: String, previousWorkspacePath: String? = null) {
        // Compare against the path that was active BEFORE changing or clearing a
        // SAF selection. ws.path is dynamic and can already point at the new mirror.
        val oldPath = previousWorkspacePath ?: runCatching { ws.path }.getOrDefault("")
        ws.path = p
        ws.ensure().onFailure { Toast.makeText(this, it.message, Toast.LENGTH_LONG).show(); return }
        if (oldPath == p) {
            Toast.makeText(this, "This folder is already open", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "Opening ${File(p).name.ifEmpty { p }}", Toast.LENGTH_SHORT).show()
        loadedToken = ""
        if (IdeService.status == IdeService.Status.STOPPED || IdeService.status == IdeService.Status.FAILED) startIde()
        else IdeService.restart(this)
    }

    // ---------------------------------------------------------------- UI

    private fun onSetupProgress(p: SetupManager.Progress) {
        if (p.error != null) {
            setupError = p.error
            showStatus("Setup stopped", p.error, "Try again") { beginSetup() }
        } else if (p.done) {
            setupError = null
            proceed()
        } else {
            setupError = null
            if (previewVisible()) previewWeb.visibility = View.GONE
            webPane.visibility = View.GONE
            statusPane.visibility = View.VISIBLE
            statusPane.showProgress(p.overall, "Step ${p.stepNo} of ${p.stepCount}  \u00B7  ${p.title}", p.detail)
        }
    }

    private fun previewVisible() = ::previewWeb.isInitialized && previewWeb.visibility == View.VISIBLE

    private fun showStatus(
        t: String, m: String, btn: String? = null,
        indeterminate: Boolean = false, fraction: Float? = null,
        onBtn: (() -> Unit)? = null          // last parameter so a trailing lambda { ... } binds to it
    ) {
        if (::previewWeb.isInitialized) previewWeb.visibility = View.GONE
        webPane.visibility = View.GONE
        statusPane.visibility = View.VISIBLE
        statusPane.showMessage(t, m, btn, indeterminate || fraction == null, onBtn)
    }

    private fun showWeb() {
        statusPane.visibility = View.GONE
        webPane.visibility = View.VISIBLE
        if (loadedToken != IdeService.token) {
            loadedToken = IdeService.token
            web.loadUrl("http://127.0.0.1:${Config.IDE_PORT}/?tkn=${IdeService.token}&folder=/workspace&sbh=${Config.STATUSBAR_PX}")
        }
    }

    // ---------------------------------------------------------------- keyboard

    /** Volume-down toggles the soft keyboard while the IDE is on screen (opening it by tapping can be slow in a WebView). */
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && webPane.visibility == View.VISIBLE && previewWeb.visibility != View.VISIBLE) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) toggleKeyboard()
            return true
        }
        return super.dispatchKeyEvent(e)
    }

    private fun toggleKeyboard() {
        val imm = getSystemService(InputMethodManager::class.java)
        val shown = ViewCompat.getRootWindowInsets(window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        if (shown) {
            imm.hideSoftInputFromWindow(web.windowToken, 0)
        } else {
            web.requestFocus()
            // put the caret in the focused editor (or the first one) so the keyboard has a text target
            web.evaluateJavascript("(function(){var t=document.querySelector('.monaco-editor.focused textarea.inputarea')||" +
                "document.querySelector('.monaco-editor textarea.inputarea');if(t)t.focus();})()", null)
            web.postDelayed({ imm.showSoftInput(web, InputMethodManager.SHOW_IMPLICIT) }, 60)
        }
    }

    // ---------------------------------------------------------------- previews / links

    /** Opens the Toolchain on top of the IDE. The IDE page, its server and the terminals keep running underneath. */
    fun openToolchain() {
        if (tcWeb.visibility == View.VISIBLE) return
        val info = try { org.json.JSONObject(paths.inRootfs("/root/.vscoderoid/toolchain.json").readText()) } catch (_: Exception) { null }
        if (info == null) {
            android.widget.Toast.makeText(this, "Toolchain is still starting. Try again in a few seconds.", android.widget.Toast.LENGTH_SHORT).show(); return
        }
        tcWeb.loadUrl("http://127.0.0.1:${info.getInt("port")}/?t=${info.getString("token")}")
        tcWeb.visibility = View.VISIBLE
        tcWeb.requestFocus()
    }

    fun closeToolchain() {
        if (tcWeb.visibility != View.VISIBLE) return
        tcWeb.visibility = View.GONE
        tcWeb.loadUrl("about:blank")          // drops the live connection, so nothing keeps polling in the background
        web.requestFocus()
    }

    /** Only two entry points: the IDE page asks to open it (Activity Bar button), the Toolchain page asks to close it. */
    private inner class IdeBridge {
        @android.webkit.JavascriptInterface fun openToolchain() { runOnUiThread { this@MainActivity.openToolchain() } }
        /** The IDE page showed its "Open Folder" box: it is closed (Escape) and the native choice is shown instead. */
        /** Same as pressing F5 on a keyboard: goes through the editor's key handling to the app's F5 command. */
        @android.webkit.JavascriptInterface fun f5() { runOnUiThread { web.press(KeyEvent.KEYCODE_F5) } }
        @android.webkit.JavascriptInterface fun openFolder() { runOnUiThread { web.press(KeyEvent.KEYCODE_ESCAPE); chooseFolder() } }
        /** Exact text of a terminal selection (xterm getSelection) goes to the Android clipboard. */
        @android.webkit.JavascriptInterface fun copyText(text: String) {
            if (text.isEmpty() || text.length > 5_000_000) return
            runOnUiThread {
                try {
                    (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("terminal", text))
                    android.widget.Toast.makeText(this@MainActivity, "Copied ${text.length} characters", android.widget.Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {}
            }
        }
    }
    private inner class TcBridge { @android.webkit.JavascriptInterface fun close() { runOnUiThread { closeToolchain() } } }

    private fun isLocal(u: Uri) = u.host == "127.0.0.1" || u.host == "localhost"

    /** Decides where a link goes: IDE stays in the IDE, local dev servers open in the preview overlay, the web opens externally. */
    private fun routeUrl(u: Uri) {
        when {
            u.scheme != "http" && u.scheme != "https" -> {}
            isLocal(u) && u.port == Config.IDE_PORT -> web.loadUrl(u.toString())
            isLocal(u) -> openPreview(u.toString())
            else -> try { startActivity(Intent(Intent.ACTION_VIEW, u)) } catch (_: Exception) {}
        }
    }

    private fun openPreview(url: String) {
        previewWeb.visibility = View.VISIBLE
        previewWeb.loadUrl(url)
    }

    private fun closePreview() {
        previewWeb.visibility = View.GONE
        previewWeb.loadUrl("about:blank")
        previewWeb.clearHistory()
    }

    /** The dev server (e.g. Live Server) was not reachable: serve the same path from the workspace with the built-in server. */
    private fun previewFallback(failed: Uri) {
        if (failed.port == Config.PREVIEW_PORT || PreviewServer.token.isEmpty()) return
        val path = failed.encodedPath?.takeIf { it.isNotEmpty() } ?: "/"
        Toast.makeText(this, "Dev server not reachable - showing the file from the built-in preview server", Toast.LENGTH_LONG).show()
        previewWeb.loadUrl("http://127.0.0.1:${Config.PREVIEW_PORT}$path?pt=${PreviewServer.token}")
    }

    private fun barButton(row: LinearLayout, label: String, click: () -> Unit): Button = Button(this).apply {
        text = label; isAllCaps = false; textSize = 14f; minWidth = 0; minimumWidth = dp(44)
        setTextColor(Color.WHITE); setBackgroundColor(Color.parseColor("#3C3C3C")); setPadding(dp(8), 0, dp(8), 0)
        isFocusable = false; isFocusableInTouchMode = false       // never steal focus from the editor
        setOnClickListener { click() }
    }.also { row.addView(it, LinearLayout.LayoutParams(-2, dp(44)).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }) }

    private fun buildKeyBar(): View {
        val on = Color.parseColor("#1E5FD0"); val off = Color.parseColor("#3C3C3C")
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Color.parseColor("#252526")) }
        val toggles = mutableMapOf<Int, Button>()
        fun refresh() { toggles.forEach { (m, b) -> b.setBackgroundColor(if (web.mods.has(m)) on else off) } }
        web.onModsChanged = { runOnUiThread { refresh() } }
        fun key(label: String, click: () -> Unit): Button = barButton(row, label, click)
        fun toggle(label: String, m: Int) { toggles[m] = key(label) { web.mods.toggle(m); refresh(); web.restartKeyboard() } }

        key("Esc") { web.press(KeyEvent.KEYCODE_ESCAPE) }
        key("Tab") { web.press(KeyEvent.KEYCODE_TAB) }
        toggle("Ctrl", KeyEvent.META_CTRL_ON)
        toggle("Alt", KeyEvent.META_ALT_ON)
        toggle("Shift", KeyEvent.META_SHIFT_ON)
        val ctrl = KeyEvent.META_CTRL_ON
        key("Copy") { web.ifTerminal({ web.chord(KeyEvent.KEYCODE_C, ctrl or KeyEvent.META_SHIFT_ON) }, { web.chord(KeyEvent.KEYCODE_C, ctrl) }) }
        key("Paste") { web.paste() }
        key("Cut") { web.chord(KeyEvent.KEYCODE_X, ctrl) }
        key("All") { web.chord(KeyEvent.KEYCODE_A, ctrl) }
        key("Undo") { web.chord(KeyEvent.KEYCODE_Z, ctrl) }
        key("Redo") { web.chord(KeyEvent.KEYCODE_Y, ctrl) }
        for (i in 0..11) key("F${i + 1}") { web.press(KeyEvent.KEYCODE_F1 + i) }      // F1 opens the Command Palette
        key("\u2190") { web.press(KeyEvent.KEYCODE_DPAD_LEFT) }
        key("\u2191") { web.press(KeyEvent.KEYCODE_DPAD_UP) }
        key("\u2193") { web.press(KeyEvent.KEYCODE_DPAD_DOWN) }
        key("\u2192") { web.press(KeyEvent.KEYCODE_DPAD_RIGHT) }
        key("Home") { web.press(KeyEvent.KEYCODE_MOVE_HOME) }
        key("End") { web.press(KeyEvent.KEYCODE_MOVE_END) }
        key("PgUp") { web.press(KeyEvent.KEYCODE_PAGE_UP) }
        key("PgDn") { web.press(KeyEvent.KEYCODE_PAGE_DOWN) }
        for (c in "{}()[]<>/\\|~`'\"$-_=+*&!#%;:") key(c.toString()) { web.typeChar(c) }
        return HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#1E1E1E")) }

        statusPane = SetupScreen(this)

        webPane = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }

        web = IdeWebView(this).apply {
            settings.apply {
                javaScriptEnabled = true; domStorageEnabled = true
                allowFileAccess = false; allowContentAccess = false
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                setSupportMultipleWindows(true); javaScriptCanOpenWindowsAutomatically = true
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (!request.isForMainFrame) return false            // iframes (VS Code webviews) must keep loading
                    val u = request.url
                    if (u.scheme != "http" && u.scheme != "https") return false
                    if (isLocal(u) && u.port == Config.IDE_PORT) return false
                    routeUrl(u)                                          // preview / external browser; the IDE page is never replaced
                    return true
                }
                override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                    if (url != null && url.startsWith("http://127.0.0.1:${Config.IDE_PORT}")) view.evaluateJavascript(Inject.TERM_HOOK_JS, null)
                }
                override fun onPageFinished(view: WebView, url: String?) {
                    if (url != null && url.startsWith("http://127.0.0.1:${Config.IDE_PORT}")) view.evaluateJavascript(Inject.JS, null)
                }
                /** If the page's renderer process dies, the app is not killed with it: the screen is rebuilt and the IDE reloads. */
                override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                    runOnUiThread { recreate() }
                    return true
                }
            }
            // window.open() / "Open in browser" from the IDE (Live Server, Simple Browser...) lands here
            webChromeClient = object : WebChromeClient() {
                override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                    val tmp = WebView(this@MainActivity)
                    var routed = false
                    fun go(u: Uri?) { if (!routed && u != null && u.scheme?.startsWith("http") == true) { routed = true; routeUrl(u); tmp.post { tmp.destroy() } } }
                    tmp.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean { go(r.url); return true }
                        override fun onPageStarted(v: WebView, url: String?, f: android.graphics.Bitmap?) { go(url?.let { Uri.parse(it) }) }
                    }
                    (resultMsg.obj as WebView.WebViewTransport).webView = tmp
                    resultMsg.sendToTarget()
                    return true
                }
            }
        }

        previewWeb = WebView(this).apply {
            visibility = View.GONE
            setBackgroundColor(Color.WHITE)
            settings.apply {
                javaScriptEnabled = true; domStorageEnabled = true
                allowFileAccess = false; allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (!request.isForMainFrame) return false
                    val u = request.url
                    if (u.scheme != "http" && u.scheme != "https") return false
                    if (isLocal(u) && u.port != Config.IDE_PORT) return false
                    routeUrl(u); return true
                }
                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame && isLocal(request.url)) previewFallback(request.url)
                }
            }
        }
        web.addJavascriptInterface(IdeBridge(), "VSCBridge")
        tcWeb = WebView(this).apply {
            visibility = View.GONE
            setBackgroundColor(Color.parseColor("#1E1E1E"))
            settings.apply {
                javaScriptEnabled = true; domStorageEnabled = false
                allowFileAccess = false; allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            }
            addJavascriptInterface(TcBridge(), "TCHost")
            webViewClient = object : WebViewClient() {
                // Nothing but the local Toolchain page is ever loaded here.
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = !(request.url.host == "127.0.0.1" || request.url.scheme == "about")
            }
        }
        web.setBackgroundColor(Color.parseColor("#1E1E1E"))
        window.decorView.setBackgroundColor(Color.parseColor("#1E1E1E"))
        webPane.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        webPane.addView(buildKeyBar(), LinearLayout.LayoutParams(-1, -2))

        root.addView(statusPane, FrameLayout.LayoutParams(-1, -1))
        root.addView(webPane, FrameLayout.LayoutParams(-1, -1))
        root.addView(previewWeb, FrameLayout.LayoutParams(-1, -1))
        root.addView(tcWeb, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
    }
}
