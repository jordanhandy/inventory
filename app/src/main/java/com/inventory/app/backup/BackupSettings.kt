package com.inventory.app.backup

import android.net.Uri
import com.inventory.app.data.SyncMetaDao
import com.inventory.app.data.SyncMetaEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.SecureRandom

@Serializable
enum class BackupFrequency(val days: Long) { DAILY(1), WEEKLY(7) }

/** The folder of versions that had only one. Its ID keeps the old job name and result, so an update loses nothing. */
const val FIRST_TARGET = "first"

/** One place that receives backups. [address] is the URI of a folder on the phone, or the URL of a folder on a server. */
@Serializable
data class BackupTarget(
    val id: String,
    val name: String,
    val address: String,
    val unmeteredOnly: Boolean = false,
    val user: String = "",
) {
    val isServer get() = !address.startsWith("content:")
}

/** Where [SecretStore] keeps the password of a server. */
internal fun passwordKey(targetId: String) = "backup.password.$targetId"

@Serializable
data class BackupSettings(
    val enabled: Boolean = false,
    val frequency: BackupFrequency = BackupFrequency.DAILY,
    val chargingOnly: Boolean = false,
    /** Counts for each destination separately. */
    val retentionCount: Int = 5,
    val destinations: List<BackupTarget> = emptyList(),
    val encrypt: Boolean = false,
    /** Marks this install's files, so two phones sharing a folder never prune each other's backups. */
    val installTag: String = "",
)

/** How versions with a single folder saved it. */
@Serializable
private data class SingleFolder(val folderUri: String? = null, val unmeteredOnly: Boolean = false)

internal fun folderName(uri: String): String =
    Uri.parse(uri).lastPathSegment.orEmpty().trimEnd('/').substringAfterLast(':').substringAfterLast('/').ifEmpty { "Backup folder" }

internal fun newBackupId(): String = ByteArray(3).also(SecureRandom()::nextBytes).toHex()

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
        val old = read<SingleFolder>("backup.settings")
        val saved = (read<BackupSettings>("backup.settings") ?: BackupSettings()).let { settings ->
            val uri = old?.folderUri ?: return@let settings
            settings.copy(destinations = listOf(BackupTarget(FIRST_TARGET, folderName(uri), uri, old.unmeteredOnly)))
        }
        if (saved.installTag.isNotEmpty()) return saved
        return saved.copy(installTag = newBackupId()).also { save(it) }
    }

    suspend fun save(settings: BackupSettings) {
        require(settings.retentionCount in 1..100) { "Keep between 1 and 100 backups" }
        dao.put(SyncMetaEntity("backup.settings", json.encodeToString(settings)))
    }

    suspend fun lastResult(targetId: String): BackupLastResult? = read(resultKey(targetId))

    suspend fun record(targetId: String, result: BackupLastResult) =
        dao.put(SyncMetaEntity(resultKey(targetId), json.encodeToString(result)))

    suspend fun forget(targetId: String) = dao.delete(resultKey(targetId))

    private fun resultKey(targetId: String) =
        if (targetId == FIRST_TARGET) "backup.last_result" else "backup.last_result.$targetId"

    private suspend inline fun <reified T> read(key: String): T? =
        dao.getValue(key)?.let { runCatching { json.decodeFromString<T>(it) }.getOrNull() }
}
