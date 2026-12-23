package com.inventory.app.ui.ask

import android.util.Log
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
import com.inventory.app.ai.ChatDao
import com.inventory.app.ai.ChatLink
import com.inventory.app.ai.ChatThread
import com.inventory.app.ai.ChatTurn
import com.inventory.app.ai.OnDeviceProvider
import com.inventory.app.ai.PreparedQuery
import com.inventory.app.ai.ProviderStatus
import com.inventory.app.ai.SentTurn
import com.inventory.app.ai.chatTitle
import com.inventory.app.ai.numberedCitations
import com.inventory.app.model.InventoryRepository
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class Exchange(
    val question: String,
    val answer: String = "",
    val links: List<ChatLink> = emptyList(),
    /** Not saved, because it holds private values. Null for an answer from an earlier session. */
    val prompt: AiPrompt? = null,
    val providerName: String = "",
    val onDevice: Boolean = true,
    val done: Boolean = false,
    val sent: SentTurn? = null,
    val error: String? = null,
    val notSaved: Boolean = false,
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
    /** Newest first. */
    val threads: List<ChatThread> = emptyList(),
    /** Null until the first answer of a new chat is saved. */
    val threadId: String? = null,
    /** Items and locations in saved links that no longer exist. */
    val missing: Set<String> = emptySet(),
    val message: String? = null,
)

class AskViewModel(
    private val engine: AiQueryEngine,
    private val settings: AiSettingsStore,
    private val chats: ChatDao,
    private val inventory: InventoryRepository,
) : ViewModel() {
    private val _uiState = MutableStateFlow(AskUiState())
    val uiState: StateFlow<AskUiState> = _uiState.asStateFlow()
    private var job: Job? = null
    private var saving: Job? = null
    private val threadsLock = Mutex()

    init {
        refresh()
        change {
            loadThreads() // First, so that the title is there when the chat appears.
            val latest = _uiState.value.threads.firstOrNull()?.id
            // Unless the user has asked something already.
            if (latest != null && _uiState.value.exchanges.isEmpty()) show(latest)
        }
    }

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

    fun newChat() = _uiState.update { if (it.busy) it else it.copy(exchanges = emptyList(), threadId = null, missing = emptySet()) }

    fun openThread(id: String) = change { show(id) }

    fun renameThread(id: String, title: String) = change { if (title.isNotBlank()) chats.rename(id, chatTitle(title)) }

    fun deleteThread(id: String) = change {
        chats.delete(id)
        if (_uiState.value.threadId == id) newChat()
    }

    fun deleteAllThreads() = change {
        chats.deleteAll()
        newChat()
    }

    /** Changes the saved chats, but never while an answer is being written. */
    private fun change(block: suspend () -> Unit) {
        if (_uiState.value.busy) return
        viewModelScope.launch {
            try {
                block()
                loadThreads()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("AskViewModel", "Saved chats are unavailable: ${e.javaClass.simpleName}")
                _uiState.update { it.copy(message = "Could not read or change the saved chats") }
            }
        }
    }

    /** One at a time, so that an older list never replaces a newer one. */
    private suspend fun loadThreads() = threadsLock.withLock {
        val threads = chats.threads()
        _uiState.update { it.copy(threads = threads) }
    }

    private suspend fun show(id: String) {
        val exchanges = chats.turns(id).map {
            Exchange(it.question, it.answer, it.links, providerName = it.providerName, onDevice = it.onDevice, done = true, sent = it.sent)
        }
        val links = exchanges.flatMap { it.links }
        val missing = links.map { it.itemId }.distinct().filter { inventory.getItem(it) == null } +
            links.mapNotNull { it.locationId }.distinct().filter { inventory.getLocation(it) == null }
        _uiState.update { if (it.busy) it else it.copy(exchanges = exchanges, threadId = id, missing = missing.toSet()) }
    }

    fun clearMessage() = _uiState.update { it.copy(message = null) }

    private suspend fun answer(query: PreparedQuery) = engine.run(query).collect { answer ->
        val links = numberedCitations(answer.citations, query.prompt).map { (ref, context) ->
            val place = context.detail.location
            ChatLink(ref, context.detail.item.id, context.detail.item.name, place?.id, place?.name)
        }
        updateLast { it.copy(answer = answer.text, links = links, done = answer.done, sent = answer.sent) }
        if (answer.done) withContext(NonCancellable) { saveLast() } // Stop must not lose a finished answer.
    }

    private suspend fun saveLast() {
        val state = _uiState.value
        val last = state.exchanges.last()
        val id = state.threadId ?: UUID.randomUUID().toString()
        try {
            chats.add(
                ChatTurn(id, last.question, last.answer, last.providerName, last.onDevice, last.sent, last.links, System.currentTimeMillis()),
            )
            _uiState.update { it.copy(threadId = id) }
            loadThreads()
        } catch (e: Exception) {
            Log.w("AskViewModel", "A chat was not saved: ${e.javaClass.simpleName}")
            updateLast { it.copy(notSaved = true) }
        }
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
            initializer { AskViewModel(container.aiEngine, container.aiSettings, container.chats.chatDao(), container.repository) }
        }
    }
}
