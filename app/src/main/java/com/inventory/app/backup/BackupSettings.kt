package com.inventory.app.backup

import com.inventory.app.data.SyncMetaDao
import com.inventory.app.data.SyncMetaEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.SecureRandom

@Serializable
enum class BackupFrequency(val days: Long) { DAILY(1), WEEKLY(7) }

@Serializable
data class BackupSettings(
    val enabled: Boolean = false,
    val frequency: BackupFrequency = BackupFrequency.DAILY,
    val chargingOnly: Boolean = false,
    val unmeteredOnly: Boolean = false,
    val retentionCount: Int = 5,
    val folderUri: String? = null,
    val encrypt: Boolean = false,
    /** Marks this install's files, so two phones sharing a folder never prune each other's backups. */
    val installTag: String = "",
)

@Serializable
data class BackupLastResult(
    val at: Long,
    val success: Boolean,
    val sizeBytes: Long? = null,
    val error: String? = null,
    val missingFiles: Int = 0,
)

class BackupSettingsStore(private val dao: SyncMetaDao) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun settings(): BackupSettings {
        val saved = read<BackupSettings>("backup.settings") ?: BackupSettings()
        if (saved.installTag.isNotEmpty()) return saved
        val tag = ByteArray(3).also(SecureRandom()::nextBytes).toHex()
        return saved.copy(installTag = tag).also { save(it) }
    }

    suspend fun save(settings: BackupSettings) {
        require(settings.retentionCount in 1..100) { "Keep between 1 and 100 backups" }
        dao.put(SyncMetaEntity("backup.settings", json.encodeToString(settings)))
    }

    suspend fun lastResult(): BackupLastResult? = read("backup.last_result")

    suspend fun record(result: BackupLastResult) =
        dao.put(SyncMetaEntity("backup.last_result", json.encodeToString(result)))

    private suspend inline fun <reified T> read(key: String): T? =
        dao.getValue(key)?.let { runCatching { json.decodeFromString<T>(it) }.getOrNull() }
}
