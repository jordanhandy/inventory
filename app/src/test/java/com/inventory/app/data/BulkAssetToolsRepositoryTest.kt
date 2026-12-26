package com.inventory.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.inventory.app.model.Attachment
import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.BulkFieldUpdate
import com.inventory.app.model.BulkItemAction
import com.inventory.app.model.Item
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BulkAssetToolsRepositoryTest {
    private lateinit var db: InventoryDatabase
    private lateinit var repository: RoomInventoryRepository
    private var now = 1_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = InventoryDatabase.inMemory(context)
        repository = RoomInventoryRepository(db) { ++now }
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun addItem(
        id: String,
        name: String = id,
        assetId: String? = null,
        manufacturer: String = "",
        purchaseFrom: String = "",
        currency: String = "USD",
        createdAt: Long = ++now,
    ): Item = repository.upsertItem(
        Item(
            id = id,
            name = name,
            assetId = assetId,
            manufacturer = manufacturer,
            purchaseFrom = purchaseFrom,
            currency = currency,
            createdAt = createdAt,
            updatedAt = createdAt,
        ),
    )

    @Test
    fun `bulk UpdateFields updates chosen fields without clobbering untouched ones`() = runBlocking {
        addItem("i1", manufacturer = "OldMake", purchaseFrom = "Store A", currency = "USD")
        addItem("i2", manufacturer = "OtherMake", purchaseFrom = "Store B", currency = "EUR")

        val affected = repository.applyBulkAction(
            listOf("i1", "i2"),
            BulkItemAction.UpdateFields(
                manufacturer = BulkFieldUpdate.Set("Makita"),
                currency = BulkFieldUpdate.Set("CAD"),
                purchaseDate = BulkFieldUpdate.Set("2025-03-14"),
            ),
        )
        assertEquals(2, affected)

        val updated1 = repository.getItem("i1")!!
        val updated2 = repository.getItem("i2")!!
        assertEquals("Makita", updated1.manufacturer)
        assertEquals("Store A", updated1.purchaseFrom)
        assertEquals("CAD", updated1.currency)
        assertEquals("2025-03-14", updated1.purchaseDate)
        assertEquals("Makita", updated2.manufacturer)
        assertEquals("Store B", updated2.purchaseFrom)
        assertEquals("CAD", updated2.currency)
    }

    @Test
    fun `bulk AssignAssetIds skips existing by default, assigns zero placeholders, and supports overwrite and clear`() = runBlocking {
        addItem("i1", assetId = "000-005", createdAt = 100L)
        addItem("i2", assetId = null, createdAt = 200L)
        addItem("i3", assetId = "0", createdAt = 300L)

        val assigned = repository.applyBulkAction(
            listOf("i1", "i2", "i3"),
            BulkItemAction.AssignAssetIds(prefix = "", overwrite = false),
        )
        assertEquals(2, assigned)
        assertEquals("000-005", repository.getItem("i1")!!.assetId)
        assertEquals("000-006", repository.getItem("i2")!!.assetId)
        assertEquals("000-007", repository.getItem("i3")!!.assetId)

        val overwritten = repository.applyBulkAction(
            listOf("i1", "i2"),
            BulkItemAction.AssignAssetIds(prefix = "A-", overwrite = true),
        )
        assertEquals(2, overwritten)
        assertEquals("A-000001", repository.getItem("i1")!!.assetId)
        assertEquals("A-000002", repository.getItem("i2")!!.assetId)

        val cleared = repository.applyBulkAction(listOf("i1"), BulkItemAction.ClearAssetIds)
        assertEquals(1, cleared)
        assertNull(repository.getItem("i1")!!.assetId)
    }

    @Test
    fun `ensureAssetIds assigns sequential IDs to all unassigned active items`() = runBlocking {
        addItem("i1", assetId = "000-010", createdAt = 100L)
        addItem("i2", assetId = null, createdAt = 200L)
        addItem("i3", assetId = "0", createdAt = 300L)

        val count = repository.ensureAssetIds()
        assertEquals(2, count)
        assertEquals("000-010", repository.getItem("i1")!!.assetId)
        assertEquals("000-011", repository.getItem("i2")!!.assetId)
        assertEquals("000-012", repository.getItem("i3")!!.assetId)
        assertEquals(0, repository.ensureAssetIds())
    }

    @Test
    fun `ensurePrimaryPhotos promotes oldest photo only when item has no primary photo`() = runBlocking {
        addItem("i1")
        addItem("i2")
        addItem("i3")

        // i1 has a document (oldest) and two photos -> oldest photo (p1) should become primary
        repository.upsertAttachment(Attachment("d1", "i1", "sha-d1", "manual.pdf", "application/pdf", 10, AttachmentKind.DOCUMENT, isPrimary = false, createdAt = 10, updatedAt = 10))
        repository.upsertAttachment(Attachment("p1", "i1", "sha-p1", "a.jpg", "image/jpeg", 10, AttachmentKind.PHOTO, isPrimary = false, createdAt = 20, updatedAt = 20))
        repository.upsertAttachment(Attachment("p2", "i1", "sha-p2", "b.jpg", "image/jpeg", 10, AttachmentKind.PHOTO, isPrimary = false, createdAt = 30, updatedAt = 30))

        // i2 already has a primary photo -> untouched
        repository.upsertAttachment(Attachment("p3", "i2", "sha-p3", "c.jpg", "image/jpeg", 10, AttachmentKind.PHOTO, isPrimary = false, createdAt = 10, updatedAt = 10))
        repository.upsertAttachment(Attachment("p4", "i2", "sha-p4", "d.jpg", "image/jpeg", 10, AttachmentKind.PHOTO, isPrimary = true, createdAt = 20, updatedAt = 20))

        // i3 has only a document -> untouched
        repository.upsertAttachment(Attachment("d2", "i3", "sha-d2", "receipt.pdf", "application/pdf", 10, AttachmentKind.DOCUMENT, isPrimary = false, createdAt = 10, updatedAt = 10))

        val updated = repository.ensurePrimaryPhotos()
        assertEquals(1, updated)
        assertTrue(repository.getAttachment("p1")!!.isPrimary)
        assertFalse(repository.getAttachment("p2")!!.isPrimary)
        assertFalse(repository.getAttachment("p3")!!.isPrimary)
        assertTrue(repository.getAttachment("p4")!!.isPrimary)
        assertFalse(repository.getAttachment("d2")!!.isPrimary)
        assertEquals(0, repository.ensurePrimaryPhotos())
    }
}
