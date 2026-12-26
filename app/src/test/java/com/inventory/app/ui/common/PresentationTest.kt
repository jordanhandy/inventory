package com.inventory.app.ui.common

import com.inventory.app.model.Item
import com.inventory.app.model.ItemDetail
import com.inventory.app.model.Label
import com.inventory.app.model.Location
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class PresentationTest {
    private fun location(id: String, name: String, parentId: String? = null) =
        Location(id = id, parentId = parentId, name = name, createdAt = 1L, updatedAt = 1L)

    private fun item(id: String, locationId: String?) =
        ItemDetail(Item(id = id, name = id, locationId = locationId, createdAt = 1L, updatedAt = 1L))

    private fun summary(items: List<ItemDetail>, locations: List<Location>) =
        groupByLocation(items, locations).map { group -> group.path to group.items.map { it.item.id } }

    @Test
    fun `groups are sorted by path and items without a location come last`() {
        val locations = listOf(location("o", "office"), location("g", "Garage"), location("b", "Shelf B", "g"))
        val items = listOf(item("none", null), item("1", "o"), item("2", "b"), item("3", "o"), item("4", "g"))
        assertEquals(
            listOf("Garage" to listOf("4"), "Garage › Shelf B" to listOf("2"), "office" to listOf("1", "3"), "No location" to listOf("none")),
            summary(items, locations),
        )
    }

    @Test
    fun `an item whose location is gone is shown under no location`() =
        assertEquals(listOf("No location" to listOf("1", "2")), summary(listOf(item("1", "gone"), item("2", null)), emptyList()))

    @Test
    fun `two locations with the same path stay apart`() {
        val groups = groupByLocation(listOf(item("1", "a"), item("2", "b")), listOf(location("a", "Shed"), location("b", "Shed")))
        assertEquals(listOf("a", "b"), groups.map { it.locationId })
    }

    @Test
    fun `locations in a cycle keep their items`() {
        val locations = listOf(location("a", "A", "b"), location("b", "B", "a"))
        assertEquals(listOf("B › A" to listOf("1")), summary(listOf(item("1", "a")), locations))
    }

    @Test
    fun `no items give no groups`() = assertEquals(emptyList<ItemGroup>(), groupByLocation(emptyList(), listOf(location("a", "A"))))

    @Test
    fun `dates follow the locale and other text stays as it is`() {
        assertEquals("Mar 14, 2025", formatDate("2025-03-14", Locale.US))
        for (text in listOf("2025-3-1", "unknown", "", "2025-02-30", "2025-03-14T10:00")) assertEquals(text, formatDate(text, Locale.US))
    }

    @Test
    fun `sortItems orders by name, price, dates, and quantity with unpriced last`() {
        val a = ItemDetail(Item(id = "a", name = "Beta", quantity = 5, purchasePriceCents = 500L, createdAt = 10L, updatedAt = 300L))
        val b = ItemDetail(Item(id = "b", name = "alpha", quantity = 1, purchasePriceCents = null, createdAt = 30L, updatedAt = 100L))
        val c = ItemDetail(Item(id = "c", name = "Gamma", quantity = 3, purchasePriceCents = 2000L, createdAt = 20L, updatedAt = 200L))
        val all = listOf(a, b, c)

        assertEquals(listOf("b", "a", "c"), sortItems(all, ItemSort.NAME_ASC).map { it.item.id })
        assertEquals(listOf("c", "a", "b"), sortItems(all, ItemSort.NAME_DESC).map { it.item.id })
        assertEquals(listOf("c", "a", "b"), sortItems(all, ItemSort.PRICE_DESC).map { it.item.id })
        assertEquals(listOf("a", "c", "b"), sortItems(all, ItemSort.PRICE_ASC).map { it.item.id })
        assertEquals(listOf("a", "c", "b"), sortItems(all, ItemSort.UPDATED_DESC).map { it.item.id })
        assertEquals(listOf("b", "c", "a"), sortItems(all, ItemSort.CREATED_DESC).map { it.item.id })
        assertEquals(listOf("a", "c", "b"), sortItems(all, ItemSort.QUANTITY_DESC).map { it.item.id })
    }

    @Test
    fun `groupItems supports none, location, label, and manufacturer`() {
        val loc = location("g", "Garage")
        val tools = Label(id = "l1", name = "Tools", createdAt = 1L, updatedAt = 1L)
        val audio = Label(id = "l2", name = "Audio", createdAt = 1L, updatedAt = 1L)
        val i1 = ItemDetail(Item(id = "1", name = "Drill", locationId = "g", manufacturer = "DeWalt", createdAt = 1L, updatedAt = 1L), labels = listOf(tools))
        val i2 = ItemDetail(Item(id = "2", name = "Amp", locationId = null, manufacturer = "dewalt", createdAt = 1L, updatedAt = 1L), labels = listOf(tools, audio))
        val i3 = ItemDetail(Item(id = "3", name = "Box", locationId = null, manufacturer = "", createdAt = 1L, updatedAt = 1L), labels = emptyList())
        val items = listOf(i1, i2, i3)

        assertEquals(listOf("" to listOf("1", "2", "3")), groupItems(items, listOf(loc), ItemGrouping.NONE).map { it.path to it.items.map { d -> d.item.id } })
        assertEquals(listOf("Garage" to listOf("1"), "No location" to listOf("2", "3")), groupItems(items, listOf(loc), ItemGrouping.LOCATION).map { it.path to it.items.map { d -> d.item.id } })
        assertEquals(listOf("Audio" to listOf("2"), "Tools" to listOf("1"), "No label" to listOf("3")), groupItems(items, listOf(loc), ItemGrouping.LABEL).map { it.path to it.items.map { d -> d.item.id } })
        assertEquals(listOf("DeWalt" to listOf("1", "2"), "No manufacturer" to listOf("3")), groupItems(items, listOf(loc), ItemGrouping.MANUFACTURER).map { it.path to it.items.map { d -> d.item.id } })
    }
}
