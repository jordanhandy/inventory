package com.inventory.app.model

import java.text.Normalizer

/** What search can look at. [key] is the name in the LAN API and in saved settings. */
enum class SearchField(val key: String, val label: String) {
    NAME("name", "Name"),
    DESCRIPTION("description", "Description"),
    MANUFACTURER("manufacturer", "Manufacturer"),
    MODEL("modelNumber", "Model"),
    SERIAL("serialNumber", "Serial number"),
    ASSET_ID("assetId", "Asset ID"),
    LOCATION("location", "Location"),
    LABELS("labels", "Labels"),
    NOTES("notes", "Notes"),
    PURCHASED_FROM("purchaseFrom", "Purchased from"),
    CUSTOM_FIELDS("customFields", "Custom fields");

    companion object {
        val STANDARD: Set<SearchField> = entries.toSet() - PURCHASED_FROM - CUSTOM_FIELDS

        fun fromKey(key: String): SearchField? = entries.find { it.key == key }
    }
}

private val WORD = Regex("[\\p{L}\\p{N}]+")
private val MARKS = Regex("\\p{Mn}+")
private const val MAX_TERMS = 16
private const val MAX_TERM_LENGTH = 64

private fun words(text: String): List<String> =
    WORD.findAll(Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(MARKS, "")).map { it.value }.toList()

/**
 * The items that match every word of [query] somewhere in [fields], best first. Equal matches keep their order.
 *
 * The web mirror has the same rules in `web-mirror/src/search.mjs`; `web-mirror/test/search-cases.json` tests both.
 */
// ponytail: scans every item for each search. Fine for tens of thousands; add an index of words beyond that.
fun rankItems(items: List<ItemDetail>, query: String, fields: Set<SearchField>): List<ItemDetail> {
    val terms = words(query).distinct().take(MAX_TERMS).map { it.take(MAX_TERM_LENGTH) }
    if (terms.isEmpty()) return emptyList()
    return items.mapNotNull { detail ->
        val texts = fields.map { field -> (if (field == SearchField.NAME) 1 else 0) to detail.texts(field).flatMap(::words).distinct() }
        var total = 0
        for (term in terms) {
            val best = texts.maxOfOrNull { (bonus, words) -> (words.maxOfOrNull { score(term, it) } ?: 0).let { if (it == 0) 0 else it * 2 + bonus } } ?: 0
            if (best == 0) return@mapNotNull null
            total += best
        }
        detail to total
    }.sortedByDescending { it.second }.map { it.first }
}

private fun ItemDetail.texts(field: SearchField): List<String> = when (field) {
    SearchField.NAME -> listOf(item.name)
    SearchField.DESCRIPTION -> listOf(item.description)
    SearchField.MANUFACTURER -> listOf(item.manufacturer)
    SearchField.MODEL -> listOf(item.modelNumber)
    SearchField.SERIAL -> listOf(item.serialNumber)
    SearchField.ASSET_ID -> listOfNotNull(item.assetId)
    SearchField.LOCATION -> listOfNotNull(location?.name)
    SearchField.LABELS -> labels.map { it.name }
    SearchField.NOTES -> listOf(item.notes)
    SearchField.PURCHASED_FROM -> listOf(item.purchaseFrom)
    SearchField.CUSTOM_FIELDS -> item.customFields.flatMap { listOf(it.key, it.value) }
}

/** 4 for the same word, 3 for its start, 2 for a part of it, 1 for a small typo, 0 for no match. */
private fun score(term: String, word: String): Int = when {
    word == term -> 4
    word.startsWith(term) -> 3
    term.length >= 3 && term in word -> 2
    isTypo(term, word) -> 1
    else -> 0
}

/** Whether [term] is one or two edits away from [word] or, for 5 letters and more, from its start. A swap is one edit. */
private fun isTypo(term: String, word: String): Boolean {
    val allowed = if (term.length < 4 || term.any(Char::isDigit)) 0 else if (term.length < 8) 1 else 2
    if (allowed == 0 || word.length < term.length - allowed) return false
    val prefix = term.length >= 5
    if (!prefix && word.length > term.length + allowed) return false
    val width = minOf(word.length, term.length + allowed)
    var beforeLast = IntArray(0)
    var last = IntArray(width + 1) { it }
    for (i in 1..term.length) {
        val row = IntArray(width + 1)
        row[0] = i
        for (j in 1..width) {
            val same = term[i - 1] == word[j - 1]
            row[j] = minOf(last[j] + 1, row[j - 1] + 1, last[j - 1] + if (same) 0 else 1)
            if (i > 1 && j > 1 && term[i - 1] == word[j - 2] && term[i - 2] == word[j - 1]) row[j] = minOf(row[j], beforeLast[j - 2] + 1)
        }
        beforeLast = last
        last = row
    }
    return if (prefix) last.min() <= allowed else last[width] <= allowed
}
