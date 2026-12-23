package com.inventory.app.sync

import com.inventory.app.backup.SecretStore
import com.inventory.app.backup.toBackupEntry
import com.inventory.app.model.MediaBlobStore
import com.inventory.app.sync.SyncException.Reason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.URL

/** Everything that talks to the mirror or changes its settings goes through here, one at a time. */
class SyncEngine(
    private val source: SyncSource,
    private val settings: SyncSettingsStore,
    private val secrets: SecretStore,
    private val blobStore: MediaBlobStore,
    private val recovery: MirrorRecovery,
    private val open: (URL, String) -> Mirror = { url, token -> MirrorClient(url, token) },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private val busy = MutableStateFlow(false)
    val running: StateFlow<Boolean> = busy.asStateFlow()

    @Volatile private var current: Job? = null

    /** Ends whatever runs now. Its caller gets [Reason.STOPPED]. */
    fun stop() {
        current?.cancel()
    }

    /** Saves the address and token once the mirror has accepted them. A blank [token] keeps the saved one. */
    suspend fun connect(address: String, token: String): MirrorHealth = exclusive {
        val url = parseMirrorUrl(address)
        val secret = token.trim().ifEmpty { secrets.get(SYNC_TOKEN).orEmpty() }
        // Other characters cannot be sent, and the error of the platform would repeat the token.
        require(secret.isNotEmpty() && secret.all { it in '!'..'~' }) { "Enter the sync token of the mirror" }
        val health = open(url, secret).health()
        secrets.put(SYNC_TOKEN, secret)
        val old = settings.settings()
        if (old.url != url.toString()) settings.clearLastResult() // It was about another mirror.
        settings.save(old.copy(url = url.toString()))
        health
    }

    /** Leaves the data on the mirror alone. A running sync is stopped first. */
    suspend fun disconnect() {
        stop()
        exclusive(wait = true) {
            secrets.put(SYNC_TOKEN, null)
            settings.clear()
        }
    }

    /** With [replaceMirror], the phone wins over whatever the mirror holds. Only the user may decide that. */
    suspend fun sync(replaceMirror: Boolean = false): SyncResult = recorded { push(it, replaceMirror) }

    /** Replaces the inventory on this phone. Returns the number of files that the mirror could not give back. */
    suspend fun recover(): Int = recorded { mirror ->
        val missing = recovery.recover(mirror)
        val version = try {
            // From here on, the phone that made this copy has to ask before it changes the mirror.
            push(mirror, replaceMirror = false).version
        } catch (_: SyncException) {
            source.state().version // The inventory is back. The next sync tries again.
        } catch (_: CancellationException) {
            null // Stopped, but the inventory is back all the same.
        }
        SyncResult(clock(), success = true, version = version, skippedFiles = missing)
    }.skippedFiles

    private suspend fun push(mirror: Mirror, replaceMirror: Boolean): SyncResult {
        val there = mirror.health()
        val here = source.state()
        val replaces = there.inventoryId?.takeIf { replaceMirror || it != here.inventoryId }
        if (replaces != null && !replaceMirror && (replaces != settings.mirrorId() || there.version > settings.mirrorVersion())) {
            throw SyncException(Reason.CONFLICT, "The mirror holds another inventory")
        }
        if (replaces == null && there.inventoryId != null && there.version > here.version) {
            throw SyncException(Reason.CONFLICT, "The mirror holds a newer copy of this inventory")
        }
        val base = if (there.inventoryId == null || replaces != null) 0L else there.version
        val delta = source.changesSince(base).copy(replaces = replaces)
        if (delta.inventoryId != here.inventoryId) throw SyncException(Reason.BUSY, "The inventory was restored during the sync")

        val missing = mirror.sendDelta(delta)
        settings.setMirror(delta.inventoryId, delta.version)
        var uploaded = 0
        var skipped = 0
        val failures = mutableListOf<SyncException>()
        // Small files first, so a video that never gets through cannot hold up the photos.
        for (sha256 in missing.sortedBy(::sizeOf)) {
            try {
                if (sizeOf(sha256) <= (there.maxFileBytes ?: Long.MAX_VALUE) && upload(mirror, sha256)) uploaded++ else skipped++
            } catch (e: SyncException) {
                if (!e.reason.retry) throw e
                mirror.health() // Throws if the mirror is gone. Otherwise the problem is this file.
                failures += e
            }
        }
        if (failures.isNotEmpty()) {
            val first = failures.first()
            throw SyncException(first.reason, "${failures.size} of ${missing.size} files could not be uploaded. Everything else is on the mirror.", first)
        }
        return SyncResult(clock(), success = true, version = delta.version, uploadedFiles = uploaded, skippedFiles = skipped)
    }

    /** Zero for a hash that is not valid or a file that is missing. */
    private fun sizeOf(sha256: String): Long = runCatching { blobStore.fileFor(sha256).length() }.getOrDefault(0L)

    /** Returns false for a file that cannot be sent at all. */
    private suspend fun upload(mirror: Mirror, sha256: String): Boolean {
        try {
            val file = blobStore.fileFor(sha256)
            if (!file.isFile || runInterruptible { file.toBackupEntry() }.sha256 != sha256) return false
            mirror.upload(sha256, file)
            return true
        } catch (_: IllegalArgumentException) { // Not a SHA-256.
            return false
        } catch (_: IOException) { // The phone could not read it. Network errors are SyncExceptions.
            return false
        } catch (e: SyncException) {
            if (e.reason == Reason.TOO_LARGE) return false
            throw e
        }
    }

    private suspend fun recorded(block: suspend (Mirror) -> SyncResult): SyncResult = exclusive {
        val url = settings.settings().url
        val token = secrets.get(SYNC_TOKEN)
        if (url == null || token == null) throw SyncException(Reason.NOT_CONFIGURED, "Enter the address and token of the mirror first")
        try {
            block(open(parseMirrorUrl(url), token)).also { withContext(NonCancellable) { settings.record(it) } }
        } catch (e: Exception) {
            // Other messages can contain private data.
            val error = e as? SyncException ?: SyncException(Reason.FAILED, "The sync failed", e)
            val message = if (e is CancellationException) "The sync was stopped before it finished" else error.message
            withContext(NonCancellable) {
                settings.record(SyncResult(clock(), success = false, error = message, conflict = error.reason == Reason.CONFLICT))
            }
            throw if (e is CancellationException) e else error
        }
    }

    private suspend fun <T> exclusive(wait: Boolean = false, block: suspend () -> T): T {
        if (wait) mutex.lock() else if (!mutex.tryLock()) throw SyncException(Reason.BUSY, "A sync is already running")
        try {
            return coroutineScope {
                val work = async(Dispatchers.IO) { block() }
                current = work
                busy.value = true // Only now, because whoever sees it may call stop().
                try {
                    work.await()
                } catch (e: CancellationException) {
                    ensureActive() // The caller itself was cancelled.
                    throw SyncException(Reason.STOPPED, "Stopped", e)
                }
            }
        } finally {
            current = null
            busy.value = false
            mutex.unlock()
        }
    }
}
