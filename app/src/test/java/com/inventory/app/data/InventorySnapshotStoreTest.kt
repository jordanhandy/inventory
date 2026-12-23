package com.inventory.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.inventory.app.model.Item
import com.inventory.app.model.ItemQuery
import com.inventory.app.model.Label
import com.inventory.app.model.Location
import com.inventory.app.sync.SyncSource
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class InventorySnapshotStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: InventoryDatabase
    private lateinit var repo: RoomInventoryRepository
    private lateinit var store: InventorySnapshotStore

    @Before fun setUp() {
        db = InventoryDatabase.inMemory(context)
        repo = RoomInventoryRepository(db) { 1_000L }
        store = InventorySnapshotStore(context, db)
    }

    @After fun tearDown() = db.close()

    private suspend fun seed() {
        repo.upsertLocation(Location(id = "z-parent", name = "Home", createdAt = 1, updatedAt = 1))
        repo.upsertLocation(Location(id = "a-child", parentId = "z-parent", name = "Garage", createdAt = 1, updatedAt = 1))
        repo.upsertLabel(Label(id = "tools", name = "Tools", createdAt = 1, updatedAt = 1))
        repo.upsertItem(Item(id = "gone", name = "Old", createdAt = 1, updatedAt = 1))
        repo.upsertItem(
            Item(id = "drill", name = "Cordless Drill", locationId = "a-child", createdAt = 1, updatedAt = 1),
            listOf("tools"),
        )
        repo.deleteItem("gone")
    }

    private suspend fun exported(): File =
        File(temp.root, "${UUID.randomUUID()}.db").also { store.exportTo(it) }

    @Test fun `snapshot restores rows, hierarchy, labels and search`() = runTest {
        seed()
        val file = exported()
        repo.upsertItem(Item(id = "extra", name = "Added later", createdAt = 1, updatedAt = 1))
        val liveVersion = repo.currentSyncVersion()

        store.replaceWith(file)

        assertEquals(listOf("drill"), repo.listItems().map { it.item.id })
        assertEquals("drill", repo.listItems(ItemQuery(searchQuery = "cordless")).single().item.id)
        assertEquals("z-parent", repo.getLocation("a-child")?.parentId)
        assertEquals("Tools", repo.getItemDetail("drill")!!.labels.single().name)
        assertEquals(liveVersion, repo.currentSyncVersion())
    }

    @Test fun `snapshot has no tokens or local settings`() = runTest {
        seed()
        repo.createSession("Mac", "SECRET_TOKEN_HASH")
        db.syncMetaDao().put(SyncMetaEntity("backup.settings", "SECRET_FOLDER"))
        db.syncMetaDao().put(SyncMetaEntity("ai.settings", "SECRET_AI"))
        db.syncMetaDao().put(SyncMetaEntity("sync.settings", "SECRET_MIRROR"))

        val raw = exported().readBytes().toString(Charsets.ISO_8859_1)

        listOf("SECRET_TOKEN_HASH", "SECRET_FOLDER", "SECRET_AI", "SECRET_MIRROR").forEach { assertFalse(it, raw.contains(it)) }
    }

    @Test fun `restore signs out sessions and keeps local settings`() = runTest {
        seed()
        val file = exported()
        repo.createSession("Mac", "hash")
        db.syncMetaDao().put(SyncMetaEntity("backup.settings", "keep"))

        store.replaceWith(file)

        assertTrue(repo.listSessions(includeRevoked = true).isEmpty())
        assertEquals("keep", db.syncMetaDao().getValue("backup.settings"))
    }

    @Test fun `failure before commit leaves live data unchanged`() = runTest {
        seed()
        val file = exported()
        repo.upsertItem(Item(id = "extra", name = "Added later", createdAt = 1, updatedAt = 1))

        val failure = runCatching { store.replaceWith(file) { throw IOException("boom") } }

        assertEquals("boom", failure.exceptionOrNull()?.message)
        assertEquals(setOf("drill", "extra"), repo.listItems().map { it.item.id }.toSet())
    }

    @Test fun `only a completed restore gives the inventory a new identity`() = runTest {
        seed()
        val source = SyncSource(db)
        val before = source.state().inventoryId
        val file = exported()
        runCatching { store.replaceWith(file) { throw IOException("boom") } }
        assertEquals(before, source.state().inventoryId)
        store.replaceWith(file)
        val after = source.state().inventoryId
        assertNotEquals(before, after)
        assertEquals(after, source.state().inventoryId)
    }

    @Test fun `garbage and newer schemas are rejected`() = runTest {
        val garbage = File(temp.root, "bad.db").apply { writeBytes(ByteArray(4096) { 7 }) }
        assertTrue(runCatching { store.replaceWith(garbage) }.exceptionOrNull() is InvalidSnapshotException)

        val newer = exported()
        SQLiteDatabase.openDatabase(newer.path, null, SQLiteDatabase.OPEN_READWRITE).use { it.version = 99 }
        assertTrue(runCatching { store.replaceWith(newer) }.exceptionOrNull() is InvalidSnapshotException)
    }
}
