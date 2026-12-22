package com.vscoderoid.pro

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Looks for newer official versions of installed toolchain software about once a day. Android decides the exact moment
 * (battery not low, network connected, Doze rules). It starts nothing permanent: one short run inside Debian, then it ends.
 * It only DISCOVERS (writes /root/.vscoderoid/updates.json); installing always needs the user's tap.
 */
class UpdateCheckWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {

    override fun doWork(): ListenableWorker.Result {
        val paths = Paths(applicationContext)
        val tools = "${Config.ENGINE_DIR}/extensions/vscoderoid-tools/updates.js"
        // Nothing to do before the engine and the built-in extension exist (first start not finished).
        if (!paths.inRootfs(tools).exists() || !paths.inRootfs("${Config.ENGINE_DIR}/node").exists()) {
            try { AppUpdater.notifyIfNew(applicationContext) } catch (_: Exception) {}
            return ListenableWorker.Result.success()
        }
        val log = Logger(File(paths.logs, "update-check.log"))
        // Proof that the background check ran: visible from inside Debian too -> cat /root/.vscoderoid/update-worker.log
        val proof = paths.inRootfs("/root/.vscoderoid/update-worker.log")
        fun mark(t: String) { try { proof.parentFile?.mkdirs(); proof.appendText("${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())} $t\n"); if (proof.length() > 60_000) proof.writeText(proof.readLines().takeLast(100).joinToString("\n") + "\n") } catch (_: Exception) {} }
        mark("worker start (attempt $runAttemptCount)")
        val code = try {
            ProotRunner(paths, WorkspaceStore(applicationContext))
                .run("timeout 900 ${Config.ENGINE_DIR}/node $tools --check --apt", log)
        } catch (e: Exception) {
            log.i("update check failed: ${e.message}"); -1
        }
        mark("worker end exit=$code")
        // App update (own release) and the read-only engine audit: each never fails the worker and stays silent offline.
        try { AppUpdater.notifyIfNew(applicationContext); mark("app update check done") } catch (e: Exception) { mark("app update check error: ${e.message}") }
        try { EngineAudit.run(applicationContext, paths); mark("engine audit written") } catch (e: Exception) { mark("engine audit error: ${e.message}") }
        // A crash is retried at most 3 times (WorkManager backs off exponentially); a normal "offline" run exits 0 and is
        // retried by the 24 h schedule and by updates.js's own back-off.
        return if (code == 0 || runAttemptCount >= 3) ListenableWorker.Result.success() else ListenableWorker.Result.retry()
    }

    companion object {
        private const val NAME = "toolchain-update-check"

        fun schedule(ctx: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()
            val req = PeriodicWorkRequest.Builder(UpdateCheckWorker::class.java, 24, TimeUnit.HOURS)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, req)
            // One extra early check (~2 min after start) at most every 12 h, so a fresh install does not wait a day for its first result.
            val sp = ctx.getSharedPreferences("update_check", Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            if (now - sp.getLong("early", 0L) > 12 * 3600_000L) {
                sp.edit().putLong("early", now).apply()
                val once = androidx.work.OneTimeWorkRequest.Builder(UpdateCheckWorker::class.java)
                    .setConstraints(constraints).setInitialDelay(2, TimeUnit.MINUTES).build()
                WorkManager.getInstance(ctx).enqueueUniqueWork("$NAME-early", androidx.work.ExistingWorkPolicy.REPLACE, once)
            }
        }
    }
}
