package com.inventory.app.backup

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Data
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

    private fun worker(attempt: Int = 0, input: Data = Data.EMPTY, run: suspend (String) -> Unit) =
        TestListenableWorkerBuilder<AutomaticBackupWorker>(context)
            .setRunAttemptCount(attempt)
            .setInputData(input)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(c: Context, name: String, p: WorkerParameters) = AutomaticBackupWorker(c, p, run)
            }).build()

    private fun notifications() = shadowOf(context.getSystemService(NotificationManager::class.java)).size()

    private val folder = BackupTarget("a", "Folder", "content://a")

    @Test fun `disabled settings schedule nothing`() {
        assertNull(backupRequest(BackupSettings(enabled = false), folder))
    }

    @Test fun `settings map to interval and constraints of each destination`() {
        val settings = BackupSettings(true, BackupFrequency.WEEKLY, chargingOnly = true)
        val spec = backupRequest(settings, folder.copy(unmeteredOnly = true))!!.workSpec
        assertEquals(TimeUnit.DAYS.toMillis(7), spec.intervalDuration)
        assertTrue(spec.constraints.requiresCharging())
        assertEquals(NetworkType.UNMETERED, spec.constraints.requiredNetworkType)
        assertEquals(NetworkType.NOT_REQUIRED, backupRequest(settings, folder)!!.workSpec.constraints.requiredNetworkType)
    }

    @Test fun `a server needs a network`() {
        val nas = BackupTarget("n", "NAS", "https://nas.example/backups")
        assertEquals(NetworkType.CONNECTED, backupRequest(BackupSettings(true), nas)!!.workSpec.constraints.requiredNetworkType)
        assertEquals(NetworkType.UNMETERED, backupRequest(BackupSettings(true), nas.copy(unmeteredOnly = true))!!.workSpec.constraints.requiredNetworkType)
    }

    @Test fun `each job backs up its own destination, and a job from an older version the first one`() = runTest {
        val ran = mutableListOf<String>()
        worker(input = backupRequest(BackupSettings(true), folder)!!.workSpec.input) { ran += it }.doWork()
        worker { ran += it }.doWork()
        assertEquals(listOf("a", FIRST_TARGET), ran)
        assertEquals("automatic-backup", workName(FIRST_TARGET))
        assertEquals("automatic-backup-a", workName("a"))
    }

    @Test fun `failures of two destinations are two notifications with their names`() = runTest {
        for (name in listOf("Folder", "NAS")) {
            val input = backupRequest(BackupSettings(true), BackupTarget(name, name, "content://$name"))!!.workSpec.input
            worker(2, input) { throw IOException("offline") }.doWork()
        }
        val shown = shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications.map { it.extras.getCharSequence("android.text").toString() }
        assertEquals(2, shown.size)
        assertTrue(shown.toString(), shown.any { it.startsWith("Folder: ") } && shown.any { it.startsWith("NAS: ") })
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
