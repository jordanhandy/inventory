package com.inventory.app.model

import java.text.Normalizer

/** A location paired with its full hierarchical path for search and display. */
data class LocationOption(
    val id: String,
    val name: String,
    val displayPath: String,
    val homeboxPath: String,
)

/** Builds cycle-safe hierarchical paths for a set of locations. */
class LocationPathIndex(locations: List<Location>) {
    private val byId = locations.associateBy { it.id }

    fun segments(locationId: String): List<String>? {
        val current = byId[locationId] ?: return null
        val chain = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        var node: Location? = current
        while (node != null && seen.add(node.id)) {
            chain.add(node.name)
            node = node.parentId?.let(byId::get)
        }
        return chain.asReversed()
    }

    fun displayPath(locationId: String): String? = segments(locationId)?.joinToString(" › ")

    fun homeboxPath(locationId: String): String? = segments(locationId)?.joinToString(" / ")
}

fun buildLocationOptions(locations: List<Location>): List<LocationOption> {
    val index = LocationPathIndex(locations)
    return locations
        .map { loc ->
            LocationOption(
                id = loc.id,
                name = loc.name,
                displayPath = index.displayPath(loc.id) ?: loc.name,
                homeboxPath = index.homeboxPath(loc.id) ?: loc.name,
            )
        }
        .sortedBy { it.displayPath.lowercase() }
}

private val DIACRITICS = Regex("\\p{Mn}+")
private val WHITESPACE = Regex("\\s+")

private fun fold(text: String): String =
    Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(DIACRITICS, "")

/** Matches when every whitespace-separated term appears anywhere in the location's full path. */
fun filterLocationOptions(options: List<LocationOption>, query: String): List<LocationOption> {
    val terms = fold(query).trim().split(WHITESPACE).filter { it.isNotEmpty() }
    if (terms.isEmpty()) return options
    return options.filter { option ->
        val target = fold(option.displayPath)
        terms.all { it in target }
    }
}
