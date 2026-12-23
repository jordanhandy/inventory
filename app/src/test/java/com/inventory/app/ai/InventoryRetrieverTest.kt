package com.inventory.app.ai

import com.inventory.app.model.Item
import com.inventory.app.model.Label
import com.inventory.app.model.Location
import com.inventory.app.ui.FakeInventoryRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

class InventoryRetrieverTest {
    private val repo = FakeInventoryRepository()
    private val retriever = InventoryRetriever(repo) { LocalDate.parse("2026-12-22") }

    private fun location(id: String, name: String, parent: String? = null) = runBlocking {
        repo.upsertLocation(Location(id = id, name = name, parentId = parent, createdAt = 1, updatedAt = 1))
    }

    private fun label(id: String, name: String) = runBlocking {
        repo.upsertLabel(Label(id = id, name = name, createdAt = 1, updatedAt = 1))
    }

    private fun item(name: String, labels: List<String> = emptyList(), change: Item.() -> Item = { this }) = runBlocking {
        repo.upsertItem(Item(id = name, name = name, createdAt = 1, updatedAt = 1).change(), labels)
    }

    private fun ask(question: String, previous: String? = null) = runBlocking { retriever.retrieve(question, previous) }

    private fun Retrieval.names() = items.map { it.detail.item.name }

    @Test fun `a full sentence finds the item`() {
        item("Soldering iron"); item("Iron pan"); item("Lamp")
        assertEquals(listOf("Soldering iron", "Iron pan"), ask("Where is my soldering iron?").names())
    }

    @Test fun `plurals find singular names`() {
        item("Battery"); item("Box"); item("Screwdriver"); item("Glass")
        assertEquals(listOf("Battery"), ask("how many batteries do I have").names())
        assertEquals(listOf("Box"), ask("list the boxes").names())
        assertEquals(listOf("Screwdriver"), ask("screwdrivers").names())
        assertEquals(listOf("Glass"), ask("glasses?").names())
    }

    @Test fun `a location includes everything nested in it`() {
        location("g", "Garage"); location("s", "Top shelf", "g"); location("k", "Kitchen")
        item("Drill") { copy(locationId = "s", quantity = 2, purchasePriceCents = 5000) }
        item("Rake") { copy(locationId = "g", purchasePriceCents = 1050) }
        item("Pan") { copy(locationId = "k", purchasePriceCents = 99900) }
        val result = ask("What is in the garage?")
        assertEquals(setOf("Drill", "Rake"), result.names().toSet())
        assertEquals(listOf("Garage", "Top shelf"), result.items.single { it.detail.item.name == "Drill" }.path)
        val garage = result.locations.single()
        assertEquals(listOf("Garage"), garage.path)
        assertEquals(2, garage.facts.items)
        assertEquals(3L, garage.facts.units)
        assertEquals(mapOf("USD" to BigDecimal("110.50")), garage.facts.totals)
    }

    @Test fun `totals keep currencies apart and count unpriced items`() {
        label("t", "Tools")
        item("Saw", listOf("t")) { copy(purchasePriceCents = 1000, quantity = 3) }
        item("File", listOf("t")) { copy(purchasePriceCents = 250, currency = "eur") }
        item("Tape", listOf("t"))
        item("Sofa") { copy(purchasePriceCents = 70000) }
        val result = ask("Total value of my tools?")
        val tools = result.labels.single()
        assertEquals("Tools", tools.name)
        assertEquals(mapOf("USD" to BigDecimal("30.00"), "EUR" to BigDecimal("2.50")), tools.facts.totals)
        assertEquals(1, tools.facts.unpriced)
        assertEquals(4, result.overall.items)
    }

    @Test fun `a place and a label together total only their overlap`() {
        location("g", "Garage"); location("k", "Kitchen"); label("t", "Tools")
        item("Saw", listOf("t")) { copy(locationId = "g", purchasePriceCents = 1000) }
        item("Bike") { copy(locationId = "g", purchasePriceCents = 5000) }
        item("Whisk", listOf("t")) { copy(locationId = "k", purchasePriceCents = 300) }
        val matching = ask("Total value of garage tools?").matchingAll!!
        assertEquals(1, matching.items)
        assertEquals(mapOf("USD" to BigDecimal("10.00")), matching.totals)
    }

    @Test fun `archived items are found but not counted`() {
        item("Old phone") { copy(archived = true, purchasePriceCents = 100) }
        item("New phone") { copy(purchasePriceCents = 200) }
        val result = ask("phone")
        assertEquals(listOf("New phone", "Old phone"), result.names())
        assertEquals(1, result.overall.items)
        assertEquals(1, result.archivedItems)
        assertEquals(mapOf("USD" to BigDecimal("2.00")), result.matchingAll!!.totals)
    }

    @Test fun `no match sends no items`() {
        item("Lamp") { copy(purchasePriceCents = 100) }
        val result = ask("Where is my unicorn?")
        assertTrue(result.items.isEmpty())
        assertEquals(1, result.overall.items)
    }

    @Test fun `a follow-up falls back to the previous question`() {
        item("Drill"); item("Lamp")
        assertEquals(listOf("Drill"), ask("How much did it cost?", "Where is my drill?").names())
        assertEquals(listOf("Lamp"), ask("And the lamp?", "Where is my drill?").names())
    }

    @Test fun `warranty questions bring the soonest expiry first`() {
        item("Fridge") { copy(warrantyExpiresAt = "2027-02-01") }
        item("Kettle") { copy(warrantyExpiresAt = "2027-01-01") }
        item("Radio") { copy(warrantyExpiresAt = "2020-01-01") }
        item("Oven") { copy(warrantyExpiresAt = "2030-01-01") }
        item("Odd") { copy(warrantyExpiresAt = "soon") }
        val result = ask("Which warranties expire soon?")
        assertEquals(listOf("Kettle", "Fridge", "Oven"), result.names())
        assertEquals(2, result.warrantiesExpiringSoon)
        assertEquals(1, result.warrantiesExpired)
    }

    @Test fun `price questions without a match bring the most expensive first`() {
        item("Cup") { copy(purchasePriceCents = 100) }; item("Car") { copy(purchasePriceCents = 900000) }; item("Gift")
        assertEquals(listOf("Car", "Cup"), ask("What is my most expensive item?").names())
    }

    @Test fun `at most twelve items are sent but all are counted`() {
        repeat(20) { item("Cable $it") }
        val result = ask("cables")
        assertEquals(12, result.items.size)
        assertEquals(20, result.matchCount)
        assertEquals(20, result.matchingAll!!.items)
    }

    @Test fun `serial numbers and custom fields are searchable`() {
        item("Router") { copy(serialNumber = "SN-7781") }
        item("Safe") { copy(customFields = mapOf("Fire rating" to "2 hours")) }
        assertEquals(listOf("Router"), ask("what has serial SN-7781").names())
        assertEquals(listOf("Safe"), ask("fire rating").names())
    }
}
