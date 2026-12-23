package com.inventory.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.inventory.app.model.Attachment
import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.BulkItemAction
import com.inventory.app.model.Item
import com.inventory.app.model.ItemQuery
import com.inventory.app.model.Label
import com.inventory.app.model.Location
import com.inventory.app.model.SearchField
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomInventoryRepositoryTest {
    private lateinit var db: InventoryDatabase
    private lateinit var repository: RoomInventoryRepository
    private var now: Long = 1_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = InventoryDatabase.inMemory(context)
        now = 1_000L
        repository = RoomInventoryRepository(db) { now }
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `create update soft-delete item increments syncVersion and excludes tombstones from default list`() = runTest {
        assertEquals(0L, repository.currentSyncVersion())

        val created = repository.upsertItem(
            Item(
                id = "item-1",
                name = "Cordless Drill",
                description = "Brushless 18V",
                createdAt = now,
                updatedAt = now,
            ),
        )
        assertEquals(1L, created.syncVersion)
        assertEquals(1L, repository.currentSyncVersion())
        assertNull(created.deletedAt)

        now = 2_000L
        val updated = repository.upsertItem(
            created.copy(name = "Impact Driver", notes = "Added case"),
        )
        assertEquals(2L, updated.syncVersion)
        assertEquals(1_000L, updated.createdAt)
        assertEquals(2_000L, updated.updatedAt)
        assertEquals(2L, repository.currentSyncVersion())

        val fetched = repository.getItem("item-1")
        assertNotNull(fetched)
        assertEquals("Impact Driver", fetched?.name)
        assertEquals(1, repository.listItems().size)

        now = 3_000L
        repository.deleteItem("item-1")
        assertEquals(3L, repository.currentSyncVersion())
        assertNull(repository.getItem("item-1"))
        assertNull(repository.getItemDetail("item-1"))
        assertTrue(repository.listItems().isEmpty())
        assertTrue(repository.observeItems().first().isEmpty())

        // Repeating delete on an already deleted item is a no-op.
        repository.deleteItem("item-1")
        assertEquals(3L, repository.currentSyncVersion())
    }

    @Test
    fun `search matches words of the chosen fields and survives odd input`() = runTest {
        repository.upsertItem(
            Item(
                id = "item-drill",
                assetId = "ASSET-900",
                name = "Hammer Drill",
                description = "Heavy masonry tool",
                manufacturer = "Makita",
                modelNumber = "XPH14",
                serialNumber = "SN-778899",
                purchaseFrom = "Hardware Depot",
                notes = "Stored in red tote",
                customFields = mapOf("voltage" to "18V", "binCode" to "GAR42"),
                createdAt = now,
                updatedAt = now,
            ),
        )
        repository.upsertItem(
            Item(
                id = "item-lamp",
                name = "Desk Lamp",
                description = "Warm LED",
                createdAt = now,
                updatedAt = now,
            ),
        )

        assertEquals(listOf("item-drill"), repository.listItems(ItemQuery(searchQuery = "Hammer")).map { it.item.id })
        assertEquals(listOf("item-drill"), repository.listItems(ItemQuery(searchQuery = "masonry")).map { it.item.id })
        assertEquals(listOf("item-drill"), repository.listItems(ItemQuery(searchQuery = "tote")).map { it.item.id })
        assertEquals(listOf("item-drill"), repository.listItems(ItemQuery(searchQuery = "SN-778899")).map { it.item.id })
        assertEquals(listOf("item-drill"), repository.listItems(ItemQuery(searchQuery = "Makita")).map { it.item.id })
        assertEquals(listOf("item-drill"), repository.listItems(ItemQuery(searchQuery = "XPH14")).map { it.item.id })
        assertEquals(listOf("item-drill"), repository.listItems(ItemQuery(searchQuery = "ASSET-900")).map { it.item.id })
        assertTrue(repository.listItems(ItemQuery(searchQuery = "GAR42")).isEmpty())
        val everywhere = SearchField.entries.toSet()
        for (query in listOf("Hardware", "GAR42", "18V")) {
            assertEquals(listOf("item-drill"), repository.listItems(ItemQuery(query, everywhere)).map { it.item.id })
            assertEquals(listOf("item-drill"), repository.observeItems(ItemQuery(query, everywhere)).first().map { it.item.id })
        }

        // Punctuation, unmatched quotes, wildcards, and FTS operators must not crash.
        assertEquals(
            listOf("item-drill"),
            repository.listItems(ItemQuery(searchQuery = "\"Hammer\" (drill)*")).map { it.item.id },
        )
        assertTrue(repository.listItems(ItemQuery(searchQuery = "OR NOT \"\"\" --- ***")).isEmpty())
        assertTrue(repository.listItems(ItemQuery(searchQuery = "name:Desk")).isEmpty())
        assertTrue(repository.listItems(ItemQuery(searchQuery = "--- *** \"\"")).isEmpty())
    }

    @Test
    fun `search forgives typos, ranks before paging and returns labels, location and photos`() = runTest {
        repository.upsertLocation(Location(id = "garage", name = "Garage", createdAt = now, updatedAt = now))
        repository.upsertLabel(Label(id = "tools", name = "Tools", createdAt = now, updatedAt = now))
        repository.upsertItem(Item(id = "best", locationId = "garage", name = "Hammer", createdAt = now, updatedAt = now), listOf("tools"))
        repository.upsertAttachment(
            Attachment(
                id = "photo", itemId = "best", sha256 = "a".repeat(64), originalFilename = "a.jpg", mimeType = "image/jpeg",
                sizeBytes = 1, kind = AttachmentKind.PHOTO, createdAt = now, updatedAt = now,
            ),
        )
        now = 2_000L
        repository.upsertItem(Item(id = "newer", name = "Box", notes = "hammer inside", createdAt = now, updatedAt = now))
        repository.upsertItem(Item(id = "other", name = "Lamp", createdAt = now, updatedAt = now))

        assertEquals(listOf("best", "newer"), repository.listItems(ItemQuery("hamemr")).map { it.item.id })
        assertEquals(listOf("newer"), repository.listItems(ItemQuery("hammer", limit = 1, offset = 1)).map { it.item.id })
        for (found in listOf(repository.listItems(ItemQuery("garage tools")), repository.observeItems(ItemQuery("garage tools")).first())) {
            val best = found.single()
            assertEquals(listOf("Garage", "Tools", "photo"), listOf(best.location?.name, best.labels.single().name, best.attachments.single().id))
        }
        // Clients that fetch changes page by version, so their order must not depend on the match.
        assertEquals(listOf("best", "newer"), repository.listItems(ItemQuery("hammer", updatedSince = 0)).map { it.item.id })
    }

    @Test
    fun `nested locations return parent hierarchy and prevent deleting location with active children`() = runTest {
        val home = repository.upsertLocation(
            Location(id = "loc-home", name = "Home", createdAt = now, updatedAt = now),
        )
        val garage = repository.upsertLocation(
            Location(id = "loc-garage", parentId = home.id, name = "Garage", createdAt = now, updatedAt = now),
        )
        val shelf = repository.upsertLocation(
            Location(id = "loc-shelf", parentId = garage.id, name = "Shelf B", createdAt = now, updatedAt = now),
        )

        val locations = repository.listLocations().associateBy { it.id }
        assertEquals(3, locations.size)
        assertNull(locations[home.id]?.parentId)
        assertEquals(home.id, locations[garage.id]?.parentId)
        assertEquals(garage.id, locations[shelf.id]?.parentId)

        // Cannot delete home while garage is an active child.
        try {
            repository.deleteLocation(home.id)
            throw AssertionError("Expected IllegalStateException when deleting parent with active children")
        } catch (_: IllegalStateException) {
            // expected
        }

        // Cannot delete shelf while an active item references it.
        repository.upsertItem(
            Item(id = "item-1", locationId = shelf.id, name = "Wrench", createdAt = now, updatedAt = now),
        )
        assertEquals(mapOf(shelf.id to 1), repository.getLocationItemCounts())
        try {
            repository.deleteLocation(shelf.id)
            throw AssertionError("Expected IllegalStateException when deleting location with active items")
        } catch (_: IllegalStateException) {
            // expected
        }

        // Once the item and child locations are soft-deleted, deleting upward succeeds.
        repository.deleteItem("item-1")
        assertTrue(repository.getLocationItemCounts().isEmpty())
        repository.deleteLocation(shelf.id)
        repository.deleteLocation(garage.id)
        repository.deleteLocation(home.id)
        assertTrue(repository.listLocations().isEmpty())
    }

    @Test
    fun `bulk actions move location add label archive and soft-delete selected items`() = runTest {
        val garage = repository.upsertLocation(
            Location(id = "loc-garage", name = "Garage", createdAt = now, updatedAt = now),
        )
        val tools = repository.upsertLabel(
            Label(id = "lbl-tools", name = "Tools", colorHex = "#FF0000", createdAt = now, updatedAt = now),
        )
        val item1 = repository.upsertItem(Item(id = "item-1", name = "Saw", createdAt = now, updatedAt = now))
        val item2 = repository.upsertItem(Item(id = "item-2", name = "Level", createdAt = now, updatedAt = now))
        repository.upsertItem(Item(id = "item-3", name = "Kettle", createdAt = now, updatedAt = now))

        val ids = listOf(item1.id, item2.id)

        assertEquals(2, repository.applyBulkAction(ids, BulkItemAction.MoveLocation(garage.id)))
        assertEquals(2, repository.applyBulkAction(ids, BulkItemAction.AddLabel(tools.id)))
        assertEquals(2, repository.applyBulkAction(ids, BulkItemAction.SetArchived(true)))

        val archivedInGarage = repository.listItems(
            ItemQuery(locationId = garage.id, labelId = tools.id, archived = true),
        )
        assertEquals(setOf("item-1", "item-2"), archivedInGarage.map { it.item.id }.toSet())
        assertTrue(archivedInGarage.all { it.location?.id == garage.id })
        assertTrue(archivedInGarage.all { detail -> detail.labels.any { it.id == tools.id } })

        assertEquals(1, repository.applyBulkAction(listOf(item2.id), BulkItemAction.RemoveLabel(tools.id)))
        assertTrue(repository.getItemDetail(item2.id)?.labels?.isEmpty() == true)

        assertEquals(2, repository.applyBulkAction(ids, BulkItemAction.Delete))
        assertEquals(listOf("item-3"), repository.listItems().map { it.item.id })
    }

    @Test
    fun `updatedSince returns items modified or soft-deleted after syncVersion`() = runTest {
        val loc = repository.upsertLocation(Location(id = "loc-1", name = "Office", createdAt = now, updatedAt = now))
        val lbl = repository.upsertLabel(Label(id = "lbl-1", name = "Work", createdAt = now, updatedAt = now))
        val a = repository.upsertItem(Item(id = "item-a", locationId = loc.id, name = "Laptop", createdAt = now, updatedAt = now))
        val b = repository.upsertItem(Item(id = "item-b", name = "Monitor", createdAt = now, updatedAt = now))
        val baseline = repository.currentSyncVersion()

        now = 2_000L
        val updatedB = repository.upsertItem(b.copy(description = "4K"))
        now = 3_000L
        repository.deleteItem(a.id)
        now = 4_000L
        repository.deleteLocation(loc.id)
        now = 5_000L
        repository.deleteLabel(lbl.id)

        val deltaItems = repository.listItemsUpdatedSince(baseline)
        assertEquals(listOf(b.id, a.id), deltaItems.map { it.id })
        assertEquals(updatedB.syncVersion, deltaItems[0].syncVersion)
        assertNull(deltaItems[0].deletedAt)
        assertNotNull(deltaItems[1].deletedAt)

        // ItemQuery with updatedSince also includes soft-deleted tombstones.
        val queryDelta = repository.listItems(ItemQuery(updatedSince = baseline))
        assertEquals(setOf(a.id, b.id), queryDelta.map { it.item.id }.toSet())
        assertTrue(queryDelta.first { it.item.id == a.id }.item.deletedAt != null)

        val locDelta = repository.listLocations(updatedSince = baseline)
        assertEquals(listOf(loc.id), locDelta.map { it.id })
        assertNotNull(locDelta.single().deletedAt)

        val lblDelta = repository.listLabels(updatedSince = baseline)
        assertEquals(listOf(lbl.id), lblDelta.map { it.id })
        assertNotNull(lblDelta.single().deletedAt)
    }

    @Test
    fun `server token hash lookup and revocation`() = runTest {
        val s1 = repository.createSession(label = "Laptop", tokenHash = "hash-1")
        now = 2_000L
        val s2 = repository.createSession(label = "Tablet", tokenHash = "hash-2")

        assertEquals(s1.id, repository.findActiveSessionByTokenHash("hash-1")?.id)
        assertNull(repository.findActiveSessionByTokenHash("missing"))
        assertEquals(2, repository.listSessions().size)

        now = 3_000L
        repository.touchSession(s1.id)
        assertEquals(3_000L, repository.findActiveSessionByTokenHash("hash-1")?.lastUsedAt)

        now = 4_000L
        repository.revokeSession(s1.id)
        assertNull(repository.findActiveSessionByTokenHash("hash-1"))
        assertEquals(listOf(s2.id), repository.listSessions().map { it.id })
        assertEquals(2, repository.listSessions(includeRevoked = true).size)

        now = 5_000L
        repository.revokeAllSessions()
        assertTrue(repository.listSessions().isEmpty())
        assertTrue(repository.listSessions(includeRevoked = true).all { it.isRevoked })
    }

    @Test
    fun `upsertItem preserves labels when null and replaces or clears when non-null without dropping attachments`() = runTest {
        val l1 = repository.upsertLabel(Label(id = "lbl-1", name = "Fragile", createdAt = now, updatedAt = now))
        val l2 = repository.upsertLabel(Label(id = "lbl-2", name = "Heavy", createdAt = now, updatedAt = now))
        val item = repository.upsertItem(
            Item(id = "item-1", name = "Camera", createdAt = now, updatedAt = now),
            labelIds = listOf(l1.id),
        )
        repository.upsertAttachment(
            Attachment(
                id = "att-1",
                itemId = item.id,
                sha256 = "abc123",
                originalFilename = "camera.jpg",
                mimeType = "image/jpeg",
                sizeBytes = 100L,
                kind = AttachmentKind.PHOTO,
                isPrimary = true,
                createdAt = now,
                updatedAt = now,
            ),
        )

        // Updating with labelIds = null keeps existing labels and attachments intact.
        repository.upsertItem(item.copy(notes = "Lens cap attached"), labelIds = null)
        val afterNullLabels = repository.getItemDetail(item.id)
        assertEquals(listOf(l1.id), afterNullLabels?.labels?.map { it.id })
        assertEquals(listOf("att-1"), afterNullLabels?.attachments?.map { it.id })

        // Updating with non-null list replaces labels.
        repository.upsertItem(item.copy(notes = "Boxed"), labelIds = listOf(l2.id))
        assertEquals(listOf(l2.id), repository.getItemDetail(item.id)?.labels?.map { it.id })

        // Passing emptyList clears labels.
        repository.upsertItem(item.copy(notes = "Unlabeled"), labelIds = emptyList())
        assertTrue(repository.getItemDetail(item.id)?.labels?.isEmpty() == true)
        assertEquals(listOf("att-1"), repository.getItemDetail(item.id)?.attachments?.map { it.id })
    }

    @Test
    fun `attachments primary switching and listReferencedBlobHashes includes tombstones`() = runTest {
        val item = repository.upsertItem(Item(id = "item-1", name = "Bike", createdAt = now, updatedAt = now))
        val a1 = repository.upsertAttachment(
            Attachment(
                id = "att-1",
                itemId = item.id,
                sha256 = "hash-a",
                originalFilename = "front.jpg",
                mimeType = "image/jpeg",
                sizeBytes = 100L,
                kind = AttachmentKind.PHOTO,
                isPrimary = true,
                createdAt = now,
                updatedAt = now,
            ),
        )
        now = 2_000L
        val a2 = repository.upsertAttachment(
            Attachment(
                id = "att-2",
                itemId = item.id,
                sha256 = "hash-b",
                originalFilename = "side.jpg",
                mimeType = "image/jpeg",
                sizeBytes = 200L,
                kind = AttachmentKind.PHOTO,
                isPrimary = false,
                createdAt = now,
                updatedAt = now,
            ),
        )

        repository.setPrimaryAttachment(item.id, a2.id)
        val afterSwitch = repository.listAttachmentsForItem(item.id).associateBy { it.id }
        assertFalse(afterSwitch.getValue(a1.id).isPrimary)
        assertTrue(afterSwitch.getValue(a2.id).isPrimary)

        val baseline = repository.currentSyncVersion()
        now = 3_000L
        repository.deleteAttachment(a1.id)
        assertEquals(listOf(a2.id), repository.listAttachmentsForItem(item.id).map { it.id })
        assertEquals(setOf("hash-a", "hash-b"), repository.listReferencedBlobHashes())

        val delta = repository.listAttachments(updatedSince = baseline)
        assertEquals(listOf(a1.id), delta.map { it.id })
        assertNotNull(delta.single().deletedAt)
    }

    @Test
    fun `storage stats counts active rows only`() = runTest {
        val loc = repository.upsertLocation(Location(id = "loc-1", name = "Shed", createdAt = now, updatedAt = now))
        repository.upsertLabel(Label(id = "lbl-1", name = "Garden", createdAt = now, updatedAt = now))
        val active = repository.upsertItem(Item(id = "item-1", locationId = loc.id, name = "Rake", createdAt = now, updatedAt = now))
        val deleted = repository.upsertItem(Item(id = "item-2", name = "Broken Pot", createdAt = now, updatedAt = now))
        repository.upsertAttachment(
            Attachment(
                id = "att-1",
                itemId = active.id,
                sha256 = "hash-1",
                originalFilename = "rake.jpg",
                mimeType = "image/jpeg",
                sizeBytes = 512L,
                kind = AttachmentKind.PHOTO,
                createdAt = now,
                updatedAt = now,
            ),
        )
        repository.deleteItem(deleted.id)

        val stats = repository.getStorageStats(mediaBytes = 512L, availableStorageBytes = 99_999L)
        assertEquals(1, stats.itemCount)
        assertEquals(1, stats.locationCount)
        assertEquals(1, stats.labelCount)
        assertEquals(1, stats.attachmentCount)
        assertEquals(512L, stats.mediaBytes)
        assertEquals(99_999L, stats.availableStorageBytes)
    }

    @Test
    fun `deleting missing item does not throw and findByHomeboxId ignores tombstones`() = runTest {
        repository.deleteItem("missing")
        assertEquals(0L, repository.currentSyncVersion())

        val loc = repository.upsertLocation(
            Location(id = "loc-1", name = "Attic", homeboxId = "hb-loc-1", createdAt = now, updatedAt = now),
        )
        val lbl = repository.upsertLabel(
            Label(id = "lbl-1", name = "Seasonal", homeboxId = "hb-lbl-1", createdAt = now, updatedAt = now),
        )
        val item = repository.upsertItem(
            Item(id = "item-1", locationId = loc.id, name = "Lights", homeboxId = "hb-item-1", createdAt = now, updatedAt = now),
        )

        assertEquals(item.id, repository.findItemByHomeboxId("hb-item-1")?.id)
        assertEquals(loc.id, repository.findLocationByHomeboxId("hb-loc-1")?.id)
        assertEquals(lbl.id, repository.findLabelByHomeboxId("hb-lbl-1")?.id)

        repository.deleteItem(item.id)
        assertNull(repository.findItemByHomeboxId("hb-item-1"))

        try {
            repository.setItemLabels("missing-item", listOf(lbl.id))
            throw AssertionError("Expected IllegalArgumentException for missing item")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun `upsertLocation rejects self-parenting and multi-node cycles`() = runTest {
        val a = repository.upsertLocation(Location(id = "loc-a", name = "A", createdAt = now, updatedAt = now))
        val b = repository.upsertLocation(Location(id = "loc-b", parentId = a.id, name = "B", createdAt = now, updatedAt = now))
        val c = repository.upsertLocation(Location(id = "loc-c", parentId = b.id, name = "C", createdAt = now, updatedAt = now))

        var threwSelf = false
        try {
            repository.upsertLocation(a.copy(parentId = a.id))
        } catch (_: IllegalArgumentException) {
            threwSelf = true
        }
        assertTrue("Expected IllegalArgumentException for self-parenting", threwSelf)

        var threwTwoNode = false
        try {
            repository.upsertLocation(a.copy(parentId = b.id))
        } catch (_: IllegalArgumentException) {
            threwTwoNode = true
        }
        assertTrue("Expected IllegalArgumentException for A -> B -> A cycle", threwTwoNode)

        var threwThreeNode = false
        try {
            repository.upsertLocation(a.copy(parentId = c.id))
        } catch (_: IllegalArgumentException) {
            threwThreeNode = true
        }
        assertTrue("Expected IllegalArgumentException for A -> B -> C -> A cycle", threwThreeNode)
    }
}
