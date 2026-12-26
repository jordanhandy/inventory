package com.inventory.app.ui.items

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.inventory.app.data.CurrencySettingsStore
import com.inventory.app.data.SearchSettingsStore
import com.inventory.app.media.sniffMimeType
import com.inventory.app.model.Attachment
import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.BulkFieldUpdate
import com.inventory.app.model.BulkItemAction
import com.inventory.app.model.InventoryRepository
import com.inventory.app.model.Item
import com.inventory.app.model.ItemDetail
import com.inventory.app.model.ItemQuery
import com.inventory.app.model.Label
import com.inventory.app.model.Location
import com.inventory.app.model.MediaBlobStore
import com.inventory.app.model.SearchField
import com.inventory.app.model.ThumbnailGenerator
import com.inventory.app.model.formatMoney
import com.inventory.app.ui.common.ItemGrouping
import com.inventory.app.ui.common.ItemSort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.Serializable
import java.util.concurrent.atomic.AtomicInteger
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale
import java.util.UUID

data class ItemsUiState(
    val isLoading: Boolean = true,
    val items: List<ItemDetail> = emptyList(),
    val locations: List<Location> = emptyList(),
    val labels: List<Label> = emptyList(),
    val searchQuery: String = "",
    val searchFields: Set<SearchField> = SearchField.STANDARD,
    val selectedLocationId: String? = null,
    val selectedLabelId: String? = null,
    val showArchived: Boolean = false,
    val sort: ItemSort = ItemSort.NAME_ASC,
    val grouping: ItemGrouping = ItemGrouping.LOCATION,
    val defaultCurrency: String = CurrencySettingsStore.DEFAULT_CURRENCY,
    /** Selection was started with the Select button, so it stays on without a selected item. */
    val selecting: Boolean = false,
    val selectedItemIds: Set<String> = emptySet(),
    val isApplyingBulkAction: Boolean = false,
    val isImportingMedia: Boolean = false,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
) {
    val isSelectionMode: Boolean get() = selecting || selectedItemIds.isNotEmpty()
    val hasActiveFilters: Boolean
        get() = searchQuery.isNotBlank() || selectedLocationId != null || selectedLabelId != null || showArchived
}

data class ItemDraft(
    val id: String? = null,
    val name: String = "",
    val description: String = "",
    val locationId: String? = null,
    val labelIds: List<String> = emptyList(),
    val assetId: String = "",
    val quantityText: String = "1",
    val manufacturer: String = "",
    val modelNumber: String = "",
    val serialNumber: String = "",
    val purchasePriceText: String = "",
    val currency: String = "USD",
    val purchaseFrom: String = "",
    val purchaseDate: String = "",
    val warrantyExpiresAt: String = "",
    val notes: String = "",
    val customFields: List<Pair<String, String>> = emptyList(),
    val archived: Boolean = false,
) : Serializable {
    /** For adding several things from one place in a row. */
    fun next(id: String) = ItemDraft(id = id, locationId = locationId, labelIds = labelIds, currency = currency)
}

/** A file chosen before its item exists. Serializable, so that it survives when Android recreates the screen. */
data class PendingFile(val uri: String, val name: String, val mimeType: String, val sizeBytes: Long?) : Serializable

sealed interface NewItemResult {
    /** [failed] files are not attached. */
    data class Saved(val item: Item, val failed: List<PendingFile>) : NewItemResult
    data class NotSaved(val reason: ItemSaveResult) : NewItemResult
}

data class ItemValidationErrors(
    val nameError: String? = null,
    val quantityError: String? = null,
    val priceError: String? = null,
    val currencyError: String? = null,
    val customFieldsError: String? = null,
) {
    val hasErrors: Boolean
        get() = nameError != null ||
            quantityError != null ||
            priceError != null ||
            currencyError != null ||
            customFieldsError != null

    /** The sections of the editor that hold a field with an error. */
    val sections: Set<EditorSection>
        get() = setOfNotNull(
            EditorSection.PURCHASE.takeIf { priceError != null || currencyError != null },
            EditorSection.NOTES.takeIf { customFieldsError != null },
        )
}

/** The parts of the editor that open and close, in the order in which they are shown. */
enum class EditorSection(val title: String) {
    DESCRIPTION("Description and labels"),
    MAKER("Manufacturer, model number, serial number"),
    PURCHASE("Purchase and warranty"),
    NOTES("Notes and custom fields"),
}

sealed interface ItemSaveResult {
    data class Saved(val item: Item) : ItemSaveResult
    data class Invalid(val errors: ItemValidationErrors) : ItemSaveResult
    data class Error(val message: String) : ItemSaveResult
}

private data class ItemsFilter(
    val searchQuery: String = "",
    val searchFields: Set<SearchField> = SearchField.STANDARD,
    val locationId: String? = null,
    val labelId: String? = null,
    val showArchived: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
class ItemsViewModel(
    private val repository: InventoryRepository,
    val blobStore: MediaBlobStore,
    private val thumbnailGenerator: ThumbnailGenerator,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
    private val loadSearchFields: suspend () -> Set<SearchField> = { SearchField.STANDARD },
    private val saveSearchFields: suspend (Set<SearchField>) -> Unit = {},
    private val currencySettings: CurrencySettingsStore? = null,
) : ViewModel() {
    private val filterFlow = MutableStateFlow(ItemsFilter())
    private val retryTrigger = MutableStateFlow(0)
    private val activeImports = AtomicInteger(0)

    private val _uiState = MutableStateFlow(ItemsUiState())
    val uiState: StateFlow<ItemsUiState> = _uiState.asStateFlow()

    init {
        observeInventory()
        viewModelScope.launch { showSearchFields(loadSearchFields()) }
        if (currencySettings != null) {
            viewModelScope.launch { currencySettings.load() }
            viewModelScope.launch {
                currencySettings.defaultCurrency.collect { code ->
                    _uiState.update { it.copy(defaultCurrency = code) }
                }
            }
        }
    }

    private fun showSearchFields(fields: Set<SearchField>) {
        filterFlow.update { it.copy(searchFields = fields) }
        _uiState.update { it.copy(searchFields = fields) }
    }

    private fun observeInventory() {
        viewModelScope.launch {
            combine(filterFlow, retryTrigger) { filter, _ -> filter }
                .flatMapLatest { filter ->
                    val query = ItemQuery(
                        searchQuery = filter.searchQuery.trim(),
                        searchFields = filter.searchFields,
                        locationId = filter.locationId,
                        labelId = filter.labelId,
                        archived = if (filter.showArchived) null else false,
                        // ponytail: cap list query at 500 rows for Phase 1; add paging if inventories exceed this.
                        limit = LIST_LIMIT,
                    )
                    combine(
                        repository.observeItems(query),
                        repository.observeLocations(),
                        repository.observeLabels(),
                    ) { items, locations, labels ->
                        Triple(items, locations, labels)
                    }.catch { error ->
                        if (error is CancellationException) throw error
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                errorMessage = error.message ?: "Failed to load items",
                            )
                        }
                    }
                }
                .collect { (items, locations, labels) ->
                    val visibleIds = items.map { it.item.id }.toSet()
                    _uiState.update { state ->
                        state.copy(
                            isLoading = false,
                            items = items,
                            locations = locations,
                            labels = labels,
                            selectedItemIds = state.selectedItemIds.intersect(visibleIds),
                            errorMessage = null,
                        )
                    }
                }
        }
    }

    fun observeItemDetail(itemId: String): Flow<ItemDetail?> =
        repository.observeItemDetail(itemId)

    suspend fun loadItemDraft(itemId: String): ItemDraft? {
        val detail = repository.getItemDetail(itemId) ?: return null
        val item = detail.item
        return ItemDraft(
            id = item.id,
            name = item.name,
            description = item.description,
            locationId = item.locationId,
            labelIds = detail.labels.map { it.id },
            assetId = item.assetId.orEmpty(),
            quantityText = item.quantity.toString(),
            manufacturer = item.manufacturer,
            modelNumber = item.modelNumber,
            serialNumber = item.serialNumber,
            purchasePriceText = formatPriceForEditor(item.purchasePriceCents),
            currency = item.currency,
            purchaseFrom = item.purchaseFrom,
            purchaseDate = item.purchaseDate.orEmpty(),
            warrantyExpiresAt = item.warrantyExpiresAt.orEmpty(),
            notes = item.notes,
            customFields = item.customFields.entries.map { it.key to it.value },
            archived = item.archived,
        )
    }

    fun onSearchQueryChange(query: String) {
        filterFlow.update { it.copy(searchQuery = query) }
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun onSearchFieldsChange(fields: Set<SearchField>) {
        showSearchFields(fields)
        viewModelScope.launch { saveSearchFields(fields) }
    }

    fun onLocationFilterChange(locationId: String?) {
        filterFlow.update { it.copy(locationId = locationId) }
        _uiState.update { it.copy(selectedLocationId = locationId) }
    }

    fun onLabelFilterChange(labelId: String?) {
        filterFlow.update { it.copy(labelId = labelId) }
        _uiState.update { it.copy(selectedLabelId = labelId) }
    }

    fun onShowArchivedChange(showArchived: Boolean) {
        filterFlow.update { it.copy(showArchived = showArchived) }
        _uiState.update { it.copy(showArchived = showArchived) }
    }

    fun onSortChange(sort: ItemSort) {
        _uiState.update { it.copy(sort = sort) }
    }

    fun onGroupingChange(grouping: ItemGrouping) {
        _uiState.update { it.copy(grouping = grouping) }
    }

    fun clearFilters() {
        filterFlow.update { ItemsFilter(searchFields = it.searchFields) }
        _uiState.update {
            it.copy(
                searchQuery = "",
                selectedLocationId = null,
                selectedLabelId = null,
                showArchived = false,
            )
        }
    }

    fun toggleItemSelection(itemId: String) {
        _uiState.update { state ->
            val next = if (itemId in state.selectedItemIds) {
                state.selectedItemIds - itemId
            } else {
                state.selectedItemIds + itemId
            }
            state.copy(selectedItemIds = next)
        }
    }

    fun startSelection() {
        _uiState.update { it.copy(selecting = true) }
    }

    fun selectAllVisible() {
        _uiState.update { state ->
            state.copy(selectedItemIds = state.items.map { it.item.id }.toSet())
        }
    }

    fun clearSelection() {
        _uiState.update { it.copy(selecting = false, selectedItemIds = emptySet()) }
    }

    fun bulkMoveLocation(locationId: String?) =
        runBulkAction(BulkItemAction.MoveLocation(locationId), "Moved")

    fun bulkAddLabel(labelId: String) =
        runBulkAction(BulkItemAction.AddLabel(labelId), "Added label to")

    fun bulkRemoveLabel(labelId: String) =
        runBulkAction(BulkItemAction.RemoveLabel(labelId), "Removed label from")

    fun bulkSetArchived(archived: Boolean) =
        runBulkAction(
            BulkItemAction.SetArchived(archived),
            if (archived) "Archived" else "Restored",
        )

    fun bulkUpdateFields(action: BulkItemAction.UpdateFields) =
        runBulkAction(action, "Updated")

    fun bulkAssignAssetIds(prefix: String = "", overwrite: Boolean = false) =
        runBulkAction(BulkItemAction.AssignAssetIds(prefix = prefix, overwrite = overwrite), "Assigned Asset IDs to")

    fun bulkClearAssetIds() =
        runBulkAction(BulkItemAction.ClearAssetIds, "Cleared Asset IDs from")

    fun bulkDelete() =
        runBulkAction(BulkItemAction.Delete, "Deleted")

    private fun runBulkAction(action: BulkItemAction, verb: String) {
        val ids = _uiState.value.selectedItemIds.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isApplyingBulkAction = true, errorMessage = null) }
            try {
                val count = repository.applyBulkAction(ids, action)
                _uiState.update {
                    it.copy(
                        selecting = false,
                        selectedItemIds = emptySet(),
                        isApplyingBulkAction = false,
                        statusMessage = "$verb $count ${if (count == 1) "item" else "items"}",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isApplyingBulkAction = false,
                        statusMessage = e.message ?: "Bulk action failed",
                    )
                }
            }
        }
    }

    suspend fun saveItem(draft: ItemDraft): ItemSaveResult {
        val errors = validateItemDraft(draft)
        if (errors.hasErrors) return ItemSaveResult.Invalid(errors)

        val quantity = draft.quantityText.trim().toInt()
        val priceCents = parsePriceToCents(draft.purchasePriceText)
        val currency = draft.currency.trim().uppercase(Locale.ROOT).ifBlank { "USD" }
        val customFields = LinkedHashMap<String, String>()
        for ((rawKey, rawValue) in draft.customFields) {
            val key = rawKey.trim()
            if (key.isNotEmpty()) {
                customFields[key] = rawValue.trim()
            }
        }

        return try {
            val existing = draft.id?.let { repository.getItem(it) }
            val now = clock()
            val item = Item(
                id = existing?.id ?: draft.id ?: idGenerator(),
                locationId = draft.locationId,
                assetId = draft.assetId.trim().ifBlank { null },
                name = draft.name.trim(),
                description = draft.description.trim(),
                quantity = quantity,
                manufacturer = draft.manufacturer.trim(),
                modelNumber = draft.modelNumber.trim(),
                serialNumber = draft.serialNumber.trim(),
                purchasePriceCents = priceCents,
                currency = currency,
                purchaseFrom = draft.purchaseFrom.trim(),
                purchaseDate = draft.purchaseDate.trim().ifBlank { null },
                warrantyExpiresAt = draft.warrantyExpiresAt.trim().ifBlank { null },
                notes = draft.notes.trim(),
                customFields = customFields,
                archived = draft.archived,
                homeboxId = existing?.homeboxId,
                createdAt = existing?.createdAt ?: now,
                updatedAt = now,
                deletedAt = existing?.deletedAt,
                syncVersion = existing?.syncVersion ?: 0L,
            )
            val saved = repository.upsertItem(item, labelIds = draft.labelIds.distinct())
            ItemSaveResult.Saved(saved)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ItemSaveResult.Error(e.message ?: "Failed to save item")
        }
    }

    /** The draft must have an ID, so that saving again after a failed file updates the same item. */
    suspend fun saveNewItem(draft: ItemDraft, files: List<PendingFile>, open: (PendingFile) -> InputStream?): NewItemResult =
        // In the view model's scope, so that leaving the screen does not cut the files off.
        viewModelScope.async {
            requireNotNull(draft.id)
            when (val saved = saveItem(draft)) {
                is ItemSaveResult.Saved -> NewItemResult.Saved(
                    saved.item,
                    files.filter { file ->
                        addAttachmentFromStream(saved.item.id, file.name, file.mimeType, file.sizeBytes) { open(file) }.isFailure
                    },
                )
                else -> NewItemResult.NotSaved(saved)
            }
        }.await()

    suspend fun deleteItem(itemId: String): Result<Unit> = try {
        repository.deleteItem(itemId)
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    suspend fun createLabel(name: String, colorHex: String = "#455A64"): Result<Label> {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Label name is required"))
        }
        return try {
            val now = clock()
            val created = repository.upsertLabel(
                Label(
                    id = idGenerator(),
                    name = trimmed,
                    colorHex = colorHex,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            Result.success(created)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun importCapturedFile(
        itemId: String,
        file: File,
        mimeType: String,
        displayName: String = file.name,
    ): Job = viewModelScope.launch {
        beginMediaImport()
        try {
            val result = addAttachmentFromStream(
                itemId = itemId,
                originalFilename = displayName,
                mimeType = mimeType,
                expectedSizeBytes = withContext(ioDispatcher) { file.length().takeIf { it >= 0L } },
                openInputStream = { if (file.isFile) file.inputStream() else null },
            )
            _uiState.update { state ->
                state.copy(
                    statusMessage = result.fold(
                        onSuccess = { "Added ${it.originalFilename}" },
                        onFailure = { it.message ?: "Failed to attach media" },
                    ),
                )
            }
        } finally {
            withContext(ioDispatcher) {
                if (file.exists()) {
                    file.delete()
                }
            }
            endMediaImport()
        }
    }

    fun importMediaStream(
        itemId: String,
        originalFilename: String,
        mimeType: String,
        expectedSizeBytes: Long? = null,
        openInputStream: () -> InputStream?,
    ): Job = viewModelScope.launch {
        beginMediaImport()
        try {
            val result = addAttachmentFromStream(
                itemId = itemId,
                originalFilename = originalFilename,
                mimeType = mimeType,
                expectedSizeBytes = expectedSizeBytes,
                openInputStream = openInputStream,
            )
            _uiState.update { state ->
                state.copy(
                    statusMessage = result.fold(
                        onSuccess = { "Added ${it.originalFilename}" },
                        onFailure = { it.message ?: "Failed to attach media" },
                    ),
                )
            }
        } finally {
            endMediaImport()
        }
    }

    private fun beginMediaImport() {
        activeImports.incrementAndGet()
        _uiState.update { it.copy(isImportingMedia = true) }
    }

    private fun endMediaImport() {
        val remaining = activeImports.decrementAndGet().coerceAtLeast(0)
        _uiState.update { it.copy(isImportingMedia = remaining > 0) }
    }

    suspend fun addAttachmentFromStream(
        itemId: String,
        originalFilename: String,
        mimeType: String,
        expectedSizeBytes: Long? = null,
        openInputStream: () -> InputStream?,
    ): Result<Attachment> = withContext(ioDispatcher) {
        try {
            val stream = openInputStream()
                ?: return@withContext Result.failure(IllegalStateException("Unable to read selected file"))
            val storedBlob = stream.use { input ->
                blobStore.put(input, expectedSizeBytes = expectedSizeBytes)
            }
            val normalizedMime = sniffMimeType(storedBlob.file) ?: mimeType.trim().ifBlank { "application/octet-stream" }
            val kind = AttachmentKind.fromMimeType(normalizedMime)
            val metadata = try {
                thumbnailGenerator.generate(
                    sourceFile = storedBlob.file,
                    thumbOutputFile = blobStore.thumbFileFor(storedBlob.sha256),
                    kind = kind,
                    mimeType = normalizedMime,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }

            val existing = repository.listAttachmentsForItem(itemId)
            val shouldBePrimary = kind == AttachmentKind.PHOTO && existing.none { it.kind == AttachmentKind.PHOTO }
            val now = clock()
            val saved = repository.upsertAttachment(
                Attachment(
                    id = idGenerator(),
                    itemId = itemId,
                    sha256 = storedBlob.sha256,
                    originalFilename = originalFilename.trim().ifBlank { storedBlob.file.name },
                    mimeType = normalizedMime,
                    sizeBytes = storedBlob.sizeBytes,
                    kind = kind,
                    isPrimary = shouldBePrimary,
                    width = metadata?.width,
                    height = metadata?.height,
                    durationMs = metadata?.durationMs,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            Result.success(saved)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun setPrimaryAttachment(itemId: String, attachmentId: String): Result<Unit> = try {
        repository.setPrimaryAttachment(itemId, attachmentId)
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    suspend fun deleteAttachment(attachmentId: String): Result<Unit> = try {
        repository.deleteAttachment(attachmentId)
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun dismissStatus() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    fun retry() {
        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        retryTrigger.update { it + 1 }
    }

    companion object {
        private const val LIST_LIMIT = 500
        private val PRICE_REGEX = Regex("^\\d+(\\.\\d{1,2})?$")
        private val CURRENCY_REGEX = Regex("^[A-Za-z]{3}$")

        fun validateItemDraft(draft: ItemDraft): ItemValidationErrors {
            val nameError = if (draft.name.isBlank()) "Item name is required" else null

            val quantityText = draft.quantityText.trim()
            val quantityError = when {
                quantityText.isEmpty() -> "Quantity is required"
                quantityText.toIntOrNull() == null -> "Enter a whole number"
                quantityText.toInt() < 0 -> "Quantity cannot be negative"
                else -> null
            }

            val priceText = draft.purchasePriceText.trim()
            val priceError = when {
                priceText.isEmpty() -> null
                !PRICE_REGEX.matches(priceText) -> "Enter a valid amount (e.g. 24.99)"
                else -> try {
                    parsePriceToCents(priceText)
                    null
                } catch (_: ArithmeticException) {
                    "Amount is too large"
                }
            }

            val currencyText = draft.currency.trim()
            val currencyError = if (currencyText.isNotEmpty() && !CURRENCY_REGEX.matches(currencyText)) {
                "Use a 3-letter currency code (e.g. USD)"
            } else {
                null
            }

            val seenKeys = HashSet<String>()
            var customFieldsError: String? = null
            for ((rawKey, rawValue) in draft.customFields) {
                val key = rawKey.trim()
                val value = rawValue.trim()
                if (key.isEmpty() && value.isNotEmpty()) {
                    customFieldsError = "Custom field key cannot be blank"
                    break
                }
                if (key.isNotEmpty() && !seenKeys.add(key.lowercase(Locale.ROOT))) {
                    customFieldsError = "Duplicate custom field key: $key"
                    break
                }
            }

            return ItemValidationErrors(
                nameError = nameError,
                quantityError = quantityError,
                priceError = priceError,
                currencyError = currencyError,
                customFieldsError = customFieldsError,
            )
        }

        fun parsePriceToCents(raw: String): Long? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            return BigDecimal(trimmed)
                .movePointRight(2)
                .setScale(0, RoundingMode.UNNECESSARY)
                .longValueExact()
        }

        fun formatPriceForEditor(cents: Long?): String {
            if (cents == null) return ""
            return BigDecimal.valueOf(cents, 2).stripTrailingZeros().let {
                if (it.scale() < 0) it.setScale(0) else it
            }.toPlainString()
        }

        fun formatCurrency(cents: Long, currencyCode: String): String =
            formatMoney(cents, currencyCode)

        fun factory(
            repository: InventoryRepository,
            blobStore: MediaBlobStore,
            thumbnailGenerator: ThumbnailGenerator,
            searchSettings: SearchSettingsStore,
            currencySettings: CurrencySettingsStore? = null,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                ItemsViewModel(
                    repository = repository,
                    blobStore = blobStore,
                    thumbnailGenerator = thumbnailGenerator,
                    loadSearchFields = searchSettings::load,
                    saveSearchFields = searchSettings::save,
                    currencySettings = currencySettings,
                ) as T
        }
    }
}
