package com.inventory.app.data

import com.inventory.app.model.SearchField

/** Which fields the search in the app looks at. Browsers keep their own choice. */
class SearchSettingsStore(private val dao: SyncMetaDao) {
    suspend fun load(): Set<SearchField> =
        dao.getValue(KEY).orEmpty().split(',').mapNotNull(SearchField::fromKey).toSet().ifEmpty { SearchField.STANDARD }

    suspend fun save(fields: Set<SearchField>) = dao.put(SyncMetaEntity(KEY, fields.joinToString(",") { it.key }))

    private companion object {
        const val KEY = "search.fields"
    }
}
