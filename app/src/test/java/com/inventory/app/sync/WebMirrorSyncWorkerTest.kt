package com.inventory.app.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker.Result
import androidx.work.NetworkType
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.inventory.app.sync.SyncException.Reason
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class WebMirrorSyncWorkerTest {
    private suspend fun work(sync: suspend () -> Unit) =
        TestListenableWorkerBuilder<WebMirrorSyncWorker>(ApplicationProvider.getApplicationContext<Context>())
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(c: Context, name: String, p: WorkerParameters) = WebMirrorSyncWorker(c, p, sync)
            }).build().doWork()

    @Test fun `without a mirror nothing is scheduled`() = assertNull(webSyncRequest(SyncSettings()))

    @Test fun `it runs every six hours on the chosen network`() {
        val wifi = webSyncRequest(SyncSettings("https://m.example"))!!.workSpec
        assertEquals(TimeUnit.HOURS.toMillis(6), wifi.intervalDuration)
        assertEquals(NetworkType.UNMETERED, wifi.constraints.requiredNetworkType)
        val any = webSyncRequest(SyncSettings("https://m.example", wifiOnly = false))!!.workSpec
        assertEquals(NetworkType.CONNECTED, any.constraints.requiredNetworkType)
    }

    @Test fun `only problems that can pass are tried again`() = runTest {
        assertEquals(Result.success(), work { })
        for (reason in Reason.entries) {
            val expected = if (reason in setOf(Reason.OFFLINE, Reason.BUSY, Reason.FAILED)) Result.retry() else Result.failure()
            assertEquals(reason.name, expected, work { throw SyncException(reason, "x") })
        }
    }
}
