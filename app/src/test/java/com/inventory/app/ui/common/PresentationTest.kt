package com.inventory.app.ui.common

import com.inventory.app.model.Item
import com.inventory.app.model.ItemDetail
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
}
