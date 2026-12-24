package com.tribackup.app.backup

import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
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
import kotlinx.coroutines.CancellationException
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
        val saved = repo.settings.current()
        val choice = if (scheduled) null else readChoice()
        // A stopped app gets no messages until it's opened again, and a stopped VPN cuts the connection.
        // Nobody is there to reopen them after a scheduled backup, so it leaves apps running.
        val s = if (scheduled) saved.copy(stopAppBeforeBackup = false) else choice?.applyTo(saved) ?: saved
        Operations.update { it.copy(place = s.storageType) }
        val engine = try {
            repo.engine(interactive = false, s = s)
        } catch (e: Exception) {
            finish("Backup failed: ${e.message}", emptyList())
            return Result.failure()
        }

        val apps = if (scheduled) {
            AppScanner.scan(ctx, s.includeSystemApps)
        } else {
            readSelection(ctx).mapNotNull { AppScanner.get(ctx, it) }
        }

        val errors = mutableListOf<String>()
        val results = mutableListOf<Operations.AppResult>()
        fun record(app: AppEntry, outcome: Operations.Outcome, note: String? = null) {
            results += Operations.AppResult(app.packageName, app.label, outcome, note)
            Operations.update { it.copy(results = results.toList()) }
        }
        var done = 0
        var skipped = 0
        var notified = 0L
        for ((i, app) in apps.withIndex()) {
            if (isStopped) break
            Operations.update { it.copy(current = i + 1, total = apps.size, item = app.label, packageName = app.packageName, step = "") }
            // Android drops notifications that come too fast, and then the result at the end is lost too.
            val now = SystemClock.elapsedRealtime()
            if (now - notified >= 1_000) {
                notified = now
                runCatching { setForeground(foreground(app.label, i + 1, apps.size)) }
            }
            try {
                if (scheduled && s.scheduleSkipUnchanged && isUnchanged(engine, app)) {
                    skipped++
                    record(app, Operations.Outcome.SKIPPED)
                    continue
                }
                if (choice?.existing == ExistingBackup.SKIP && hasThisVersion(engine, app)) {
                    skipped++
                    record(app, Operations.Outcome.SKIPPED)
                    continue
                }
                val replace = choice?.existing == ExistingBackup.REPLACE
                engine.backup(app, replaceSameVersion = replace) { step -> Operations.update { it.copy(step = step) } }
                done++
                record(app, Operations.Outcome.DONE)
            } catch (e: CancellationException) {
                finish("Backup cancelled. Backed up $done of ${apps.size} apps", errors, results)
                throw e
            } catch (e: Exception) {
                errors += "${app.label}: ${e.message}"
                Operations.update { it.copy(errors = errors.toList()) }
                record(app, Operations.Outcome.FAILED, e.message)
            }
        }
        val summary = buildString {
            if (isStopped) append("Backup cancelled. ")
            append("Backed up $done of ${apps.size} apps")
            if (skipped > 0) append(", $skipped already backed up")
            if (errors.isNotEmpty()) append(", ${errors.size} failed")
        }
        finish(summary, errors, results)
        return Result.success()
    }

    /** APK-only backups of an unchanged version add nothing; data backups always run. */
    private suspend fun isUnchanged(engine: BackupEngine, app: AppEntry): Boolean {
        if (engine.plannedParts(app.packageName).isNotEmpty()) return false
        val latest = engine.listBackups(app.packageName).firstOrNull() ?: return false
        return latest.meta.versionCode == app.versionCode && latest.meta.apks.isNotEmpty()
    }

    private suspend fun hasThisVersion(engine: BackupEngine, app: AppEntry) =
        engine.listBackups(app.packageName).any { it.meta.versionCode == app.versionCode }

    private fun readChoice(): BackupChoice? {
        val existing = inputData.getString(KEY_EXISTING) ?: return null
        return BackupChoice(
            apk = inputData.getBoolean(KEY_APK, true),
            data = inputData.getBoolean(KEY_DATA, false),
            externalData = inputData.getBoolean(KEY_EXT_DATA, false),
            obb = inputData.getBoolean(KEY_OBB, false),
            permissions = inputData.getBoolean(KEY_PERMISSIONS, false),
            existing = ExistingBackup.valueOf(existing),
            place = StorageType.valueOf(inputData.getString(KEY_PLACE) ?: return null),
        )
    }

    private fun finish(summary: String, errors: List<String>, results: List<Operations.AppResult> = emptyList()) {
        Operations.set(Operations.Progress(running = false, summary = summary, errors = errors, results = results.toList(), place = Operations.state.value.place))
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
        private const val KEY_APK = "apk"
        private const val KEY_DATA = "data"
        private const val KEY_EXT_DATA = "ext_data"
        private const val KEY_OBB = "obb"
        private const val KEY_PERMISSIONS = "permissions"
        private const val KEY_EXISTING = "existing"
        private const val KEY_PLACE = "place"
        private const val NOTIF_PROGRESS = 1
        private const val NOTIF_RESULT = 2
        private const val WORK_PERIODIC = "scheduled_backup"
        private const val WORK_MANUAL = "manual_backup"

        private fun selectionFile(ctx: Context) = File(ctx.filesDir, "pending_backup.txt")
        private fun readSelection(ctx: Context) =
            selectionFile(ctx).takeIf { it.exists() }?.readLines()?.filter { it.isNotBlank() }.orEmpty()

        fun runNow(ctx: Context, packages: List<String>, choice: BackupChoice) {
            selectionFile(ctx).writeText(packages.joinToString("\n"))
            val req = OneTimeWorkRequestBuilder<BackupWorker>()
                .setInputData(
                    workDataOf(
                        KEY_APK to choice.apk,
                        KEY_DATA to choice.data,
                        KEY_EXT_DATA to choice.externalData,
                        KEY_OBB to choice.obb,
                        KEY_PERMISSIONS to choice.permissions,
                        KEY_PLACE to choice.place.name,
                        KEY_EXISTING to choice.existing.name,
                    )
                )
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
                s.storageType == StorageType.LOCAL -> NetworkType.NOT_REQUIRED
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
