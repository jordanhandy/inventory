package com.inventory.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InventoryReportTest {
    private fun loc(id: String, name: String, parentId: String? = null) = Location(
        id = id,
        parentId = parentId,
        name = name,
        createdAt = 1L,
        updatedAt = 1L,
    )

    private fun detail(
        id: String,
        name: String,
        qty: Int = 1,
        priceCents: Long? = null,
        currency: String = "USD",
        location: Location? = null,
        archived: Boolean = false,
    ) = ItemDetail(
        item = Item(
            id = id,
            name = name,
            quantity = qty,
            purchasePriceCents = priceCents,
            currency = currency,
            locationId = location?.id,
            archived = archived,
            createdAt = 1L,
            updatedAt = 1L,
        ),
        location = location,
    )

    @Test
    fun computesAssetCountsCurrencyTotalsTiersTopItemsAndLocationRollups() {
        val house = loc("house", "House")
        val office = loc("office", "Office", parentId = "house")
        val garage = loc("garage", "Garage")
        val locations = listOf(house, office, garage)
        val labels = listOf(Label("l1", "Electronics", createdAt = 1L, updatedAt = 1L))

        val items = listOf(
            detail("1", "Laptop", qty = 1, priceCents = 1500_00L, currency = "USD", location = office),
            detail("2", "Monitor", qty = 2, priceCents = 300_00L, currency = "USD", location = office),
            detail("3", "Drill", qty = 1, priceCents = 80_00L, currency = "EUR", location = garage),
            detail("4", "Cables", qty = 5, priceCents = null, currency = "USD", location = null),
            detail("5", "Old Phone", qty = 1, priceCents = 500_00L, currency = "USD", location = house, archived = true),
        )

        val report = buildInventoryReport(
            items = items,
            locations = locations,
            labels = labels,
            defaultCurrency = "EUR",
        )

        // Active items only in main counts (4 active, 1 archived)
        assertEquals(4, report.totalItems)
        assertEquals(9, report.totalUnits)
        assertEquals(3, report.pricedItems)
        assertEquals(1, report.unpricedItems)
        assertEquals(1, report.archivedItems)
        assertEquals(3, report.totalLocations)
        assertEquals(1, report.totalLabels)

        // Default currency (EUR) comes first, then USD; never mixes currencies
        assertEquals(listOf("EUR", "USD"), report.currencyTotals.map { it.currency })
        assertEquals(80_00L, report.currencyTotals[0].totalValueCents)
        assertEquals(2100_00L, report.currencyTotals[1].totalValueCents) // 1500*1 + 300*2

        // Top items sorted by line value descending (Laptop 1500, Monitor 600, Drill 80)
        assertEquals(listOf("1", "2", "3"), report.topValuedItems.map { it.itemId })
        assertEquals(600_00L, report.topValuedItems[1].lineValueCents)

        // Pricing tiers
        val tierMap = report.priceTiers.associateBy { it.tier }
        assertEquals(1, tierMap[PriceTier.UNPRICED]?.itemCount)
        assertEquals(1, tierMap[PriceTier.UNDER_100]?.itemCount)
        assertEquals(1, tierMap[PriceTier.FROM_100_TO_499]?.itemCount)
        assertEquals(0, tierMap[PriceTier.FROM_500_TO_999]?.itemCount)
        assertEquals(1, tierMap[PriceTier.OVER_1000]?.itemCount)

        // Location rollups: House includes Office's 2 items (3 units, $2100)
        val houseRow = report.locationSummaries.first { it.locationId == "house" }
        assertEquals(2, houseRow.itemCount)
        assertEquals(3, houseRow.unitCount)
        assertEquals(2100_00L, houseRow.totalsByCurrency["USD"])

        val unassigned = report.locationSummaries.first { it.locationId == null }
        assertEquals(1, unassigned.itemCount)
        assertEquals(5, unassigned.unitCount)
        assertTrue(unassigned.totalsByCurrency.isEmpty())
    }

    @Test
    fun `a location is top level without a parent or when the parent is gone`() {
        val garage = loc("garage", "Garage")
        val shelf = loc("shelf", "Shelf", parentId = "garage")
        val attic = loc("attic", "Attic", parentId = "gone")
        val locations = listOf(garage, shelf, attic)
        val report = buildInventoryReport(locations.map { detail(it.id, it.name, location = it) }, locations, emptyList())
        assertEquals(mapOf("garage" to true, "shelf" to false, "attic" to true), report.locationSummaries.associate { it.locationId to it.isTopLevel })
    }
}
