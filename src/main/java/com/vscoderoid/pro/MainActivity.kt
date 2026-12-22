package com.vscoderoid.pro

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.HorizontalScrollView
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts

class MainActivity : ComponentActivity() {

    private lateinit var paths: Paths
    private lateinit var ws: WorkspaceStore
    private lateinit var setup: SetupManager

    private lateinit var statusPane: LinearLayout
    private lateinit var webPane: LinearLayout
    private lateinit var title: TextView
    private lateinit var message: TextView
    private lateinit var bar: ProgressBar
    private lateinit var action: Button
    private lateinit var folder: Button
    private lateinit var web: IdeWebView

    private var setupRunning = false
    private var userStopped = false
    private var askedNotifications = false
    private var loadedToken = ""

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) onFolderPicked(uri)
    }
    private val ideListener: (IdeService.Status, String?) -> Unit = { s, m -> runOnUiThread { onIdeStatus(s, m) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        paths = Paths(this); ws = WorkspaceStore(this)
        setup = SetupManager(this, paths, ProotRunner(paths, ws))
        buildUi()
        IdeService.listeners.add(ideListener)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { moveTaskToBack(true) }   // keep the IDE running in background
        })
    }

    override fun onResume() { super.onResume(); proceed() }

    override fun onDestroy() {
        IdeService.listeners.remove(ideListener)
        web.destroy()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- flow

    private fun hasStorageAccess() = Environment.isExternalStorageManager()

    private fun proceed() {
        if (!hasStorageAccess()) {
            showStatus("Storage access needed",
                "VScoderoid Pro keeps your projects in ${Config.DEFAULT_WORKSPACE}. Allow \"All files access\" to continue.",
                "Grant access") {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
            }
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && !askedNotifications &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askedNotifications = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        when (IdeService.status) {
            IdeService.Status.READY -> showWeb()
            IdeService.Status.STARTING -> showStatus("Starting IDE", "Please wait...", indeterminate = true)
            IdeService.Status.FAILED -> {}                       // error screen stays until the user retries
            IdeService.Status.STOPPED -> if (!setupRunning && !userStopped) beginSetupOrStart()
        }
    }

    private fun beginSetupOrStart() {
        userStopped = false
        if (setup.isComplete()) { startIde(); return }
        setupRunning = true
        Thread {
            val ok = setup.run { p -> runOnUiThread { showProgress(p) } }
            runOnUiThread { setupRunning = false; if (ok) startIde() }
        }.start()
    }

    private fun startIde() {
        ws.ensure().onFailure {
            showStatus("Workspace problem", it.message ?: "Cannot open workspace", "Choose folder") { pickFolder.launch(null) }
            return
        }
        showStatus("Starting IDE", "Please wait...", indeterminate = true)
        IdeService.start(this)
    }

    private fun onIdeStatus(s: IdeService.Status, msg: String?) {
        when (s) {
            IdeService.Status.READY -> showWeb()
            IdeService.Status.STARTING -> showStatus("Starting IDE", "Please wait...", indeterminate = true)
            IdeService.Status.FAILED -> showStatus("IDE failed", msg ?: "Unknown error", "Retry") { startIde() }
            IdeService.Status.STOPPED -> {}
        }
    }

    private fun onFolderPicked(uri: Uri) {
        val p = WorkspaceStore.uriToPath(uri)
        if (p == null) { Toast.makeText(this, "Could not resolve that folder to a path", Toast.LENGTH_LONG).show(); return }
        ws.path = p
        ws.ensure().onFailure { Toast.makeText(this, it.message, Toast.LENGTH_LONG).show(); return }
        Toast.makeText(this, "Workspace: $p", Toast.LENGTH_SHORT).show()
        if (IdeService.status == IdeService.Status.STOPPED || IdeService.status == IdeService.Status.FAILED) startIde()
        else { loadedToken = ""; IdeService.restart(this) }
    }

    // ---------------------------------------------------------------- UI

    private fun showProgress(p: SetupManager.Progress) {
        if (p.error != null) {
            showStatus("Setup failed", p.error, "Retry") { if (!setupRunning) beginSetupOrStart() }
        } else {
            showStatus(p.step?.label ?: "Setup", p.message, fraction = p.fraction)
        }
    }

    private fun showStatus(
        t: String, m: String, btn: String? = null,
        indeterminate: Boolean = false, fraction: Float? = null,
        onBtn: (() -> Unit)? = null          // last parameter so a trailing lambda { ... } binds to it
    ) {
        webPane.visibility = View.GONE
        statusPane.visibility = View.VISIBLE
        title.text = t; message.text = m
        bar.visibility = if (indeterminate || fraction != null) View.VISIBLE else View.GONE
        bar.isIndeterminate = indeterminate || fraction == null
        if (fraction != null) { bar.isIndeterminate = false; bar.max = 1000; bar.progress = (fraction * 1000).toInt() }
        action.visibility = if (btn != null) View.VISIBLE else View.GONE
        action.text = btn
        action.setOnClickListener { onBtn?.invoke() }
        folder.visibility = if (hasStorageAccess()) View.VISIBLE else View.GONE
    }

    private fun showWeb() {
        statusPane.visibility = View.GONE
        webPane.visibility = View.VISIBLE
        if (loadedToken != IdeService.token) {
            loadedToken = IdeService.token
            web.loadUrl("http://127.0.0.1:${Config.IDE_PORT}/?tkn=${IdeService.token}&folder=/workspace")
        }
    }

    private fun buildKeyBar(): View {
        val on = Color.parseColor("#1E5FD0"); val off = Color.parseColor("#3C3C3C")
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Color.parseColor("#252526")) }
        val toggles = mutableMapOf<Int, Button>()
        fun refresh() { toggles.forEach { (m, b) -> b.setBackgroundColor(if (web.mods.has(m)) on else off) } }
        web.onModsChanged = { runOnUiThread { refresh() } }
        fun key(label: String, click: () -> Unit): Button = Button(this).apply {
            text = label; isAllCaps = false; textSize = 14f; minWidth = 0; minimumWidth = dp(44)
            setTextColor(Color.WHITE); setBackgroundColor(off); setPadding(dp(8), 0, dp(8), 0)
            isFocusable = false; isFocusableInTouchMode = false       // never steal focus from the editor
            setOnClickListener { click() }
        }.also { row.addView(it, LinearLayout.LayoutParams(-2, dp(44)).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }) }
        fun toggle(label: String, m: Int) { toggles[m] = key(label) { web.mods.toggle(m); refresh() } }

        key("Esc") { web.press(KeyEvent.KEYCODE_ESCAPE) }
        key("Tab") { web.press(KeyEvent.KEYCODE_TAB) }
        toggle("Ctrl", KeyEvent.META_CTRL_ON)
        toggle("Alt", KeyEvent.META_ALT_ON)
        toggle("Shift", KeyEvent.META_SHIFT_ON)
        key("F1") { web.press(KeyEvent.KEYCODE_F1) }                  // opens the VS Code Command Palette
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
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#1E1E1E")) }

        statusPane = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        title = TextView(this).apply { textSize = 22f; setTextColor(Color.WHITE); gravity = Gravity.CENTER }
        message = TextView(this).apply { textSize = 15f; setTextColor(Color.LTGRAY); gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(12)) }
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        action = Button(this)
        folder = Button(this).apply { text = "Choose workspace folder"; setOnClickListener { pickFolder.launch(null) } }
        listOf(title, message, bar, action, folder).forEach { statusPane.addView(it, LinearLayout.LayoutParams(-1, -2)) }

        webPane = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val bar2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Color.parseColor("#252526")) }
        fun tb(label: String, f: () -> Unit) = Button(this).apply {
            text = label; isAllCaps = false; setOnClickListener { f() }
        }.also { bar2.addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
        tb("Folder") { pickFolder.launch(null) }
        tb("Restart") { loadedToken = ""; showStatus("Restarting IDE", "Please wait...", indeterminate = true); IdeService.restart(this) }
        tb("Stop") { userStopped = true; IdeService.stop(this); showStatus("IDE stopped", "The IDE server is not running.", "Start IDE") { userStopped = false; loadedToken = ""; startIde() } }

        web = IdeWebView(this).apply {
            settings.apply {
                javaScriptEnabled = true; domStorageEnabled = true
                allowFileAccess = false; allowContentAccess = false
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val h = request.url.host
                    if (h == "127.0.0.1" || h == "localhost") return false    // IDE + local dev-server previews
                    startActivity(Intent(Intent.ACTION_VIEW, request.url))     // everything else leaves the app
                    return true
                }
            }
        }
        webPane.addView(bar2, LinearLayout.LayoutParams(-1, -2))
        webPane.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        webPane.addView(buildKeyBar(), LinearLayout.LayoutParams(-1, -2))

        root.addView(statusPane, LinearLayout.LayoutParams(-1, -1))
        root.addView(webPane, LinearLayout.LayoutParams(-1, -1))
        setContentView(root)
    }
}
