package com.inventory.app.model

enum class PriceTier(val label: String) {
    UNPRICED("Unpriced"),
    UNDER_100("Under 100"),
    FROM_100_TO_499("100 – 499"),
    FROM_500_TO_999("500 – 999"),
    OVER_1000("1,000+"),
}

data class CurrencyTotal(
    val currency: String,
    val totalValueCents: Long,
    val itemCount: Int,
    val unitCount: Int,
)

data class PriceTierSummary(
    val tier: PriceTier,
    val itemCount: Int,
    val totalsByCurrency: Map<String, Long>,
)

data class TopValuedItem(
    val itemId: String,
    val name: String,
    val locationPath: String?,
    val quantity: Int,
    val unitPriceCents: Long,
    val lineValueCents: Long,
    val currency: String,
)

data class LocationReportRow(
    val locationId: String?,
    val name: String,
    val displayPath: String,
    val itemCount: Int,
    val unitCount: Int,
    val totalsByCurrency: Map<String, Long>,
    val isTopLevel: Boolean = false,
)

data class InventoryReport(
    val defaultCurrency: String,
    val totalItems: Int,
    val totalUnits: Int,
    val pricedItems: Int,
    val unpricedItems: Int,
    val archivedItems: Int,
    val totalLocations: Int,
    val totalLabels: Int,
    val currencyTotals: List<CurrencyTotal>,
    val priceTiers: List<PriceTierSummary>,
    val topValuedItems: List<TopValuedItem>,
    val locationSummaries: List<LocationReportRow>,
)

private const val MAX_TOP_ITEMS = 8

/**
 * Pure report calculator for the Home page and reporting center.
 * Active (non-archived) items drive counts, currency totals, tiers, top items, and location rollups.
 */
fun buildInventoryReport(
    items: List<ItemDetail>,
    locations: List<Location>,
    labels: List<Label>,
    defaultCurrency: String = "USD",
): InventoryReport {
    val normDefault = normalizeCurrencyCode(defaultCurrency) ?: "USD"
    val active = items.filter { !it.item.archived }
    val archivedCount = items.size - active.size
    val pathIndex = LocationPathIndex(locations)
    val locById = locations.associateBy { it.id }

    var totalUnits = 0
    var pricedItems = 0
    var unpricedItems = 0

    val currencyValueAcc = LinkedHashMap<String, Long>()
    val currencyItemsAcc = LinkedHashMap<String, Int>()
    val currencyUnitsAcc = LinkedHashMap<String, Int>()

    val tierItemCounts = PriceTier.entries.associateWith { 0 }.toMutableMap()
    val tierTotals = PriceTier.entries.associateWith { LinkedHashMap<String, Long>() }

    val topCandidates = mutableListOf<TopValuedItem>()

    // Per-location rollup (including ancestors up to root, cycle-safe)
    data class LocAcc(
        var itemCount: Int = 0,
        var unitCount: Int = 0,
        val totals: LinkedHashMap<String, Long> = LinkedHashMap(),
    )
    val locAcc = LinkedHashMap<String?, LocAcc>()

    for (detail in active) {
        val item = detail.item
        val qty = item.quantity.coerceAtLeast(0)
        val multiplier = qty.coerceAtLeast(1).toLong()
        totalUnits += qty

        val price = item.purchasePriceCents
        val currency = normalizeCurrencyCode(item.currency) ?: normDefault
        val lineValue = price?.let { it * multiplier }

        if (price != null && lineValue != null) {
            pricedItems++
            currencyValueAcc[currency] = (currencyValueAcc[currency] ?: 0L) + lineValue
            currencyItemsAcc[currency] = (currencyItemsAcc[currency] ?: 0) + 1
            currencyUnitsAcc[currency] = (currencyUnitsAcc[currency] ?: 0) + qty

            val tier = when {
                price < 100_00L -> PriceTier.UNDER_100
                price < 500_00L -> PriceTier.FROM_100_TO_499
                price < 1000_00L -> PriceTier.FROM_500_TO_999
                else -> PriceTier.OVER_1000
            }
            tierItemCounts[tier] = (tierItemCounts[tier] ?: 0) + 1
            val tierCurrMap = tierTotals.getValue(tier)
            tierCurrMap[currency] = (tierCurrMap[currency] ?: 0L) + lineValue

            topCandidates.add(
                TopValuedItem(
                    itemId = item.id,
                    name = item.name,
                    locationPath = item.locationId?.let(pathIndex::displayPath),
                    quantity = qty,
                    unitPriceCents = price,
                    lineValueCents = lineValue,
                    currency = currency,
                ),
            )
        } else {
            unpricedItems++
            tierItemCounts[PriceTier.UNPRICED] = (tierItemCounts[PriceTier.UNPRICED] ?: 0) + 1
        }

        // Credit item to its location and every ancestor location (cycle-safe)
        val locId = item.locationId?.takeIf { it in locById }
        if (locId == null) {
            val acc = locAcc.getOrPut(null) { LocAcc() }
            acc.itemCount++
            acc.unitCount += qty
            if (lineValue != null) {
                acc.totals[currency] = (acc.totals[currency] ?: 0L) + lineValue
            }
        } else {
            val seen = mutableSetOf<String>()
            var cursor: Location? = locById[locId]
            while (cursor != null && seen.add(cursor.id)) {
                val acc = locAcc.getOrPut(cursor.id) { LocAcc() }
                acc.itemCount++
                acc.unitCount += qty
                if (lineValue != null) {
                    acc.totals[currency] = (acc.totals[currency] ?: 0L) + lineValue
                }
                cursor = cursor.parentId?.let(locById::get)
            }
        }
    }

    val currencyTotals = currencyValueAcc.entries
        .map { (curr, total) ->
            CurrencyTotal(
                currency = curr,
                totalValueCents = total,
                itemCount = currencyItemsAcc[curr] ?: 0,
                unitCount = currencyUnitsAcc[curr] ?: 0,
            )
        }
        .sortedWith(compareByDescending<CurrencyTotal> { it.currency == normDefault }.thenByDescending { it.totalValueCents })

    val priceTiers = PriceTier.entries.map { tier ->
        PriceTierSummary(
            tier = tier,
            itemCount = tierItemCounts[tier] ?: 0,
            totalsByCurrency = tierTotals.getValue(tier).toMap(),
        )
    }

    val topValuedItems = topCandidates
        .sortedWith(compareByDescending<TopValuedItem> { it.lineValueCents }.thenBy { it.name.lowercase() })
        .take(MAX_TOP_ITEMS)

    val locationSummaries = buildList {
        for (loc in locations) {
            val acc = locAcc[loc.id] ?: continue
            add(
                LocationReportRow(
                    locationId = loc.id,
                    name = loc.name,
                    displayPath = pathIndex.displayPath(loc.id) ?: loc.name,
                    itemCount = acc.itemCount,
                    unitCount = acc.unitCount,
                    totalsByCurrency = acc.totals.toMap(),
                    isTopLevel = loc.parentId !in locById,
                ),
            )
        }
        locAcc[null]?.let { acc ->
            add(
                LocationReportRow(
                    locationId = null,
                    name = "Unassigned",
                    displayPath = "Unassigned",
                    itemCount = acc.itemCount,
                    unitCount = acc.unitCount,
                    totalsByCurrency = acc.totals.toMap(),
                ),
            )
        }
    }.sortedWith(
        compareBy<LocationReportRow> { it.locationId == null }
            .thenByDescending { it.totalsByCurrency.values.sum() }
            .thenByDescending { it.itemCount }
            .thenBy { it.displayPath.lowercase() },
    )

    return InventoryReport(
        defaultCurrency = normDefault,
        totalItems = active.size,
        totalUnits = totalUnits,
        pricedItems = pricedItems,
        unpricedItems = unpricedItems,
        archivedItems = archivedCount,
        totalLocations = locations.size,
        totalLabels = labels.size,
        currencyTotals = currencyTotals,
        priceTiers = priceTiers,
        topValuedItems = topValuedItems,
        locationSummaries = locationSummaries,
    )
}
