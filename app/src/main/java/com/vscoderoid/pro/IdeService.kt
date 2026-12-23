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

    enum class Status { STOPPED, STOPPING, STARTING, READY, FAILED }

    companion object {
        const val ACTION_START = "com.vscoderoid.pro.START"
        const val ACTION_STOP = "com.vscoderoid.pro.STOP"
        const val ACTION_RESTART = "com.vscoderoid.pro.RESTART"
        private const val CHANNEL = "ide"
        private const val LIFECYCLE_PREFS = "ide_lifecycle"
        private const val KEY_USER_STOPPED = "user_stopped"

        fun wasUserStopped(ctx: Context): Boolean =
            ctx.getSharedPreferences(LIFECYCLE_PREFS, Context.MODE_PRIVATE).getBoolean(KEY_USER_STOPPED, false)

        @Volatile var status: Status = Status.STOPPED
        @Volatile var token: String = ""
        val listeners = CopyOnWriteArraySet<(Status, String?) -> Unit>()

        private fun send(ctx: Context, action: String) =
            ContextCompat.startForegroundService(ctx, Intent(ctx, IdeService::class.java).setAction(action))
        fun start(ctx: Context) {
            ctx.getSharedPreferences(LIFECYCLE_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_USER_STOPPED, false).commit()
            publish(Status.STARTING)
            send(ctx, ACTION_START)
        }
        fun restart(ctx: Context) = send(ctx, ACTION_RESTART)
        fun stop(ctx: Context) = send(ctx, ACTION_STOP)

        internal fun publish(s: Status, msg: String? = null) { status = s; listeners.forEach { it(s, msg) } }
    }

    @Volatile private var process: Process? = null
    @Volatile private var stopping = false
    @Volatile private var restartRequested = false
    @Volatile private var stopInFlight = false
    @Volatile private var startAfterStop = false
    @Volatile private var stopStartId = 0
    private var supervisor: Thread? = null
    @Volatile private var guardThread: Thread? = null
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
                synchronized(this) {
                    stopStartId = maxOf(stopStartId, startId)
                    if (!stopInFlight) {
                        stopInFlight = true
                        stopping = true
                        publish(Status.STOPPING)
                        guardThread?.interrupt()
                        preview.stop()
                        Thread({
                            // Wait until the IDE process has actually exited before declaring STOPPED.
                            killProcess()
                            try { supervisor?.join() } catch (_: InterruptedException) {}
                            // Flush pending SAF writes only after Linux has stopped writing the mirror.
                            ws.syncSafWorkspace(force = true)
                            synchronized(this) {
                                if (startAfterStop) {
                                    startAfterStop = false
                                    stopInFlight = false
                                    stopping = false
                                    getSharedPreferences(LIFECYCLE_PREFS, Context.MODE_PRIVATE)
                                        .edit().putBoolean(KEY_USER_STOPPED, false).commit()
                                    startSupervisor()
                                } else {
                                    getSharedPreferences(LIFECYCLE_PREFS, Context.MODE_PRIVATE)
                                        .edit().putBoolean(KEY_USER_STOPPED, true).commit()
                                    publish(Status.STOPPED)
                                    stopForeground(STOP_FOREGROUND_REMOVE)
                                    stopInFlight = false
                                    stopSelfResult(stopStartId)
                                }
                            }
                        }, "ide-stop").start()
                    }
                }
            }
            ACTION_RESTART -> {
                synchronized(this) {
                    if (stopInFlight) startAfterStop = true
                    else {
                        getSharedPreferences(LIFECYCLE_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_USER_STOPPED, false).apply()
                        if (supervisor?.isAlive == true) { restartRequested = true; Thread { killProcess() }.start() }
                        else { stopping = false; startSupervisor() }
                    }
                }
            }
            else -> {
                synchronized(this) {
                    getSharedPreferences(LIFECYCLE_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_USER_STOPPED, false).apply()
                    if (stopInFlight) startAfterStop = true
                    else {
                        stopping = false
                        if (supervisor?.isAlive != true) startSupervisor()
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopping = true
        guardThread?.interrupt()
        preview.stop()
        killProcess()
        super.onDestroy()
    }

    /** While the IDE runs: if the user deletes the workspace folder or its .nomedia file, they are made again within seconds. */
    private fun startGuard() {
        if (guardThread?.isAlive == true) return
        guardThread = Thread({
            while (!stopping) {
                try {
                    ws.ensure()
                    if (ws.accessMode() == WorkspaceAccessMode.FSA && ws.hasAllFiles()) ws.ensureDefaultPublic()
                    // WorkspaceStore only synchronizes when SAF mode is explicitly selected.
                    ws.syncSafWorkspace()
                } catch (_: Exception) {}
                try { Thread.sleep(2000) } catch (_: InterruptedException) { break }
            }
        }, "workspace-guard").also { it.start() }
    }

    private fun startSupervisor() {
        stopping = false; restartRequested = false
        preview.start()
        startGuard()
        supervisor = Thread({ supervise() }, "ide-supervisor").also { it.start() }
    }

    private fun supervise() {
        var crashes = 0
        try {
            while (!stopping) {
                publish(Status.STARTING)
                ws.ensure().onFailure { publish(Status.FAILED, it.message); return }
                Scripts.install(this, paths)
                if (stopping) break
                Scripts.installBuiltinExtensions(this, paths)
                if (stopping) break
                token = newToken()
                val pb = try { proot.command("exec ${Config.SCRIPTS_DIR}/start-ide.sh",
                    mapOf("VSC_PORT" to Config.IDE_PORT.toString())) }
                    catch (e: Exception) { publish(Status.FAILED, e.message); return }
                val p = pb.start()
                process = p
                if (stopping) { killProcess(); break }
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

    @Synchronized private fun killProcess() {
        val p = process ?: return
        try {
            if (p.isAlive) {
                p.destroy()
                if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly()
            }
        } catch (_: Exception) { try { p.destroyForcibly() } catch (_: Exception) {} }
        finally { if (process === p) process = null }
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
