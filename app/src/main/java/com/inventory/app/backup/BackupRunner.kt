package com.inventory.app.backup

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.FilterOutputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC)

internal fun backupsToPrune(names: List<String>, installTag: String, keep: Int): List<String> {
    val own = Regex("^inventory-auto-${Regex.escape(installTag)}-\\d{8}-\\d{6}\\.(zip|invbackup)$")
    return names.filter(own::matches).sortedByDescending { it.substringBeforeLast('.') }.drop(keep)
}

class BackupRunner(
    private val engine: BackupEngine,
    private val store: BackupSettingsStore,
    private val secrets: SecretStore,
    private val openFolder: (String) -> BackupDestination,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    // Verifying and renaming happen after the engine lock is released, so runs need their own lock.
    private val mutex = Mutex()

    suspend fun run(automatic: Boolean): BackupLastResult = withContext(Dispatchers.IO) {
        if (!mutex.tryLock()) throw BackupException(BackupException.Reason.BUSY, "Another backup is running")
        try {
            backUp(automatic).also { store.record(it) }
        } catch (e: Exception) {
            val message = when (e) {
                is CancellationException -> "Backup was stopped before it finished"
                is SecurityException -> "Access to the backup folder was lost. Choose the folder again."
                else -> e.message ?: "Backup failed"
            }
            withContext(NonCancellable) { store.record(BackupLastResult(clock(), success = false, error = message)) }
            throw e
        } finally {
            mutex.unlock()
        }
    }

    private suspend fun backUp(automatic: Boolean): BackupLastResult {
        val settings = store.settings()
        val folder = openFolder(settings.folderUri ?: throw IllegalStateException("Choose a backup folder first"))
        val passphrase = if (settings.encrypt) {
            secrets.get(BACKUP_PASSPHRASE)?.toCharArray() ?: throw IllegalStateException("Enter the backup passphrase again")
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
                // The run lock is held here, so no other run can own these partial files.
                val stale = Regex("^inventory-(auto|manual)-${settings.installTag}-.*\\.partial$")
                folder.list().filter { stale.matches(it.name) }.forEach { quietly { folder.delete(it) } }
                val partial = folder.create("$name.partial").also { working = it }
                val out = CountingOutputStream(folder.output(partial))
                out.use { write(it) }
                size = out.count
            }
            folder.input(working!!).use { engine.verify(it, passphrase) }
            val renamed = folder.rename(working!!, name)
            if (renamed != null) {
                working = null
            } else {
                val partial = working!!
                val copy = folder.create(name).also { working = it }
                try {
                    folder.input(partial).use { input -> folder.output(copy).use { input.copyTo(it) } }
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
                    val doomed = backupsToPrune(files.map { it.name }, settings.installTag, settings.retentionCount).toSet()
                    files.filter { it.name in doomed }.forEach { file -> quietly { folder.delete(file) } }
                }
            }
            return BackupLastResult(clock(), success = true, sizeBytes = size, missingFiles = manifest.missingBlobs.size)
        } finally {
            working?.let { file -> quietly { folder.delete(file) } }
        }
    }

    private inline fun quietly(block: () -> Unit) {
        try {
            block()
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
