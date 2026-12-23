package com.inventory.app.ui.ask

import android.database.sqlite.SQLiteException
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.inventory.app.ai.AiQueryEngine
import com.inventory.app.ai.AiSettingsStore
import com.inventory.app.ai.Availability
import com.inventory.app.ai.ChatDao
import com.inventory.app.ai.ChatDatabase
import com.inventory.app.ai.ChatTurn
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
    private lateinit var chats: ChatDatabase
    private val repo = FakeInventoryRepository()
    private val local = FakeOnDevice()
    private val cloud = FakeCloud()

    @Before fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        db = InventoryDatabase.inMemory(ApplicationProvider.getApplicationContext())
        settings = AiSettingsStore(db.syncMetaDao())
        chats = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ChatDatabase::class.java).allowMainThreadQueries().build()
        runBlocking { repo.upsertItem(Item(id = "d", name = "Drill", serialNumber = "SN-1234", createdAt = 1, updatedAt = 1)) }
        vm = newViewModel()
    }

    private fun newViewModel(dao: ChatDao = chats.chatDao()) =
        AskViewModel(AiQueryEngine(InventoryRetriever(repo), settings, listOf(local, cloud)), settings, dao, repo)

    private suspend fun stopViewModel() = vm.viewModelScope.coroutineContext.job.cancelAndJoin()

    @After fun tearDown() {
        runBlocking { stopViewModel() }
        Dispatchers.resetMain()
        db.close()
        chats.close()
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
        assertEquals("d", done.links.single().itemId)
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
        val model = AskViewModel(AiQueryEngine(InventoryRetriever(repo), late, listOf(local, cloud)), late, chats.chatDao(), repo)
        model.selectProvider("local")
        model.ask("drill")
        delay(300)
        gate.complete(Unit)
        withContext(Dispatchers.Default) { withTimeout(5_000) { model.uiState.first { !it.busy } } }
        model.viewModelScope.coroutineContext.job.cancelAndJoin()
        assertTrue("sent to the cloud", cloud.prompts.isEmpty())
        assertEquals(1, local.prompts.size)
    }

    @Test fun `a thread is named after its first question and comes back after a restart`() = runBlocking {
        vm.ask("Where is my drill?"); answered(1)
        vm.ask("How old is it?"); answered(2)
        assertEquals("Where is my drill?", vm.uiState.value.threads.single().title)
        stopViewModel(); vm = newViewModel()
        val back = await { it.exchanges.size == 2 }
        assertEquals("It is here [#1]", back.exchanges.last().answer)
        assertEquals("d", back.exchanges.last().links.single().itemId)
        assertEquals(back.threads.single().id, back.threadId)
        vm.ask("And now?"); answered(3)
        assertTrue(local.prompts.last().user.contains("How old is it?"))
    }

    @Test fun `threads keep separate histories`() = runBlocking {
        vm.ask("drill one"); answered(1)
        val first = vm.uiState.value.threadId!!
        vm.newChat(); answered(0)
        vm.ask("lamp two"); answered(1)
        assertFalse(local.prompts.last().user.contains("drill one"))
        vm.openThread(first)
        assertEquals("drill one", await { it.threadId == first }.exchanges.single().question)
        assertEquals(2, vm.uiState.value.threads.size)
    }

    @Test fun `a restored thread gives the cloud only the redacted text`() = runBlocking {
        useCloud(); settings.update { it.copy(confirmBeforeSend = false) }
        vm.ask("Is SN-1234 my drill?"); answered(1)
        stopViewModel(); vm = newViewModel()
        await { it.exchanges.size == 1 }
        vm.ask("And the price?"); answered(2)
        val text = cloud.prompts.last().fullText
        assertTrue(text, text.contains("(hidden)"))
        assertFalse(text, text.contains("SN-1234"))
    }

    @Test fun `stopped and failed answers make no thread`() = runBlocking {
        local.chunks = flow { emit("Partly"); awaitCancellation() }
        vm.ask("drill"); await { it.exchanges.singleOrNull()?.answer == "Partly" }
        vm.stop(); answered(1)
        local.available = Availability.Unavailable("no chip")
        vm.ask("drill"); answered(2)
        assertTrue(chats.chatDao().threads().isEmpty())
    }

    @Test fun `threads cannot change while an answer is written`() = runBlocking {
        vm.ask("drill"); answered(1)
        val id = vm.uiState.value.threadId!!
        local.chunks = flow { emit("Partly"); awaitCancellation() }
        vm.ask("more"); await { it.exchanges.lastOrNull()?.answer == "Partly" }
        vm.newChat(); vm.deleteThread(id); vm.deleteAllThreads()
        assertEquals(2, vm.uiState.value.exchanges.size)
        assertEquals(1, chats.chatDao().threads().size)
    }

    @Test fun `rename and delete`() = runBlocking {
        vm.ask("drill"); answered(1)
        val id = vm.uiState.value.threadId!!
        vm.renameThread(id, "  Tools ")
        await { it.threads.single().title == "Tools" }
        vm.renameThread(id, " ")
        assertEquals("Tools", vm.uiState.value.threads.single().title)
        vm.deleteThread(id)
        val gone = await { it.threads.isEmpty() }
        assertTrue(gone.exchanges.isEmpty())
        assertNull(gone.threadId)
    }

    @Test fun `an answer stays on screen when it cannot be saved`() = runBlocking {
        val broken = object : ChatDao by chats.chatDao() {
            override suspend fun add(turn: ChatTurn) = throw SQLiteException("disk full")
        }
        stopViewModel(); vm = newViewModel(broken)
        vm.ask("drill")
        val shown = answered(1).exchanges.single()
        assertEquals("It is here [#1]", shown.answer)
        assertTrue(shown.notSaved)
        assertNull(shown.error)
    }

    @Test fun `links to deleted items are marked`() = runBlocking {
        vm.ask("drill"); answered(1)
        repo.deleteItem("d")
        stopViewModel(); vm = newViewModel()
        assertEquals(setOf("d"), await { it.exchanges.size == 1 }.missing)
    }
}
