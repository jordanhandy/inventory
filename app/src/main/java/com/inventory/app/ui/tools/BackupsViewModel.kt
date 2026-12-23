package com.inventory.app.ui.tools

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.inventory.app.AppContainer
import com.inventory.app.backup.BACKUP_PASSPHRASE
import com.inventory.app.backup.BackupDestination
import com.inventory.app.backup.BackupEngine
import com.inventory.app.backup.BackupException
import com.inventory.app.backup.BackupFile
import com.inventory.app.backup.BackupLastResult
import com.inventory.app.backup.BackupRunner
import com.inventory.app.backup.BackupServerException
import com.inventory.app.backup.BackupSettings
import com.inventory.app.backup.BackupSettingsStore
import com.inventory.app.backup.BackupTarget
import com.inventory.app.backup.SavedBackup
import com.inventory.app.backup.SecretStore
import com.inventory.app.backup.backupErrorMessage
import com.inventory.app.backup.check
import com.inventory.app.backup.folderName
import com.inventory.app.backup.newBackupId
import com.inventory.app.backup.parseServerUrl
import com.inventory.app.backup.passwordKey
import com.inventory.app.backup.savedBackups
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream

/** [EDITING] also means that nothing was tested yet, or that the test failed. */
enum class ServerState { EDITING, TESTING, SAVED }

enum class RestoreState { IDLE, RUNNING, NEEDS_PASSPHRASE, WRONG_PASSPHRASE, DONE }

data class BackupsUiState(
    val loaded: Boolean = false,
    val settings: BackupSettings = BackupSettings(),
    /** The last result of each destination, by its ID. */
    val last: Map<String, BackupLastResult> = emptyMap(),
    /** The ID of the destination that is being written now. */
    val backingUp: String? = null,
    val restore: RestoreState = RestoreState.IDLE,
    val message: String? = null,
    val server: ServerState = ServerState.EDITING,
    val serverError: String? = null,
    /** The backups of the destination that the user wants to restore from. Null while they are loading. */
    val saved: List<SavedBackup>? = null,
    val savedError: String? = null,
)

class BackupsViewModel(
    private val store: BackupSettingsStore,
    private val runner: BackupRunner,
    private val engine: BackupEngine,
    private val secrets: SecretStore,
    private val schedule: (BackupSettings) -> Unit,
    private val cancelJob: (String) -> Unit,
    private val releaseFolder: (String) -> Unit,
    private val open: (BackupTarget, String?) -> BackupDestination,
) : ViewModel() {
    private val _uiState = MutableStateFlow(BackupsUiState())
    val uiState: StateFlow<BackupsUiState> = _uiState.asStateFlow()
    private val saveLock = Mutex()
    private var serverTest: Job? = null
    private var listing: Job? = null

    init { refresh() }

    fun refresh() = guarded("Could not load backup settings") { reload() }

    private suspend fun reload() {
        val settings = store.settings()
        val last = settings.destinations.mapNotNull { t -> store.lastResult(t.id)?.let { t.id to it } }.toMap()
        _uiState.update { it.copy(loaded = true, settings = settings, last = last) }
    }

    fun update(change: (BackupSettings) -> BackupSettings) = guarded("Could not save backup settings") { save(change) }

    private suspend fun save(change: (BackupSettings) -> BackupSettings) {
        saveLock.withLock {
            val old = store.settings()
            val next = change(old).let { if (it.destinations.isEmpty()) it.copy(enabled = false) else it }
            require(next.destinations.distinctBy { it.address }.size == next.destinations.size) { DUPLICATE }
            store.save(next)
            (old.destinations.map { it.id } - next.destinations.map { it.id }.toSet()).forEach {
                cancelJob(it)
                store.forget(it)
                withContext(Dispatchers.IO) { secrets.put(passwordKey(it), null) }
            }
            (old.destinations.map { it.address } - next.destinations.map { it.address }.toSet()).forEach(releaseFolder)
            schedule(next)
        }
        reload()
    }

    fun addFolder(uri: String, name: String = folderName(uri)) =
        update { it.copy(destinations = it.destinations + BackupTarget(newBackupId(), name, uri)) }

    fun editTarget(target: BackupTarget) =
        update { s -> s.copy(destinations = s.destinations.map { if (it.id == target.id) target else it }) }

    /** Tests the server and saves it only if everything works. An empty [password] keeps the saved one. */
    fun saveServer(target: BackupTarget, password: String) {
        if (_uiState.value.server == ServerState.TESTING) return
        _uiState.update { it.copy(server = ServerState.TESTING, serverError = null) }
        serverTest = viewModelScope.launch {
            try {
                val url = parseServerUrl(target.address)
                val next = target.copy(name = target.name.ifBlank { url.host }, address = url.toString().removeSuffix("/"))
                val others = store.settings().destinations
                require(others.none { it.id != next.id && it.address == next.address }) { DUPLICATE }
                val old = others.find { it.id == next.id }?.let { parseServerUrl(it.address) }
                val sameServer = old != null && old.scheme == url.scheme && old.host == url.host && old.port == url.port
                require(old == null || sameServer || password.isNotEmpty() || next.user.isEmpty()) {
                    "Enter the password again, because the server is another one now"
                }
                withContext(Dispatchers.IO) {
                    val used = password.ifEmpty { if (sameServer) secrets.get(passwordKey(next.id)) else null }
                    open(next, used).check()
                    secrets.put(passwordKey(next.id), used)
                }
                save { s ->
                    s.copy(destinations = if (old == null) s.destinations + next else s.destinations.map { if (it.id == next.id) next else it })
                }
                _uiState.update { it.copy(server = ServerState.SAVED) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = if (e is BackupServerException || e is IllegalArgumentException) e.message else null
                _uiState.update { it.copy(server = ServerState.EDITING, serverError = message ?: "The server could not be tested") }
            }
        }
    }

    fun endServer() {
        serverTest?.cancel()
        _uiState.update { it.copy(server = ServerState.EDITING, serverError = null) }
    }

    fun listBackups(targetId: String) {
        val target = _uiState.value.settings.destinations.find { it.id == targetId } ?: return
        listing?.cancel()
        _uiState.update { it.copy(saved = null, savedError = null) }
        listing = viewModelScope.launch {
            try {
                val found = withContext(Dispatchers.IO) { savedBackups(openSaved(target).list()) }
                _uiState.update { it.copy(saved = found) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = if (e is BackupServerException) e.message else "The backups could not be read"
                _uiState.update { it.copy(savedError = message) }
            }
        }
    }

    /** What [restore] reads for a file that [listBackups] found. */
    fun savedBackup(targetId: String, fileId: String): () -> InputStream = {
        val target = _uiState.value.settings.destinations.find { it.id == targetId } ?: throw IOException("This destination was removed")
        openSaved(target).input(BackupFile(fileId, fileId))
    }

    private fun openSaved(target: BackupTarget) = open(target, secrets.get(passwordKey(target.id)))

    /** The backups that are already there stay. */
    fun removeTarget(id: String) = update { s -> s.copy(destinations = s.destinations.filter { it.id != id }) }

    fun setPassphrase(value: String) {
        if (value.length < 8) {
            _uiState.update { it.copy(message = "Use at least 8 characters") }
            return
        }
        guarded("Could not save the passphrase") {
            withContext(Dispatchers.IO) { secrets.put(BACKUP_PASSPHRASE, value) }
            saveLock.withLock { store.save(store.settings().copy(encrypt = true)) }
            reload()
        }
    }

    fun disableEncryption() = guarded("Could not change encryption") {
        saveLock.withLock { store.save(store.settings().copy(encrypt = false)) }
        withContext(Dispatchers.IO) { secrets.put(BACKUP_PASSPHRASE, null) }
        reload()
    }

    /** Backs up to one destination, or to all of them one after another. */
    fun backUp(id: String? = null) {
        val targets = _uiState.value.settings.destinations.filter { id == null || it.id == id }
        if (_uiState.value.backingUp != null || targets.isEmpty()) return
        _uiState.update { it.copy(backingUp = targets.first().id) }
        viewModelScope.launch {
            val failures = mutableListOf<String>()
            try {
                for (target in targets) {
                    _uiState.update { it.copy(backingUp = target.id) }
                    try {
                        runner.run(target.id, automatic = false)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failures += "${target.name}: ${backupErrorMessage(e)}"
                    }
                    reload()
                }
                val summary = when {
                    failures.isEmpty() -> "Backup finished"
                    targets.size == 1 -> failures.single()
                    else -> "${targets.size - failures.size} of ${targets.size} backups finished. ${failures.joinToString(" ")}"
                }
                _uiState.update { it.copy(message = summary) }
            } finally {
                _uiState.update { it.copy(backingUp = null) }
            }
        }
    }

    fun restore(open: () -> InputStream, passphrase: String?) {
        if (_uiState.value.restore == RestoreState.RUNNING) return
        _uiState.update { it.copy(restore = RestoreState.RUNNING, message = null) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { open().use { engine.restore(it, passphrase?.toCharArray()) } }
                _uiState.update { it.copy(restore = RestoreState.DONE, message = "Backup restored") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val reason = (e as? BackupException)?.reason
                val next = when (reason) {
                    BackupException.Reason.PASSPHRASE_REQUIRED -> RestoreState.NEEDS_PASSPHRASE
                    BackupException.Reason.WRONG_PASSPHRASE -> RestoreState.WRONG_PASSPHRASE
                    else -> RestoreState.IDLE
                }
                val message = "${(e.message ?: "Restore failed").trimEnd('.')}. Your inventory was not changed."
                _uiState.update { it.copy(restore = next, message = message.takeIf { next == RestoreState.IDLE }) }
            }
        }
    }

    fun endRestore() = _uiState.update { it.copy(restore = RestoreState.IDLE) }

    fun clearMessage() = _uiState.update { it.copy(message = null) }

    private fun guarded(fallback: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(message = e.message ?: fallback) }
            }
        }
    }

    companion object {
        private const val DUPLICATE = "That folder is already a destination"

        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                BackupsViewModel(
                    container.backupSettings, container.backupRunner, container.backupEngine,
                    container.secretStore, container.backupScheduler::apply, container.backupScheduler::cancel,
                    container::releaseBackupFolder, container::openDestination,
                )
            }
        }
    }
}
