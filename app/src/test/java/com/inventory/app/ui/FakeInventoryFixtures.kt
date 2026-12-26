package com.inventory.app.ui

import com.inventory.app.model.Attachment
import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.BulkFieldUpdate
import com.inventory.app.model.BulkItemAction
import com.inventory.app.model.generateAssetIds
import com.inventory.app.model.isUnassignedAssetId
import com.inventory.app.model.InventoryRepository
import com.inventory.app.model.Item
import com.inventory.app.model.ItemDetail
import com.inventory.app.model.ItemQuery
import com.inventory.app.model.Label
import com.inventory.app.model.Location
import com.inventory.app.model.MediaBlobStore
import com.inventory.app.model.MediaMetadata
import com.inventory.app.model.ServerSession
import com.inventory.app.model.StorageStats
import com.inventory.app.model.StoredBlob
import com.inventory.app.model.ThumbnailGenerator
import com.inventory.app.model.rankItems
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

class FakeInventoryRepository : InventoryRepository {
    private val items = MutableStateFlow<Map<String, Item>>(emptyMap())
    private val itemLabels = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    private val locations = MutableStateFlow<Map<String, Location>>(emptyMap())
    private val labels = MutableStateFlow<Map<String, Label>>(emptyMap())
    private val attachments = MutableStateFlow<Map<String, Attachment>>(emptyMap())
    private val sessions = MutableStateFlow<Map<String, ServerSession>>(emptyMap())
    private var syncVersion = 0L
    var nowMs = 1_000L

    var failNextObserveItems: Throwable? = null
    var failNextObserveLocations: Throwable? = null
    var failNextObserveLabels: Throwable? = null
    var failNextObserveSessions: Throwable? = null
    var failNextGetStorageStats: Throwable? = null
    var failNextRevokeSession: Throwable? = null
    var failNextBulkAction: Throwable? = null

    override suspend fun currentSyncVersion(): Long = syncVersion

    private fun nextVersion(): Long = ++syncVersion

    override fun observeItems(query: ItemQuery): Flow<List<ItemDetail>> {
        val failure = failNextObserveItems
        if (failure != null) {
            failNextObserveItems = null
            return flow { throw failure }
        }
        return combine(items, locations, labels, itemLabels, attachments) { iMap, locMap, labMap, relMap, attMap ->
            filterItems(query, iMap, locMap, labMap, relMap, attMap)
        }
    }

    override fun observeItemDetail(itemId: String): Flow<ItemDetail?> =
        combine(items, locations, labels, itemLabels, attachments) { iMap, locMap, labMap, relMap, attMap ->
            val item = iMap[itemId]?.takeIf { it.deletedAt == null } ?: return@combine null
            buildDetail(item, locMap, labMap, relMap, attMap)
        }

    override suspend fun listItems(query: ItemQuery): List<ItemDetail> =
        filterItems(query, items.value, locations.value, labels.value, itemLabels.value, attachments.value)

    override suspend fun listItemsUpdatedSince(syncVersion: Long, limit: Int, offset: Int): List<Item> =
        items.value.values
            .filter { it.syncVersion > syncVersion }
            .sortedBy { it.syncVersion }
            .drop(offset)
            .take(limit)

    override suspend fun getItem(itemId: String): Item? =
        items.value[itemId]?.takeIf { it.deletedAt == null }

    override suspend fun getItemDetail(itemId: String): ItemDetail? {
        val item = getItem(itemId) ?: return null
        return buildDetail(item, locations.value, labels.value, itemLabels.value, attachments.value)
    }

    override suspend fun findItemByHomeboxId(homeboxId: String): Item? =
        items.value.values.firstOrNull { it.homeboxId == homeboxId && it.deletedAt == null }

    override suspend fun upsertItem(item: Item, labelIds: List<String>?): Item {
        val existing = items.value[item.id]
        val saved = item.copy(
            createdAt = existing?.createdAt ?: item.createdAt,
            updatedAt = ++nowMs,
            syncVersion = nextVersion(),
        )
        items.value = items.value + (saved.id to saved)
        if (labelIds != null) {
            itemLabels.value = itemLabels.value + (saved.id to labelIds.toSet())
        }
        return saved
    }

    override suspend fun setItemLabels(itemId: String, labelIds: List<String>) {
        requireNotNull(getItem(itemId)) { "Item not found: $itemId" }
        itemLabels.value = itemLabels.value + (itemId to labelIds.toSet())
        val existing = items.value[itemId]!!
        items.value = items.value + (itemId to existing.copy(updatedAt = ++nowMs, syncVersion = nextVersion()))
    }

    override suspend fun deleteItem(itemId: String) {
        val existing = items.value[itemId] ?: return
        if (existing.deletedAt != null) return
        val now = ++nowMs
        items.value = items.value + (itemId to existing.copy(deletedAt = now, updatedAt = now, syncVersion = nextVersion()))
    }

    override suspend fun applyBulkAction(itemIds: Collection<String>, action: BulkItemAction): Int {
        failNextBulkAction?.let {
            failNextBulkAction = null
            throw it
        }
        val activeIds = itemIds.distinct().filter { getItem(it) != null }
        if (activeIds.isEmpty()) return 0
        val now = ++nowMs
        val version = nextVersion()
        val updatedItems = items.value.toMutableMap()
        val updatedLabels = itemLabels.value.toMutableMap()

        when (action) {
            is BulkItemAction.MoveLocation -> {
                if (action.locationId != null && getLocation(action.locationId) == null) {
                    throw IllegalArgumentException("Location not found: ${action.locationId}")
                }
                activeIds.forEach { id ->
                    updatedItems[id] = updatedItems[id]!!.copy(locationId = action.locationId, updatedAt = now, syncVersion = version)
                }
            }
            is BulkItemAction.AddLabel -> {
                if (getLabel(action.labelId) == null) {
                    throw IllegalArgumentException("Label not found: ${action.labelId}")
                }
                activeIds.forEach { id ->
                    updatedLabels[id] = updatedLabels[id].orEmpty() + action.labelId
                    updatedItems[id] = updatedItems[id]!!.copy(updatedAt = now, syncVersion = version)
                }
            }
            is BulkItemAction.RemoveLabel -> {
                activeIds.forEach { id ->
                    updatedLabels[id] = updatedLabels[id].orEmpty() - action.labelId
                    updatedItems[id] = updatedItems[id]!!.copy(updatedAt = now, syncVersion = version)
                }
            }
            is BulkItemAction.SetArchived -> {
                activeIds.forEach { id ->
                    updatedItems[id] = updatedItems[id]!!.copy(archived = action.archived, updatedAt = now, syncVersion = version)
                }
            }
            is BulkItemAction.UpdateFields -> {
                activeIds.forEach { id ->
                    val item = updatedItems[id]!!
                    updatedItems[id] = item.copy(
                        manufacturer = (action.manufacturer as? BulkFieldUpdate.Set)?.value?.trim() ?: item.manufacturer,
                        purchaseFrom = (action.purchaseFrom as? BulkFieldUpdate.Set)?.value?.trim() ?: item.purchaseFrom,
                        currency = (action.currency as? BulkFieldUpdate.Set)?.value?.trim()?.uppercase()?.ifBlank { item.currency } ?: item.currency,
                        purchaseDate = when (val d = action.purchaseDate) {
                            BulkFieldUpdate.Unchanged -> item.purchaseDate
                            is BulkFieldUpdate.Set -> d.value?.trim()?.ifBlank { null }
                        },
                        warrantyExpiresAt = when (val w = action.warrantyExpiresAt) {
                            BulkFieldUpdate.Unchanged -> item.warrantyExpiresAt
                            is BulkFieldUpdate.Set -> w.value?.trim()?.ifBlank { null }
                        },
                        updatedAt = now,
                        syncVersion = version,
                    )
                }
            }
            is BulkItemAction.AssignAssetIds -> {
                val ordered = activeIds.map { updatedItems[it]!! }.sortedWith(compareBy<Item> { it.createdAt }.thenBy { it.id })
                val targets = if (action.overwrite) ordered else ordered.filter { isUnassignedAssetId(it.assetId) }
                val targetIds = targets.map { it.id }.toSet()
                val existing = updatedItems.values.filter { it.deletedAt == null && (!action.overwrite || it.id !in targetIds) }.map { it.assetId }
                val ids = generateAssetIds(existing, targets.size, action.prefix)
                targets.zip(ids).forEach { (item, newId) ->
                    updatedItems[item.id] = item.copy(assetId = newId, updatedAt = now, syncVersion = version)
                }
                items.value = updatedItems
                return targets.size
            }
            BulkItemAction.ClearAssetIds -> {
                val targets = activeIds.map { updatedItems[it]!! }.filter { !it.assetId.isNullOrBlank() }
                targets.forEach { item ->
                    updatedItems[item.id] = item.copy(assetId = null, updatedAt = now, syncVersion = version)
                }
                items.value = updatedItems
                return targets.size
            }
            BulkItemAction.Delete -> {
                activeIds.forEach { id ->
                    updatedItems[id] = updatedItems[id]!!.copy(deletedAt = now, updatedAt = now, syncVersion = version)
                }
            }
        }

        items.value = updatedItems
        itemLabels.value = updatedLabels
        return activeIds.size
    }

    override fun observeLocations(): Flow<List<Location>> {
        val failure = failNextObserveLocations
        if (failure != null) {
            failNextObserveLocations = null
            return flow { throw failure }
        }
        return locations.map { map ->
            map.values.filter { it.deletedAt == null }.sortedBy { it.name }
        }
    }

    override fun observeLocationItemCounts(): Flow<Map<String, Int>> =
        items.map { map ->
            map.values
                .filter { it.deletedAt == null && it.locationId != null }
                .groupingBy { it.locationId!! }
                .eachCount()
        }

    override suspend fun listLocations(updatedSince: Long?): List<Location> =
        locations.value.values
            .filter { if (updatedSince == null) it.deletedAt == null else it.syncVersion > updatedSince }
            .sortedBy { it.name }

    override suspend fun getLocation(locationId: String): Location? =
        locations.value[locationId]?.takeIf { it.deletedAt == null }

    override suspend fun getLocationItemCounts(): Map<String, Int> =
        items.value.values
            .filter { it.deletedAt == null && it.locationId != null }
            .groupingBy { it.locationId!! }
            .eachCount()

    override suspend fun findLocationByHomeboxId(homeboxId: String): Location? =
        locations.value.values.firstOrNull { it.homeboxId == homeboxId && it.deletedAt == null }

    override suspend fun upsertLocation(location: Location): Location {
        val existing = locations.value[location.id]
        val saved = location.copy(
            createdAt = existing?.createdAt ?: location.createdAt,
            updatedAt = ++nowMs,
            syncVersion = nextVersion(),
        )
        locations.value = locations.value + (saved.id to saved)
        return saved
    }

    override suspend fun deleteLocation(locationId: String) {
        val existing = locations.value[locationId] ?: return
        if (existing.deletedAt != null) return
        if (locations.value.values.any { it.deletedAt == null && it.parentId == locationId }) {
            throw IllegalStateException("Cannot delete location with active child locations: $locationId")
        }
        if (items.value.values.any { it.deletedAt == null && it.locationId == locationId }) {
            throw IllegalStateException("Cannot delete location with active items: $locationId")
        }
        val now = ++nowMs
        locations.value = locations.value + (locationId to existing.copy(deletedAt = now, updatedAt = now, syncVersion = nextVersion()))
    }

    override fun observeLabels(): Flow<List<Label>> {
        val failure = failNextObserveLabels
        if (failure != null) {
            failNextObserveLabels = null
            return flow { throw failure }
        }
        return labels.map { map -> map.values.filter { it.deletedAt == null }.sortedBy { it.name } }
    }

    override suspend fun listLabels(updatedSince: Long?): List<Label> =
        labels.value.values
            .filter { if (updatedSince == null) it.deletedAt == null else it.syncVersion > updatedSince }
            .sortedBy { it.name }

    override suspend fun getLabel(labelId: String): Label? =
        labels.value[labelId]?.takeIf { it.deletedAt == null }

    override suspend fun findLabelByHomeboxId(homeboxId: String): Label? =
        labels.value.values.firstOrNull { it.homeboxId == homeboxId && it.deletedAt == null }

    override suspend fun upsertLabel(label: Label): Label {
        val existing = labels.value[label.id]
        val saved = label.copy(
            createdAt = existing?.createdAt ?: label.createdAt,
            updatedAt = ++nowMs,
            syncVersion = nextVersion(),
        )
        labels.value = labels.value + (saved.id to saved)
        return saved
    }

    override suspend fun deleteLabel(labelId: String) {
        val existing = labels.value[labelId] ?: return
        if (existing.deletedAt != null) return
        val now = ++nowMs
        labels.value = labels.value + (labelId to existing.copy(deletedAt = now, updatedAt = now, syncVersion = nextVersion()))
    }

    override fun observeAttachmentsForItem(itemId: String): Flow<List<Attachment>> =
        attachments.map { map ->
            map.values.filter { it.itemId == itemId && it.deletedAt == null }
                .sortedWith(compareByDescending<Attachment> { it.isPrimary }.thenBy { it.createdAt })
        }

    override suspend fun listAttachmentsForItem(itemId: String): List<Attachment> =
        attachments.value.values
            .filter { it.itemId == itemId && it.deletedAt == null }
            .sortedWith(compareByDescending<Attachment> { it.isPrimary }.thenBy { it.createdAt })

    override suspend fun listAttachments(updatedSince: Long?): List<Attachment> =
        attachments.value.values
            .filter { if (updatedSince == null) it.deletedAt == null else it.syncVersion > updatedSince }
            .sortedBy { it.createdAt }

    override suspend fun getAttachment(attachmentId: String): Attachment? =
        attachments.value[attachmentId]?.takeIf { it.deletedAt == null }

    override suspend fun upsertAttachment(attachment: Attachment): Attachment {
        val updated = attachments.value.toMutableMap()
        val now = ++nowMs
        val version = nextVersion()
        if (attachment.isPrimary && attachment.deletedAt == null) {
            updated.entries
                .filter { it.value.itemId == attachment.itemId && it.key != attachment.id && it.value.isPrimary }
                .forEach { (k, v) -> updated[k] = v.copy(isPrimary = false, updatedAt = now, syncVersion = version) }
        }
        val existing = updated[attachment.id]
        val saved = attachment.copy(
            createdAt = existing?.createdAt ?: attachment.createdAt,
            updatedAt = now,
            syncVersion = version,
        )
        updated[saved.id] = saved
        attachments.value = updated
        return saved
    }

    override suspend fun setPrimaryAttachment(itemId: String, attachmentId: String) {
        val existing = getAttachment(attachmentId)
        if (existing == null || existing.itemId != itemId) {
            throw IllegalArgumentException("Attachment not found for item $itemId: $attachmentId")
        }
        val now = ++nowMs
        val version = nextVersion()
        attachments.value = attachments.value.mapValues { (id, att) ->
            when {
                id == attachmentId -> att.copy(isPrimary = true, updatedAt = now, syncVersion = version)
                att.itemId == itemId && att.isPrimary -> att.copy(isPrimary = false, updatedAt = now, syncVersion = version)
                else -> att
            }
        }
    }

    override suspend fun deleteAttachment(attachmentId: String) {
        val existing = attachments.value[attachmentId] ?: return
        if (existing.deletedAt != null) return
        val now = ++nowMs
        attachments.value = attachments.value + (attachmentId to existing.copy(deletedAt = now, updatedAt = now, syncVersion = nextVersion()))
    }

    override suspend fun listReferencedBlobHashes(): Set<String> =
        attachments.value.values.map { it.sha256 }.toSet()

    override fun observeSessions(): Flow<List<ServerSession>> {
        val failure = failNextObserveSessions
        if (failure != null) {
            failNextObserveSessions = null
            return flow { throw failure }
        }
        return sessions.map { map -> map.values.filter { !it.isRevoked }.sortedByDescending { it.lastUsedAt } }
    }

    override suspend fun listSessions(includeRevoked: Boolean): List<ServerSession> =
        sessions.value.values.filter { includeRevoked || !it.isRevoked }

    override suspend fun createSession(label: String, tokenHash: String): ServerSession {
        val now = ++nowMs
        val session = ServerSession("sess-$now", label, now, now, null)
        sessions.value = sessions.value + (session.id to session)
        return session
    }

    override suspend fun findActiveSessionByTokenHash(tokenHash: String): ServerSession? = null
    override suspend fun touchSession(sessionId: String) {}
    override suspend fun revokeSession(sessionId: String) {
        failNextRevokeSession?.let {
            failNextRevokeSession = null
            throw it
        }
        val existing = sessions.value[sessionId] ?: return
        if (existing.isRevoked) return
        sessions.value = sessions.value + (sessionId to existing.copy(revokedAt = ++nowMs))
    }

    override suspend fun revokeAllSessions() {
        failNextRevokeSession?.let {
            failNextRevokeSession = null
            throw it
        }
        val now = ++nowMs
        sessions.value = sessions.value.mapValues { (_, session) ->
            if (session.isRevoked) session else session.copy(revokedAt = now)
        }
    }

    override suspend fun <T> runInTransaction(block: suspend () -> T): T = block()

    override suspend fun getStorageStats(mediaBytes: Long, availableStorageBytes: Long): StorageStats {
        failNextGetStorageStats?.let {
            failNextGetStorageStats = null
            throw it
        }
        return StorageStats(
            itemCount = items.value.values.count { it.deletedAt == null },
            locationCount = locations.value.values.count { it.deletedAt == null },
            labelCount = labels.value.values.count { it.deletedAt == null },
            attachmentCount = attachments.value.values.count { it.deletedAt == null },
            mediaBytes = mediaBytes,
            availableStorageBytes = availableStorageBytes,
        )
    }

    private fun filterItems(
        query: ItemQuery,
        iMap: Map<String, Item>,
        locMap: Map<String, Location>,
        labMap: Map<String, Label>,
        relMap: Map<String, Set<String>>,
        attMap: Map<String, Attachment>,
    ): List<ItemDetail> {
        val includeDeleted = query.updatedSince != null
        return iMap.values
            .filter { includeDeleted || it.deletedAt == null }
            .filter { query.locationId == null || it.locationId == query.locationId }
            .filter { query.archived == null || it.archived == query.archived }
            .filter { query.updatedSince == null || it.syncVersion > query.updatedSince }
            .filter { item ->
                if (query.labelId == null) true
                else {
                    val itemLabIds = relMap[item.id].orEmpty()
                    query.labelId in itemLabIds && labMap[query.labelId]?.deletedAt == null
                }
            }
            .sortedWith(compareByDescending<Item> { it.updatedAt }.thenBy { it.name })
            .map { buildDetail(it, locMap, labMap, relMap, attMap) }
            .let { if (query.searchQuery.isBlank()) it else rankItems(it, query.searchQuery, query.searchFields) }
            .drop(query.offset)
            .take(query.limit)
    }

    private fun buildDetail(
        item: Item,
        locMap: Map<String, Location>,
        labMap: Map<String, Label>,
        relMap: Map<String, Set<String>>,
        attMap: Map<String, Attachment>,
    ): ItemDetail = ItemDetail(
        item = item,
        location = item.locationId?.let { locMap[it]?.takeIf { l -> l.deletedAt == null } },
        labels = relMap[item.id].orEmpty()
            .mapNotNull { labMap[it]?.takeIf { l -> l.deletedAt == null } }
            .sortedBy { it.name },
        attachments = attMap.values
            .filter { it.itemId == item.id && it.deletedAt == null }
            .sortedWith(compareByDescending<Attachment> { it.isPrimary }.thenBy { it.createdAt }),
    )
}

class FakeMediaBlobStore(private val rootDir: File) : MediaBlobStore {
    var failNextPut: Throwable? = null
    var mediaBytes: Long = 0L
    var availableStorageBytesValue: Long = 100L * 1024 * 1024

    override suspend fun put(input: InputStream, expectedSizeBytes: Long?): StoredBlob {
        failNextPut?.let {
            failNextPut = null
            throw it
        }
        val bytes = input.readBytes()
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
        val file = fileFor(hash)
        file.parentFile?.mkdirs()
        val dedup = file.exists()
        if (!dedup) file.writeBytes(bytes)
        return StoredBlob(sha256 = hash, sizeBytes = bytes.size.toLong(), file = file, deduplicated = dedup)
    }

    override fun fileFor(sha256: String): File = File(rootDir, "media/$sha256")
    override fun thumbFileFor(sha256: String): File = File(rootDir, "thumbs/$sha256.jpg")
    override suspend fun deleteUnreferenced(referencedHashes: Set<String>): Int = 0
    override suspend fun totalMediaBytes(): Long = mediaBytes
    override fun availableStorageBytes(): Long = availableStorageBytesValue
}

class FakeThumbnailGenerator : ThumbnailGenerator {
    var lastKind: AttachmentKind? = null
    var lastMimeType: String? = null

    override suspend fun generate(
        sourceFile: File,
        thumbOutputFile: File,
        kind: AttachmentKind,
        mimeType: String,
    ): MediaMetadata {
        lastKind = kind
        lastMimeType = mimeType
        thumbOutputFile.parentFile?.mkdirs()
        thumbOutputFile.writeBytes(byteArrayOf(1, 2, 3))
        return MediaMetadata(
            thumbnailFile = thumbOutputFile,
            width = 1280,
            height = 720,
            durationMs = if (kind == AttachmentKind.VIDEO) 4_200L else null,
        )
    }
}
