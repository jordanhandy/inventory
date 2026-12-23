package com.inventory.app.ui.tools

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.inventory.app.AppContainer
import com.inventory.app.backup.BACKUP_PASSPHRASE
import com.inventory.app.backup.BackupEngine
import com.inventory.app.backup.BackupException
import com.inventory.app.backup.BackupLastResult
import com.inventory.app.backup.BackupRunner
import com.inventory.app.backup.BackupSettings
import com.inventory.app.backup.BackupSettingsStore
import com.inventory.app.backup.BackupTarget
import com.inventory.app.backup.SecretStore
import com.inventory.app.backup.backupErrorMessage
import com.inventory.app.backup.folderName
import com.inventory.app.backup.newBackupId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.InputStream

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
)

class BackupsViewModel(
    private val store: BackupSettingsStore,
    private val runner: BackupRunner,
    private val engine: BackupEngine,
    private val secrets: SecretStore,
    private val schedule: (BackupSettings) -> Unit,
    private val cancelJob: (String) -> Unit,
    private val releaseFolder: (String) -> Unit = {},
) : ViewModel() {
    private val _uiState = MutableStateFlow(BackupsUiState())
    val uiState: StateFlow<BackupsUiState> = _uiState.asStateFlow()
    private val saveLock = Mutex()

    init { refresh() }

    fun refresh() = guarded("Could not load backup settings") { reload() }

    private suspend fun reload() {
        val settings = store.settings()
        val last = settings.destinations.mapNotNull { t -> store.lastResult(t.id)?.let { t.id to it } }.toMap()
        _uiState.update { it.copy(loaded = true, settings = settings, last = last) }
    }

    fun update(change: (BackupSettings) -> BackupSettings) = guarded("Could not save backup settings") {
        saveLock.withLock {
            val old = store.settings()
            val next = change(old).let { if (it.destinations.isEmpty()) it.copy(enabled = false) else it }
            require(next.destinations.distinctBy { it.folderUri }.size == next.destinations.size) { "That folder is already a destination" }
            store.save(next)
            (old.destinations.map { it.id } - next.destinations.map { it.id }.toSet()).forEach { cancelJob(it); store.forget(it) }
            (old.destinations.map { it.folderUri } - next.destinations.map { it.folderUri }.toSet()).forEach(releaseFolder)
            schedule(next)
        }
        reload()
    }

    fun addFolder(uri: String, name: String = folderName(uri)) =
        update { it.copy(destinations = it.destinations + BackupTarget(newBackupId(), name, uri)) }

    fun editTarget(target: BackupTarget) =
        update { s -> s.copy(destinations = s.destinations.map { if (it.id == target.id) target else it }) }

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
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                BackupsViewModel(
                    container.backupSettings, container.backupRunner, container.backupEngine,
                    container.secretStore, container.backupScheduler::apply, container.backupScheduler::cancel,
                    container::releaseBackupFolder,
                )
            }
        }
    }
}
