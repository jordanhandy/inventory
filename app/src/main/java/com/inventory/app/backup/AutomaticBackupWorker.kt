package com.inventory.app.backup

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.inventory.app.InventoryApplication
import com.inventory.app.MainActivity
import com.inventory.app.R
import kotlinx.coroutines.CancellationException
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.TimeUnit

private const val TARGET_ID = "target"
private const val TARGET_NAME = "name"
private const val CHANNEL_ID = "backups"
private const val PROGRESS_ID = 8746
private const val FAILURE_ID = 8747

internal fun workName(targetId: String) = if (targetId == FIRST_TARGET) "automatic-backup" else "automatic-backup-$targetId"

internal fun backupRequest(settings: BackupSettings, target: BackupTarget): PeriodicWorkRequest? {
    if (!settings.enabled) return null
    val constraints = Constraints.Builder()
        .setRequiresCharging(settings.chargingOnly)
        .setRequiredNetworkType(
            when {
                target.unmeteredOnly -> NetworkType.UNMETERED
                target.isServer -> NetworkType.CONNECTED
                else -> NetworkType.NOT_REQUIRED
            },
        )
        .build()
    return PeriodicWorkRequestBuilder<AutomaticBackupWorker>(settings.frequency.days, TimeUnit.DAYS)
        .setConstraints(constraints)
        .setInputData(workDataOf(TARGET_ID to target.id, TARGET_NAME to target.name))
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES)
        .build()
}

class BackupScheduler(private val context: Context) {
    fun apply(settings: BackupSettings) {
        val manager = WorkManager.getInstance(context)
        for (target in settings.destinations) {
            val request = backupRequest(settings, target)
            if (request == null) {
                cancel(target.id)
            } else {
                manager.enqueueUniquePeriodicWork(workName(target.id), ExistingPeriodicWorkPolicy.UPDATE, request)
            }
        }
    }

    fun cancel(targetId: String) {
        WorkManager.getInstance(context).cancelUniqueWork(workName(targetId))
    }
}

internal fun shouldRetry(error: Exception, attempt: Int): Boolean = attempt < 2 && when (error) {
    is BackupException -> error.reason == BackupException.Reason.BUSY || error.reason == BackupException.Reason.DAMAGED
    is BackupServerException -> error.temporary
    is FileNotFoundException -> false
    is IOException -> true
    else -> false
}

class AutomaticBackupWorker(
    context: Context,
    params: WorkerParameters,
    private val runBackup: suspend (String) -> Unit,
) : CoroutineWorker(context, params) {
    @Suppress("unused") // WorkManager creates the worker through this constructor.
    constructor(context: Context, params: WorkerParameters) : this(
        context,
        params,
        { (context.applicationContext as InventoryApplication).container.backupRunner.run(it, automatic = true) },
    )

    override suspend fun doWork(): Result {
        try {
            setForeground(foregroundInfo())
        } catch (e: IllegalStateException) {
            // ponytail: Android can refuse this from the background, leaving a ~10 minute limit.
            // Incremental backups are the upgrade path if large libraries time out.
            Log.i("BackupWorker", "Running without foreground priority")
        }
        return try {
            // Jobs from versions with a single folder carry no ID.
            runBackup(inputData.getString(TARGET_ID) ?: FIRST_TARGET)
            Result.success()
        } catch (e: CancellationException) {
            // Turning the schedule off also cancels a running backup, which is not a failure.
            if (stopReason != WorkInfo.STOP_REASON_CANCELLED_BY_APP) {
                notifyFailure("The backup was stopped before it finished")
            }
            throw e
        } catch (e: Exception) {
            if (shouldRetry(e, runAttemptCount)) {
                Result.retry()
            } else {
                notifyFailure(backupErrorMessage(e))
                Result.failure()
            }
        }
    }

    private fun manager(): NotificationManager =
        applicationContext.getSystemService(NotificationManager::class.java).also {
            it.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, applicationContext.getString(R.string.backup_channel_name), NotificationManager.IMPORTANCE_DEFAULT),
            )
        }

    private fun notification(title: Int, text: String?, ongoing: Boolean): Notification {
        val open = PendingIntent.getActivity(
            applicationContext, 0, Intent(applicationContext, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle(applicationContext.getString(title))
            .setContentText(text)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .build()
    }

    private fun foregroundInfo(): ForegroundInfo {
        manager()
        return ForegroundInfo(
            PROGRESS_ID,
            notification(R.string.backup_running, null, ongoing = true),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    private fun notifyFailure(message: String) {
        val text = inputData.getString(TARGET_NAME)?.let { "$it: $message" } ?: message
        manager().notify(inputData.getString(TARGET_ID), FAILURE_ID, notification(R.string.backup_failed, text, ongoing = false))
    }
}
