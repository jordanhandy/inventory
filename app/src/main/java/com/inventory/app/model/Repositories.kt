package com.inventory.app.model

import kotlinx.coroutines.flow.Flow
import java.io.File
import java.io.IOException
import java.io.InputStream

interface InventoryRepository {
    suspend fun currentSyncVersion(): Long

    fun observeItems(query: ItemQuery = ItemQuery()): Flow<List<ItemDetail>>
    fun observeItemDetail(itemId: String): Flow<ItemDetail?>
    suspend fun listItems(query: ItemQuery = ItemQuery()): List<ItemDetail>
    suspend fun listItemsUpdatedSince(syncVersion: Long, limit: Int = 500, offset: Int = 0): List<Item>
    suspend fun getItem(itemId: String): Item?
    suspend fun getItemDetail(itemId: String): ItemDetail?
    suspend fun findItemByHomeboxId(homeboxId: String): Item?
    suspend fun upsertItem(item: Item, labelIds: List<String>? = null): Item
    suspend fun setItemLabels(itemId: String, labelIds: List<String>)
    suspend fun deleteItem(itemId: String)
    suspend fun applyBulkAction(itemIds: Collection<String>, action: BulkItemAction): Int
    suspend fun ensureAssetIds(prefix: String = ""): Int = 0
    suspend fun ensurePrimaryPhotos(): Int = 0

    fun observeLocations(): Flow<List<Location>>
    fun observeLocationItemCounts(): Flow<Map<String, Int>>
    suspend fun listLocations(updatedSince: Long? = null): List<Location>
    suspend fun getLocation(locationId: String): Location?
    suspend fun getLocationItemCounts(): Map<String, Int>
    suspend fun findLocationByHomeboxId(homeboxId: String): Location?
    suspend fun upsertLocation(location: Location): Location
    suspend fun deleteLocation(locationId: String)

    fun observeLabels(): Flow<List<Label>>
    suspend fun listLabels(updatedSince: Long? = null): List<Label>
    suspend fun getLabel(labelId: String): Label?
    suspend fun findLabelByHomeboxId(homeboxId: String): Label?
    suspend fun upsertLabel(label: Label): Label
    suspend fun deleteLabel(labelId: String)

    fun observeAttachmentsForItem(itemId: String): Flow<List<Attachment>>
    suspend fun listAttachmentsForItem(itemId: String): List<Attachment>
    suspend fun listAttachments(updatedSince: Long? = null): List<Attachment>
    suspend fun getAttachment(attachmentId: String): Attachment?
    suspend fun upsertAttachment(attachment: Attachment): Attachment
    suspend fun setPrimaryAttachment(itemId: String, attachmentId: String)
    suspend fun deleteAttachment(attachmentId: String)
    suspend fun listReferencedBlobHashes(): Set<String>

    fun observeSessions(): Flow<List<ServerSession>>
    suspend fun listSessions(includeRevoked: Boolean = false): List<ServerSession>
    suspend fun createSession(label: String, tokenHash: String): ServerSession
    suspend fun findActiveSessionByTokenHash(tokenHash: String): ServerSession?
    suspend fun touchSession(sessionId: String)
    suspend fun revokeSession(sessionId: String)
    suspend fun revokeAllSessions()

    suspend fun <T> runInTransaction(block: suspend () -> T): T
    suspend fun getStorageStats(mediaBytes: Long = 0L, availableStorageBytes: Long = 0L): StorageStats
}

data class StoredBlob(
    val sha256: String,
    val sizeBytes: Long,
    val file: File,
    val deduplicated: Boolean,
)

class InsufficientStorageException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

interface MediaBlobStore {
    suspend fun put(input: InputStream, expectedSizeBytes: Long? = null): StoredBlob
    fun fileFor(sha256: String): File
    fun thumbFileFor(sha256: String): File
    suspend fun deleteUnreferenced(referencedHashes: Set<String>): Int
    suspend fun totalMediaBytes(): Long
    fun availableStorageBytes(): Long
}

data class MediaMetadata(
    val thumbnailFile: File? = null,
    val width: Int? = null,
    val height: Int? = null,
    val durationMs: Long? = null,
)

interface ThumbnailGenerator {
    suspend fun generate(
        sourceFile: File,
        thumbOutputFile: File,
        kind: AttachmentKind,
        mimeType: String,
    ): MediaMetadata
}
