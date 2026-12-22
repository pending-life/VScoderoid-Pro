package com.vscoderoid.pro

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.system.Os
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.TimeUnit

/** Foreground service that supervises the single IDE server process (node + Code-OSS server inside Debian/PRoot). */
class IdeService : Service() {

    enum class Status { STOPPED, STARTING, READY, FAILED }

    companion object {
        const val ACTION_START = "com.vscoderoid.pro.START"
        const val ACTION_STOP = "com.vscoderoid.pro.STOP"
        const val ACTION_RESTART = "com.vscoderoid.pro.RESTART"
        private const val CHANNEL = "ide"

        @Volatile var status: Status = Status.STOPPED
        @Volatile var token: String = ""
        val listeners = CopyOnWriteArraySet<(Status, String?) -> Unit>()

        private fun send(ctx: Context, action: String) =
            ContextCompat.startForegroundService(ctx, Intent(ctx, IdeService::class.java).setAction(action))
        fun start(ctx: Context) = send(ctx, ACTION_START)
        fun restart(ctx: Context) = send(ctx, ACTION_RESTART)
        fun stop(ctx: Context) = send(ctx, ACTION_STOP)

        internal fun publish(s: Status, msg: String? = null) { status = s; listeners.forEach { it(s, msg) } }
    }

    @Volatile private var process: Process? = null
    @Volatile private var stopping = false
    @Volatile private var restartRequested = false
    private var supervisor: Thread? = null
    private lateinit var paths: Paths
    private lateinit var ws: WorkspaceStore
    private lateinit var proot: ProotRunner
    private lateinit var log: Logger
    private lateinit var preview: PreviewServer

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        paths = Paths(this); ws = WorkspaceStore(this); proot = ProotRunner(paths, ws)
        CrashLog.install(paths.logs)
        log = Logger(File(paths.logs, "ide.log"))
        preview = PreviewServer({ File(ws.path) }, log)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        ServiceCompat.startForeground(this, 1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        when (intent?.action) {
            ACTION_STOP -> {
                stopping = true
                preview.stop()
                Thread { killProcess() }.start()
                stopSelf()
            }
            ACTION_RESTART -> {
                if (supervisor?.isAlive == true) { restartRequested = true; Thread { killProcess() }.start() }
                else startSupervisor()
            }
            else -> if (supervisor?.isAlive != true) startSupervisor()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopping = true
        preview.stop()
        Thread { killProcess() }.start()
        super.onDestroy()
    }

    /** While the IDE runs: if the user deletes the workspace folder or its .nomedia file, they are made again within seconds. */
    @Volatile private var guarding = false
    private fun startGuard() {
        if (guarding) return
        guarding = true
        Thread({
            while (!stopping) {
                try { ws.ensure(); if (ws.hasAllFiles()) ws.ensureDefaultPublic() } catch (_: Exception) {}
                try { Thread.sleep(2000) } catch (_: InterruptedException) { break }
            }
            guarding = false
        }, "workspace-guard").start()
    }

    private fun startSupervisor() {
        preview.start()
        startGuard()
        stopping = false; restartRequested = false
        supervisor = Thread({ supervise() }, "ide-supervisor").also { it.start() }
    }

    private fun supervise() {
        var crashes = 0
        try {
            while (!stopping) {
                publish(Status.STARTING)
                ws.ensure().onFailure { publish(Status.FAILED, it.message); return }
                Scripts.install(this, paths)
                Scripts.installBuiltinExtensions(this, paths)
                token = newToken()
                val pb = try { proot.command("exec ${Config.SCRIPTS_DIR}/start-ide.sh",
                    mapOf("VSC_PORT" to Config.IDE_PORT.toString())) }
                    catch (e: Exception) { publish(Status.FAILED, e.message); return }
                val p = pb.start()
                process = p
                // destroy() closes the stream while this thread is reading it. That IOException used to be uncaught, and an uncaught
                // exception in ANY thread ends the whole app ("VScoderoid Pro keeps stopping") each time the IDE was restarted.
                Thread({ try { p.inputStream.bufferedReader().forEachLine { log.i(it) } } catch (_: Exception) {} }, "ide-log").start()

                if (waitReady(p, 120_000)) { crashes = 0; publish(Status.READY) }
                else if (p.isAlive) { log.i("IDE not ready within timeout"); p.destroyForcibly() }

                val code = p.waitFor()
                if (stopping) break
                if (restartRequested) { restartRequested = false; continue }
                crashes++
                log.i("IDE exited with $code (crash $crashes)")
                if (crashes > 3) {
                    publish(Status.FAILED, "IDE stopped repeatedly (exit $code). See logs/ide.log"); return
                }
                Thread.sleep(2000)
            }
            publish(Status.STOPPED)
        } catch (e: Exception) {
            log.i("supervisor error: ${e.stackTraceToString()}")
            publish(Status.FAILED, e.message)
        }
    }

    private fun waitReady(p: Process, timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (!p.isAlive) return false
            try {
                val c = URL("http://127.0.0.1:${Config.IDE_PORT}/").openConnection() as HttpURLConnection
                c.connectTimeout = 800; c.readTimeout = 2500; c.instanceFollowRedirects = false
                val code = c.responseCode; c.disconnect()
                if (code < 500) return true
            } catch (_: Exception) {}
            Thread.sleep(700)
        }
        return false
    }

    private fun newToken(): String {
        val b = ByteArray(16); SecureRandom().nextBytes(b)
        val t = b.joinToString("") { "%02x".format(it) }
        val f = paths.inRootfs("root/.vscoderoid/token")
        f.parentFile?.mkdirs()
        f.writeText(t)
        try { Os.chmod(f.path, 384) } catch (_: Exception) {} // 0600
        return t
    }

    private fun killProcess() {
        val p = process ?: return
        p.destroy()
        if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "IDE server", NotificationManager.IMPORTANCE_LOW))
    }

    private fun notification(): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val folder = PendingIntent.getActivity(this, 2,
            Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_PICK_FOLDER, true), flags)
        val restart = PendingIntent.getService(this, 3, Intent(this, IdeService::class.java).setAction(ACTION_RESTART), flags)
        val stop = PendingIntent.getService(this, 1, Intent(this, IdeService::class.java).setAction(ACTION_STOP), flags)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("VScoderoid Pro")
            .setContentText("IDE server is running")
            .setContentIntent(open)
            .addAction(0, "Folder", folder)
            .addAction(0, "Restart", restart)
            .addAction(0, "Stop", stop)
            .setOngoing(true)
            .build()
    }
}
