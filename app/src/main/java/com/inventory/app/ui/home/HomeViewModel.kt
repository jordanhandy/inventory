package com.inventory.app.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.inventory.app.data.CurrencySettingsStore
import com.inventory.app.model.InventoryReport
import com.inventory.app.model.InventoryRepository
import com.inventory.app.model.ItemQuery
import com.inventory.app.model.buildInventoryReport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

data class HomeUiState(
    val isLoading: Boolean = true,
    val report: InventoryReport? = null,
    val errorMessage: String? = null,
)

class HomeViewModel(
    private val repository: InventoryRepository,
    private val currencySettings: CurrencySettingsStore,
) : ViewModel() {
    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch { currencySettings.load() }
        viewModelScope.launch {
            combine(
                repository.observeItems(ItemQuery(archived = null, limit = REPORT_ITEM_LIMIT)),
                repository.observeLocations(),
                repository.observeLabels(),
                currencySettings.defaultCurrency,
            ) { items, locations, labels, defaultCurrency ->
                buildInventoryReport(
                    items = items,
                    locations = locations,
                    labels = labels,
                    defaultCurrency = defaultCurrency,
                )
            }.catch { error ->
                if (error is CancellationException) throw error
                _uiState.value = HomeUiState(
                    isLoading = false,
                    errorMessage = error.message ?: "Could not load inventory report",
                )
            }.collect { report ->
                _uiState.value = HomeUiState(isLoading = false, report = report)
            }
        }
    }

    companion object {
        // ponytail: caps reporting scan at 5,000 items in memory; add SQL aggregates if inventories exceed this.
        private const val REPORT_ITEM_LIMIT = 5_000

        fun factory(
            repository: InventoryRepository,
            currencySettings: CurrencySettingsStore,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                HomeViewModel(repository, currencySettings) as T
        }
    }
}
