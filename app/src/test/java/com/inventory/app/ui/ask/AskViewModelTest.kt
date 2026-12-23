package com.inventory.app.ui.ask

import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.inventory.app.ai.AiQueryEngine
import com.inventory.app.ai.AiSettingsStore
import com.inventory.app.ai.Availability
import com.inventory.app.ai.FakeCloud
import com.inventory.app.ai.FakeOnDevice
import com.inventory.app.ai.InventoryRetriever
import com.inventory.app.data.InventoryDatabase
import com.inventory.app.data.SyncMetaDao
import com.inventory.app.data.SyncMetaEntity
import com.inventory.app.model.Item
import com.inventory.app.ui.FakeInventoryRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AskViewModelTest {
    private lateinit var db: InventoryDatabase
    private lateinit var settings: AiSettingsStore
    private lateinit var vm: AskViewModel
    private val local = FakeOnDevice()
    private val cloud = FakeCloud()

    @Before fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        db = InventoryDatabase.inMemory(ApplicationProvider.getApplicationContext())
        settings = AiSettingsStore(db.syncMetaDao())
        val repo = FakeInventoryRepository()
        runBlocking { repo.upsertItem(Item(id = "d", name = "Drill", serialNumber = "SN-1234", createdAt = 1, updatedAt = 1)) }
        vm = AskViewModel(AiQueryEngine(InventoryRetriever(repo), settings, listOf(local, cloud)), settings)
    }

    @After fun tearDown() {
        runBlocking { vm.viewModelScope.coroutineContext.job.cancelAndJoin() }
        Dispatchers.resetMain()
        db.close()
    }

    private suspend fun await(match: (AskUiState) -> Boolean) = withContext(Dispatchers.Default) {
        withTimeout(5_000) { vm.uiState.first(match) }
    }

    private suspend fun answered(count: Int) = await { s -> !s.busy && s.exchanges.size == count && s.confirm == null }

    private suspend fun useCloud() { settings.update { it.copy(cloudEnabled = true, providerId = "cloud") } }

    @Test fun `answers with links and keeps the prompt for inspection`() = runBlocking {
        vm.ask("Where is my drill?")
        val done = answered(1).exchanges.single()
        assertEquals("It is here [#1]", done.answer)
        assertEquals("d", done.citations.single().detail.item.id)
        assertSame(local.prompts.single(), done.prompt)
        assertNull(done.error)
    }

    @Test fun `follow-ups carry the earlier answer`() = runBlocking {
        vm.ask("Where is my drill?"); answered(1)
        vm.ask("How old is it?"); answered(2)
        assertTrue(local.prompts.last().user.contains("Where is my drill?"))
        assertTrue(local.prompts.last().user.contains("It is here"))
    }

    @Test fun `a cloud question waits for approval and sends nothing before it`() = runBlocking {
        useCloud()
        vm.ask("drill")
        val shown = await { it.confirm != null }.confirm!!
        assertTrue(cloud.prompts.isEmpty())
        vm.confirmSend()
        assertEquals("Serial SN-1234 [#1]", answered(1).exchanges.single().answer)
        assertSame(shown.prompt, cloud.prompts.single())
    }

    @Test fun `declining removes the question and sends nothing`() = runBlocking {
        useCloud()
        vm.ask("drill"); await { it.confirm != null }
        vm.cancelSend()
        assertTrue(answered(0).exchanges.isEmpty())
        assertTrue(cloud.prompts.isEmpty())
    }

    @Test fun `stop keeps the text so far and allows the next question`() = runBlocking {
        local.chunks = flow { emit("Partly"); awaitCancellation() }
        vm.ask("drill"); await { it.exchanges.singleOrNull()?.answer == "Partly" }
        vm.stop()
        assertEquals("Partly", answered(1).exchanges.single().answer)
        local.chunks = flow { emit("Full") }
        vm.ask("drill")
        assertEquals("Full", answered(2).exchanges.last().answer)
        assertFalse("an unfinished answer is not history", local.prompts.last().user.contains("Partly"))
    }

    @Test fun `a question stopped before the answer starts is marked as interrupted`() = runBlocking {
        local.chunks = flow { awaitCancellation() }
        vm.ask("drill"); await { it.exchanges.singleOrNull()?.prompt != null }
        vm.stop()
        assertTrue(answered(1).exchanges.single().interrupted)
        local.chunks = flow { emit("Full") }
        vm.ask("drill")
        assertFalse(answered(2).exchanges.last().interrupted)
    }

    @Test fun `errors stay with their question`() = runBlocking {
        local.available = Availability.Unavailable("no chip")
        vm.ask("drill")
        assertTrue(answered(1).exchanges.single().error!!.contains("No on-device model"))
    }

    @Test fun `choosing a provider is saved and shown`() = runBlocking {
        settings.update { it.copy(cloudEnabled = true) }
        vm.selectProvider("cloud")
        await { s -> s.providers.any { it.selected && it.provider.id == "cloud" } }
        assertEquals("cloud", settings.settings().providerId)
    }

    @Test fun `a question asked right after choosing a provider uses that provider`() = runBlocking {
        useCloud(); settings.update { it.copy(confirmBeforeSend = false) }
        val gate = CompletableDeferred<Unit>()
        val slow = object : SyncMetaDao by db.syncMetaDao() {
            override suspend fun put(entity: SyncMetaEntity) { gate.await(); db.syncMetaDao().put(entity) }
        }
        val late = AiSettingsStore(slow)
        val repo = FakeInventoryRepository()
        val model = AskViewModel(AiQueryEngine(InventoryRetriever(repo), late, listOf(local, cloud)), late)
        model.selectProvider("local")
        model.ask("drill")
        delay(300)
        gate.complete(Unit)
        withContext(Dispatchers.Default) { withTimeout(5_000) { model.uiState.first { !it.busy } } }
        model.viewModelScope.coroutineContext.job.cancelAndJoin()
        assertTrue("sent to the cloud", cloud.prompts.isEmpty())
        assertEquals(1, local.prompts.size)
    }

    @Test fun `clear empties the conversation`() = runBlocking {
        vm.ask("drill"); answered(1)
        vm.clear()
        assertTrue(answered(0).exchanges.isEmpty())
    }
}
