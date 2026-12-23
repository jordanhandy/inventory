package com.inventory.app.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

@Entity(
    tableName = "locations",
    foreignKeys = [
        ForeignKey(
            entity = LocationEntity::class,
            parentColumns = ["id"],
            childColumns = ["parentId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["parentId"]),
        Index(value = ["homeboxId"], unique = true),
        Index(value = ["syncVersion"]),
        Index(value = ["deletedAt"]),
    ],
)
@Serializable
data class LocationEntity(
    @PrimaryKey val id: String,
    val parentId: String? = null,
    val name: String,
    val description: String = "",
    val homeboxId: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long? = null,
    val syncVersion: Long = 0L,
)

@Entity(
    tableName = "labels",
    indices = [
        Index(value = ["homeboxId"]),
        Index(value = ["syncVersion"]),
        Index(value = ["deletedAt"]),
    ],
)
@Serializable
data class LabelEntity(
    @PrimaryKey val id: String,
    val name: String,
    val colorHex: String = "#607D8B",
    val description: String = "",
    val homeboxId: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long? = null,
    val syncVersion: Long = 0L,
)

@Entity(
    tableName = "items",
    foreignKeys = [
        ForeignKey(
            entity = LocationEntity::class,
            parentColumns = ["id"],
            childColumns = ["locationId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["locationId"]),
        Index(value = ["homeboxId"]),
        Index(value = ["syncVersion"]),
        Index(value = ["deletedAt"]),
    ],
)
@Serializable
data class ItemEntity(
    @PrimaryKey val id: String,
    val locationId: String? = null,
    val assetId: String? = null,
    val name: String,
    val description: String = "",
    val quantity: Int = 1,
    val manufacturer: String = "",
    val modelNumber: String = "",
    val serialNumber: String = "",
    val purchasePriceCents: Long? = null,
    val currency: String = "USD",
    val purchaseFrom: String = "",
    val purchaseDate: String? = null,
    val warrantyExpiresAt: String? = null,
    val notes: String = "",
    val customFieldsJson: String = "{}",
    val archived: Boolean = false,
    val homeboxId: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long? = null,
    val syncVersion: Long = 0L,
)

// ponytail: unused since search tolerates typos (model/ItemSearch.kt). Drop the table with the next schema change.
@Entity(tableName = "items_fts")
@Fts4(contentEntity = ItemEntity::class)
data class ItemFtsEntity(
    val name: String,
    val description: String,
    val notes: String,
    val manufacturer: String,
    val modelNumber: String,
    val serialNumber: String,
    val assetId: String?,
    val purchaseFrom: String,
    val customFieldsJson: String,
)

@Entity(
    tableName = "item_labels",
    primaryKeys = ["itemId", "labelId"],
    foreignKeys = [
        ForeignKey(
            entity = ItemEntity::class,
            parentColumns = ["id"],
            childColumns = ["itemId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = LabelEntity::class,
            parentColumns = ["id"],
            childColumns = ["labelId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["itemId"]),
        Index(value = ["labelId"]),
    ],
)
data class ItemLabelCrossRef(
    val itemId: String,
    val labelId: String,
)

@Entity(
    tableName = "attachments",
    foreignKeys = [
        ForeignKey(
            entity = ItemEntity::class,
            parentColumns = ["id"],
            childColumns = ["itemId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["itemId"]),
        Index(value = ["sha256"]),
        Index(value = ["syncVersion"]),
        Index(value = ["deletedAt"]),
    ],
)
@Serializable
data class AttachmentEntity(
    @PrimaryKey val id: String,
    val itemId: String,
    val sha256: String,
    val originalFilename: String,
    val mimeType: String,
    val sizeBytes: Long,
    val kind: String,
    val isPrimary: Boolean = false,
    val width: Int? = null,
    val height: Int? = null,
    val durationMs: Long? = null,
    val title: String = "",
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long? = null,
    val syncVersion: Long = 0L,
)

@Entity(
    tableName = "server_tokens",
    indices = [
        Index(value = ["tokenHash"], unique = true),
    ],
)
data class ServerTokenEntity(
    @PrimaryKey val id: String,
    val label: String,
    val tokenHash: String,
    val createdAt: Long,
    val lastUsedAt: Long,
    val revokedAt: Long? = null,
)

@Entity(tableName = "sync_meta")
data class SyncMetaEntity(
    @PrimaryKey val key: String,
    val value: String,
)
