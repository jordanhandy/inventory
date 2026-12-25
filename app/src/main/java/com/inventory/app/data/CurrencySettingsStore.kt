package com.inventory.app.data

import com.inventory.app.model.normalizeCurrencyCode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Persists the user's preferred default currency in `sync_meta` (defaults to USD). */
class CurrencySettingsStore(private val dao: SyncMetaDao) {
    private val _defaultCurrency = MutableStateFlow(DEFAULT_CURRENCY)
    val defaultCurrency: StateFlow<String> = _defaultCurrency.asStateFlow()

    suspend fun load(): String {
        val stored = normalizeCurrencyCode(dao.getValue(KEY)) ?: DEFAULT_CURRENCY
        _defaultCurrency.value = stored
        return stored
    }

    suspend fun save(code: String): String {
        val normalized = requireNotNull(normalizeCurrencyCode(code)) {
            "Currency must be a 3-letter ISO code"
        }
        dao.put(SyncMetaEntity(KEY, normalized))
        _defaultCurrency.value = normalized
        return normalized
    }

    companion object {
        const val KEY = "settings.default_currency"
        const val DEFAULT_CURRENCY = "USD"
    }
}
