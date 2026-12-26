package com.inventory.app.server

import com.inventory.app.model.Attachment
import com.inventory.app.model.ImportPreview
import com.inventory.app.model.ImportReport
import com.inventory.app.model.ImportRowWarning
import com.inventory.app.model.ItemDetail
import com.inventory.app.model.Label
import com.inventory.app.model.Location
import com.inventory.app.model.ServerSession
import kotlinx.serialization.Serializable

@Serializable
data class ApiErrorResponse(
    val error: String,
    val code: String,
    val retryAfterSeconds: Long? = null,
)

@Serializable
data class HealthResponse(
    val status: String = "ok",
    val version: String = "1",
    val serverTime: Long,
)

@Serializable
data class PairRequest(
    val pin: String,
    val clientLabel: String = "LAN Client",
)

@Serializable
data class SessionDto(
    val id: String,
    val label: String,
    val createdAt: Long,
    val lastUsedAt: Long,
    val revokedAt: Long? = null,
)

@Serializable
data class PairResponse(
    val token: String,
    val sessionId: String,
    val session: SessionDto,
)

@Serializable
data class SessionsResponse(
    val sessions: List<SessionDto>,
)

@Serializable
data class LocationDto(
    val id: String,
    val parentId: String? = null,
    val name: String,
    val description: String = "",
    val homeboxId: String? = null,
    val itemCount: Int = 0,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long? = null,
    val syncVersion: Long = 0L,
)

@Serializable
data class LocationsResponse(
    val locations: List<LocationDto>,
)

@Serializable
data class CreateLocationRequest(
    val parentId: String? = null,
    val name: String,
    val description: String = "",
)

@Serializable
data class LabelDto(
    val id: String,
    val name: String,
    val colorHex: String = "#607D8B",
    val description: String = "",
    val homeboxId: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long? = null,
    val syncVersion: Long = 0L,
)

@Serializable
data class LabelsResponse(
    val labels: List<LabelDto>,
)

@Serializable
data class CreateLabelRequest(
    val name: String,
    val colorHex: String = "#607D8B",
    val description: String = "",
)

@Serializable
data class AttachmentDto(
    val id: String,
    val itemId: String,
    val sha256: String,
    val originalFilename: String,
    val mimeType: String,
    val sizeBytes: Long,
    val kind: String,
    val isPrimary: Boolean,
    val width: Int? = null,
    val height: Int? = null,
    val durationMs: Long? = null,
    val title: String = "",
    val contentUrl: String,
    val thumbUrl: String,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long? = null,
    val syncVersion: Long = 0L,
)

@Serializable
data class ItemDto(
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
    val location: LocationDto? = null,
    val labels: List<LabelDto> = emptyList(),
    val attachments: List<AttachmentDto> = emptyList(),
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long? = null,
    val syncVersion: Long = 0L,
)

@Serializable
data class ItemsResponse(
    val items: List<ItemDto>,
    val limit: Int,
    val offset: Int,
    val syncVersion: Long,
)

@Serializable
data class CreateItemRequest(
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
    val labelIds: List<String> = emptyList(),
)

@Serializable
data class BulkItemRequest(
    val itemIds: List<String>,
    val action: String,
    val locationId: String? = null,
    val labelId: String? = null,
    val archived: Boolean? = null,
    val manufacturer: String? = null,
    val purchaseFrom: String? = null,
    val currency: String? = null,
    val purchaseDate: String? = null,
    val warrantyExpiresAt: String? = null,
    val clearFields: List<String> = emptyList(),
    val prefix: String? = null,
    val overwrite: Boolean = false,
)

@Serializable
data class EnsureAssetIdsRequest(
    val prefix: String = "",
)

@Serializable
data class BulkItemResponse(
    val affectedCount: Int,
)

@Serializable
data class ImportWarningDto(
    val rowNumber: Int,
    val field: String? = null,
    val message: String,
)

@Serializable
data class ImportPreviewDto(
    val importToken: String,
    val format: String,
    val locationsToCreate: Int,
    val labelsToCreate: Int,
    val itemsToCreate: Int,
    val itemsExisting: Int,
    val attachmentsToImport: Int,
    val warnings: List<ImportWarningDto>,
)

@Serializable
data class ImportCommitRequest(
    val importToken: String,
    val conflictMode: String = "SKIP",
)

@Serializable
data class ImportReportDto(
    val format: String,
    val conflictMode: String,
    val locationsCreated: Int,
    val labelsCreated: Int,
    val itemsCreated: Int,
    val itemsUpdated: Int,
    val itemsSkipped: Int,
    val attachmentsImported: Int,
    val errors: List<ImportWarningDto>,
)

@Serializable
data class CurrencySettingsDto(
    val defaultCurrency: String,
)

@Serializable
data class StatsDto(
    val itemCount: Int,
    val locationCount: Int,
    val labelCount: Int,
    val attachmentCount: Int,
    val mediaBytes: Long,
    val availableStorageBytes: Long,
    val syncVersion: Long,
)

internal fun ServerSession.toDto(): SessionDto = SessionDto(
    id = id,
    label = label,
    createdAt = createdAt,
    lastUsedAt = lastUsedAt,
    revokedAt = revokedAt,
)

internal fun Location.toDto(itemCount: Int = 0): LocationDto = LocationDto(
    id = id,
    parentId = parentId,
    name = name,
    description = description,
    homeboxId = homeboxId,
    itemCount = itemCount,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
    syncVersion = syncVersion,
)

internal fun Label.toDto(): LabelDto = LabelDto(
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

internal fun Attachment.toDto(): AttachmentDto = AttachmentDto(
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
    contentUrl = "/api/v1/attachments/$id/content",
    thumbUrl = "/api/v1/attachments/$id/thumb",
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
    syncVersion = syncVersion,
)

internal fun ItemDetail.toDto(): ItemDto = ItemDto(
    id = item.id,
    locationId = item.locationId,
    assetId = item.assetId,
    name = item.name,
    description = item.description,
    quantity = item.quantity,
    manufacturer = item.manufacturer,
    modelNumber = item.modelNumber,
    serialNumber = item.serialNumber,
    purchasePriceCents = item.purchasePriceCents,
    currency = item.currency,
    purchaseFrom = item.purchaseFrom,
    purchaseDate = item.purchaseDate,
    warrantyExpiresAt = item.warrantyExpiresAt,
    notes = item.notes,
    customFields = item.customFields,
    archived = item.archived,
    homeboxId = item.homeboxId,
    location = location?.toDto(),
    labels = labels.map { it.toDto() },
    attachments = attachments.map { it.toDto() },
    createdAt = item.createdAt,
    updatedAt = item.updatedAt,
    deletedAt = item.deletedAt,
    syncVersion = item.syncVersion,
)

internal fun ImportRowWarning.toDto(): ImportWarningDto = ImportWarningDto(
    rowNumber = rowNumber,
    field = field,
    message = message,
)

internal fun ImportPreview.toDto(): ImportPreviewDto = ImportPreviewDto(
    importToken = importToken,
    format = format.name,
    locationsToCreate = locationsToCreate,
    labelsToCreate = labelsToCreate,
    itemsToCreate = itemsToCreate,
    itemsExisting = itemsExisting,
    attachmentsToImport = attachmentsToImport,
    warnings = warnings.map { it.toDto() },
)

internal fun ImportReport.toDto(): ImportReportDto = ImportReportDto(
    format = format.name,
    conflictMode = conflictMode.name,
    locationsCreated = locationsCreated,
    labelsCreated = labelsCreated,
    itemsCreated = itemsCreated,
    itemsUpdated = itemsUpdated,
    itemsSkipped = itemsSkipped,
    attachmentsImported = attachmentsImported,
    errors = errors.map { it.toDto() },
)
