package com.inventory.app.ui.tools

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.inventory.app.AppContainer
import com.inventory.app.sync.SyncEngine
import com.inventory.app.sync.SyncResult
import com.inventory.app.sync.SyncSettings
import com.inventory.app.sync.SyncSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class WebSyncUiState(
    val loaded: Boolean = false,
    val settings: SyncSettings = SyncSettings(),
    val last: SyncResult? = null,
    val running: Boolean = false,
    val message: String? = null,
)

class WebSyncViewModel(
    private val engine: SyncEngine,
    private val store: SyncSettingsStore,
    private val schedule: (SyncSettings) -> Unit,
) : ViewModel() {
    private val _uiState = MutableStateFlow(WebSyncUiState())
    val uiState: StateFlow<WebSyncUiState> = _uiState.asStateFlow()

    init {
        // Background syncs and the LAN page use the same engine.
        viewModelScope.launch {
            engine.running.collect { running ->
                _uiState.update { it.copy(running = running) }
                if (!running) reload()
            }
        }
    }

    fun refresh() = guarded { null }

    fun connect(address: String, token: String) = guarded {
        val health = engine.connect(address, token)
        schedule(store.settings())
        if (health.inventoryId == null) "Connected. The mirror is empty." else "Connected. The mirror holds an inventory."
    }

    fun setWifiOnly(on: Boolean) = guarded {
        val next = store.settings().copy(wifiOnly = on)
        store.save(next)
        schedule(next)
        null
    }

    fun sync(replaceMirror: Boolean = false) = guarded {
        engine.sync(replaceMirror)
        "Sync finished"
    }

    fun stop() = engine.stop()

    fun recover() = guarded {
        engine.recover()
        "Inventory restored from the mirror"
    }

    fun disconnect() = guarded {
        engine.disconnect()
        schedule(SyncSettings())
        "Mirror disconnected"
    }

    fun clearMessage() = _uiState.update { it.copy(message = null) }

    private suspend fun reload() {
        val settings = store.settings()
        val last = store.lastResult()
        _uiState.update { it.copy(loaded = true, settings = settings, last = last) }
    }

    /** Runs [action] and shows the message that it returns. */
    private fun guarded(action: suspend () -> String?) {
        viewModelScope.launch {
            val message = try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.message ?: "Web Sync failed"
            }
            reload()
            if (message != null) _uiState.update { it.copy(message = message) }
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { WebSyncViewModel(container.syncEngine, container.syncSettings, container.webSyncScheduler::apply) }
        }
    }
}
