package com.inventory.app.ai

import com.inventory.app.data.SyncMetaDao
import com.inventory.app.data.SyncMetaEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

const val OPENROUTER_KEY = "ai.openrouter.key"

@Serializable
data class AiSettings(
    /** Null picks the first on-device model that is ready, never a cloud one. */
    val providerId: String? = null,
    val cloudEnabled: Boolean = false,
    val cloudModel: String = "anthropic/claude-haiku-5.5",
    val confirmBeforeSend: Boolean = true,
    /** Names of custom fields whose values may be sent to the cloud. */
    val shareableFields: Set<String> = emptySet(),
)

/** Settings under `ai.` stay out of backups; see InventorySnapshotStore. */
class AiSettingsStore(private val dao: SyncMetaDao) {
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Mutex()

    suspend fun settings(): AiSettings =
        dao.getValue(KEY)?.let { runCatching { json.decodeFromString<AiSettings>(it) }.getOrNull() } ?: AiSettings()

    suspend fun update(change: suspend (AiSettings) -> AiSettings): AiSettings = lock.withLock {
        change(settings()).also { dao.put(SyncMetaEntity(KEY, json.encodeToString(it))) }
    }

    private companion object {
        const val KEY = "ai.settings"
    }
}
