package com.tribackup.app.backup

import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.tribackup.app.App
import com.tribackup.app.R
import com.tribackup.app.settings.AppSettings
import com.tribackup.app.settings.StorageType
import java.io.File
import java.util.concurrent.TimeUnit

class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo = foreground("Preparing backup…", 0, 0)

    private fun foreground(text: String, cur: Int, total: Int): ForegroundInfo {
        val n = NotificationCompat.Builder(applicationContext, App.CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat_backup)
            .setContentTitle("Backing up apps")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(total, cur, total == 0)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(NOTIF_PROGRESS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else ForegroundInfo(NOTIF_PROGRESS, n)
    }

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val scheduled = inputData.getBoolean(KEY_SCHEDULED, false)
        runCatching { setForeground(foreground("Preparing…", 0, 0)) }
        Operations.set(Operations.Progress(running = true, title = "Backup", step = "Preparing…"))

        val repo = App.repo(ctx)
        val engine = try {
            repo.engine(interactive = false)
        } catch (e: Exception) {
            finish("Backup failed: ${e.message}", emptyList())
            return Result.failure()
        }
        val s = repo.settings.current()

        val apps = if (scheduled) {
            AppScanner.scan(ctx, s.includeSystemApps)
        } else {
            readSelection(ctx).mapNotNull { AppScanner.get(ctx, it) }
        }

        val errors = mutableListOf<String>()
        var done = 0
        var skipped = 0
        for ((i, app) in apps.withIndex()) {
            if (isStopped) break
            Operations.update { it.copy(current = i + 1, total = apps.size, item = app.label, step = "") }
            runCatching { setForeground(foreground(app.label, i + 1, apps.size)) }
            try {
                if (scheduled && s.scheduleSkipUnchanged && isUnchanged(engine, app)) {
                    skipped++
                    continue
                }
                engine.backup(app) { step -> Operations.update { it.copy(step = step) } }
                done++
            } catch (e: Exception) {
                errors += "${app.label}: ${e.message}"
                Operations.update { it.copy(errors = errors.toList()) }
            }
        }
        val summary = buildString {
            append("Backed up $done of ${apps.size} apps")
            if (skipped > 0) append(", $skipped unchanged")
            if (errors.isNotEmpty()) append(", ${errors.size} failed")
        }
        finish(summary, errors)
        return Result.success()
    }

    /** APK-only backups of an unchanged version add nothing; data backups always run. */
    private suspend fun isUnchanged(engine: BackupEngine, app: AppEntry): Boolean {
        if (engine.plannedParts(app.packageName).isNotEmpty()) return false
        val latest = engine.listBackups(app.packageName).firstOrNull() ?: return false
        return latest.meta.versionCode == app.versionCode && latest.meta.apks.isNotEmpty()
    }

    private fun finish(summary: String, errors: List<String>) {
        Operations.set(Operations.Progress(running = false, summary = summary, errors = errors))
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        val n = NotificationCompat.Builder(applicationContext, App.CHANNEL_RESULT)
            .setSmallIcon(R.drawable.ic_stat_backup)
            .setContentTitle(summary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(errors.take(10).joinToString("\n")))
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(NOTIF_RESULT, n) }
    }

    companion object {
        const val KEY_SCHEDULED = "scheduled"
        private const val NOTIF_PROGRESS = 1
        private const val NOTIF_RESULT = 2
        private const val WORK_PERIODIC = "scheduled_backup"
        private const val WORK_MANUAL = "manual_backup"

        private fun selectionFile(ctx: Context) = File(ctx.filesDir, "pending_backup.txt")
        private fun readSelection(ctx: Context) =
            selectionFile(ctx).takeIf { it.exists() }?.readLines()?.filter { it.isNotBlank() }.orEmpty()

        fun runNow(ctx: Context, packages: List<String>) {
            selectionFile(ctx).writeText(packages.joinToString("\n"))
            val req = OneTimeWorkRequestBuilder<BackupWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(WORK_MANUAL, ExistingWorkPolicy.KEEP, req)
        }

        fun cancel(ctx: Context) {
            WorkManager.getInstance(ctx).cancelUniqueWork(WORK_MANUAL)
            WorkManager.getInstance(ctx).cancelUniqueWork(WORK_PERIODIC)
        }

        fun applySchedule(ctx: Context, s: AppSettings) {
            val wm = WorkManager.getInstance(ctx)
            if (!s.scheduleEnabled) {
                wm.cancelUniqueWork(WORK_PERIODIC)
                return
            }
            val network = when {
                s.storageType != StorageType.WEBDAV -> NetworkType.NOT_REQUIRED
                s.scheduleRequireUnmetered -> NetworkType.UNMETERED
                else -> NetworkType.CONNECTED
            }
            val constraints = Constraints.Builder()
                .setRequiresCharging(s.scheduleRequireCharging)
                .setRequiresBatteryNotLow(true)
                .setRequiredNetworkType(network)
                .build()
            val req = PeriodicWorkRequestBuilder<BackupWorker>(s.scheduleIntervalHours.toLong(), TimeUnit.HOURS)
                .setConstraints(constraints)
                .setInputData(workDataOf(KEY_SCHEDULED to true))
                .build()
            wm.enqueueUniquePeriodicWork(WORK_PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, req)
        }
    }
}
