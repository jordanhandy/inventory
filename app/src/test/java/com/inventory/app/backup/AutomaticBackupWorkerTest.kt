package com.inventory.app.backup

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class AutomaticBackupWorkerTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before fun setUp() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun worker(attempt: Int = 0, run: suspend () -> Unit) =
        TestListenableWorkerBuilder<AutomaticBackupWorker>(context)
            .setRunAttemptCount(attempt)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(c: Context, name: String, p: WorkerParameters) = AutomaticBackupWorker(c, p, run)
            }).build()

    private fun notifications() = shadowOf(context.getSystemService(NotificationManager::class.java)).size()

    @Test fun `disabled or folderless settings schedule nothing`() {
        assertNull(backupRequest(BackupSettings(enabled = false, folderUri = "content://x")))
        assertNull(backupRequest(BackupSettings(enabled = true, folderUri = null)))
    }

    @Test fun `settings map to interval and constraints`() {
        val spec = backupRequest(
            BackupSettings(true, BackupFrequency.WEEKLY, chargingOnly = true, unmeteredOnly = true, folderUri = "content://x"),
        )!!.workSpec
        assertEquals(TimeUnit.DAYS.toMillis(7), spec.intervalDuration)
        assertTrue(spec.constraints.requiresCharging())
        assertEquals(NetworkType.UNMETERED, spec.constraints.requiredNetworkType)
        val plain = backupRequest(BackupSettings(true, folderUri = "content://x"))!!.workSpec
        assertEquals(NetworkType.NOT_REQUIRED, plain.constraints.requiredNetworkType)
    }

    @Test fun `success returns success without a notification`() = runTest {
        assertEquals(ListenableWorker.Result.success(), worker { }.doWork())
        assertEquals(0, notifications())
    }

    @Test fun `io errors retry then fail with a notification`() = runTest {
        assertEquals(ListenableWorker.Result.retry(), worker(0) { throw IOException("offline") }.doWork())
        assertEquals(0, notifications())
        assertEquals(ListenableWorker.Result.failure(), worker(2) { throw IOException("offline") }.doWork())
        assertEquals(1, notifications())
    }

    @Test fun `lost folder access and bad configuration never retry`() {
        assertFalse(shouldRetry(SecurityException(), 0))
        assertFalse(shouldRetry(IllegalStateException(), 0))
        assertFalse(shouldRetry(FileNotFoundException(), 0))
        assertTrue(shouldRetry(BackupException(BackupException.Reason.BUSY, "busy"), 0))
        assertFalse(shouldRetry(BackupException(BackupException.Reason.WRONG_PASSPHRASE, "x"), 0))
    }
}
