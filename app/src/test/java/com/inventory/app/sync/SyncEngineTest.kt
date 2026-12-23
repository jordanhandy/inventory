package com.inventory.app.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.inventory.app.model.Item
import com.inventory.app.model.ItemQuery
import com.inventory.app.model.Label
import com.inventory.app.model.Location
import com.inventory.app.sync.SyncException.Reason
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class SyncEngineTest {
    @get:Rule val temp = TemporaryFolder()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val mirror = FakeMirror()
    private val phones = mutableListOf<TestPhone>()

    private fun Phone() = TestPhone(context, temp.newFolder(), mirror).also { phones += it }
    private val phone by lazy { Phone() } // After the rule has made its folder.

    @After fun tearDown() = phones.forEach { it.db.close() }

    // Which mirror state leads to what

    @Test fun `an empty mirror gets everything`() = runBlocking {
        phone.connected().apply { item("drill"); photo("a", "drill") }
        val result = phone.engine.sync()
        assertEquals(SyncResult(at = 5_000, success = true, version = phone.repo.currentSyncVersion(), uploadedFiles = 1), result)
        assertEquals(result, phone.settings.lastResult())
        assertEquals(setOf("drill"), mirror.items.keys)
        assertEquals(1, mirror.files.size)
        assertEquals(phone.source.state().inventoryId, phone.settings.mirrorId())
        assertFalse(phone.engine.running.value)
    }

    @Test fun `the same inventory gets only what is new`() = runBlocking {
        phone.connected().item("drill"); phone.engine.sync()
        phone.item("saw"); phone.engine.sync()
        assertEquals(1, mirror.deltas.last().items.size)
        assertEquals(setOf("drill", "saw"), mirror.items.keys)
        phone.engine.sync()
        assertTrue(mirror.deltas.last().items.isEmpty())
    }

    @Test fun `a mirror that lost its latest data is filled up again`() = runBlocking {
        phone.connected().item("drill"); phone.engine.sync()
        val old = mirror.version
        phone.item("saw"); phone.engine.sync()
        mirror.version = old; mirror.items.remove("saw")
        phone.engine.sync()
        assertEquals(setOf("drill", "saw"), mirror.items.keys)
    }

    @Test fun `a newer copy of the same inventory stops the sync`() = runBlocking {
        phone.connected().item("drill"); phone.engine.sync()
        mirror.version += 5
        assertEquals(Reason.CONFLICT, phone.failure { phone.engine.sync() })
        assertTrue(phone.settings.lastResult()!!.run { conflict && !success })
        phone.engine.sync(replaceMirror = true)
        assertEquals(phone.repo.currentSyncVersion(), mirror.version)
    }

    @Test fun `after a local restore the mirror follows without asking`() = runBlocking {
        phone.connected().item("drill")
        val backup = File(temp.root, "b.db").also { phone.snapshots.exportTo(it) }
        phone.item("added later"); phone.engine.sync()
        phone.snapshots.replaceWith(backup)
        phone.engine.sync()
        assertEquals("the item that the restore removed is gone", setOf("drill"), mirror.items.keys)
        assertEquals(phone.source.state().inventoryId, mirror.inventoryId)
    }

    @Test fun `a wiped or foreign phone never replaces the mirror by itself`() = runBlocking {
        phone.connected().item("drill"); phone.engine.sync()
        val other = Phone().connected()
        assertEquals(Reason.CONFLICT, other.failure { other.engine.sync() })
        assertEquals(setOf("drill"), mirror.items.keys)
        assertNull(other.settings.mirrorId())
        other.item("mine"); other.engine.sync(replaceMirror = true)
        assertEquals(setOf("mine"), mirror.items.keys)
        assertEquals("the first phone now has to ask", Reason.CONFLICT, phone.failure { phone.engine.sync() })
    }

    @Test fun `edits of an old phone after a recovery are not replaced without asking`() = runBlocking {
        phone.connected().item("drill"); phone.engine.sync()
        val fresh = Phone().connected()
        mirror.onHealth = { throw SyncException(Reason.OFFLINE, "gone") }
        assertEquals("the inventory is back, even if the sync after it fails", 0, fresh.engine.recover())
        assertTrue(fresh.settings.lastResult()!!.success)
        mirror.onHealth = {}
        phone.item("old phone edit"); phone.engine.sync()
        assertEquals(Reason.CONFLICT, fresh.failure { fresh.engine.sync() })
        assertTrue("old phone edit" in mirror.items.keys)
    }

    @Test fun `a recovery takes over the mirror at once`() = runBlocking {
        phone.connected().item("drill"); phone.engine.sync()
        val fresh = Phone().connected()
        fresh.engine.recover()
        assertEquals(fresh.source.state().inventoryId, mirror.inventoryId)
        assertEquals(Reason.CONFLICT, phone.failure { phone.engine.sync() })
    }

    // Interruptions

    @Test fun `one file that always fails does not hold up the others`() = runBlocking {
        phone.connected().item("drill")
        val sizes = listOf(3, 1, 2).associateBy { size -> phone.photo("p$size", "drill", ByteArray(size)) }
        val order = mutableListOf<Int>()
        mirror.onUpload = { order += sizes.getValue(it); if (sizes[it] == 1) throw SyncException(Reason.OFFLINE, "reset") }
        assertEquals(Reason.OFFLINE, phone.failure { phone.engine.sync() })
        assertEquals("smallest first", listOf(1, 2, 3), order)
        assertEquals(2, mirror.files.size)
        assertTrue(phone.settings.lastResult()!!.error!!.contains("1 of 3"))
    }

    @Test fun `files over the limit of the mirror are not sent`() = runBlocking {
        phone.connected().item("drill"); phone.photo("a", "drill", ByteArray(10)); phone.photo("b", "drill", ByteArray(5))
        mirror.maxFileBytes = 5
        mirror.onUpload = { check(phone.blobs.fileFor(it).length() <= 5) }
        assertEquals(1 to 1, phone.engine.sync().run { uploadedFiles to skippedFiles })
    }

    @Test fun `files that failed are sent next time, the others are not repeated`() = runBlocking {
        phone.connected().item("drill"); listOf("a", "b", "c").forEach { phone.photo(it, "drill") }
        var calls = 0
        mirror.onUpload = { if (++calls == 2) mirror.onHealth = { throw SyncException(Reason.OFFLINE, "gone") }; if (calls == 2) throw SyncException(Reason.OFFLINE, "gone") }
        assertEquals(Reason.OFFLINE, phone.failure { phone.engine.sync() })
        assertEquals("gone", phone.settings.lastResult()!!.error)
        assertEquals(1, mirror.uploads)
        mirror.onHealth = {}
        assertEquals(2, phone.engine.sync().uploadedFiles)
        assertEquals(3, mirror.files.size)
    }

    @Test fun `a lost answer does no harm`() = runBlocking {
        phone.connected().item("drill"); phone.photo("a", "drill")
        mirror.afterDelta = { mirror.afterDelta = {}; throw SyncException(Reason.OFFLINE, "lost") }
        assertEquals(Reason.OFFLINE, phone.failure { phone.engine.sync() })
        assertEquals(1, phone.engine.sync().uploadedFiles)

        val backup = File(temp.root, "b.db").also { phone.snapshots.exportTo(it) }
        phone.snapshots.replaceWith(backup)
        mirror.afterDelta = { mirror.afterDelta = {}; throw SyncException(Reason.OFFLINE, "lost") }
        assertEquals(Reason.OFFLINE, phone.failure { phone.engine.sync() })
        assertTrue("also after a replacement", phone.engine.sync().success)
    }

    @Test fun `an edit during a sync arrives by the next one`() = runBlocking {
        phone.connected().item("drill"); phone.photo("a", "drill")
        mirror.afterDelta = { mirror.afterDelta = {}; phone.item("drill", "New name") }
        phone.engine.sync(); phone.engine.sync()
        assertTrue(mirror.items.getValue("drill").toString().contains("New name"))
    }

    @Test fun `a restore during a sync is not mistaken for a foreign mirror`() = runBlocking {
        phone.connected().item("drill"); phone.engine.sync()
        val backup = File(temp.root, "b.db").also { phone.snapshots.exportTo(it) }
        mirror.onHealth = { mirror.onHealth = {}; phone.snapshots.replaceWith(backup) }
        runCatching { phone.engine.sync() }
        assertFalse(phone.settings.lastResult()!!.conflict)
        assertTrue(phone.engine.sync().success)
        assertEquals(phone.source.state().inventoryId, mirror.inventoryId)
    }

    @Test fun `files that are missing, damaged or too large are skipped and counted`() = runBlocking {
        phone.connected().item("drill")
        val (gone, bad, big) = listOf("a", "b", "c").map { phone.photo(it, "drill") }
        phone.photo("d", "drill")
        phone.blobs.fileFor(gone).delete()
        phone.blobs.fileFor(bad).writeText("changed")
        mirror.onUpload = { if (it == big) throw SyncException(Reason.TOO_LARGE, "big") }
        val result = phone.engine.sync()
        assertEquals(listOf(1, 3, true), listOf(result.uploadedFiles, result.skippedFiles, result.success))
    }

    @Test fun `only one sync runs at a time, and stopping one frees the way`() = runBlocking {
        phone.connected().item("drill")
        val started = CompletableDeferred<Unit>()
        mirror.onHealth = { started.complete(Unit); awaitCancellation() }
        val job = launch(Dispatchers.IO) { phone.engine.sync() }
        started.await()
        assertTrue(phone.engine.running.value)
        assertEquals(Reason.BUSY, phone.failure { phone.engine.sync() })
        assertEquals(Reason.BUSY, phone.failure { phone.engine.recover() })
        assertNull("a refused start is not a result", phone.settings.lastResult())
        job.cancelAndJoin()
        assertFalse(phone.settings.lastResult()!!.success)
        mirror.onHealth = {}
        assertTrue(phone.engine.sync().success)
    }

    @Test fun `the user can stop a sync, and the next one continues`() = runBlocking {
        phone.connected().item("drill"); phone.photo("a", "drill", ByteArray(1)); phone.photo("b", "drill", ByteArray(2))
        val started = CompletableDeferred<Unit>()
        mirror.onUpload = { if (mirror.uploads == 1) { started.complete(Unit); awaitCancellation() } }
        val sync = async(Dispatchers.IO) { phone.failure { phone.engine.sync() } }
        started.await()
        phone.engine.stop()
        assertEquals(Reason.STOPPED, sync.await())
        assertFalse(phone.engine.running.value)
        assertEquals("The sync was stopped before it finished", phone.settings.lastResult()!!.error)
        mirror.onUpload = {}
        assertEquals(1, phone.engine.sync().uploadedFiles)
    }

    @Test fun `a stopped recovery changes nothing`() = runBlocking {
        filled()
        val fresh = Phone().connected().apply { item("mine") }
        val before = fresh.content()
        val started = CompletableDeferred<Unit>()
        mirror.onDownload = { started.complete(Unit); awaitCancellation() }
        val recovery = async(Dispatchers.IO) { fresh.failure { fresh.engine.recover() } }
        started.await()
        fresh.engine.stop()
        assertEquals(Reason.STOPPED, recovery.await())
        assertEquals(before, fresh.content())
        assertFalse(fresh.settings.lastResult()!!.success)
    }

    @Test fun `stopping the sync after a recovery still reports the recovery`() = runBlocking {
        filled()
        val fresh = Phone().connected()
        val started = CompletableDeferred<Unit>()
        mirror.onHealth = { started.complete(Unit); awaitCancellation() }
        val recovery = async(Dispatchers.IO) { runCatching { fresh.engine.recover() } }
        started.await()
        fresh.engine.stop()
        recovery.await()
        assertTrue(fresh.settings.lastResult()!!.success)
        assertEquals(1, fresh.repo.listItems().size)
    }

    @Test fun `disconnecting stops a running sync first`() = runBlocking {
        phone.connected().item("drill")
        val started = CompletableDeferred<Unit>()
        mirror.onHealth = { started.complete(Unit); awaitCancellation() }
        val sync = async(Dispatchers.IO) { phone.failure { phone.engine.sync() } }
        started.await()
        phone.engine.disconnect()
        assertEquals(Reason.STOPPED, sync.await())
        assertEquals(listOf(null, null), listOf(phone.settings.settings().url, phone.settings.lastResult()))
    }

    // Setup

    @Test fun `another address clears the result of the old mirror`() = runBlocking {
        phone.connected().item("drill")
        mirror.inventoryId = "stranger"
        assertEquals(Reason.CONFLICT, phone.failure { phone.engine.sync() })
        phone.connected()
        assertTrue("the same address keeps it", phone.settings.lastResult()!!.conflict)
        phone.engine.connect("https://other.example", "")
        assertNull(phone.settings.lastResult())
    }

    @Test fun `connecting checks the mirror before anything is saved`() = runBlocking {
        mirror.onHealth = { throw SyncException(Reason.WRONG_SERVER, "no") }
        assertEquals(Reason.WRONG_SERVER, phone.failure { phone.engine.connect("https://mirror.example", "token") })
        assertTrue(runCatching { phone.engine.connect("nonsense", "token") }.exceptionOrNull() is IllegalArgumentException)
        assertNull(phone.settings.settings().url)
        assertNull(phone.secrets.get(SYNC_TOKEN))
        assertEquals(Reason.NOT_CONFIGURED, phone.failure { phone.engine.sync() })
        mirror.onHealth = {}
        phone.engine.connect(" https://mirror.example/ ", " token ")
        assertEquals("https://mirror.example", phone.settings.settings().url)
        assertEquals("token", phone.secrets.get(SYNC_TOKEN))
    }

    @Test fun `disconnecting forgets the mirror but changes nothing on it`() = runBlocking {
        phone.connected().item("drill"); phone.engine.sync()
        phone.engine.disconnect()
        assertEquals(listOf(SyncSettings(), null, null, null),
            listOf(phone.settings.settings(), phone.settings.mirrorId(), phone.settings.lastResult(), phone.secrets.get(SYNC_TOKEN)))
        assertEquals(setOf("drill"), mirror.items.keys)
    }

    // Recovery

    private suspend fun filled() = phone.connected().apply {
        repo.upsertLocation(Location(id = "z", name = "House", createdAt = 1, updatedAt = 1))
        repo.upsertLocation(Location(id = "a", name = "Garage", parentId = "z", createdAt = 1, updatedAt = 1))
        repo.upsertLabel(Label(id = "tools", name = "Tools", createdAt = 1, updatedAt = 1))
        repo.upsertItem(
            Item(id = "drill", name = "Cordless drill", locationId = "a", customFields = mapOf("Lent to" to "Sam"), createdAt = 1, updatedAt = 1), listOf("tools"),
        )
        photo("p", "drill")
        item("gone"); photo("q", "gone"); repo.deleteItem("gone")
        engine.sync()
    }

    @Test fun `a new phone gets everything back`() = runBlocking {
        filled()
        val fresh = Phone().connected().apply { item("junk"); repo.createSession("Mac", "hash") }
        assertEquals(0, fresh.engine.recover())
        assertEquals(phone.content(), fresh.content())
        assertEquals("drill", fresh.repo.listItems(ItemQuery(searchQuery = "cordless")).single().item.id)
        assertEquals(mapOf("Lent to" to "Sam"), fresh.repo.getItem("drill")!!.customFields)
        val sha = fresh.repo.listAttachmentsForItem("drill").single().sha256
        assertEquals("p", fresh.blobs.fileFor(sha).readText())
        assertTrue(fresh.repo.listSessions(includeRevoked = true).isEmpty())
        assertTrue(fresh.repo.currentSyncVersion() >= phone.repo.currentSyncVersion())

        fresh.item("new")
        assertTrue("the new phone may continue", fresh.engine.sync().success)
        assertTrue("new" in mirror.items.keys)
        assertNotEquals(phone.source.state().inventoryId, mirror.inventoryId)
        phone.item("old phone edit")
        assertEquals("the old one has to ask", Reason.CONFLICT, phone.failure { phone.engine.sync() })
    }

    @Test fun `files that the mirror does not have are counted`() = runBlocking {
        filled(); mirror.files.clear()
        assertEquals(1, Phone().connected().engine.recover())
    }

    @Test fun `a file that is damaged on the mirror does not block the rest`() = runBlocking {
        filled()
        val sha = mirror.files.keys.single()
        mirror.files[sha] = "other".toByteArray()
        val fresh = Phone().connected()
        assertEquals(1, fresh.engine.recover())
        assertEquals("Cordless drill", fresh.repo.getItem("drill")!!.name)
        assertFalse(fresh.blobs.fileFor(sha).exists())
    }

    @Test fun `files already on the phone are not fetched, damaged ones are`() = runBlocking {
        filled()
        val sha = phone.repo.listAttachmentsForItem("drill").single().sha256
        phone.blobs.fileFor(sha).writeText("damaged")
        assertEquals(0, phone.engine.recover())
        assertEquals("p", phone.blobs.fileFor(sha).readText())
        mirror.files.clear()
        assertEquals("nothing had to be fetched", 0, phone.engine.recover())
    }

    @Test fun `a recovery that cannot finish changes nothing`() = runBlocking {
        filled()
        val fresh = Phone().connected().apply { item("mine") }
        val before = fresh.content() to fresh.source.state()

        fresh.free = 1
        assertEquals(Reason.LOW_STORAGE, fresh.failure { fresh.engine.recover() })
        fresh.free = 500L shl 20

        val drill = mirror.items.getValue("drill")
        for (broken in listOf(
            drill.toItemEntity().copy(locationId = "nowhere"), drill.toItemEntity().copy(name = " "), drill.toItemEntity().copy(quantity = -1),
            drill.toItemEntity().copy(customFieldsJson = """{"a":{"b":1}}"""),
        )) {
            mirror.items["drill"] = broken.toMirrorItem(emptyList())
            assertEquals(Reason.FAILED, fresh.failure { fresh.engine.recover() })
        }
        mirror.items["drill"] = drill
        mirror.attachments["p"] = mirror.attachments.getValue("p").copy(kind = "HOLOGRAM")
        assertEquals(Reason.FAILED, fresh.failure { fresh.engine.recover() })
        mirror.attachments["p"] = mirror.attachments.getValue("p").copy(kind = "PHOTO", sha256 = "../${UUID.randomUUID()}")
        assertEquals(Reason.FAILED, fresh.failure { fresh.engine.recover() })

        assertEquals(before, fresh.content() to fresh.source.state())
        assertNull(fresh.settings.mirrorId())
    }

    @Test fun `an empty mirror cannot wipe the phone`() = runBlocking {
        phone.connected().item("drill")
        assertEquals(Reason.FAILED, phone.failure { phone.engine.recover() })
        assertEquals(1, phone.repo.listItems().size)
    }
}
