package com.inventory.app.ui.ask

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.inventory.app.AppContainer
import com.inventory.app.ai.AiException
import com.inventory.app.ai.AiPrompt
import com.inventory.app.ai.AiQueryEngine
import com.inventory.app.ai.AiSettingsStore
import com.inventory.app.ai.AiTurn
import com.inventory.app.ai.ItemContext
import com.inventory.app.ai.OnDeviceProvider
import com.inventory.app.ai.PreparedQuery
import com.inventory.app.ai.ProviderStatus
import com.inventory.app.ai.SentTurn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class Exchange(
    val question: String,
    val answer: String = "",
    val citations: List<ItemContext> = emptyList(),
    val prompt: AiPrompt? = null,
    val providerName: String = "",
    val onDevice: Boolean = true,
    val done: Boolean = false,
    val sent: SentTurn? = null,
    val error: String? = null,
) {
    /** Neither finished nor failed. Once nothing runs any more, that means the user stopped it. */
    val interrupted: Boolean get() = !done && error == null
}

data class AskUiState(
    val exchanges: List<Exchange> = emptyList(),
    val busy: Boolean = false,
    /** A cloud question that waits for the user to approve its text. */
    val confirm: PreparedQuery? = null,
    val providers: List<ProviderStatus> = emptyList(),
)

/** The conversation lives only here, in memory. */
class AskViewModel(private val engine: AiQueryEngine, private val settings: AiSettingsStore) : ViewModel() {
    private val _uiState = MutableStateFlow(AskUiState())
    val uiState: StateFlow<AskUiState> = _uiState.asStateFlow()
    private var job: Job? = null
    private var saving: Job? = null

    init { refresh() }

    fun refresh() {
        viewModelScope.launch {
            val status = engine.status()
            _uiState.update { it.copy(providers = status) }
        }
    }

    fun selectProvider(id: String) {
        saving = viewModelScope.launch {
            settings.update { it.copy(providerId = id) }
            refresh()
        }
    }

    fun ask(question: String) {
        if (_uiState.value.busy || question.isBlank()) return
        val history = _uiState.value.exchanges.filter { it.done }.map { AiTurn(it.question, it.answer, it.sent) }
        _uiState.update { it.copy(exchanges = it.exchanges + Exchange(question.trim()), busy = true) }
        launchAnswer {
            saving?.join() // Otherwise the question could still go to the provider chosen before.
            val query = engine.prepare(question, history)
            updateLast {
                it.copy(prompt = query.prompt, providerName = query.provider.displayName, onDevice = query.provider is OnDeviceProvider)
            }
            if (query.needsConfirmation) _uiState.update { it.copy(confirm = query) } else answer(query)
        }
    }

    fun confirmSend() {
        val query = _uiState.value.confirm ?: return
        _uiState.update { it.copy(confirm = null) }
        launchAnswer { answer(query) }
    }

    fun cancelSend() {
        if (_uiState.value.confirm == null) return
        _uiState.update { it.copy(confirm = null, busy = false, exchanges = it.exchanges.dropLast(1)) }
    }

    fun stop() {
        job?.cancel()
    }

    fun clear() {
        if (_uiState.value.busy) return
        _uiState.update { it.copy(exchanges = emptyList()) }
    }

    private suspend fun answer(query: PreparedQuery) = engine.run(query).collect { answer ->
        updateLast { it.copy(answer = answer.text, citations = answer.citations, done = answer.done, sent = answer.sent) }
    }

    private fun launchAnswer(block: suspend () -> Unit) {
        job = viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = if (e is AiException || e is IllegalArgumentException) e.message else null
                updateLast { it.copy(error = message ?: "Something went wrong. Try again.") }
            } finally {
                _uiState.update { it.copy(busy = it.confirm != null) }
            }
        }
    }

    private fun updateLast(change: (Exchange) -> Exchange) =
        _uiState.update { it.copy(exchanges = it.exchanges.dropLast(1) + change(it.exchanges.last())) }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { AskViewModel(container.aiEngine, container.aiSettings) }
        }
    }
}
