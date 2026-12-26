package com.inventory.app.ui.common

import com.inventory.app.model.ItemDetail
import com.inventory.app.model.Location
import com.inventory.app.model.LocationPathIndex
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.FormatStyle
import java.util.Locale

enum class ItemSort(val label: String) {
    NAME_ASC("Name (A–Z)"),
    NAME_DESC("Name (Z–A)"),
    PRICE_DESC("Price (high–low)"),
    PRICE_ASC("Price (low–high)"),
    UPDATED_DESC("Recently updated"),
    CREATED_DESC("Newest added"),
    QUANTITY_DESC("Quantity (high–low)"),
}

enum class ItemGrouping(val label: String) {
    LOCATION("Location"),
    NONE("None"),
    LABEL("Label"),
    MANUFACTURER("Manufacturer"),
}

data class ItemGroup(val locationId: String?, val path: String, val items: List<ItemDetail>)

fun sortItems(items: List<ItemDetail>, sort: ItemSort): List<ItemDetail> {
    val byNameAsc = compareBy<ItemDetail> { it.item.name.lowercase() }.thenBy { it.item.id }
    val comparator = when (sort) {
        ItemSort.NAME_ASC -> byNameAsc
        ItemSort.NAME_DESC -> compareByDescending<ItemDetail> { it.item.name.lowercase() }.thenBy { it.item.id }
        ItemSort.PRICE_DESC -> compareBy<ItemDetail> { it.item.purchasePriceCents == null }
            .thenByDescending { it.item.purchasePriceCents ?: 0L }
            .then(byNameAsc)
        ItemSort.PRICE_ASC -> compareBy<ItemDetail> { it.item.purchasePriceCents == null }
            .thenBy { it.item.purchasePriceCents ?: 0L }
            .then(byNameAsc)
        ItemSort.UPDATED_DESC -> compareByDescending<ItemDetail> { it.item.updatedAt }.then(byNameAsc)
        ItemSort.CREATED_DESC -> compareByDescending<ItemDetail> { it.item.createdAt }.then(byNameAsc)
        ItemSort.QUANTITY_DESC -> compareByDescending<ItemDetail> { it.item.quantity }.then(byNameAsc)
    }
    return items.sortedWith(comparator)
}

fun groupItems(items: List<ItemDetail>, locations: List<Location>, grouping: ItemGrouping): List<ItemGroup> {
    if (items.isEmpty()) return emptyList()
    return when (grouping) {
        ItemGrouping.NONE -> listOf(ItemGroup(null, "", items))
        ItemGrouping.LOCATION -> groupByLocation(items, locations)
        ItemGrouping.LABEL -> items.groupBy { detail ->
            detail.labels.minByOrNull { it.name.lowercase() }?.id
        }.map { (id, group) ->
            val name = id?.let { labelId ->
                group.firstNotNullOfOrNull { d -> d.labels.find { it.id == labelId }?.name }
            } ?: "No label"
            ItemGroup(id, name, group)
        }.sortedWith(compareBy({ it.locationId == null }, { it.path.lowercase() }))
        ItemGrouping.MANUFACTURER -> items.groupBy { detail ->
            detail.item.manufacturer.trim().lowercase().ifEmpty { null }
        }.map { (key, group) ->
            val label = key?.let { group.first().item.manufacturer.trim() } ?: "No manufacturer"
            ItemGroup(key, label, group)
        }.sortedWith(compareBy({ it.locationId == null }, { it.path.lowercase() }))
    }
}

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
