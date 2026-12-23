package com.inventory.app.backup

import android.util.Log
import com.inventory.app.data.InvalidSnapshotException
import com.inventory.app.data.InventoryDatabase
import com.inventory.app.data.InventorySnapshotStore
import com.inventory.app.model.InventoryRepository
import com.inventory.app.model.MediaBlobStore
import com.inventory.app.model.ThumbnailGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

interface BackupEngine {
    /** Calls [sink] once the manifest is final. The sink opens the output and calls `write` exactly once. */
    suspend fun export(passphrase: CharArray?, sink: suspend (BackupManifest, suspend (OutputStream) -> Unit) -> Unit): BackupManifest
    suspend fun verify(input: InputStream, passphrase: CharArray?): BackupManifest
    suspend fun restore(input: InputStream, passphrase: CharArray?): BackupManifest

    /** Replaces the inventory with the database that [build] writes to the given file, with the same checks as [restore]. */
    suspend fun restoreDatabase(build: suspend (File) -> Unit, beforeCommit: suspend () -> Unit)
}

class LocalBackupEngine(
    private val snapshots: InventorySnapshotStore,
    private val repository: InventoryRepository,
    private val blobStore: MediaBlobStore,
    private val thumbnails: ThumbnailGenerator?,
    private val stagingRoot: File,
    private val appVersion: String,
    private val scope: CoroutineScope,
    private val kdfIterations: Int = 600_000,
    private val clock: () -> Long = System::currentTimeMillis,
) : BackupEngine {
    private val mutex = Mutex()

    override suspend fun export(
        passphrase: CharArray?,
        sink: suspend (BackupManifest, suspend (OutputStream) -> Unit) -> Unit,
    ): BackupManifest = exclusive { staging ->
        val snapshot = File(staging, DATABASE_NAME)
        snapshots.exportTo(snapshot)
        val entries = linkedMapOf(DATABASE_NAME to runInterruptible { snapshot.toBackupEntry() })
        val missing = mutableListOf<String>()
        for (hash in snapshots.activeBlobHashes()) {
            val file = blobStore.fileFor(hash)
            val entry = if (file.isFile) runInterruptible { file.toBackupEntry() } else null
            if (entry?.sha256 == hash) entries[mediaEntryName(hash)] = entry else missing += hash
        }
        val manifest = BackupManifest(
            appVersion = appVersion,
            schemaVersion = InventoryDatabase.SCHEMA_VERSION,
            syncVersion = snapshots.syncVersion(),
            createdAt = clock(),
            encrypted = passphrase != null,
            entries = entries,
            missingBlobs = missing,
        )
        sink(manifest) { raw ->
            runInterruptible(Dispatchers.IO) {
                val buffered = BufferedOutputStream(raw, 64 * 1024)
                val encrypted = passphrase?.let { EncryptingOutputStream(buffered, it, kdfIterations) }
                writeArchive(encrypted ?: buffered, manifest) { name ->
                    if (name == DATABASE_NAME) snapshot else blobStore.fileFor(name.substringAfterLast('/'))
                }
                encrypted?.finish()
                buffered.flush()
            }
        }
        manifest
    }

    override suspend fun verify(input: InputStream, passphrase: CharArray?): BackupManifest =
        runInterruptible(Dispatchers.IO) { readArchive(input, passphrase) { null } }

    override suspend fun restore(input: InputStream, passphrase: CharArray?): BackupManifest = exclusive { staging ->
        val manifest = runInterruptible(Dispatchers.IO) {
            readArchive(input, passphrase, onManifest = ::requireSpace) { name -> File(staging, name) }
        }
        val database = File(staging, DATABASE_NAME)
        replacing {
            snapshots.validate(database)
            for (name in manifest.entries.keys - DATABASE_NAME) {
                val file = File(staging, name)
                file.inputStream().use { blobStore.put(it, file.length()) }
                file.delete()
            }
            snapshots.replaceWith(database)
        }
        manifest
    }

    override suspend fun restoreDatabase(build: suspend (File) -> Unit, beforeCommit: suspend () -> Unit) = exclusive { staging ->
        val database = File(staging, DATABASE_NAME)
        build(database)
        replacing { snapshots.replaceWith(database, beforeCommit) }
    }

    private suspend fun replacing(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: InvalidSnapshotException) {
            throw BackupException(BackupException.Reason.DAMAGED, e.message ?: "Backup database is damaged", e)
        }
        scope.launch { tidyMedia() }
    }

    private fun requireSpace(manifest: BackupManifest) {
        // Blobs move out of staging one at a time, so the peak is the total plus the largest file.
        var needed = SPACE_MARGIN
        for (entry in manifest.entries.values) needed = saturatedAdd(needed, entry.sizeBytes)
        needed = saturatedAdd(needed, manifest.entries.values.maxOf { it.sizeBytes })
        if (blobStore.availableStorageBytes() < needed) {
            throw BackupException(BackupException.Reason.LOW_STORAGE, "Not enough free storage to restore this backup")
        }
    }

    private fun saturatedAdd(a: Long, b: Long) = if (a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b

    private suspend fun tidyMedia() {
        try {
            blobStore.deleteUnreferenced(repository.listReferencedBlobHashes())
            val generator = thumbnails ?: return
            repository.listAttachments().distinctBy { it.sha256 }.forEach { a ->
                val source = blobStore.fileFor(a.sha256)
                val thumb = blobStore.thumbFileFor(a.sha256)
                if (source.isFile && !thumb.isFile) {
                    try {
                        generator.generate(source, thumb, a.kind, a.mimeType)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // One unreadable file must not stop the rest.
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("BackupEngine", "Media cleanup after restore failed", e)
        }
    }

    private suspend fun <T> exclusive(block: suspend (File) -> T): T {
        if (!mutex.tryLock()) {
            throw BackupException(BackupException.Reason.BUSY, "Another backup or restore is running")
        }
        try {
            // The lock is held, so anything left here is from a killed process.
            stagingRoot.deleteRecursively()
            val staging = File(stagingRoot, UUID.randomUUID().toString())
            if (!staging.mkdirs()) throw IOException("Unable to create staging folder")
            return withContext(Dispatchers.IO) { block(staging) }
        } finally {
            stagingRoot.listFiles()?.forEach { it.deleteRecursively() }
            mutex.unlock()
        }
    }

    private companion object {
        const val SPACE_MARGIN = 50L * 1024 * 1024
    }
}
