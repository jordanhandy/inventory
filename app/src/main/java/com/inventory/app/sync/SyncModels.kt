package com.inventory.app.sync

import com.inventory.app.data.AttachmentEntity
import com.inventory.app.data.ItemEntity
import com.inventory.app.data.LabelEntity
import com.inventory.app.data.LocationEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Defaults are written out, because the mirror expects every field. */
internal val MIRROR_JSON = Json { encodeDefaults = true; ignoreUnknownKeys = true }

const val MIRROR_PROTOCOL = 1

@Serializable
data class MirrorHealth(
    val inventoryId: String?, val version: Long, val items: Int, val attachments: Int, val blobs: Int, val lastSyncedAt: Long?,
    val maxFileBytes: Long? = null,
)

/** Rows changed after [baseVersion]. With [replaces], the mirror first drops the inventory of that ID. */
@Serializable
data class MirrorDelta(
    val protocol: Int = MIRROR_PROTOCOL,
    val inventoryId: String,
    val replaces: String? = null,
    val baseVersion: Long,
    val version: Long,
    val locations: List<LocationEntity> = emptyList(),
    val labels: List<LabelEntity> = emptyList(),
    /** See [toMirrorItem]. */
    val items: List<JsonObject> = emptyList(),
    val attachments: List<AttachmentEntity> = emptyList(),
)

@Serializable
data class DeltaResult(val missingBlobHashes: List<String>)

@Serializable
data class MirrorExport(
    val inventoryId: String?,
    val version: Long,
    val locations: List<LocationEntity>,
    val labels: List<LabelEntity>,
    val items: List<JsonObject>,
    val attachments: List<AttachmentEntity>,
)

/** On the mirror, an item holds its custom fields as an object and its label IDs as a list. */
internal fun ItemEntity.toMirrorItem(labelIds: List<String>): JsonObject {
    val row = MIRROR_JSON.encodeToJsonElement(ItemEntity.serializer(), this).jsonObject
    val fields = MIRROR_JSON.parseToJsonElement(customFieldsJson.ifBlank { "{}" })
    return JsonObject(row - "customFieldsJson" + mapOf("customFields" to fields, "labelIds" to JsonArray(labelIds.map(::JsonPrimitive))))
}

internal fun JsonObject.toItemEntity(): ItemEntity =
    MIRROR_JSON.decodeFromJsonElement(ItemEntity.serializer(), this).copy(customFieldsJson = (this["customFields"] ?: JsonObject(emptyMap())).toString())

internal fun JsonObject.labelIds(): List<String> = getValue("labelIds").jsonArray.map { it.jsonPrimitive.content }

class SyncException(val reason: Reason, message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** Only the reasons that can pass by themselves are tried again in the background. */
    enum class Reason(val retry: Boolean = false) {
        NOT_CONFIGURED, BAD_ADDRESS, OFFLINE(retry = true), WRONG_SERVER, BAD_TOKEN, CONFLICT, TOO_LARGE, LOW_STORAGE, STOPPED, BUSY(retry = true), FAILED(retry = true),
    }
}
