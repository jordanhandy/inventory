package com.inventory.app.sync

import android.content.Context
import com.inventory.app.backup.FakeSecretStore
import com.inventory.app.backup.LocalBackupEngine
import com.inventory.app.data.InventoryDatabase
import com.inventory.app.data.InventorySnapshotStore
import com.inventory.app.data.RoomInventoryRepository
import com.inventory.app.media.LocalMediaBlobStore
import com.inventory.app.model.Attachment
import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.Item
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.ByteArrayInputStream
import java.io.File

/** One installed app with its own data. */
class TestPhone(context: Context, folder: File, mirror: Mirror) {
    val db = InventoryDatabase.inMemory(context)
    val repo = RoomInventoryRepository(db) { 1_000L }
    var free = 500L shl 20
    val blobs = LocalMediaBlobStore(File(folder, "files"), { free }, 0L)
    val snapshots = InventorySnapshotStore(context, db)
    private val backups =
        LocalBackupEngine(snapshots, repo, blobs, null, File(folder, "staging"), "test", CoroutineScope(Dispatchers.Unconfined), 1_000)
    val settings = SyncSettingsStore(db.syncMetaDao())
    val secrets = FakeSecretStore()
    val source = SyncSource(db)
    val engine = SyncEngine(source, settings, secrets, blobs, MirrorRecovery(context, backups, blobs, settings), { _, _ -> mirror }, { 5_000L })

    suspend fun connected() = apply { engine.connect("https://mirror.example", "token") }
    suspend fun item(id: String, name: String = id) = repo.upsertItem(Item(id = id, name = name, createdAt = 1, updatedAt = 1))

    suspend fun photo(id: String, itemId: String, bytes: ByteArray = id.toByteArray()): String {
        val sha = blobs.put(ByteArrayInputStream(bytes)).sha256
        repo.upsertAttachment(
            Attachment(
                id = id, itemId = itemId, sha256 = sha, originalFilename = "$id.jpg", mimeType = "image/jpeg", sizeBytes = bytes.size.toLong(),
                kind = AttachmentKind.PHOTO, createdAt = 1, updatedAt = 1,
            ),
        )
        return sha
    }

    suspend fun failure(block: suspend () -> Unit) = (runCatching { block() }.exceptionOrNull() as SyncException).reason
    suspend fun content() = source.changesSince(0).run { listOf(locations, labels, items, attachments) }
}
