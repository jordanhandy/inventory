package com.inventory.app.ai

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.inventory.app.data.InventoryDatabase
import com.inventory.app.data.InventorySnapshotStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ChatStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private var db = ChatDatabase.build(context)
    private val dao get() = db.chatDao()

    @After fun tearDown() = db.close()

    private fun turn(thread: String, question: String, at: Long, sent: SentTurn? = null) =
        ChatTurn(thread, question, "answer", "Fake", sent == null, sent, listOf(ChatLink(1, "d", "Drill", "g", "Garage")), at)

    @Test fun `threads and turns survive a restart, newest thread first`() = runBlocking {
        dao.add(turn("a", "First", 1, SentTurn("(hidden)?", "(hidden)")))
        dao.add(turn("b", "Second", 2))
        dao.add(turn("a", "More", 3))
        db.close()
        db = ChatDatabase.build(context)
        assertEquals(listOf("a" to "First", "b" to "Second"), dao.threads().map { it.id to it.title })
        val turns = dao.turns("a")
        assertEquals(listOf("First", "More"), turns.map { it.question })
        assertEquals(SentTurn("(hidden)?", "(hidden)"), turns[0].sent)
        assertEquals(null, turns[1].sent)
        assertEquals(ChatLink(1, "d", "Drill", "g", "Garage"), turns[0].links.single())
    }

    @Test fun `a new turn keeps a chosen title`() = runBlocking {
        dao.add(turn("a", "First", 1))
        dao.rename("a", "Tools")
        dao.add(turn("a", "More", 2))
        assertEquals("Tools", dao.threads().single().title)
    }

    @Test fun `deleting a thread deletes its turns only`() = runBlocking {
        dao.add(turn("a", "First", 1)); dao.add(turn("b", "Second", 2))
        dao.delete("a")
        assertEquals(0, dao.turns("a").size)
        assertEquals(1, dao.turns("b").size)
        dao.deleteAll()
        assertEquals(0, dao.threads().size + dao.turns("b").size)
    }

    @Test fun `titles are one short line`() {
        assertEquals("Where is it?", chatTitle(" Where\n is  it? "))
        assertEquals(MAX_CHAT_TITLE, chatTitle("x".repeat(200)).length)
    }

    @Test fun `an inventory snapshot holds no chat text`() = runBlocking {
        dao.add(turn("a", "CHATMARKER", 1))
        val inventory = InventoryDatabase.build(context)
        val copy = File(context.cacheDir, "copy.db")
        InventorySnapshotStore(context, inventory).exportTo(copy)
        inventory.close()
        assertTrue(copy.length() > 0)
        assertFalse(copy.readBytes().toString(Charsets.ISO_8859_1).contains("CHATMARKER"))
    }
}
