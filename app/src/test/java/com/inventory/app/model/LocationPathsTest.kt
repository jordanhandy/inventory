package com.inventory.app.model

import org.junit.Assert.assertEquals
import org.junit.Test

class LocationPathsTest {
    private fun loc(id: String, name: String, parentId: String? = null) = Location(
        id = id,
        parentId = parentId,
        name = name,
        createdAt = 1L,
        updatedAt = 1L,
    )

    @Test
    fun buildsDisplayAndHomeboxPathsForNestedLocations() {
        val locations = listOf(
            loc("root", "Home"),
            loc("office", "Office", parentId = "root"),
            loc("desk", "Desk", parentId = "office"),
            loc("garage", "Garage"),
        )
        val index = LocationPathIndex(locations)

        assertEquals("Home", index.displayPath("root"))
        assertEquals("Home › Office › Desk", index.displayPath("desk"))
        assertEquals("Home / Office / Desk", index.homeboxPath("desk"))
        assertEquals("Garage", index.displayPath("garage"))
        assertEquals(null, index.displayPath("missing"))
    }

    @Test
    fun guardsAgainstParentCycles() {
        val locations = listOf(
            loc("a", "Alpha", parentId = "b"),
            loc("b", "Beta", parentId = "a"),
        )
        val index = LocationPathIndex(locations)
        assertEquals("Beta › Alpha", index.displayPath("a"))
    }

    @Test
    fun filtersLocationsByNameAndPathCaseAndAccentInsensitive() {
        val locations = listOf(
            loc("home", "Maison"),
            loc("cafe", "Café Bar", parentId = "home"),
            loc("garage", "Garage"),
            loc("shelf", "Top Shelf", parentId = "garage"),
        )
        val options = buildLocationOptions(locations)

        assertEquals(listOf("cafe"), filterLocationOptions(options, "cafe").map { it.id })
        assertEquals(listOf("shelf"), filterLocationOptions(options, "garage shelf").map { it.id })
        assertEquals(options.map { it.id }, filterLocationOptions(options, "  ").map { it.id })
    }
}
