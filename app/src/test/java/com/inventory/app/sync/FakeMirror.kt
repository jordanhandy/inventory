package com.inventory.app.sync

import com.inventory.app.data.AttachmentEntity
import com.inventory.app.data.LabelEntity
import com.inventory.app.data.LocationEntity
import com.inventory.app.sync.SyncException.Reason
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.InputStream

/** Follows the rules of web-mirror/src/store.mjs, in memory. */
class FakeMirror : Mirror {
    var inventoryId: String? = null
    var version = 0L
    val locations = sortedMapOf<String, LocationEntity>()
    val labels = sortedMapOf<String, LabelEntity>()
    val items = sortedMapOf<String, JsonObject>()
    val attachments = sortedMapOf<String, AttachmentEntity>()
    val files = mutableMapOf<String, ByteArray>()
    val deltas = mutableListOf<MirrorDelta>()
    var uploads = 0
    var maxFileBytes: Long? = null
    var onHealth: suspend () -> Unit = {}
    var afterDelta: suspend () -> Unit = {}
    var onDownload: suspend () -> Unit = {}
    var onUpload: suspend (String) -> Unit = {}

    override suspend fun health(): MirrorHealth {
        onHealth()
        return MirrorHealth(inventoryId, version, items.size, attachments.size, files.size, null, maxFileBytes)
    }

    override suspend fun sendDelta(delta: MirrorDelta): List<String> {
        val fits = if (delta.replaces != null) {
            delta.replaces == inventoryId && delta.baseVersion == 0L
        } else {
            inventoryId == null && delta.baseVersion == 0L ||
                inventoryId == delta.inventoryId && delta.baseVersion <= version && delta.version >= version
        }
        if (!fits) throw SyncException(Reason.CONFLICT, "conflict")
        deltas += delta
        if (delta.replaces != null) listOf(locations, labels, items, attachments).forEach { it.clear() }
        delta.locations.forEach { locations[it.id] = it }
        delta.labels.forEach { labels[it.id] = it }
        delta.items.forEach { items[it.getValue("id").jsonPrimitive.content] = it }
        delta.attachments.forEach { attachments[it.id] = it }
        inventoryId = delta.inventoryId
        version = delta.version
        files.keys.retainAll(active())
        val missing = (active() - files.keys).sorted()
        afterDelta()
        return missing
    }

    private fun active() = attachments.values
        .filter { it.deletedAt == null && items[it.itemId]?.get("deletedAt") == JsonNull }.map { it.sha256 }.toSet()

    override suspend fun upload(sha256: String, file: File) {
        onUpload(sha256)
        files[sha256] = file.readBytes()
        uploads++
    }

    override suspend fun export() =
        MirrorExport(inventoryId, version, locations.values.toList(), labels.values.toList(), items.values.toList(), attachments.values.toList())

    override suspend fun <T : Any> download(sha256: String, consume: suspend (InputStream) -> T): T? =
        onDownload().let { files[sha256] }?.let { consume(it.inputStream()) }
}
