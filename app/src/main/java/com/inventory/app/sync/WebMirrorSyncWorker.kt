package com.inventory.app.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.inventory.app.InventoryApplication
import java.util.concurrent.TimeUnit

private const val WORK_NAME = "web-mirror-sync"

internal fun webSyncRequest(settings: SyncSettings): PeriodicWorkRequest? {
    if (settings.url == null) return null
    val network = if (settings.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
    return PeriodicWorkRequestBuilder<WebMirrorSyncWorker>(6, TimeUnit.HOURS)
        .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES)
        .build()
}

class WebSyncScheduler(private val context: Context) {
    fun apply(settings: SyncSettings) {
        val manager = WorkManager.getInstance(context)
        val request = webSyncRequest(settings)
        if (request == null) {
            manager.cancelUniqueWork(WORK_NAME)
        } else {
            manager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}

/** Android stops a worker after about ten minutes. Each file counts by itself, so the next run continues from there. */
class WebMirrorSyncWorker(
    context: Context,
    params: WorkerParameters,
    private val sync: suspend () -> Unit,
) : CoroutineWorker(context, params) {
    @Suppress("unused") // WorkManager creates the worker through this constructor.
    constructor(context: Context, params: WorkerParameters) : this(
        context,
        params,
        { (context.applicationContext as InventoryApplication).container.syncEngine.sync() },
    )

    /** The engine records problems, and the Web Sync screen shows them. */
    override suspend fun doWork(): Result = try {
        sync()
        Result.success()
    } catch (e: SyncException) {
        if (e.reason.retry) Result.retry() else Result.failure()
    }
}
