package com.inventory.app.ui.tools

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.inventory.app.AppContainer
import com.inventory.app.ai.AiException
import com.inventory.app.ai.AiQueryEngine
import com.inventory.app.ai.AiSettings
import com.inventory.app.ai.AiSettingsStore
import com.inventory.app.ai.CloudProvider
import com.inventory.app.ai.LocalModel
import com.inventory.app.ai.LocalQwenProvider
import com.inventory.app.ai.OPENROUTER_KEY
import com.inventory.app.ai.ProviderStatus
import com.inventory.app.backup.SecretStore
import com.inventory.app.model.InventoryRepository
import com.inventory.app.model.ItemQuery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream

data class AiSettingsUiState(
    val loaded: Boolean = false,
    val settings: AiSettings = AiSettings(),
    val providers: List<ProviderStatus> = emptyList(),
    val fieldNames: List<String> = emptyList(),
    val hasKey: Boolean = false,
    val model: LocalModel? = null,
    val importing: Boolean = false,
    val downloading: Boolean = false,
    val message: String? = null,
)

class AiSettingsViewModel(
    private val store: AiSettingsStore,
    private val secrets: SecretStore,
    private val engine: AiQueryEngine,
    private val repository: InventoryRepository,
    private val local: LocalQwenProvider,
    private val downloadNano: suspend () -> Unit,
) : ViewModel() {
    private val _uiState = MutableStateFlow(AiSettingsUiState())
    val uiState: StateFlow<AiSettingsUiState> = _uiState.asStateFlow()

    init { refresh() }

    fun refresh() = guarded("Could not load AI settings") { reload() }

    private suspend fun reload() {
        val settings = store.settings()
        val providers = engine.status()
        val fields = repository.listItems(ItemQuery(limit = Int.MAX_VALUE)).flatMap { it.item.customFields.keys }
            .map { it.trim() }.sorted().distinctBy { it.lowercase() }.sortedWith(String.CASE_INSENSITIVE_ORDER)
        val (hasKey, model) = withContext(Dispatchers.IO) { (secrets.get(OPENROUTER_KEY) != null) to local.model() }
        _uiState.update {
            it.copy(loaded = true, settings = settings, providers = providers, fieldNames = fields, hasKey = hasKey, model = model)
        }
    }

    fun setCloudEnabled(on: Boolean) = change { current ->
        val usesCloud = engine.status().any { it.provider is CloudProvider && it.provider.id == current.providerId }
        current.copy(cloudEnabled = on, providerId = current.providerId.takeIf { on || !usesCloud })
    }

    fun setConfirm(on: Boolean) = change { it.copy(confirmBeforeSend = on) }

    fun setShareable(field: String, on: Boolean) = change {
        val name = field.trim().lowercase()
        it.copy(shareableFields = if (on) it.shareableFields + name else it.shareableFields - name)
    }

    fun setCloudModel(name: String) = change {
        require(name.isNotBlank()) { "Enter a model name" }
        it.copy(cloudModel = name.trim())
    }

    fun saveKey(key: String) = guarded("Could not save the key") {
        require(key.isNotBlank()) { "Enter a key" }
        withContext(Dispatchers.IO) { secrets.put(OPENROUTER_KEY, key.trim()) }
        reload()
    }

    fun removeKey() = guarded("Could not remove the key") {
        withContext(Dispatchers.IO) { secrets.put(OPENROUTER_KEY, null) }
        reload()
    }

    fun importModel(open: () -> InputStream, name: String, sizeBytes: Long?, expectedSha256: String) {
        if (_uiState.value.importing) return
        _uiState.update { it.copy(importing = true) }
        guarded("Could not import the model") {
            try {
                withContext(Dispatchers.IO) { open().use { local.import(it, name, sizeBytes, expectedSha256) } }
                reload()
            } finally {
                _uiState.update { it.copy(importing = false) }
            }
        }
    }

    fun deleteModel() = guarded("Could not delete the model") {
        local.delete()
        reload()
    }

    fun downloadGeminiNano() {
        if (_uiState.value.downloading) return
        _uiState.update { it.copy(downloading = true) }
        guarded("Could not download Gemini Nano") {
            try {
                downloadNano()
                reload()
            } finally {
                _uiState.update { it.copy(downloading = false) }
            }
        }
    }

    fun clearMessage() = _uiState.update { it.copy(message = null) }

    private fun change(change: suspend (AiSettings) -> AiSettings) = guarded("Could not save AI settings") {
        store.update(change)
        reload()
    }

    private fun guarded(fallback: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // These carry text written for the user. Others can hold technical detail.
                val readable = e is AiException || e is IllegalArgumentException || e is IOException
                _uiState.update { it.copy(message = e.message.takeIf { readable } ?: fallback) }
            }
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                AiSettingsViewModel(
                    container.aiSettings, container.secretStore, container.aiEngine, container.repository,
                    container.localModel, container.geminiNano::download,
                )
            }
        }
    }
}
