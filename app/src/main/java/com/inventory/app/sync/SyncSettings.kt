package com.inventory.app.sync

import com.inventory.app.data.SyncMetaDao
import com.inventory.app.data.SyncMetaEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Name of the sync token in the secret store. */
const val SYNC_TOKEN = "sync.token"

@Serializable
data class SyncSettings(val url: String? = null, val wifiOnly: Boolean = true)

@Serializable
data class SyncResult(
    val at: Long,
    val success: Boolean,
    val version: Long? = null,
    val uploadedFiles: Int = 0,
    val skippedFiles: Int = 0,
    val error: String? = null,
    /** The mirror holds an inventory that this phone may not replace without asking. */
    val conflict: Boolean = false,
)

/** Keys start with `sync.`, which keeps them out of backups. */
class SyncSettingsStore(private val dao: SyncMetaDao) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun settings(): SyncSettings = read(SETTINGS) ?: SyncSettings()
    suspend fun save(settings: SyncSettings) = dao.put(SyncMetaEntity(SETTINGS, json.encodeToString(settings)))

    suspend fun lastResult(): SyncResult? = read(LAST_RESULT)
    suspend fun clearLastResult() = dao.delete(LAST_RESULT)
    suspend fun record(result: SyncResult) = dao.put(SyncMetaEntity(LAST_RESULT, json.encodeToString(result)))

    /** The inventory that the mirror held after this phone's last sync or recovery. */
    suspend fun mirrorId(): String? = dao.getValue(MIRROR_ID)

    /** Its version at that time. If the mirror has moved on since, another phone has changed it. */
    suspend fun mirrorVersion(): Long = dao.getValue(MIRROR_VERSION)?.toLongOrNull() ?: 0L

    suspend fun setMirror(id: String, version: Long) {
        // In this order, a crash in between can only lead to a question, never to a silent replacement.
        dao.put(SyncMetaEntity(MIRROR_VERSION, "0"))
        dao.put(SyncMetaEntity(MIRROR_ID, id))
        dao.put(SyncMetaEntity(MIRROR_VERSION, version.toString()))
    }

    suspend fun clear() = listOf(SETTINGS, LAST_RESULT, MIRROR_ID, MIRROR_VERSION).forEach { dao.delete(it) }

    private suspend inline fun <reified T> read(key: String): T? =
        dao.getValue(key)?.let { runCatching { json.decodeFromString<T>(it) }.getOrNull() }

    private companion object {
        const val SETTINGS = "sync.settings"
        const val LAST_RESULT = "sync.last_result"
        const val MIRROR_ID = "sync.mirror_id"
        const val MIRROR_VERSION = "sync.mirror_version"
    }
}
