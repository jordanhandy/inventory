package com.inventory.app.ui.tools

import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.inventory.app.sync.FakeMirror
import com.inventory.app.sync.SYNC_TOKEN
import com.inventory.app.sync.SyncException
import com.inventory.app.sync.SyncSettings
import com.inventory.app.sync.TestPhone
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class WebSyncViewModelTest {
    @get:Rule val temp = TemporaryFolder()
    private val mirror = FakeMirror()
    private val scheduled = mutableListOf<SyncSettings>()
    private lateinit var phone: TestPhone
    private lateinit var vm: WebSyncViewModel

    @Before fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        phone = TestPhone(ApplicationProvider.getApplicationContext(), temp.newFolder(), mirror)
        vm = WebSyncViewModel(phone.engine, phone.settings, scheduled::add)
    }

    @After fun tearDown() {
        // Closing Room while the view model still uses it can deadlock.
        runBlocking { vm.viewModelScope.coroutineContext.job.cancelAndJoin() }
        Dispatchers.resetMain()
        phone.db.close()
    }

    private suspend fun await(match: (WebSyncUiState) -> Boolean) = withContext(Dispatchers.Default) {
        withTimeout(5_000) { vm.uiState.first(match) }
    }

    private suspend fun connect() {
        vm.connect("https://mirror.example", "SECRET")
        // This message comes last. The address shows up before the schedule is set.
        await { it.settings.url != null && !it.running && it.message.orEmpty().startsWith("Connected") }
    }

    @Test fun `a tested mirror is saved and scheduled, and the token is not shown`() = runBlocking {
        mirror.onHealth = { throw SyncException(SyncException.Reason.BAD_TOKEN, "rejected") }
        vm.connect("https://mirror.example", "SECRET")
        await { it.message == "rejected" }
        vm.connect("nonsense", "SECRET")
        await { it.message.orEmpty().startsWith("Enter a full address") }
        assertTrue(scheduled.isEmpty())
        assertNull(phone.settings.settings().url)

        mirror.onHealth = {}
        connect()
        assertEquals("https://mirror.example", scheduled.single().url)
        assertFalse(vm.uiState.value.toString().contains("SECRET"))
    }

    @Test fun `the network choice changes the schedule`() = runBlocking {
        connect()
        vm.setWifiOnly(false)
        await { !it.settings.wifiOnly }
        assertEquals(SyncSettings("https://mirror.example", wifiOnly = false), scheduled.last())
    }

    @Test fun `a sync shows that it runs and how it ended`() = runBlocking {
        connect(); phone.item("drill")
        val release = CompletableDeferred<Unit>()
        mirror.onHealth = { release.await() }
        vm.sync()
        await { it.running }
        release.complete(Unit)
        assertTrue(await { it.last != null && !it.running }.last!!.success)
        mirror.onHealth = { throw SyncException(SyncException.Reason.OFFLINE, "offline") }
        vm.sync()
        assertEquals("offline", await { it.last?.success == false }.last!!.error)
    }

    @Test fun `stop ends a running sync`() = runBlocking {
        connect()
        val reached = CompletableDeferred<Unit>()
        mirror.onHealth = { reached.complete(Unit); awaitCancellation() }
        vm.sync(); reached.await()
        vm.stop()
        assertFalse(await { it.last != null && !it.running }.last!!.success)
    }

    @Test fun `a sync started elsewhere shows up too`() = runBlocking {
        connect()
        mirror.onHealth = { await { it.running } }
        phone.engine.sync()
        assertTrue(await { it.last != null }.last!!.success)
    }

    @Test fun `a conflict can be solved both ways`() = runBlocking {
        val other = TestPhone(ApplicationProvider.getApplicationContext(), temp.newFolder(), mirror).connected()
        other.item("saw"); other.engine.sync(); other.db.close()
        phone.item("drill")
        connect(); vm.sync()
        await { it.last?.conflict == true && !it.running }
        vm.recover()
        await { it.last?.success == true && !it.running }
        assertEquals(listOf("saw"), phone.repo.listItems().map { it.item.id })

        mirror.version += 10; mirror.inventoryId = "stranger"
        vm.sync()
        await { it.last?.conflict == true && !it.running }
        vm.sync(replaceMirror = true)
        await { it.last?.success == true && !it.running }
        assertEquals(phone.source.state().inventoryId, mirror.inventoryId)
    }

    @Test fun `disconnecting removes everything and the schedule`() = runBlocking {
        connect(); vm.sync(); await { it.last != null && !it.running }
        vm.disconnect()
        await { it.settings.url == null && it.last == null }
        assertNull(phone.secrets.get(SYNC_TOKEN))
        assertEquals(SyncSettings(), scheduled.last())
    }
}
