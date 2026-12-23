package com.inventory.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

data class LocationItemCount(
    val locationId: String,
    val itemCount: Int,
)

@Dao
interface LocationDao {
    @Query("SELECT * FROM locations WHERE deletedAt IS NULL ORDER BY name ASC")
    fun observeActive(): Flow<List<LocationEntity>>

    @Query("SELECT * FROM locations WHERE deletedAt IS NULL ORDER BY name ASC")
    suspend fun listActive(): List<LocationEntity>

    @Query("SELECT * FROM locations WHERE syncVersion > :updatedSince ORDER BY syncVersion ASC")
    suspend fun listUpdatedSince(updatedSince: Long): List<LocationEntity>

    @Query("SELECT * FROM locations WHERE id = :id AND deletedAt IS NULL LIMIT 1")
    suspend fun getActiveById(id: String): LocationEntity?

    @Query("SELECT * FROM locations WHERE id = :id LIMIT 1")
    suspend fun getByIdRaw(id: String): LocationEntity?

    @Query("SELECT * FROM locations WHERE homeboxId = :homeboxId AND deletedAt IS NULL LIMIT 1")
    suspend fun findActiveByHomeboxId(homeboxId: String): LocationEntity?

    @Query("SELECT COUNT(*) FROM locations WHERE parentId = :locationId AND deletedAt IS NULL")
    suspend fun countActiveChildren(locationId: String): Int

    @Query("SELECT COUNT(*) FROM locations WHERE deletedAt IS NULL")
    suspend fun countActive(): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: LocationEntity)

    @Update
    suspend fun update(entity: LocationEntity)
}

@Dao
interface LabelDao {
    @Query("SELECT * FROM labels WHERE deletedAt IS NULL ORDER BY name ASC")
    fun observeActive(): Flow<List<LabelEntity>>

    @Query("SELECT * FROM labels WHERE deletedAt IS NULL ORDER BY name ASC")
    suspend fun listActive(): List<LabelEntity>

    @Query("SELECT * FROM labels WHERE syncVersion > :updatedSince ORDER BY syncVersion ASC")
    suspend fun listUpdatedSince(updatedSince: Long): List<LabelEntity>

    @Query("SELECT * FROM labels WHERE id = :id AND deletedAt IS NULL LIMIT 1")
    suspend fun getActiveById(id: String): LabelEntity?

    @Query("SELECT * FROM labels WHERE id = :id LIMIT 1")
    suspend fun getByIdRaw(id: String): LabelEntity?

    @Query("SELECT * FROM labels WHERE homeboxId = :homeboxId AND deletedAt IS NULL LIMIT 1")
    suspend fun findActiveByHomeboxId(homeboxId: String): LabelEntity?

    @Query("SELECT COUNT(*) FROM labels WHERE deletedAt IS NULL")
    suspend fun countActive(): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: LabelEntity)

    @Update
    suspend fun update(entity: LabelEntity)
}

@Dao
interface ItemDao {
    @Query(
        """
        SELECT * FROM items
        WHERE (:includeDeleted = 1 OR deletedAt IS NULL)
          AND (:locationId IS NULL OR locationId = :locationId)
          AND (:archived IS NULL OR archived = :archived)
          AND (:updatedSince IS NULL OR syncVersion > :updatedSince)
          AND (:labelId IS NULL OR EXISTS (
              SELECT 1 FROM item_labels il
              JOIN labels l ON l.id = il.labelId
              WHERE il.itemId = items.id AND il.labelId = :labelId AND l.deletedAt IS NULL
          ))
        ORDER BY CASE WHEN :updatedSince IS NOT NULL THEN syncVersion END ASC, updatedAt DESC, name ASC
        LIMIT :limit OFFSET :offset
        """,
    )
    fun observeFiltered(
        includeDeleted: Boolean,
        locationId: String?,
        labelId: String?,
        archived: Boolean?,
        updatedSince: Long?,
        limit: Int,
        offset: Int,
    ): Flow<List<ItemEntity>>

    @Query(
        """
        SELECT * FROM items
        WHERE (:includeDeleted = 1 OR deletedAt IS NULL)
          AND (:locationId IS NULL OR locationId = :locationId)
          AND (:archived IS NULL OR archived = :archived)
          AND (:updatedSince IS NULL OR syncVersion > :updatedSince)
          AND (:labelId IS NULL OR EXISTS (
              SELECT 1 FROM item_labels il
              JOIN labels l ON l.id = il.labelId
              WHERE il.itemId = items.id AND il.labelId = :labelId AND l.deletedAt IS NULL
          ))
        ORDER BY CASE WHEN :updatedSince IS NOT NULL THEN syncVersion END ASC, updatedAt DESC, name ASC
        LIMIT :limit OFFSET :offset
        """,
    )
    suspend fun listFiltered(
        includeDeleted: Boolean,
        locationId: String?,
        labelId: String?,
        archived: Boolean?,
        updatedSince: Long?,
        limit: Int,
        offset: Int,
    ): List<ItemEntity>

    @Query(
        """
        SELECT items.* FROM items
        JOIN items_fts ON items.rowid = items_fts.rowid
        WHERE items_fts MATCH :ftsQuery
          AND (:includeDeleted = 1 OR items.deletedAt IS NULL)
          AND (:locationId IS NULL OR items.locationId = :locationId)
          AND (:archived IS NULL OR items.archived = :archived)
          AND (:updatedSince IS NULL OR items.syncVersion > :updatedSince)
          AND (:labelId IS NULL OR EXISTS (
              SELECT 1 FROM item_labels il
              JOIN labels l ON l.id = il.labelId
              WHERE il.itemId = items.id AND il.labelId = :labelId AND l.deletedAt IS NULL
          ))
        ORDER BY CASE WHEN :updatedSince IS NOT NULL THEN items.syncVersion END ASC, items.updatedAt DESC, items.name ASC
        LIMIT :limit OFFSET :offset
        """,
    )
    fun observeSearch(
        ftsQuery: String,
        includeDeleted: Boolean,
        locationId: String?,
        labelId: String?,
        archived: Boolean?,
        updatedSince: Long?,
        limit: Int,
        offset: Int,
    ): Flow<List<ItemEntity>>

    @Query(
        """
        SELECT items.* FROM items
        JOIN items_fts ON items.rowid = items_fts.rowid
        WHERE items_fts MATCH :ftsQuery
          AND (:includeDeleted = 1 OR items.deletedAt IS NULL)
          AND (:locationId IS NULL OR items.locationId = :locationId)
          AND (:archived IS NULL OR items.archived = :archived)
          AND (:updatedSince IS NULL OR items.syncVersion > :updatedSince)
          AND (:labelId IS NULL OR EXISTS (
              SELECT 1 FROM item_labels il
              JOIN labels l ON l.id = il.labelId
              WHERE il.itemId = items.id AND il.labelId = :labelId AND l.deletedAt IS NULL
          ))
        ORDER BY CASE WHEN :updatedSince IS NOT NULL THEN items.syncVersion END ASC, items.updatedAt DESC, items.name ASC
        LIMIT :limit OFFSET :offset
        """,
    )
    suspend fun listSearch(
        ftsQuery: String,
        includeDeleted: Boolean,
        locationId: String?,
        labelId: String?,
        archived: Boolean?,
        updatedSince: Long?,
        limit: Int,
        offset: Int,
    ): List<ItemEntity>

    @Query("SELECT * FROM items WHERE syncVersion > :syncVersion ORDER BY syncVersion ASC LIMIT :limit OFFSET :offset")
    suspend fun listUpdatedSince(syncVersion: Long, limit: Int, offset: Int): List<ItemEntity>

    @Query("SELECT * FROM items WHERE id = :id AND deletedAt IS NULL LIMIT 1")
    fun observeActiveById(id: String): Flow<ItemEntity?>

    @Query("SELECT * FROM items WHERE id = :id AND deletedAt IS NULL LIMIT 1")
    suspend fun getActiveById(id: String): ItemEntity?

    @Query("SELECT * FROM items WHERE id = :id LIMIT 1")
    suspend fun getByIdRaw(id: String): ItemEntity?

    @Query("SELECT id FROM items WHERE id IN (:ids) AND deletedAt IS NULL")
    suspend fun findActiveIds(ids: List<String>): List<String>

    @Query("SELECT * FROM items WHERE homeboxId = :homeboxId AND deletedAt IS NULL LIMIT 1")
    suspend fun findActiveByHomeboxId(homeboxId: String): ItemEntity?

    @Query("SELECT COUNT(*) FROM items WHERE locationId = :locationId AND deletedAt IS NULL")
    suspend fun countActiveInLocation(locationId: String): Int

    @Query("SELECT COUNT(*) FROM items WHERE deletedAt IS NULL")
    suspend fun countActive(): Int

    @Query(
        """
        SELECT locationId, COUNT(*) AS itemCount
        FROM items
        WHERE deletedAt IS NULL AND locationId IS NOT NULL
        GROUP BY locationId
        """,
    )
    fun observeLocationItemCounts(): Flow<List<LocationItemCount>>

    @Query(
        """
        SELECT locationId, COUNT(*) AS itemCount
        FROM items
        WHERE deletedAt IS NULL AND locationId IS NOT NULL
        GROUP BY locationId
        """,
    )
    suspend fun getLocationItemCounts(): List<LocationItemCount>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: ItemEntity)

    @Update
    suspend fun update(entity: ItemEntity)

    @Query("UPDATE items SET locationId = :locationId, updatedAt = :updatedAt, syncVersion = :syncVersion WHERE id IN (:ids) AND deletedAt IS NULL")
    suspend fun bulkMoveLocation(ids: List<String>, locationId: String?, updatedAt: Long, syncVersion: Long): Int

    @Query("UPDATE items SET archived = :archived, updatedAt = :updatedAt, syncVersion = :syncVersion WHERE id IN (:ids) AND deletedAt IS NULL")
    suspend fun bulkSetArchived(ids: List<String>, archived: Boolean, updatedAt: Long, syncVersion: Long): Int

    @Query("UPDATE items SET deletedAt = :deletedAt, updatedAt = :updatedAt, syncVersion = :syncVersion WHERE id IN (:ids) AND deletedAt IS NULL")
    suspend fun bulkSoftDelete(ids: List<String>, deletedAt: Long, updatedAt: Long, syncVersion: Long): Int

    @Query("UPDATE items SET updatedAt = :updatedAt, syncVersion = :syncVersion WHERE id IN (:ids) AND deletedAt IS NULL")
    suspend fun bulkTouch(ids: List<String>, updatedAt: Long, syncVersion: Long): Int

    @Query("SELECT * FROM item_labels")
    fun observeAllItemLabels(): Flow<List<ItemLabelCrossRef>>

    @Query("SELECT * FROM item_labels WHERE itemId = :itemId")
    fun observeItemLabelsForItem(itemId: String): Flow<List<ItemLabelCrossRef>>

    @Query("SELECT * FROM item_labels WHERE itemId IN (:itemIds)")
    suspend fun listItemLabelsForItems(itemIds: List<String>): List<ItemLabelCrossRef>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertItemLabels(refs: List<ItemLabelCrossRef>)

    @Query("DELETE FROM item_labels WHERE itemId = :itemId")
    suspend fun deleteItemLabelsForItem(itemId: String)

    @Query("DELETE FROM item_labels WHERE labelId = :labelId AND itemId IN (:itemIds)")
    suspend fun deleteLabelFromItems(itemIds: List<String>, labelId: String)
}

@Dao
interface AttachmentDao {
    @Query("SELECT * FROM attachments WHERE deletedAt IS NULL ORDER BY isPrimary DESC, createdAt ASC")
    fun observeActive(): Flow<List<AttachmentEntity>>

    @Query("SELECT * FROM attachments WHERE itemId = :itemId AND deletedAt IS NULL ORDER BY isPrimary DESC, createdAt ASC")
    fun observeActiveForItem(itemId: String): Flow<List<AttachmentEntity>>

    @Query("SELECT * FROM attachments WHERE itemId = :itemId AND deletedAt IS NULL ORDER BY isPrimary DESC, createdAt ASC")
    suspend fun listActiveForItem(itemId: String): List<AttachmentEntity>

    @Query("SELECT * FROM attachments WHERE itemId IN (:itemIds) AND deletedAt IS NULL ORDER BY isPrimary DESC, createdAt ASC")
    suspend fun listActiveForItems(itemIds: List<String>): List<AttachmentEntity>

    @Query("SELECT * FROM attachments WHERE deletedAt IS NULL ORDER BY createdAt ASC")
    suspend fun listActive(): List<AttachmentEntity>

    @Query("SELECT * FROM attachments WHERE syncVersion > :updatedSince ORDER BY syncVersion ASC")
    suspend fun listUpdatedSince(updatedSince: Long): List<AttachmentEntity>

    @Query("SELECT * FROM attachments WHERE id = :id AND deletedAt IS NULL LIMIT 1")
    suspend fun getActiveById(id: String): AttachmentEntity?

    @Query("SELECT * FROM attachments WHERE id = :id LIMIT 1")
    suspend fun getByIdRaw(id: String): AttachmentEntity?

    @Query("SELECT DISTINCT sha256 FROM attachments")
    suspend fun listAllReferencedBlobHashes(): List<String>

    @Query("SELECT COUNT(*) FROM attachments WHERE deletedAt IS NULL")
    suspend fun countActive(): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: AttachmentEntity)

    @Update
    suspend fun update(entity: AttachmentEntity)

    @Query(
        """
        UPDATE attachments
        SET isPrimary = 0, updatedAt = :updatedAt, syncVersion = :syncVersion
        WHERE itemId = :itemId AND id != :exceptId AND isPrimary = 1 AND deletedAt IS NULL
        """,
    )
    suspend fun clearOtherPrimary(itemId: String, exceptId: String, updatedAt: Long, syncVersion: Long)
}

@Dao
interface ServerTokenDao {
    @Query("SELECT * FROM server_tokens WHERE revokedAt IS NULL ORDER BY lastUsedAt DESC, createdAt DESC")
    fun observeActive(): Flow<List<ServerTokenEntity>>

    @Query("SELECT * FROM server_tokens WHERE revokedAt IS NULL ORDER BY lastUsedAt DESC, createdAt DESC")
    suspend fun listActive(): List<ServerTokenEntity>

    @Query("SELECT * FROM server_tokens ORDER BY createdAt DESC")
    suspend fun listAll(): List<ServerTokenEntity>

    @Query("SELECT * FROM server_tokens WHERE tokenHash = :tokenHash AND revokedAt IS NULL LIMIT 1")
    suspend fun findActiveByTokenHash(tokenHash: String): ServerTokenEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: ServerTokenEntity)

    @Query("UPDATE server_tokens SET lastUsedAt = :lastUsedAt WHERE id = :id AND revokedAt IS NULL")
    suspend fun touch(id: String, lastUsedAt: Long)

    @Query("UPDATE server_tokens SET revokedAt = :revokedAt WHERE id = :id AND revokedAt IS NULL")
    suspend fun revoke(id: String, revokedAt: Long)

    @Query("UPDATE server_tokens SET revokedAt = :revokedAt WHERE revokedAt IS NULL")
    suspend fun revokeAll(revokedAt: Long)
}

@Dao
interface SyncMetaDao {
    @Query("SELECT value FROM sync_meta WHERE `key` = :key LIMIT 1")
    suspend fun getValue(key: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(meta: SyncMetaEntity)

    @Query("DELETE FROM sync_meta WHERE `key` = :key")
    suspend fun delete(key: String)
}

@Dao
interface SnapshotDao {
    @Query("SELECT * FROM locations ORDER BY id LIMIT :limit OFFSET :offset")
    suspend fun locations(limit: Int, offset: Int): List<LocationEntity>
    @Query("SELECT * FROM labels ORDER BY id LIMIT :limit OFFSET :offset")
    suspend fun labels(limit: Int, offset: Int): List<LabelEntity>
    @Query("SELECT * FROM items ORDER BY id LIMIT :limit OFFSET :offset")
    suspend fun items(limit: Int, offset: Int): List<ItemEntity>
    @Query("SELECT * FROM item_labels ORDER BY itemId, labelId LIMIT :limit OFFSET :offset")
    suspend fun itemLabels(limit: Int, offset: Int): List<ItemLabelCrossRef>
    @Query("SELECT * FROM attachments ORDER BY id LIMIT :limit OFFSET :offset")
    suspend fun attachments(limit: Int, offset: Int): List<AttachmentEntity>

    @Insert suspend fun insertLocations(rows: List<LocationEntity>)
    @Insert suspend fun insertLabels(rows: List<LabelEntity>)
    @Insert suspend fun insertItems(rows: List<ItemEntity>)
    @Insert suspend fun insertItemLabels(rows: List<ItemLabelCrossRef>)
    @Insert suspend fun insertAttachments(rows: List<AttachmentEntity>)

    @Query("DELETE FROM item_labels") suspend fun clearItemLabels()
    @Query("DELETE FROM attachments") suspend fun clearAttachments()
    @Query("DELETE FROM items") suspend fun clearItems()
    @Query("DELETE FROM labels") suspend fun clearLabels()
    // RESTRICT foreign keys fire even when deferred, so detach children before deleting.
    @Query("UPDATE locations SET parentId = NULL") suspend fun detachLocations()
    @Query("DELETE FROM locations") suspend fun clearLocations()
    @Query("DELETE FROM server_tokens") suspend fun clearTokens()

    @Query("SELECT DISTINCT sha256 FROM attachments WHERE deletedAt IS NULL")
    suspend fun activeBlobHashes(): List<String>
}
