package com.inventory.app.backup

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC)

/** Provider messages can contain folder paths, so only messages written by this app are shown. */
internal fun backupErrorMessage(error: Exception): String = when (error) {
    is BackupException -> error.message ?: "Backup failed"
    is CancellationException -> "Backup was stopped before it finished"
    is BackupServerException -> error.message ?: "Backup failed"
    is SecurityException -> "Access to the backup folder was lost. Choose the folder again."
    is IOException -> "Could not write the backup. Check that the folder still exists and has free space."
    else -> "Backup failed"
}

/** [current] is the backup just written. It is kept even if a wrong clock made older files look newer. */
internal fun backupsToPrune(names: List<String>, installTag: String, keep: Int, current: String): List<String> {
    val own = Regex("^inventory-auto-${Regex.escape(installTag)}-\\d{8}-\\d{6}\\.(zip|invbackup)$")
    return names.filter { own.matches(it) && it != current }.sortedByDescending { it.substringBeforeLast('.') }.drop(keep - 1)
}

class SavedBackup(val file: BackupFile, val at: Long, val encrypted: Boolean)

/** The finished backups of any phone, newest first. */
internal fun savedBackups(files: List<BackupFile>): List<SavedBackup> {
    val pattern = Regex("^inventory-(?:auto|manual)-[0-9a-f]+-(\\d{8}-\\d{6})\\.(zip|invbackup)$")
    return files.mapNotNull { file ->
        val (stamp, extension) = pattern.find(file.name)?.destructured ?: return@mapNotNull null
        val at = runCatching { STAMP.parse(stamp, Instant::from) }.getOrNull() ?: return@mapNotNull null
        SavedBackup(file, at.toEpochMilli(), extension == "invbackup")
    }.sortedByDescending { it.at }
}

class BackupRunner(
    private val engine: BackupEngine,
    private val store: BackupSettingsStore,
    private val secrets: SecretStore,
    private val open: (BackupTarget) -> BackupDestination,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    // Verifying and renaming happen after the engine lock is released, so runs need their own lock.
    private val mutex = Mutex()

    /** Automatic runs wait for their turn. A person who asks for a backup hears at once that another one is running. */
    suspend fun run(targetId: String, automatic: Boolean): BackupLastResult = withContext(Dispatchers.IO) {
        if (automatic) mutex.lock() else if (!mutex.tryLock()) throw BackupException(BackupException.Reason.BUSY, "Another backup is running")
        try {
            backUp(targetId, automatic).also { store.record(targetId, it) }
        } catch (e: Exception) {
            withContext(NonCancellable) {
                store.record(targetId, BackupLastResult(clock(), success = false, error = backupErrorMessage(e)))
            }
            throw e
        } finally {
            mutex.unlock()
        }
    }

    private suspend fun backUp(targetId: String, automatic: Boolean): BackupLastResult {
        val settings = store.settings()
        val target = settings.destinations.find { it.id == targetId } ?: throw notConfigured("This destination was removed")
        val folder = open(target)
        val passphrase = if (settings.encrypt) {
            secrets.get(BACKUP_PASSPHRASE)?.toCharArray() ?: throw notConfigured("Enter the backup passphrase again")
        } else {
            null
        }
        val kind = if (automatic) "auto" else "manual"
        val extension = if (settings.encrypt) "invbackup" else "zip"
        val name = "inventory-$kind-${settings.installTag}-${STAMP.format(Instant.ofEpochMilli(clock()))}.$extension"
        var working: BackupFile? = null
        try {
            var size = 0L
            val manifest = engine.export(passphrase) { _, write ->
                removeLeftovers(folder, settings.installTag, passphrase)
                val partial = folder.create("$name.partial").also { working = it }
                folder.write(partial) { raw ->
                    val out = CountingOutputStream(raw)
                    write(out)
                    size = out.count
                }
            }
            folder.input(working!!).use { engine.verify(it, passphrase) }
            val renamed = folder.rename(working!!, name)
            if (renamed != null) {
                working = null
            } else {
                val partial = working!!
                val copy = folder.create(name).also { working = it }
                try {
                    folder.input(partial).use { input -> folder.write(copy) { input.copyTo(it) } }
                    folder.input(copy).use { engine.verify(it, passphrase) }
                    working = null
                } finally {
                    quietly { folder.delete(partial) }
                }
            }
            if (automatic) {
                // The new backup is safe already, so a pruning problem is not a backup failure.
                quietly {
                    val files = folder.list()
                    val doomed = backupsToPrune(files.map { it.name }, settings.installTag, settings.retentionCount, name).toSet()
                    files.filter { it.name in doomed }.forEach { file -> quietly { folder.delete(file) } }
                }
            }
            return BackupLastResult(clock(), success = true, sizeBytes = size, missingFiles = manifest.missingBlobs.size)
        } finally {
            working?.let { file -> quietly { folder.delete(file) } }
        }
    }

    /** Cleans up after a killed run. The run lock is held, so no other run can own these files. */
    private suspend fun removeLeftovers(folder: BackupDestination, installTag: String, passphrase: CharArray?) {
        val files = folder.list()
        val stale = Regex("^inventory-(auto|manual)-$installTag-.*\\.partial$")
        for (partial in files.filter { stale.matches(it.name) }) {
            // Both names exist when a copy was cut short, so the copy may be incomplete.
            val copy = files.find { it.name == partial.name.removeSuffix(".partial") }
            quietly {
                if (copy != null && isDamaged(folder, copy, passphrase)) folder.delete(copy)
                folder.delete(partial)
            }
        }
    }

    private suspend fun isDamaged(folder: BackupDestination, file: BackupFile, passphrase: CharArray?): Boolean = try {
        folder.input(file).use { engine.verify(it, passphrase) }
        false
    } catch (e: BackupException) {
        e.reason == BackupException.Reason.DAMAGED || e.reason == BackupException.Reason.NOT_A_BACKUP
    }

    private fun notConfigured(message: String) = BackupException(BackupException.Reason.NOT_CONFIGURED, message)

    private inline fun quietly(block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("BackupRunner", "Backup folder cleanup failed: ${e.javaClass.simpleName}")
        }
    }
}

private class CountingOutputStream(out: OutputStream) : FilterOutputStream(out) {
    var count = 0L
        private set
    override fun write(b: Int) { out.write(b); count++ }
    override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); count += len }
}
