package com.inventory.app.ui.tools

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.inventory.app.importer.HomeboxCsvExporter
import com.inventory.app.importer.HomeboxImportCoordinator
import com.inventory.app.model.ConflictMode
import com.inventory.app.model.ImportPreview
import com.inventory.app.model.ImportReport
import com.inventory.app.model.InventoryRepository
import com.inventory.app.model.ItemQuery
import com.inventory.app.model.Label
import com.inventory.app.model.MediaBlobStore
import com.inventory.app.model.StorageStats
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.UUID

sealed interface ImportWizardState {
    data object Idle : ImportWizardState
    data class LoadingPreview(val sourceLabel: String) : ImportWizardState
    data class PreviewReady(
        val sourceLabel: String,
        val preview: ImportPreview,
        val conflictMode: ConflictMode = ConflictMode.SKIP,
    ) : ImportWizardState
    data class Importing(
        val sourceLabel: String,
        val conflictMode: ConflictMode,
    ) : ImportWizardState
    data class Completed(
        val sourceLabel: String,
        val report: ImportReport,
    ) : ImportWizardState
    data class Error(
        val sourceLabel: String?,
        val message: String,
    ) : ImportWizardState
}

data class ToolsUiState(
    val labels: List<Label> = emptyList(),
    val labelsLoading: Boolean = true,
    val labelsError: String? = null,
    val storageStats: StorageStats? = null,
    val storageLoading: Boolean = true,
    val storageError: String? = null,
    val importState: ImportWizardState = ImportWizardState.Idle,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class ToolsViewModel(
    private val repository: InventoryRepository,
    private val blobStore: MediaBlobStore,
    private val importCoordinator: HomeboxImportCoordinator,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) : ViewModel() {
    private val labelsRetryTrigger = MutableStateFlow(0)

    private val _uiState = MutableStateFlow(ToolsUiState())
    val uiState: StateFlow<ToolsUiState> = _uiState.asStateFlow()

    init {
        observeLabels()
        refreshStorageStats()
    }

    private fun observeLabels() {
        viewModelScope.launch {
            labelsRetryTrigger
                .flatMapLatest {
                    repository.observeLabels()
                        .catch { error ->
                            if (error is CancellationException) throw error
                            _uiState.update {
                                it.copy(
                                    labelsLoading = false,
                                    labelsError = error.message ?: "Failed to load labels",
                                )
                            }
                        }
                }
                .collect { labels ->
                    _uiState.update {
                        it.copy(
                            labelsLoading = false,
                            labels = labels,
                            labelsError = null,
                        )
                    }
                }
        }
    }

    fun retryLabels() {
        _uiState.update { it.copy(labelsLoading = true, labelsError = null) }
        labelsRetryTrigger.update { it + 1 }
    }

    suspend fun ensureAssetIds(prefix: String = ""): Result<Int> = withContext(ioDispatcher) {
        runCatching { repository.ensureAssetIds(prefix) }
    }

    suspend fun ensurePrimaryPhotos(): Result<Int> = withContext(ioDispatcher) {
        runCatching { repository.ensurePrimaryPhotos() }
    }

    fun refreshStorageStats() {
        _uiState.update { it.copy(storageLoading = true, storageError = null) }
        viewModelScope.launch {
            try {
                val stats = withContext(ioDispatcher) {
                    val mediaBytes = blobStore.totalMediaBytes()
                    val availableBytes = blobStore.availableStorageBytes()
                    repository.getStorageStats(
                        mediaBytes = mediaBytes,
                        availableStorageBytes = availableBytes,
                    )
                }
                _uiState.update {
                    it.copy(
                        storageLoading = false,
                        storageStats = stats,
                        storageError = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        storageLoading = false,
                        storageError = e.message ?: "Failed to load storage stats",
                    )
                }
            }
        }
    }

    suspend fun createLabel(
        name: String,
        colorHex: String,
        description: String = "",
    ): Result<Label> {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Label name is required"))
        }
        val normalizedHex = normalizeHexColor(colorHex)
            ?: return Result.failure(IllegalArgumentException("Enter a valid hex color (#RGB or #RRGGBB)"))
        return try {
            val now = clock()
            val saved = repository.upsertLabel(
                Label(
                    id = idGenerator(),
                    name = trimmed,
                    colorHex = normalizedHex,
                    description = description.trim(),
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            _uiState.update { it.copy(errorMessage = null, statusMessage = "Created ${saved.name}") }
            refreshStorageStats()
            Result.success(saved)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _uiState.update { it.copy(errorMessage = e.message ?: "Failed to create label") }
            Result.failure(e)
        }
    }

    suspend fun updateLabel(
        id: String,
        name: String,
        colorHex: String,
        description: String = "",
    ): Result<Label> {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Label name is required"))
        }
        val normalizedHex = normalizeHexColor(colorHex)
            ?: return Result.failure(IllegalArgumentException("Enter a valid hex color (#RGB or #RRGGBB)"))
        return try {
            val existing = repository.getLabel(id)
                ?: return Result.failure(IllegalArgumentException("Label not found"))
            val saved = repository.upsertLabel(
                existing.copy(
                    name = trimmed,
                    colorHex = normalizedHex,
                    description = description.trim(),
                    updatedAt = clock(),
                ),
            )
            _uiState.update { it.copy(errorMessage = null, statusMessage = "Updated ${saved.name}") }
            Result.success(saved)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _uiState.update { it.copy(errorMessage = e.message ?: "Failed to update label") }
            Result.failure(e)
        }
    }

    suspend fun deleteLabel(labelId: String): Result<Unit> = try {
        repository.deleteLabel(labelId)
        _uiState.update { it.copy(errorMessage = null, statusMessage = "Deleted label") }
        refreshStorageStats()
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        _uiState.update { it.copy(errorMessage = e.message ?: "Failed to delete label") }
        Result.failure(e)
    }

    fun previewCsv(sourceLabel: String, openStream: () -> InputStream): Job? =
        runPreview(sourceLabel) {
            openStream().use { stream -> importCoordinator.previewCsv(stream) }
        }

    fun previewZip(sourceLabel: String, openStream: () -> InputStream): Job? =
        runPreview(sourceLabel) {
            openStream().use { stream -> importCoordinator.previewZip(stream) }
        }

    fun previewDirectory(
        sourceLabel: String,
        loadDirectory: suspend () -> File,
        cleanupDir: File? = null,
    ): Job? = runPreview(sourceLabel) {
        try {
            val dir = loadDirectory()
            importCoordinator.previewDirectory(dir)
        } finally {
            cleanupDir?.deleteRecursively()
        }
    }

    private fun runPreview(sourceLabel: String, block: suspend () -> ImportPreview): Job? {
        val current = _uiState.value.importState
        if (current is ImportWizardState.LoadingPreview || current is ImportWizardState.Importing) return null
        _uiState.update {
            it.copy(
                importState = ImportWizardState.LoadingPreview(sourceLabel),
                errorMessage = null,
            )
        }
        return viewModelScope.launch {
            try {
                val preview = withContext(ioDispatcher) { block() }
                _uiState.update {
                    it.copy(
                        importState = ImportWizardState.PreviewReady(
                            sourceLabel = sourceLabel,
                            preview = preview,
                            conflictMode = ConflictMode.SKIP,
                        ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        importState = ImportWizardState.Error(
                            sourceLabel = sourceLabel,
                            message = e.message ?: "Failed to analyze import file",
                        ),
                    )
                }
            }
        }
    }

    fun setConflictMode(mode: ConflictMode) {
        _uiState.update { state ->
            val current = state.importState
            if (current is ImportWizardState.PreviewReady) {
                state.copy(importState = current.copy(conflictMode = mode))
            } else {
                state
            }
        }
    }

    fun commitImport(): Job? {
        val current = _uiState.value.importState as? ImportWizardState.PreviewReady ?: return null
        _uiState.update {
            it.copy(
                importState = ImportWizardState.Importing(
                    sourceLabel = current.sourceLabel,
                    conflictMode = current.conflictMode,
                ),
                errorMessage = null,
            )
        }
        return viewModelScope.launch {
            try {
                val report = withContext(ioDispatcher) {
                    importCoordinator.commit(current.preview.importToken, current.conflictMode)
                }
                _uiState.update {
                    it.copy(
                        importState = ImportWizardState.Completed(
                            sourceLabel = current.sourceLabel,
                            report = report,
                        ),
                    )
                }
                refreshStorageStats()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        importState = ImportWizardState.Error(
                            sourceLabel = current.sourceLabel,
                            message = e.message ?: "Import failed",
                        ),
                    )
                }
            }
        }
    }

    fun resetImport() {
        val current = _uiState.value.importState
        if (current is ImportWizardState.Importing) return
        if (current is ImportWizardState.PreviewReady) {
            val token = current.preview.importToken
            viewModelScope.launch(ioDispatcher) {
                try {
                    importCoordinator.discard(token)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Best-effort cleanup; TTL sweep handles leftovers.
                }
            }
        }
        _uiState.update { it.copy(importState = ImportWizardState.Idle, errorMessage = null) }
    }

    fun setImportError(sourceLabel: String?, message: String) {
        _uiState.update {
            it.copy(importState = ImportWizardState.Error(sourceLabel = sourceLabel, message = message))
        }
    }

    suspend fun exportHomeboxCsv(outputStream: OutputStream): Result<Int> = withContext(ioDispatcher) {
        try {
            val allItems = mutableListOf<com.inventory.app.model.ItemDetail>()
            var offset = 0
            val pageSize = 500
            while (true) {
                val page = repository.listItems(ItemQuery(archived = null, limit = pageSize, offset = offset))
                allItems.addAll(page)
                if (page.size < pageSize) break
                offset += page.size
            }
            val locations = repository.listLocations()
            HomeboxCsvExporter().export(allItems, locations, outputStream)
            Result.success(allItems.size)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun dismissStatus() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    companion object {
        val PRESET_LABEL_COLORS: List<String> = listOf(
            "#0F6B6E",
            "#1E88E5",
            "#3949AB",
            "#8E24AA",
            "#D81B60",
            "#E53935",
            "#FB8C00",
            "#43A047",
            "#6D4C41",
            "#546E7A",
        )

        private val SHORT_HEX_REGEX = Regex("^#([0-9a-fA-F]{3})$")
        private val FULL_HEX_REGEX = Regex("^#([0-9a-fA-F]{6})$")

        internal fun normalizeHexColor(raw: String): String? {
            val trimmed = raw.trim()
            FULL_HEX_REGEX.matchEntire(trimmed)?.let {
                return "#${it.groupValues[1].uppercase(Locale.US)}"
            }
            SHORT_HEX_REGEX.matchEntire(trimmed)?.let { match ->
                val digits = match.groupValues[1].uppercase(Locale.US)
                return "#${digits[0]}${digits[0]}${digits[1]}${digits[1]}${digits[2]}${digits[2]}"
            }
            return null
        }

        fun factory(
            repository: InventoryRepository,
            blobStore: MediaBlobStore,
            importCoordinator: HomeboxImportCoordinator,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = ToolsViewModel(
                repository = repository,
                blobStore = blobStore,
                importCoordinator = importCoordinator,
            ) as T
        }
    }
}
