package com.inventory.app.model

/**
 * Homebox-compatible sequential Asset ID helpers.
 * Blank strings and "0" / "000-000" are treated as unassigned placeholders.
 */
fun isUnassignedAssetId(raw: String?): Boolean {
    val trimmed = raw?.trim().orEmpty()
    return trimmed.isEmpty() || trimmed == "0" || trimmed == "000-000"
}

/**
 * Formats [number] using Homebox's `NNN-NNN` convention when [prefix] is blank
 * (e.g. `1 -> 000-001`, `142 -> 000-142`), or `${prefix}%06d` when a prefix is given.
 */
fun formatAssetId(number: Int, prefix: String = ""): String {
    require(number >= 1) { "Asset ID sequence must be >= 1" }
    val cleanPrefix = prefix.trim()
    if (cleanPrefix.isEmpty()) {
        val high = number / 1000
        val low = number % 1000
        return "%03d-%03d".format(java.util.Locale.US, high, low)
    }
    return "%s%06d".format(java.util.Locale.US, cleanPrefix, number)
}

/**
 * Finds the next sequential number above all existing Asset IDs matching [prefix].
 */
fun nextAssetIdSequence(existing: Collection<String?>, prefix: String = ""): Int {
    val cleanPrefix = prefix.trim()
    var maxNum = 0
    for (raw in existing) {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) continue
        val parsed = if (cleanPrefix.isEmpty()) {
            val match = Regex("""^(\d+)-(\d{3})$""").matchEntire(value)
            if (match != null) {
                (match.groupValues[1] + match.groupValues[2]).toIntOrNull()
            } else {
                value.toIntOrNull()
            }
        } else if (value.startsWith(cleanPrefix, ignoreCase = true)) {
            value.substring(cleanPrefix.length).replace("-", "").toIntOrNull()
        } else {
            null
        }
        if (parsed != null && parsed > maxNum) maxNum = parsed
    }
    return maxNum + 1
}

/**
 * Generates [count] unique sequential Asset IDs that do not collide with [existingAll].
 */
fun generateAssetIds(existingAll: Collection<String?>, count: Int, prefix: String = ""): List<String> {
    if (count <= 0) return emptyList()
    val taken = existingAll.mapNotNull { it?.trim()?.lowercase()?.ifEmpty { null } }.toMutableSet()
    var seq = nextAssetIdSequence(existingAll, prefix)
    val result = ArrayList<String>(count)
    while (result.size < count) {
        val candidate = formatAssetId(seq++, prefix)
        if (taken.add(candidate.lowercase())) {
            result += candidate
        }
    }
    return result
}
