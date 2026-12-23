package com.inventory.app.media

import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.InventoryRepository
import com.inventory.app.model.MediaBlobStore
import com.inventory.app.model.ThumbnailGenerator
import java.io.File

/**
 * The type of an image or PDF from its first bytes, or null for anything else. Declared types and file names cannot be
 * trusted alone: Homebox stores files without an extension and calls many photos `application/octet-stream`.
 */
internal fun sniffMimeType(file: File): String? {
    val bytes = ByteArray(12)
    val size = file.inputStream().use { it.read(bytes) }.coerceAtLeast(0)
    val head = String(bytes, 0, size, Charsets.ISO_8859_1)
    return when {
        head.startsWith("\u00FF\u00D8\u00FF") -> "image/jpeg"
        head.startsWith("\u0089PNG\r\n\u001A\n") -> "image/png"
        head.startsWith("GIF87a") || head.startsWith("GIF89a") -> "image/gif"
        head.startsWith("RIFF") && head.endsWith("WEBP") -> "image/webp"
        head.startsWith("%PDF-") -> "application/pdf"
        head.startsWith("ftyp", 4) -> when (head.drop(8)) {
            "heic", "heix", "heim", "heis", "mif1" -> "image/heic"
            "avif" -> "image/avif"
            else -> null
        }
        else -> null
    }
}

/** Corrects attachments that were stored as documents before the app looked at their content. Safe to repeat. */
suspend fun repairAttachmentTypes(repository: InventoryRepository, blobStore: MediaBlobStore, thumbnails: ThumbnailGenerator) {
    for (attachment in repository.listAttachments()) {
        if (attachment.kind != AttachmentKind.DOCUMENT) continue
        val file = blobStore.fileFor(attachment.sha256)
        if (!file.isFile) continue
        val mimeType = sniffMimeType(file) ?: continue
        if (mimeType == attachment.mimeType) continue
        val kind = AttachmentKind.fromMimeType(mimeType)
        val metadata = thumbnails.generate(file, blobStore.thumbFileFor(attachment.sha256), kind, mimeType)
        repository.runInTransaction {
            // Read again: the user may have edited or deleted it in the meantime.
            repository.getAttachment(attachment.id)?.let {
                repository.upsertAttachment(it.copy(kind = kind, mimeType = mimeType, width = metadata.width, height = metadata.height))
            }
        }
    }
}
