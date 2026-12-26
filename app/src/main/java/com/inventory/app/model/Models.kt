package com.inventory.app.model

data class Location(
    val id: String,
    val parentId: String? = null,
    val name: String,
    val description: String = "",
    val homeboxId: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long? = null,
    val syncVersion: Long = 0L,
) {
    init {
        require(name.isNotBlank()) { "Location name must not be blank" }
    }
}

data class Label(
    val id: String,
    val name: String,
    val colorHex: String = "#607D8B",
    val description: String = "",
    val homeboxId: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long? = null,
    val syncVersion: Long = 0L,
) {
    init {
        require(name.isNotBlank()) { "Label name must not be blank" }
    }
}

data class Item(
    val id: String,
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
    val customFields: Map<String, String> = emptyMap(),
    val archived: Boolean = false,
    val homeboxId: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long? = null,
    val syncVersion: Long = 0L,
) {
    init {
        require(name.isNotBlank()) { "Item name must not be blank" }
        require(quantity >= 0) { "Item quantity must be non-negative" }
    }
}

enum class AttachmentKind {
    PHOTO,
    VIDEO,
    DOCUMENT;

    companion object {
        fun fromMimeType(mimeType: String): AttachmentKind {
            val normalized = mimeType.trim().lowercase()
            return when {
                normalized.startsWith("image/") -> PHOTO
                normalized.startsWith("video/") -> VIDEO
                else -> DOCUMENT
            }
        }
    }
}

data class Attachment(
    val id: String,
    val itemId: String,
    val sha256: String,
    val originalFilename: String,
    val mimeType: String,
    val sizeBytes: Long,
    val kind: AttachmentKind,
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

data class ItemDetail(
    val item: Item,
    val location: Location? = null,
    val labels: List<Label> = emptyList(),
    val attachments: List<Attachment> = emptyList(),
)

data class ItemQuery(
    val searchQuery: String = "",
    val searchFields: Set<SearchField> = SearchField.STANDARD,
    val locationId: String? = null,
    val labelId: String? = null,
    val archived: Boolean? = null,
    val updatedSince: Long? = null,
    val limit: Int = 100,
    val offset: Int = 0,
)

sealed interface BulkFieldUpdate<out T> {
    data object Unchanged : BulkFieldUpdate<Nothing>
    data class Set<T>(val value: T) : BulkFieldUpdate<T>
}

sealed interface BulkItemAction {
    data class MoveLocation(val locationId: String?) : BulkItemAction
    data class AddLabel(val labelId: String) : BulkItemAction
    data class RemoveLabel(val labelId: String) : BulkItemAction
    data class SetArchived(val archived: Boolean) : BulkItemAction
    data class UpdateFields(
        val manufacturer: BulkFieldUpdate<String> = BulkFieldUpdate.Unchanged,
        val purchaseFrom: BulkFieldUpdate<String> = BulkFieldUpdate.Unchanged,
        val currency: BulkFieldUpdate<String> = BulkFieldUpdate.Unchanged,
        val purchaseDate: BulkFieldUpdate<String?> = BulkFieldUpdate.Unchanged,
        val warrantyExpiresAt: BulkFieldUpdate<String?> = BulkFieldUpdate.Unchanged,
    ) : BulkItemAction
    data class AssignAssetIds(val prefix: String = "", val overwrite: Boolean = false) : BulkItemAction
    data object ClearAssetIds : BulkItemAction
    data object Delete : BulkItemAction
}

data class ServerSession(
    val id: String,
    val label: String,
    val createdAt: Long,
    val lastUsedAt: Long,
    val revokedAt: Long? = null,
) {
    val isRevoked: Boolean get() = revokedAt != null
}

data class StorageStats(
    val itemCount: Int,
    val locationCount: Int,
    val labelCount: Int,
    val attachmentCount: Int,
    val mediaBytes: Long,
    val availableStorageBytes: Long,
)
