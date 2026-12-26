package com.inventory.app.data

import androidx.room.withTransaction
import com.inventory.app.model.Attachment
import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.BulkFieldUpdate
import com.inventory.app.model.BulkItemAction
import com.inventory.app.model.InventoryRepository
import com.inventory.app.model.Item
import com.inventory.app.model.ItemDetail
import com.inventory.app.model.ItemQuery
import com.inventory.app.model.Label
import com.inventory.app.model.Location
import com.inventory.app.model.ServerSession
import com.inventory.app.model.StorageStats
import com.inventory.app.model.generateAssetIds
import com.inventory.app.model.isUnassignedAssetId
import com.inventory.app.model.rankItems
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

internal const val KEY_SYNC_VERSION = "current_sync_version"

/** Changes with every restore, because restored rows carry old version numbers. */
internal const val KEY_INVENTORY_ID = "sync.inventory_id"

class RoomInventoryRepository(
    private val db: InventoryDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
) : InventoryRepository {
    private val locationDao = db.locationDao()
    private val labelDao = db.labelDao()
    private val itemDao = db.itemDao()
    private val attachmentDao = db.attachmentDao()
    private val serverTokenDao = db.serverTokenDao()
    private val syncMetaDao = db.syncMetaDao()
    private val json = Json

    override suspend fun currentSyncVersion(): Long =
        syncMetaDao.getValue(KEY_SYNC_VERSION)?.toLongOrNull() ?: 0L

    override fun observeItems(query: ItemQuery): Flow<List<ItemDetail>> {
        val isSearch = query.searchQuery.isNotBlank()
        val details = combine(
            itemDao.observeFiltered(
                includeDeleted = query.updatedSince != null,
                locationId = query.locationId,
                labelId = query.labelId,
                archived = query.archived,
                updatedSince = query.updatedSince,
                limit = if (isSearch) Int.MAX_VALUE else query.limit.coerceAtLeast(0),
                offset = if (isSearch) 0 else query.offset.coerceAtLeast(0),
            ),
            locationDao.observeActive(),
            labelDao.observeActive(),
            itemDao.observeAllItemLabels(),
            attachmentDao.observeActive(),
        ) { items, locations, labels, crossRefs, attachments ->
            buildItemDetails(items, locations, labels, crossRefs, attachments).let { if (isSearch) search(it, query) else it }
        }
        return if (isSearch) details.flowOn(Dispatchers.Default) else details
    }

    /** One page of the matches. Clients that fetch changes rely on the order of versions, all others get the best match first. */
    private fun search(candidates: List<ItemDetail>, query: ItemQuery): List<ItemDetail> {
        val ranked = rankItems(candidates, query.searchQuery, query.searchFields)
        val ordered = if (query.updatedSince == null) ranked else ranked.sortedBy { it.item.syncVersion }
        return ordered.drop(query.offset.coerceAtLeast(0)).take(query.limit.coerceAtLeast(0))
    }

    override fun observeItemDetail(itemId: String): Flow<ItemDetail?> =
        combine(
            itemDao.observeActiveById(itemId),
            locationDao.observeActive(),
            labelDao.observeActive(),
            itemDao.observeItemLabelsForItem(itemId),
            attachmentDao.observeActiveForItem(itemId),
        ) { item, locations, labels, crossRefs, attachments ->
            if (item == null) {
                null
            } else {
                buildItemDetails(listOf(item), locations, labels, crossRefs, attachments).single()
            }
        }

    override suspend fun listItems(query: ItemQuery): List<ItemDetail> {
        val isSearch = query.searchQuery.isNotBlank()
        val items = itemDao.listFiltered(
            includeDeleted = query.updatedSince != null,
            locationId = query.locationId,
            labelId = query.labelId,
            archived = query.archived,
            updatedSince = query.updatedSince,
            limit = if (isSearch) Int.MAX_VALUE else query.limit.coerceAtLeast(0),
            offset = if (isSearch) 0 else query.offset.coerceAtLeast(0),
        )
        if (items.isEmpty()) return emptyList()

        val locations = locationDao.listActive()
        val labels = labelDao.listActive()
        val crossRefs = items.map { it.id }.chunked(SQL_CHUNK_SIZE).flatMap { itemDao.listItemLabelsForItems(it) }
        val details = withContext(Dispatchers.Default) {
            buildItemDetails(items, locations, labels, crossRefs, emptyList()).let { if (isSearch) search(it, query) else it }
        }
        val attachments = details.map { it.item.id }.chunked(SQL_CHUNK_SIZE).flatMap { attachmentDao.listActiveForItems(it) }
            .groupBy({ it.itemId }, { it.toDomain() })
        return details.map { it.copy(attachments = attachments[it.item.id].orEmpty()) }
    }

    override suspend fun listItemsUpdatedSince(syncVersion: Long, limit: Int, offset: Int): List<Item> =
        itemDao.listUpdatedSince(syncVersion, limit.coerceAtLeast(0), offset.coerceAtLeast(0))
            .map { it.toDomain() }

    override suspend fun getItem(itemId: String): Item? =
        itemDao.getActiveById(itemId)?.toDomain()

    override suspend fun getItemDetail(itemId: String): ItemDetail? {
        val item = itemDao.getActiveById(itemId) ?: return null
        val location = item.locationId?.let { locationDao.getActiveById(it)?.toDomain() }
        val labelById = labelDao.listActive().associateBy({ it.id }, { it.toDomain() })
        val labels = itemDao.listItemLabelsForItems(listOf(item.id))
            .mapNotNull { labelById[it.labelId] }
            .sortedBy { it.name }
        val attachments = attachmentDao.listActiveForItem(item.id).map { it.toDomain() }
        return ItemDetail(item.toDomain(), location, labels, attachments)
    }

    override suspend fun findItemByHomeboxId(homeboxId: String): Item? =
        itemDao.findActiveByHomeboxId(homeboxId)?.toDomain()

    override suspend fun upsertItem(item: Item, labelIds: List<String>?): Item =
        db.withTransaction {
            val now = clock()
            val version = nextSyncVersion()
            val existing = itemDao.getByIdRaw(item.id)
            val entity = item.toEntity(
                createdAt = existing?.createdAt ?: item.createdAt,
                updatedAt = now,
                syncVersion = version,
            )
            if (existing == null) {
                itemDao.insert(entity)
            } else {
                itemDao.update(entity)
            }
            if (labelIds != null) {
                itemDao.deleteItemLabelsForItem(item.id)
                val refs = labelIds.distinct().map { ItemLabelCrossRef(item.id, it) }
                if (refs.isNotEmpty()) {
                    itemDao.insertItemLabels(refs)
                }
            }
            entity.toDomain()
        }

    override suspend fun setItemLabels(itemId: String, labelIds: List<String>) {
        db.withTransaction {
            val existing = itemDao.getActiveById(itemId)
                ?: throw IllegalArgumentException("Item not found: $itemId")
            val now = clock()
            val version = nextSyncVersion()
            itemDao.deleteItemLabelsForItem(itemId)
            val refs = labelIds.distinct().map { ItemLabelCrossRef(itemId, it) }
            if (refs.isNotEmpty()) {
                itemDao.insertItemLabels(refs)
            }
            itemDao.update(existing.copy(updatedAt = now, syncVersion = version))
        }
    }

    override suspend fun deleteItem(itemId: String) {
        db.withTransaction {
            val existing = itemDao.getByIdRaw(itemId) ?: return@withTransaction
            if (existing.deletedAt != null) return@withTransaction
            val now = clock()
            val version = nextSyncVersion()
            itemDao.update(existing.copy(deletedAt = now, updatedAt = now, syncVersion = version))
        }
    }

    override suspend fun applyBulkAction(itemIds: Collection<String>, action: BulkItemAction): Int {
        val requestedIds = itemIds.distinct()
        if (requestedIds.isEmpty()) return 0

        return db.withTransaction {
            val activeIds = requestedIds.chunked(SQL_CHUNK_SIZE).flatMap { itemDao.findActiveIds(it) }
            if (activeIds.isEmpty()) return@withTransaction 0

            val now = clock()
            val version = nextSyncVersion()
            when (action) {
                is BulkItemAction.MoveLocation -> {
                    if (action.locationId != null && locationDao.getActiveById(action.locationId) == null) {
                        throw IllegalArgumentException("Location not found: ${action.locationId}")
                    }
                    activeIds.chunked(SQL_CHUNK_SIZE).sumOf { chunk ->
                        itemDao.bulkMoveLocation(chunk, action.locationId, now, version)
                    }
                }

                is BulkItemAction.AddLabel -> {
                    if (labelDao.getActiveById(action.labelId) == null) {
                        throw IllegalArgumentException("Label not found: ${action.labelId}")
                    }
                    activeIds.chunked(SQL_CHUNK_SIZE).sumOf { chunk ->
                        itemDao.insertItemLabels(chunk.map { ItemLabelCrossRef(it, action.labelId) })
                        itemDao.bulkTouch(chunk, now, version)
                    }
                }

                is BulkItemAction.RemoveLabel -> {
                    activeIds.chunked(SQL_CHUNK_SIZE).sumOf { chunk ->
                        itemDao.deleteLabelFromItems(chunk, action.labelId)
                        itemDao.bulkTouch(chunk, now, version)
                    }
                }

                is BulkItemAction.SetArchived -> {
                    activeIds.chunked(SQL_CHUNK_SIZE).sumOf { chunk ->
                        itemDao.bulkSetArchived(chunk, action.archived, now, version)
                    }
                }

                is BulkItemAction.UpdateFields -> {
                    val entities = activeIds.chunked(SQL_CHUNK_SIZE).flatMap { itemDao.listActiveByIds(it) }
                    entities.forEach { entity ->
                        val updated = entity.copy(
                            manufacturer = when (val m = action.manufacturer) {
                                BulkFieldUpdate.Unchanged -> entity.manufacturer
                                is BulkFieldUpdate.Set -> m.value.trim()
                            },
                            purchaseFrom = when (val p = action.purchaseFrom) {
                                BulkFieldUpdate.Unchanged -> entity.purchaseFrom
                                is BulkFieldUpdate.Set -> p.value.trim()
                            },
                            currency = when (val c = action.currency) {
                                BulkFieldUpdate.Unchanged -> entity.currency
                                is BulkFieldUpdate.Set -> c.value.trim().uppercase().ifBlank { entity.currency }
                            },
                            purchaseDate = when (val d = action.purchaseDate) {
                                BulkFieldUpdate.Unchanged -> entity.purchaseDate
                                is BulkFieldUpdate.Set -> d.value?.trim()?.ifBlank { null }
                            },
                            warrantyExpiresAt = when (val w = action.warrantyExpiresAt) {
                                BulkFieldUpdate.Unchanged -> entity.warrantyExpiresAt
                                is BulkFieldUpdate.Set -> w.value?.trim()?.ifBlank { null }
                            },
                            updatedAt = now,
                            syncVersion = version,
                        )
                        itemDao.update(updated)
                    }
                    entities.size
                }

                is BulkItemAction.AssignAssetIds -> {
                    val entities = activeIds.chunked(SQL_CHUNK_SIZE).flatMap { itemDao.listActiveByIds(it) }
                        .sortedWith(compareBy<ItemEntity> { it.createdAt }.thenBy { it.id })
                    val targets = if (action.overwrite) entities else entities.filter { isUnassignedAssetId(it.assetId) }
                    if (targets.isEmpty()) return@withTransaction 0
                    val targetIds = targets.map { it.id }.toSet()
                    val existingOthers = if (action.overwrite) {
                        itemDao.listAllActive().filterNot { it.id in targetIds }.map { it.assetId }
                    } else {
                        itemDao.listActiveAssetIds()
                    }
                    val generated = generateAssetIds(existingOthers, targets.size, action.prefix)
                    targets.zip(generated).forEach { (entity, newId) ->
                        itemDao.update(entity.copy(assetId = newId, updatedAt = now, syncVersion = version))
                    }
                    targets.size
                }

                BulkItemAction.ClearAssetIds -> {
                    val entities = activeIds.chunked(SQL_CHUNK_SIZE).flatMap { itemDao.listActiveByIds(it) }
                        .filter { !it.assetId.isNullOrBlank() }
                    entities.forEach { entity ->
                        itemDao.update(entity.copy(assetId = null, updatedAt = now, syncVersion = version))
                    }
                    entities.size
                }

                BulkItemAction.Delete -> {
                    activeIds.chunked(SQL_CHUNK_SIZE).sumOf { chunk ->
                        itemDao.bulkSoftDelete(chunk, now, now, version)
                    }
                }
            }
        }
    }

    override suspend fun ensureAssetIds(prefix: String): Int = db.withTransaction {
        val all = itemDao.listAllActive()
        val targets = all.filter { isUnassignedAssetId(it.assetId) }
        if (targets.isEmpty()) return@withTransaction 0
        val now = clock()
        val version = nextSyncVersion()
        val generated = generateAssetIds(all.map { it.assetId }, targets.size, prefix)
        targets.zip(generated).forEach { (entity, newId) ->
            itemDao.update(entity.copy(assetId = newId, updatedAt = now, syncVersion = version))
        }
        targets.size
    }

    override suspend fun ensurePrimaryPhotos(): Int = db.withTransaction {
        val activeItemIds = itemDao.listAllActive().map { it.id }.toSet()
        val photosByItem = attachmentDao.listActive()
            .filter { it.itemId in activeItemIds && it.kind == AttachmentKind.PHOTO.name }
            .groupBy { it.itemId }
        val toPromote = photosByItem.values.mapNotNull { photos ->
            if (photos.any { it.isPrimary }) null
            else photos.minWithOrNull(compareBy<AttachmentEntity> { it.createdAt }.thenBy { it.id })
        }
        if (toPromote.isEmpty()) return@withTransaction 0
        val now = clock()
        val version = nextSyncVersion()
        toPromote.forEach { att ->
            attachmentDao.update(att.copy(isPrimary = true, updatedAt = now, syncVersion = version))
        }
        toPromote.size
    }

    override fun observeLocations(): Flow<List<Location>> =
        locationDao.observeActive().map { list -> list.map { it.toDomain() } }

    override fun observeLocationItemCounts(): Flow<Map<String, Int>> =
        itemDao.observeLocationItemCounts().map { counts ->
            counts.associate { it.locationId to it.itemCount }
        }

    override suspend fun listLocations(updatedSince: Long?): List<Location> =
        if (updatedSince == null) {
            locationDao.listActive()
        } else {
            locationDao.listUpdatedSince(updatedSince)
        }.map { it.toDomain() }

    override suspend fun getLocation(locationId: String): Location? =
        locationDao.getActiveById(locationId)?.toDomain()

    override suspend fun getLocationItemCounts(): Map<String, Int> =
        itemDao.getLocationItemCounts().associate { it.locationId to it.itemCount }

    override suspend fun findLocationByHomeboxId(homeboxId: String): Location? =
        locationDao.findActiveByHomeboxId(homeboxId)?.toDomain()

    override suspend fun upsertLocation(location: Location): Location =
        db.withTransaction {
            if (location.parentId != null) {
                val visited = mutableSetOf(location.id)
                var cursor: String? = location.parentId
                while (cursor != null) {
                    if (!visited.add(cursor)) {
                        if (cursor == location.id) {
                            throw IllegalArgumentException("Location cannot be moved inside itself or its descendant.")
                        }
                        break
                    }
                    cursor = locationDao.getByIdRaw(cursor)?.parentId
                }
            }
            val now = clock()
            val version = nextSyncVersion()
            val existing = locationDao.getByIdRaw(location.id)
            val entity = location.toEntity(
                createdAt = existing?.createdAt ?: location.createdAt,
                updatedAt = now,
                syncVersion = version,
            )
            if (existing == null) {
                locationDao.insert(entity)
            } else {
                locationDao.update(entity)
            }
            entity.toDomain()
        }

    override suspend fun deleteLocation(locationId: String) {
        db.withTransaction {
            val existing = locationDao.getByIdRaw(locationId) ?: return@withTransaction
            if (existing.deletedAt != null) return@withTransaction
            if (locationDao.countActiveChildren(locationId) > 0) {
                throw IllegalStateException("Cannot delete location with active child locations: $locationId")
            }
            if (itemDao.countActiveInLocation(locationId) > 0) {
                throw IllegalStateException("Cannot delete location with active items: $locationId")
            }
            val now = clock()
            val version = nextSyncVersion()
            locationDao.update(existing.copy(deletedAt = now, updatedAt = now, syncVersion = version))
        }
    }

    override fun observeLabels(): Flow<List<Label>> =
        labelDao.observeActive().map { list -> list.map { it.toDomain() } }

    override suspend fun listLabels(updatedSince: Long?): List<Label> =
        if (updatedSince == null) {
            labelDao.listActive()
        } else {
            labelDao.listUpdatedSince(updatedSince)
        }.map { it.toDomain() }

    override suspend fun getLabel(labelId: String): Label? =
        labelDao.getActiveById(labelId)?.toDomain()

    override suspend fun findLabelByHomeboxId(homeboxId: String): Label? =
        labelDao.findActiveByHomeboxId(homeboxId)?.toDomain()

    override suspend fun upsertLabel(label: Label): Label =
        db.withTransaction {
            val now = clock()
            val version = nextSyncVersion()
            val existing = labelDao.getByIdRaw(label.id)
            val entity = label.toEntity(
                createdAt = existing?.createdAt ?: label.createdAt,
                updatedAt = now,
                syncVersion = version,
            )
            if (existing == null) {
                labelDao.insert(entity)
            } else {
                labelDao.update(entity)
            }
            entity.toDomain()
        }

    override suspend fun deleteLabel(labelId: String) {
        db.withTransaction {
            val existing = labelDao.getByIdRaw(labelId) ?: return@withTransaction
            if (existing.deletedAt != null) return@withTransaction
            val now = clock()
            val version = nextSyncVersion()
            labelDao.update(existing.copy(deletedAt = now, updatedAt = now, syncVersion = version))
        }
    }

    override fun observeAttachmentsForItem(itemId: String): Flow<List<Attachment>> =
        attachmentDao.observeActiveForItem(itemId).map { list -> list.map { it.toDomain() } }

    override suspend fun listAttachmentsForItem(itemId: String): List<Attachment> =
        attachmentDao.listActiveForItem(itemId).map { it.toDomain() }

    override suspend fun listAttachments(updatedSince: Long?): List<Attachment> =
        if (updatedSince == null) {
            attachmentDao.listActive()
        } else {
            attachmentDao.listUpdatedSince(updatedSince)
        }.map { it.toDomain() }

    override suspend fun getAttachment(attachmentId: String): Attachment? =
        attachmentDao.getActiveById(attachmentId)?.toDomain()

    override suspend fun upsertAttachment(attachment: Attachment): Attachment =
        db.withTransaction {
            val now = clock()
            val version = nextSyncVersion()
            val existing = attachmentDao.getByIdRaw(attachment.id)
            val entity = attachment.toEntity(
                createdAt = existing?.createdAt ?: attachment.createdAt,
                updatedAt = now,
                syncVersion = version,
            )
            if (entity.isPrimary && entity.deletedAt == null) {
                attachmentDao.clearOtherPrimary(entity.itemId, entity.id, now, version)
            }
            if (existing == null) {
                attachmentDao.insert(entity)
            } else {
                attachmentDao.update(entity)
            }
            entity.toDomain()
        }

    override suspend fun setPrimaryAttachment(itemId: String, attachmentId: String) {
        db.withTransaction {
            val existing = attachmentDao.getActiveById(attachmentId)
            if (existing == null || existing.itemId != itemId) {
                throw IllegalArgumentException("Attachment not found for item $itemId: $attachmentId")
            }
            val now = clock()
            val version = nextSyncVersion()
            attachmentDao.clearOtherPrimary(itemId, attachmentId, now, version)
            attachmentDao.update(existing.copy(isPrimary = true, updatedAt = now, syncVersion = version))
        }
    }

    override suspend fun deleteAttachment(attachmentId: String) {
        db.withTransaction {
            val existing = attachmentDao.getByIdRaw(attachmentId) ?: return@withTransaction
            if (existing.deletedAt != null) return@withTransaction
            val now = clock()
            val version = nextSyncVersion()
            attachmentDao.update(existing.copy(deletedAt = now, updatedAt = now, syncVersion = version))
        }
    }

    override suspend fun listReferencedBlobHashes(): Set<String> =
        attachmentDao.listAllReferencedBlobHashes().toSet()

    override fun observeSessions(): Flow<List<ServerSession>> =
        serverTokenDao.observeActive().map { list -> list.map { it.toDomain() } }

    override suspend fun listSessions(includeRevoked: Boolean): List<ServerSession> =
        if (includeRevoked) {
            serverTokenDao.listAll()
        } else {
            serverTokenDao.listActive()
        }.map { it.toDomain() }

    override suspend fun createSession(label: String, tokenHash: String): ServerSession =
        db.withTransaction {
            val now = clock()
            val entity = ServerTokenEntity(
                id = UUID.randomUUID().toString(),
                label = label,
                tokenHash = tokenHash,
                createdAt = now,
                lastUsedAt = now,
                revokedAt = null,
            )
            serverTokenDao.insert(entity)
            entity.toDomain()
        }

    override suspend fun findActiveSessionByTokenHash(tokenHash: String): ServerSession? =
        serverTokenDao.findActiveByTokenHash(tokenHash)?.toDomain()

    override suspend fun touchSession(sessionId: String) {
        serverTokenDao.touch(sessionId, clock())
    }

    override suspend fun revokeSession(sessionId: String) {
        serverTokenDao.revoke(sessionId, clock())
    }

    override suspend fun revokeAllSessions() {
        serverTokenDao.revokeAll(clock())
    }

    override suspend fun <T> runInTransaction(block: suspend () -> T): T =
        db.withTransaction { block() }

    override suspend fun getStorageStats(mediaBytes: Long, availableStorageBytes: Long): StorageStats =
        db.withTransaction {
            StorageStats(
                itemCount = itemDao.countActive(),
                locationCount = locationDao.countActive(),
                labelCount = labelDao.countActive(),
                attachmentCount = attachmentDao.countActive(),
                mediaBytes = mediaBytes,
                availableStorageBytes = availableStorageBytes,
            )
        }

    private suspend fun nextSyncVersion(): Long {
        val next = currentSyncVersion() + 1L
        syncMetaDao.put(SyncMetaEntity(KEY_SYNC_VERSION, next.toString()))
        return next
    }

    private fun buildItemDetails(
        items: List<ItemEntity>,
        locations: List<LocationEntity>,
        labels: List<LabelEntity>,
        crossRefs: List<ItemLabelCrossRef>,
        attachments: List<AttachmentEntity>,
    ): List<ItemDetail> {
        val locationById = locations.associateBy({ it.id }, { it.toDomain() })
        val labelById = labels.associateBy({ it.id }, { it.toDomain() })
        val labelIdsByItem = crossRefs.groupBy({ it.itemId }, { it.labelId })
        val attachmentsByItem = attachments.groupBy({ it.itemId }, { it.toDomain() })
        return items.map { entity ->
            val domainItem = entity.toDomain()
            val itemLabels = labelIdsByItem[entity.id].orEmpty()
                .mapNotNull { labelById[it] }
                .sortedBy { it.name }
            ItemDetail(
                item = domainItem,
                location = entity.locationId?.let { locationById[it] },
                labels = itemLabels,
                attachments = attachmentsByItem[entity.id].orEmpty(),
            )
        }
    }

    private fun LocationEntity.toDomain(): Location = Location(
        id = id,
        parentId = parentId,
        name = name,
        description = description,
        homeboxId = homeboxId,
        createdAt = createdAt,
        updatedAt = updatedAt,
        deletedAt = deletedAt,
        syncVersion = syncVersion,
    )

    private fun Location.toEntity(createdAt: Long, updatedAt: Long, syncVersion: Long): LocationEntity =
        LocationEntity(
            id = id,
            parentId = parentId,
            name = name,
            description = description,
            homeboxId = homeboxId,
            createdAt = createdAt,
            updatedAt = updatedAt,
            deletedAt = deletedAt,
            syncVersion = syncVersion,
        )

    private fun LabelEntity.toDomain(): Label = Label(
        id = id,
        name = name,
        colorHex = colorHex,
        description = description,
        homeboxId = homeboxId,
        createdAt = createdAt,
        updatedAt = updatedAt,
        deletedAt = deletedAt,
        syncVersion = syncVersion,
    )

    private fun Label.toEntity(createdAt: Long, updatedAt: Long, syncVersion: Long): LabelEntity =
        LabelEntity(
            id = id,
            name = name,
            colorHex = colorHex,
            description = description,
            homeboxId = homeboxId,
            createdAt = createdAt,
            updatedAt = updatedAt,
            deletedAt = deletedAt,
            syncVersion = syncVersion,
        )

    private fun ItemEntity.toDomain(): Item = Item(
        id = id,
        locationId = locationId,
        assetId = assetId,
        name = name,
        description = description,
        quantity = quantity,
        manufacturer = manufacturer,
        modelNumber = modelNumber,
        serialNumber = serialNumber,
        purchasePriceCents = purchasePriceCents,
        currency = currency,
        purchaseFrom = purchaseFrom,
        purchaseDate = purchaseDate,
        warrantyExpiresAt = warrantyExpiresAt,
        notes = notes,
        customFields = if (customFieldsJson.isBlank()) {
            emptyMap()
        } else {
            json.decodeFromString<Map<String, String>>(customFieldsJson)
        },
        archived = archived,
        homeboxId = homeboxId,
        createdAt = createdAt,
        updatedAt = updatedAt,
        deletedAt = deletedAt,
        syncVersion = syncVersion,
    )

    private fun Item.toEntity(createdAt: Long, updatedAt: Long, syncVersion: Long): ItemEntity =
        ItemEntity(
            id = id,
            locationId = locationId,
            assetId = assetId,
            name = name,
            description = description,
            quantity = quantity,
            manufacturer = manufacturer,
            modelNumber = modelNumber,
            serialNumber = serialNumber,
            purchasePriceCents = purchasePriceCents,
            currency = currency,
            purchaseFrom = purchaseFrom,
            purchaseDate = purchaseDate,
            warrantyExpiresAt = warrantyExpiresAt,
            notes = notes,
            customFieldsJson = json.encodeToString(customFields),
            archived = archived,
            homeboxId = homeboxId,
            createdAt = createdAt,
            updatedAt = updatedAt,
            deletedAt = deletedAt,
            syncVersion = syncVersion,
        )

    private fun AttachmentEntity.toDomain(): Attachment = Attachment(
        id = id,
        itemId = itemId,
        sha256 = sha256,
        originalFilename = originalFilename,
        mimeType = mimeType,
        sizeBytes = sizeBytes,
        kind = AttachmentKind.valueOf(kind),
        isPrimary = isPrimary,
        width = width,
        height = height,
        durationMs = durationMs,
        title = title,
        createdAt = createdAt,
        updatedAt = updatedAt,
        deletedAt = deletedAt,
        syncVersion = syncVersion,
    )

    private fun Attachment.toEntity(createdAt: Long, updatedAt: Long, syncVersion: Long): AttachmentEntity =
        AttachmentEntity(
            id = id,
            itemId = itemId,
            sha256 = sha256,
            originalFilename = originalFilename,
            mimeType = mimeType,
            sizeBytes = sizeBytes,
            kind = kind.name,
            isPrimary = isPrimary,
            width = width,
            height = height,
            durationMs = durationMs,
            title = title,
            createdAt = createdAt,
            updatedAt = updatedAt,
            deletedAt = deletedAt,
            syncVersion = syncVersion,
        )

    private fun ServerTokenEntity.toDomain(): ServerSession = ServerSession(
        id = id,
        label = label,
        createdAt = createdAt,
        lastUsedAt = lastUsedAt,
        revokedAt = revokedAt,
    )

    companion object {
        private const val SQL_CHUNK_SIZE = 500
    }
}
