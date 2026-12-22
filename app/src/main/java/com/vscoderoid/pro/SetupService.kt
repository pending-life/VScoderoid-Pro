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
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Runs the first-time setup as a foreground service. The setup therefore keeps running when the user switches to another app, when
 * a system picker is open or the screen is off; Android no longer kills the process in the middle of the download or extraction.
 * Every step is resumable, so even if the process dies the next start continues from the saved state and the partial download.
 */
class SetupService : Service() {
    companion object {
        private const val CHANNEL = "setup"
        @Volatile var running = false
        @Volatile var last: SetupManager.Progress? = null
        val listeners = CopyOnWriteArraySet<(SetupManager.Progress) -> Unit>()

        fun start(ctx: Context) {
            if (running) return
            ContextCompat.startForegroundService(ctx, Intent(ctx, SetupService::class.java))
        }
    }

    @Volatile private var cancelled = false
    private var worker: Thread? = null
    private var wake: PowerManager.WakeLock? = null
    private var lastNotifyPct = -1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        ServiceCompat.startForeground(this, 2, notification(0, "Preparing...", true), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (worker?.isAlive == true) return START_NOT_STICKY
        running = true; cancelled = false
        try {
            wake = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vscoderoid:setup").apply { acquire(3 * 60 * 60 * 1000L) }
        } catch (_: Exception) {}
        Downloader.online = { Net.online(applicationContext) }
        worker = Thread({
            try { work() } catch (e: Throwable) {
                running = false
                try { CrashLog.write(Paths(this).logs, "setup-worker", e) } catch (_: Exception) {}
                try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
                stopSelf()
            }
        }, "setup-worker").also { it.start() }
        return START_NOT_STICKY
    }

    private fun work() {
        val paths = Paths(this); val ws = WorkspaceStore(this)
        val setup = SetupManager(this, paths, ProotRunner(paths, ws))
        var ok = false
        try {
            ok = setup.run({ cancelled }) { p ->
                last = p
                listeners.forEach { it(p) }
                val pct = (p.overall * 100).toInt()
                if (pct != lastNotifyPct) {
                    lastNotifyPct = pct
                    try { getSystemService(NotificationManager::class.java).notify(2, notification(pct, p.title, false)) } catch (_: Exception) {}
                }
            }
        } finally {
            running = false
            try { wake?.release() } catch (_: Exception) {}
        }
        if (ok) {
            // Hand over to the IDE right away, also when the app is not on screen. If Android refuses a background start,
            // the app starts the IDE the next time it is opened.
            try { IdeService.start(this) } catch (_: Exception) {}
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { cancelled = true; super.onDestroy() }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "First-time setup", NotificationManager.IMPORTANCE_LOW))
    }

    private fun notification(pct: Int, text: String, indeterminate: Boolean): Notification {
        val open = PendingIntent.getActivity(this, 10, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("Setting up VScoderoid Pro")
            .setContentText(if (indeterminate) text else "$pct% \u00B7 $text")
            .setProgress(100, pct, indeterminate)
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).build()
    }
}
