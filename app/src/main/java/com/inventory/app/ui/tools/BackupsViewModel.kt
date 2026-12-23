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
import com.inventory.app.backup.SecretStore
import com.inventory.app.backup.backupErrorMessage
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
    val last: BackupLastResult? = null,
    val backingUp: Boolean = false,
    val restore: RestoreState = RestoreState.IDLE,
    val message: String? = null,
)

class BackupsViewModel(
    private val store: BackupSettingsStore,
    private val runner: BackupRunner,
    private val engine: BackupEngine,
    private val secrets: SecretStore,
    private val schedule: (BackupSettings) -> Unit,
) : ViewModel() {
    private val _uiState = MutableStateFlow(BackupsUiState())
    val uiState: StateFlow<BackupsUiState> = _uiState.asStateFlow()
    private val saveLock = Mutex()

    init { refresh() }

    fun refresh() = guarded("Could not load backup settings") { reload() }

    private suspend fun reload() {
        val settings = store.settings()
        val last = store.lastResult()
        _uiState.update { it.copy(loaded = true, settings = settings, last = last) }
    }

    fun update(change: (BackupSettings) -> BackupSettings) = guarded("Could not save backup settings") {
        saveLock.withLock {
            val next = change(store.settings())
            store.save(next)
            schedule(next)
        }
        reload()
    }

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

    fun backUpNow() {
        if (_uiState.value.backingUp) return
        _uiState.update { it.copy(backingUp = true) }
        viewModelScope.launch {
            try {
                runner.run(automatic = false)
                _uiState.update { it.copy(message = "Backup finished") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(message = backupErrorMessage(e)) }
            } finally {
                _uiState.update { it.copy(backingUp = false) }
            }
            reload()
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
                    container.secretStore, container.backupScheduler::apply,
                )
            }
        }
    }
}
