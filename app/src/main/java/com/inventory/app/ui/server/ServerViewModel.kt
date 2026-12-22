package com.inventory.app.ui.server

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.inventory.app.model.InventoryRepository
import com.inventory.app.model.ServerSession
import com.inventory.app.server.LanServerService
import com.inventory.app.server.LanServerState
import com.inventory.app.server.PairingPin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

data class ServerUiState(
    val running: Boolean = false,
    val url: String? = null,
    val port: Int = LanServerService.DEFAULT_PORT,
    val pin: String? = null,
    val pinExpiresAt: Long? = null,
    val pinRemainingSeconds: Long = 0L,
    val onWifi: Boolean = false,
    val serverError: String? = null,
    val sessions: List<ServerSession> = emptyList(),
    val errorMessage: String? = null,
    val statusMessage: String? = null,
) {
    val pinExpired: Boolean
        get() = running && pin != null && pinRemainingSeconds <= 0L

    val formattedPinCountdown: String
        get() = ServerViewModel.formatPinCountdown(pinRemainingSeconds)
}

@OptIn(ExperimentalCoroutinesApi::class)
class ServerViewModel(
    private val repository: InventoryRepository,
    private val serverState: StateFlow<LanServerState>,
    private val onStartServer: () -> Unit,
    private val onStopServer: () -> Unit,
    private val onRegeneratePin: () -> PairingPin?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val tickIntervalMs: Long = 1_000L,
) : ViewModel() {
    private val _uiState = MutableStateFlow(ServerUiState())
    val uiState: StateFlow<ServerUiState> = _uiState.asStateFlow()

    init {
        observeServerState()
        observeSessions()
    }

    private fun observeServerState() {
        viewModelScope.launch {
            serverState
                .flatMapLatest { state ->
                    val expiresAt = state.pinExpiresAt
                    if (!state.running || state.pin == null || expiresAt == null) {
                        flowOf(state to 0L)
                    } else {
                        flow {
                            var remaining = remainingSeconds(expiresAt)
                            emit(state to remaining)
                            while (remaining > 0L) {
                                delay(tickIntervalMs)
                                // Bound by both wall clock (handles device sleep) and decrement (deterministic tests).
                                remaining = minOf(remaining - 1L, remainingSeconds(expiresAt))
                                emit(state to remaining)
                            }
                        }
                    }
                }
                .collect { (state, remaining) ->
                    _uiState.update {
                        it.copy(
                            running = state.running,
                            url = state.url,
                            port = state.port,
                            pin = state.pin,
                            pinExpiresAt = state.pinExpiresAt,
                            pinRemainingSeconds = remaining,
                            onWifi = state.onWifi,
                            serverError = state.error,
                        )
                    }
                }
        }
    }

    private fun observeSessions() {
        viewModelScope.launch {
            repository.observeSessions()
                .catch { error ->
                    if (error is CancellationException) throw error
                    _uiState.update {
                        it.copy(errorMessage = error.message ?: "Failed to load paired sessions")
                    }
                }
                .collect { sessions ->
                    _uiState.update { it.copy(sessions = sessions) }
                }
        }
    }

    fun setServerEnabled(enabled: Boolean) {
        if (enabled) {
            onStartServer()
        } else {
            onStopServer()
        }
    }

    fun regeneratePin() {
        val next = onRegeneratePin()
        if (next == null) {
            _uiState.update { it.copy(errorMessage = "Start the server before regenerating the PIN") }
        } else {
            _uiState.update {
                it.copy(
                    errorMessage = null,
                    statusMessage = "Pairing PIN regenerated",
                )
            }
        }
    }

    fun revokeSession(sessionId: String) {
        viewModelScope.launch {
            try {
                repository.revokeSession(sessionId)
                _uiState.update { it.copy(errorMessage = null, statusMessage = "Session revoked") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Failed to revoke session") }
            }
        }
    }

    fun revokeAllSessions() {
        viewModelScope.launch {
            try {
                repository.revokeAllSessions()
                _uiState.update { it.copy(errorMessage = null, statusMessage = "All sessions revoked") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Failed to revoke sessions") }
            }
        }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun dismissStatus() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    private fun remainingSeconds(expiresAtMs: Long): Long {
        val deltaMs = expiresAtMs - clock()
        return if (deltaMs <= 0L) 0L else (deltaMs + 999L) / 1_000L
    }

    companion object {
        fun formatPinCountdown(totalSeconds: Long): String {
            val clamped = totalSeconds.coerceAtLeast(0L)
            val minutes = clamped / 60L
            val seconds = clamped % 60L
            return String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }

        fun factory(
            repository: InventoryRepository,
            serverState: StateFlow<LanServerState>,
            onStartServer: () -> Unit,
            onStopServer: () -> Unit,
            onRegeneratePin: () -> PairingPin?,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = ServerViewModel(
                repository = repository,
                serverState = serverState,
                onStartServer = onStartServer,
                onStopServer = onStopServer,
                onRegeneratePin = onRegeneratePin,
            ) as T
        }
    }
}
