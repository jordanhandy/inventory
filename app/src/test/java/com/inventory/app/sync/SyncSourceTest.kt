package com.inventory.app.sync

import androidx.test.core.app.ApplicationProvider
import com.inventory.app.data.InventoryDatabase
import com.inventory.app.data.RoomInventoryRepository
import com.inventory.app.model.Attachment
import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.BulkItemAction
import com.inventory.app.model.Item
import com.inventory.app.model.Label
import com.inventory.app.model.Location
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SyncSourceTest {
    private val db = InventoryDatabase.inMemory(ApplicationProvider.getApplicationContext())
    private val repo = RoomInventoryRepository(db) { 1_000L }
    private val source = SyncSource(db)

    @Before fun seed() = runBlocking {
        repo.upsertLocation(Location(id = "g", name = "Garage", createdAt = 1, updatedAt = 1))
        repo.upsertLabel(Label(id = "tools", name = "Tools", createdAt = 1, updatedAt = 1))
        repo.upsertItem(
            Item(
                id = "drill", name = "Drill", locationId = "g", purchasePriceCents = 1299, customFields = mapOf("Lent to" to "Sam \"S\""),
                createdAt = 1, updatedAt = 1,
            ),
            listOf("tools"),
        )
        repo.upsertAttachment(
            Attachment(
                id = "a", itemId = "drill", sha256 = "a".repeat(64), originalFilename = "p.jpg", mimeType = "image/jpeg", sizeBytes = 5,
                kind = AttachmentKind.PHOTO, createdAt = 1, updatedAt = 1,
            ),
        )
        Unit
    }

    @After fun tearDown() = db.close()

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private fun MirrorDelta.itemIds() = items.map { it.text("id") }

    @Test fun `everything is sent in the format of the protocol`() = runBlocking {
        val delta = source.changesSince(0)
        assertEquals(source.state(), PhoneState(delta.inventoryId, delta.version))
        assertEquals(repo.currentSyncVersion(), delta.version)
        val json = MIRROR_JSON.encodeToJsonElement(MirrorDelta.serializer(), delta).jsonObject
        assertEquals("1", json.text("protocol"))
        assertEquals(JsonNull, json["replaces"])
        assertEquals("0", json.text("baseVersion"))
        val item = json.getValue("items").jsonArray.single().jsonObject
        assertEquals("Sam \"S\"", item.getValue("customFields").jsonObject.text("Lent to"))
        assertEquals(listOf("tools"), item.getValue("labelIds").jsonArray.map { it.jsonPrimitive.content })
        assertEquals("1299", item.text("purchasePriceCents"))
        assertEquals("false", item.text("archived"))
        assertNull(item["customFieldsJson"])
        assertEquals("PHOTO", json.getValue("attachments").jsonArray.single().jsonObject.text("kind"))
        assertEquals("Garage", json.getValue("locations").jsonArray.single().jsonObject.text("name"))
    }

    @Test fun `only newer rows are sent, and deleted rows are among them`() = runBlocking {
        repo.upsertItem(Item(id = "saw", name = "Saw", createdAt = 1, updatedAt = 1))
        val base = repo.currentSyncVersion()
        assertTrue(source.changesSince(base).run { items.isEmpty() && locations.isEmpty() && labels.isEmpty() && attachments.isEmpty() })
        repo.deleteItem("saw")
        repo.deleteAttachment("a")
        val delta = source.changesSince(base)
        assertEquals(base, delta.baseVersion)
        assertEquals("1000", delta.items.single().text("deletedAt"))
        assertNotNull(delta.attachments.single().deletedAt)
        assertTrue(delta.locations.isEmpty())
    }

    @Test fun `every way to change an item is noticed`() = runBlocking {
        repo.upsertLabel(Label(id = "l2", name = "Two", createdAt = 1, updatedAt = 1))
        val changes = listOf<suspend () -> Unit>(
            { repo.setItemLabels("drill", listOf("l2")) },
            { repo.applyBulkAction(listOf("drill"), BulkItemAction.AddLabel("tools")) },
            { repo.applyBulkAction(listOf("drill"), BulkItemAction.RemoveLabel("tools")) },
            { repo.applyBulkAction(listOf("drill"), BulkItemAction.MoveLocation(null)) },
            { repo.applyBulkAction(listOf("drill"), BulkItemAction.SetArchived(true)) },
            { repo.applyBulkAction(listOf("drill"), BulkItemAction.Delete) },
        )
        changes.forEachIndexed { index, change ->
            val base = repo.currentSyncVersion()
            change()
            assertEquals("change $index", listOf("drill"), source.changesSince(base).itemIds())
        }
    }

    @Test fun `large inventories are complete`() = runBlocking {
        repo.runInTransaction {
            repeat(1_200) { repo.upsertItem(Item(id = "i$it", name = "Item $it", createdAt = 1, updatedAt = 1), listOf("tools")) }
        }
        val delta = source.changesSince(0)
        assertEquals(1_201, delta.items.size)
        assertTrue(delta.items.all { it.getValue("labelIds").jsonArray.size == 1 })
    }

    @Test fun `settings are stored and disconnecting removes them but not the identity`() = runBlocking {
        val store = SyncSettingsStore(db.syncMetaDao())
        assertEquals(SyncSettings(), store.settings())
        assertTrue(store.settings().wifiOnly)
        val id = source.state().inventoryId
        store.save(SyncSettings("https://mirror.example", wifiOnly = false))
        store.setMirror("m", 3)
        store.record(SyncResult(at = 5, success = true, version = 3, uploadedFiles = 1))
        assertEquals(SyncSettings("https://mirror.example", wifiOnly = false), store.settings())
        assertEquals("m", store.mirrorId())
        assertEquals(1, store.lastResult()!!.uploadedFiles)
        store.clear()
        assertEquals(listOf(SyncSettings(), null, null), listOf(store.settings(), store.mirrorId(), store.lastResult()))
        assertEquals(id, source.state().inventoryId)
    }
}
