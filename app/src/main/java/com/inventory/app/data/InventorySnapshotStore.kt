package com.inventory.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

class InvalidSnapshotException(message: String, cause: Throwable? = null) : IOException(message, cause)

class InventorySnapshotStore(private val context: Context, private val db: InventoryDatabase) {
    private val dao = db.snapshotDao()

    suspend fun activeBlobHashes(): List<String> = dao.activeBlobHashes()

    suspend fun syncVersion(): Long = db.versionOrZero()

    suspend fun exportTo(target: File) = withContext(Dispatchers.IO) {
        db.openHelper.writableDatabase.execSQL("VACUUM INTO ?", arrayOf<Any?>(target.absolutePath))
        SQLiteDatabase.openDatabase(target.path, null, SQLiteDatabase.OPEN_READWRITE).use { copy ->
            copy.rawQuery("PRAGMA secure_delete = ON", null).use { it.moveToFirst() }
            copy.execSQL("DELETE FROM server_tokens")
            copy.execSQL("DELETE FROM sync_meta WHERE `key` LIKE 'backup.%' OR `key` LIKE 'ai.%' OR `key` LIKE 'sync.%'")
            // VACUUM may renumber items.rowid, which the external-content FTS index points at.
            copy.execSQL("INSERT INTO items_fts(items_fts) VALUES('rebuild')")
        }
    }

    suspend fun replaceWith(staged: File, beforeCommit: suspend () -> Unit = {}) = withContext(Dispatchers.IO) {
        validate(staged)
        val source = Room.databaseBuilder(context, InventoryDatabase::class.java, staged.absolutePath)
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .build()
        try {
            val from = source.snapshotDao()
            db.withTransaction {
                val version = maxOf(db.versionOrZero(), source.versionOrZero())
                db.openHelper.writableDatabase.execSQL("PRAGMA defer_foreign_keys = ON")
                dao.clearItemLabels()
                dao.clearAttachments()
                dao.clearItems()
                dao.clearLabels()
                dao.detachLocations()
                dao.clearLocations()
                dao.clearTokens()
                copy(from::locations, dao::insertLocations)
                copy(from::labels, dao::insertLabels)
                copy(from::items, dao::insertItems)
                copy(from::itemLabels, dao::insertItemLabels)
                copy(from::attachments, dao::insertAttachments)
                db.syncMetaDao().put(SyncMetaEntity(KEY_SYNC_VERSION, version.toString()))
                db.syncMetaDao().put(SyncMetaEntity(KEY_INVENTORY_ID, UUID.randomUUID().toString()))
                beforeCommit()
            }
        } catch (e: IllegalStateException) {
            throw InvalidSnapshotException("Backup database does not match this app", e)
        } catch (e: SQLiteException) {
            throw InvalidSnapshotException("Backup database could not be read", e)
        } finally {
            source.close()
        }
    }

    suspend fun validate(staged: File): Unit = withContext(Dispatchers.IO) {
        try {
            // Newer SQLite versions report FTS tables as broken when checked through a read-only connection.
            SQLiteDatabase.openDatabase(staged.path, null, SQLiteDatabase.OPEN_READWRITE).use { raw ->
                if (raw.version !in 1..InventoryDatabase.SCHEMA_VERSION) {
                    throw InvalidSnapshotException("Backup was made by a newer version of the app")
                }
                raw.rawQuery("PRAGMA integrity_check", null).use {
                    if (!it.moveToFirst() || it.getString(0) != "ok") {
                        throw InvalidSnapshotException("Backup database is damaged")
                    }
                }
                raw.rawQuery("PRAGMA foreign_key_check", null).use {
                    if (it.moveToFirst()) throw InvalidSnapshotException("Backup database has broken links")
                }
            }
        } catch (e: SQLiteException) {
            throw InvalidSnapshotException("Backup database is damaged", e)
        }
    }

    private suspend fun InventoryDatabase.versionOrZero(): Long =
        syncMetaDao().getValue(KEY_SYNC_VERSION)?.toLongOrNull() ?: 0L

    private suspend fun <T> copy(read: suspend (Int, Int) -> List<T>, write: suspend (List<T>) -> Unit) {
        var offset = 0
        while (true) {
            val rows = read(PAGE, offset)
            if (rows.isEmpty()) return
            write(rows)
            offset += rows.size
        }
    }

    private companion object {
        const val PAGE = 200
    }
}
