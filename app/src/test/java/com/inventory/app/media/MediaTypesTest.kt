package com.inventory.app.media

import com.inventory.app.model.Attachment
import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.Item
import com.inventory.app.model.MediaMetadata
import com.inventory.app.model.ThumbnailGenerator
import com.inventory.app.ui.FakeInventoryRepository
import com.inventory.app.ui.FakeMediaBlobStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MediaTypesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 16)

    private fun sniff(bytes: ByteArray) = sniffMimeType(folder.newFile().apply { writeBytes(bytes) })

    @Test
    fun `images and PDFs are recognised by their first bytes`() {
        fun text(value: String) = value.toByteArray(Charsets.ISO_8859_1)
        assertEquals("image/jpeg", sniff(jpeg))
        assertEquals("image/png", sniff(text("\u0089PNG\r\n\u001a\n....")))
        assertEquals("image/gif", sniff(text("GIF89a......")))
        assertEquals("image/webp", sniff(text("RIFF\u0001\u0002\u0003\u0004WEBPVP8 ")))
        assertEquals("image/heic", sniff(text("\u0000\u0000\u0000\u0018ftypheic....")))
        assertEquals("image/heic", sniff(text("\u0000\u0000\u0000\u0018ftypmif1....")))
        assertEquals("image/avif", sniff(text("\u0000\u0000\u0000\u0018ftypavif....")))
        assertEquals("application/pdf", sniff(text("%PDF-1.7\n....")))
        for (other in listOf("", "hi", "<svg onload='x'/>", "<script>1</script>", "RIFF\u0001\u0002\u0003\u0004WAVEfmt ", "\u0000\u0000\u0000\u0018ftypisom....")) {
            assertEquals(null, sniff(text(other)))
        }
    }

    @Test
    fun `stored photos with a wrong type are repaired once`() = runTest {
        val repository = FakeInventoryRepository()
        val blobs = FakeMediaBlobStore(folder.newFolder())
        val made = mutableListOf<AttachmentKind>()
        val thumbnails = object : ThumbnailGenerator {
            override suspend fun generate(sourceFile: File, thumbOutputFile: File, kind: AttachmentKind, mimeType: String): MediaMetadata {
                made += kind
                return MediaMetadata(width = 40, height = 30)
            }
        }
        repository.upsertItem(Item(id = "i", name = "Drill", createdAt = 1, updatedAt = 1))
        suspend fun add(id: String, bytes: ByteArray) = repository.upsertAttachment(
            Attachment(
                id = id, itemId = "i", sha256 = blobs.put(bytes.inputStream(), null).sha256, originalFilename = id,
                mimeType = "application/octet-stream", sizeBytes = bytes.size.toLong(), kind = AttachmentKind.DOCUMENT,
                createdAt = 1, updatedAt = 1,
            ),
        )
        add("photo", jpeg)
        val note = add("note", "hello there".toByteArray())
        val gone = add("gone", "lost".toByteArray()).also { blobs.fileFor(it.sha256).delete() }

        repairAttachmentTypes(repository, blobs, thumbnails)
        val photo = repository.getAttachment("photo")!!
        assertEquals(listOf(AttachmentKind.PHOTO, "image/jpeg", 40, 30), listOf(photo.kind, photo.mimeType, photo.width, photo.height))
        assertEquals(note, repository.getAttachment("note"))
        assertEquals(gone, repository.getAttachment("gone"))

        repairAttachmentTypes(repository, blobs, thumbnails)
        assertEquals(photo, repository.getAttachment("photo"))
        assertEquals(listOf(AttachmentKind.PHOTO), made)
    }
}
