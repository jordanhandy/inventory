package com.inventory.app.sync

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import com.inventory.app.backup.BackupEngine
import com.inventory.app.backup.BackupException
import com.inventory.app.backup.toBackupEntry
import com.inventory.app.data.AttachmentEntity
import com.inventory.app.data.InventoryDatabase
import com.inventory.app.data.ItemLabelCrossRef
import com.inventory.app.data.KEY_SYNC_VERSION
import com.inventory.app.data.SyncMetaEntity
import com.inventory.app.media.moveAtomically
import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.InsufficientStorageException
import com.inventory.app.model.MediaBlobStore
import com.inventory.app.sync.SyncException.Reason
import kotlinx.coroutines.runInterruptible
import java.io.File

/** Replaces the inventory on the phone with the one on the mirror. The live rows change only after everything has arrived. */
class MirrorRecovery(
    private val context: Context,
    private val backups: BackupEngine,
    private val blobStore: MediaBlobStore,
    private val settings: SyncSettingsStore,
) {
    /** Returns the number of files that the mirror did not have, or had only damaged. */
    suspend fun recover(mirror: Mirror): Int {
        val export = mirror.export()
        val mirrorId = export.inventoryId ?: throw SyncException(Reason.FAILED, "The mirror is empty")
        var missing = 0
        try {
            backups.restoreDatabase(
                build = { database ->
                    writeDatabase(export, database)
                    missing = fetchFiles(mirror, export, database.parentFile!!)
                },
                // The recovered phone may replace the mirror without asking.
                beforeCommit = { settings.setMirror(mirrorId, export.version) },
            )
        } catch (e: BackupException) {
            throw when (e.reason) {
                BackupException.Reason.BUSY -> SyncException(Reason.BUSY, "A backup or restore is running", e)
                else -> SyncException(Reason.FAILED, DAMAGED, e)
            }
        } catch (e: InsufficientStorageException) {
            throw SyncException(Reason.LOW_STORAGE, NO_SPACE, e)
        }
        return missing
    }

    private suspend fun writeDatabase(export: MirrorExport, target: File) {
        try {
            val items = export.items.map { it.toItemEntity() to it.labelIds() }
            check(export)
            items.forEach { (item, _) ->
                require(item.name.isNotBlank() && item.quantity >= 0)
                MIRROR_JSON.decodeFromString<Map<String, String>>(item.customFieldsJson)
            }
            val db = Room.databaseBuilder(context, InventoryDatabase::class.java, target.absolutePath)
                .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
                .build()
            try {
                db.withTransaction {
                    db.openHelper.writableDatabase.execSQL("PRAGMA defer_foreign_keys = ON")
                    val dao = db.snapshotDao()
                    dao.insertLocations(export.locations)
                    dao.insertLabels(export.labels)
                    dao.insertItems(items.map { it.first })
                    dao.insertItemLabels(items.flatMap { (item, labels) -> labels.map { ItemLabelCrossRef(item.id, it) } })
                    dao.insertAttachments(export.attachments)
                    db.syncMetaDao().put(SyncMetaEntity(KEY_SYNC_VERSION, export.version.toString()))
                }
            } finally {
                db.close()
            }
        } catch (e: IllegalArgumentException) { // Includes everything that JSON decoding throws.
            throw SyncException(Reason.FAILED, DAMAGED, e)
        } catch (e: NoSuchElementException) {
            throw SyncException(Reason.FAILED, DAMAGED, e)
        } catch (e: SQLiteException) {
            throw SyncException(Reason.FAILED, DAMAGED, e)
        }
    }

    private fun check(export: MirrorExport) {
        require(export.version >= 0)
        require(export.locations.all { it.name.isNotBlank() } && export.labels.all { it.name.isNotBlank() })
        export.attachments.forEach {
            AttachmentKind.valueOf(it.kind)
            blobStore.fileFor(it.sha256) // Throws unless it is a SHA-256.
        }
    }

    private suspend fun fetchFiles(mirror: Mirror, export: MirrorExport, staging: File): Int {
        val activeItems = export.items.map { it.toItemEntity() }.filter { it.deletedAt == null }.map { it.id }.toSet()
        val wanted = export.attachments.filter { it.deletedAt == null && it.itemId in activeItems }
            .distinctBy { it.sha256 }.filterNot { isPresent(it.sha256) }
        requireSpace(wanted)
        return wanted.count { !fetch(mirror, it.sha256, staging) }
    }

    private suspend fun isPresent(sha256: String): Boolean {
        val file = blobStore.fileFor(sha256)
        return file.isFile && runInterruptible { file.toBackupEntry() }.sha256 == sha256
    }

    private fun requireSpace(files: List<AttachmentEntity>) {
        var needed = SPACE_MARGIN
        for (file in files) needed += file.sizeBytes.coerceIn(0, Long.MAX_VALUE - needed)
        if (blobStore.availableStorageBytes() < needed) throw SyncException(Reason.LOW_STORAGE, NO_SPACE)
    }

    private suspend fun fetch(mirror: Mirror, sha256: String, staging: File): Boolean {
        val target = blobStore.fileFor(sha256)
        val damaged = File(staging, sha256)
        // One damaged file must not cost the user the rest of the inventory.
        return mirror.download(sha256) { input ->
            // The store keeps a file that already exists, so a damaged one has to make way.
            if (target.isFile) moveAtomically(target, damaged)
            try {
                val stored = blobStore.put(input)
                if (stored.sha256 != sha256 && !stored.deduplicated) stored.file.delete()
                stored.sha256 == sha256
            } finally {
                if (damaged.isFile && !target.isFile) moveAtomically(damaged, target)
            }
        } ?: false
    }

    private companion object {
        const val SPACE_MARGIN = 50L * 1024 * 1024
        const val DAMAGED = "The inventory on the mirror is damaged"
        const val NO_SPACE = "Not enough free storage to restore from the mirror"
    }
}
