package com.inventory.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ModelsTest {
    @Test
    fun `item requires non-blank name and non-negative quantity`() {
        assertThrows(IllegalArgumentException::class.java) {
            Item(id = "1", name = "   ", createdAt = 1L, updatedAt = 1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            Item(id = "1", name = "Drill", quantity = -1, createdAt = 1L, updatedAt = 1L)
        }
    }

    @Test
    fun `attachment kind inferred from mime type`() {
        assertEquals(AttachmentKind.PHOTO, AttachmentKind.fromMimeType("image/jpeg"))
        assertEquals(AttachmentKind.PHOTO, AttachmentKind.fromMimeType("IMAGE/WEBP"))
        assertEquals(AttachmentKind.VIDEO, AttachmentKind.fromMimeType("video/mp4"))
        assertEquals(AttachmentKind.VIDEO, AttachmentKind.fromMimeType("video/quicktime"))
        assertEquals(AttachmentKind.DOCUMENT, AttachmentKind.fromMimeType("application/pdf"))
        assertEquals(AttachmentKind.DOCUMENT, AttachmentKind.fromMimeType("text/plain"))
    }

    @Test
    fun `location and label require non-blank name`() {
        assertThrows(IllegalArgumentException::class.java) {
            Location(id = "loc-1", name = "  ", createdAt = 1L, updatedAt = 1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            Label(id = "lbl-1", name = "", createdAt = 1L, updatedAt = 1L)
        }
    }

    @Test
    fun `syncable models default to active tombstone and zero sync version`() {
        val location = Location(id = "loc-1", name = "Garage", createdAt = 10L, updatedAt = 10L)
        val label = Label(id = "lbl-1", name = "Tools", createdAt = 10L, updatedAt = 10L)
        val item = Item(id = "item-1", name = "Drill", createdAt = 10L, updatedAt = 10L)
        val attachment = Attachment(
            id = "att-1",
            itemId = "item-1",
            sha256 = "deadbeef",
            originalFilename = "drill.jpg",
            mimeType = "image/jpeg",
            sizeBytes = 42L,
            kind = AttachmentKind.fromMimeType("image/jpeg"),
            createdAt = 10L,
            updatedAt = 10L,
        )

        assertNull(location.deletedAt)
        assertEquals(0L, location.syncVersion)
        assertNull(label.deletedAt)
        assertEquals(0L, label.syncVersion)
        assertNull(item.deletedAt)
        assertEquals(0L, item.syncVersion)
        assertEquals(1, item.quantity)
        assertEquals("USD", item.currency)
        assertNull(attachment.deletedAt)
        assertEquals(0L, attachment.syncVersion)
    }
}
