package com.inventory.app.ui.common

import com.inventory.app.model.ItemDetail
import com.inventory.app.model.Location
import com.inventory.app.model.LocationPathIndex
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.FormatStyle
import java.util.Locale

data class ItemGroup(val locationId: String?, val path: String, val items: List<ItemDetail>)

/** Groups are sorted by path, with "No location" last. Items keep their order. */
fun groupByLocation(items: List<ItemDetail>, locations: List<Location>): List<ItemGroup> {
    val paths = LocationPathIndex(locations)
    return items.groupBy { detail -> detail.item.locationId?.takeIf { paths.displayPath(it) != null } }
        .map { (id, group) -> ItemGroup(id, id?.let(paths::displayPath) ?: "No location", group) }
        .sortedWith(compareBy({ it.locationId == null }, { it.path.lowercase() }))
}

/** Imported items can hold any text as a date. Only a full ISO date is formatted. */
fun formatDate(raw: String, locale: Locale = Locale.getDefault()): String = try {
    LocalDate.parse(raw).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
} catch (e: DateTimeParseException) {
    raw
}
