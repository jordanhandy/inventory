package com.inventory.app.ai

import androidx.test.core.app.ApplicationProvider
import com.inventory.app.data.InventoryDatabase
import com.inventory.app.data.SyncMetaEntity
import com.inventory.app.model.Item
import com.inventory.app.ui.FakeInventoryRepository
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
class AiQueryEngineTest {
    private val db = InventoryDatabase.inMemory(ApplicationProvider.getApplicationContext())
    private val settings = AiSettingsStore(db.syncMetaDao())
    private val repo = FakeInventoryRepository()
    private val first = FakeOnDevice("first")
    private val second = FakeOnDevice("second")
    private val cloud = FakeCloud()
    private val engine = AiQueryEngine(InventoryRetriever(repo), settings, listOf(first, second, cloud))

    init {
        runBlocking { repo.upsertItem(Item(id = "d", name = "Drill", serialNumber = "SN-1234", createdAt = 1, updatedAt = 1)) }
    }

    @After fun tearDown() = db.close()

    private fun reasonOf(block: suspend () -> Unit) =
        assertThrows(AiException::class.java) { runBlocking { block() } }.reason

    private fun useCloud(confirm: Boolean = true) = runBlocking {
        settings.update { it.copy(providerId = "cloud", cloudEnabled = true, confirmBeforeSend = confirm) }
    }

    @Test fun `starts private`() = runBlocking {
        val s = settings.settings()
        assertFalse(s.cloudEnabled)
        assertTrue(s.confirmBeforeSend)
        assertTrue(s.shareableFields.isEmpty())
        db.syncMetaDao().put(SyncMetaEntity("ai.settings", "broken"))
        assertEquals(AiSettings(), settings.settings())
    }

    @Test fun `without a choice the first ready on-device provider answers`() = runBlocking {
        first.available = Availability.Unavailable("no chip")
        val query = engine.prepare("drill", emptyList())
        assertSame(second, query.provider)
        assertFalse(query.needsConfirmation)
        val answers = engine.run(query).toList()
        assertEquals("It is here [#1]", answers.last().text)
        assertTrue(answers.last().done)
        assertEquals("Drill", answers.last().citations.single().detail.item.name)
    }

    @Test fun `never falls back to the cloud`() {
        useCloud(); runBlocking { settings.update { it.copy(providerId = null) } }
        first.available = Availability.Unavailable("no chip"); second.available = Availability.Unavailable("no model")
        assertEquals(AiException.Reason.UNAVAILABLE, reasonOf { engine.prepare("drill", emptyList()) })
        runBlocking { settings.update { it.copy(providerId = "first") } }
        assertEquals(AiException.Reason.UNAVAILABLE, reasonOf { engine.prepare("drill", emptyList()) })
        assertTrue(cloud.prompts.isEmpty())
    }

    @Test fun `a chosen provider that is unavailable is not replaced by another`() {
        runBlocking { settings.update { it.copy(providerId = "first") } }
        first.available = Availability.Unavailable("no chip")
        val e = assertThrows(AiException::class.java) { runBlocking { engine.prepare("drill", emptyList()) } }
        assertTrue(e.message!!, e.message!!.contains("no chip"))
        assertTrue(second.prompts.isEmpty())
    }

    @Test fun `the cloud needs its own switch`() {
        runBlocking { settings.update { it.copy(providerId = "cloud") } }
        assertEquals(AiException.Reason.UNAVAILABLE, reasonOf { engine.prepare("drill", emptyList()) })
    }

    @Test fun `the confirmed prompt is the one that was shown and values are restored`() = runBlocking {
        useCloud()
        val query = engine.prepare("drill", emptyList())
        assertTrue(query.needsConfirmation)
        assertFalse(query.prompt.user.contains("1234"))
        repo.upsertItem(Item(id = "d2", name = "Drill two", createdAt = 1, updatedAt = 1))
        val answers = engine.run(query).toList()
        assertSame(query.prompt, cloud.prompts.single())
        assertEquals("Serial SN-1234 [#1]", answers.last().text)
        assertTrue(answers.none { "SERI" in it.text })
    }

    @Test fun `a finished cloud answer carries a version without private values`() = runBlocking {
        useCloud()
        val answers = engine.run(engine.prepare("drill SN-1234", emptyList())).toList()
        assertEquals(SentTurn("drill (hidden)", "Serial (hidden) [#1]"), answers.last().sent)
        settings.update { it.copy(providerId = "first") }
        assertEquals(null, engine.run(engine.prepare("drill", emptyList())).toList().last().sent)
    }

    @Test fun `the prompt is not built on the calling thread`() = runBlocking {
        var builder: Thread? = null
        val watched = AiQueryEngine(InventoryRetriever(repo), settings, listOf(first)) { builder = Thread.currentThread(); LocalDate.now() }
        watched.prepare("drill", emptyList())
        assertFalse(builder === Thread.currentThread())
    }

    @Test fun `turning the cloud off after the preview stops the request`() {
        useCloud()
        val query = runBlocking { engine.prepare("drill", emptyList()) }
        runBlocking { settings.update { it.copy(cloudEnabled = false) } }
        assertEquals(AiException.Reason.UNAVAILABLE, reasonOf { engine.run(query).toList() })
        assertTrue(cloud.prompts.isEmpty())
    }

    @Test fun `confirmation can be turned off for the cloud`() = runBlocking {
        useCloud(confirm = false)
        assertFalse(engine.prepare("drill", emptyList()).needsConfirmation)
    }

    @Test fun `blank and very long questions are refused`() {
        for (question in listOf("  ", "x".repeat(MAX_QUESTION_CHARS + 1))) {
            assertThrows(IllegalArgumentException::class.java) { runBlocking { engine.prepare(question, emptyList()) } }
        }
    }

    @Test fun `an empty answer or an unknown failure is a clear error`() {
        first.chunks = flow { emit("  ") }
        assertEquals(AiException.Reason.FAILED, reasonOf { engine.run(engine.prepare("drill", emptyList())).toList() })
        first.chunks = flow { throw IllegalStateException("native detail") }
        val e = assertThrows(AiException::class.java) { runBlocking { engine.run(engine.prepare("drill", emptyList())).toList() } }
        assertFalse(e.message!!.contains("native detail"))
    }

    @Test fun `status lists every provider and marks the one in use`() = runBlocking {
        first.available = Availability.Unavailable("no chip")
        val status = engine.status()
        assertEquals(listOf("first", "second", "cloud"), status.map { it.provider.id })
        assertEquals("second", status.single { it.selected }.provider.id)
        assertEquals(Availability.Unavailable("Cloud AI is turned off"), status.last().availability)
    }
}
