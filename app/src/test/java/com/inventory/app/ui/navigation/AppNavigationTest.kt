package com.inventory.app.ui.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppNavigationTest {
    @Test
    fun `every bottom navigation tab has distinct outline and filled icons`() {
        val tabs = AppTab.entries
        assertEquals(4, tabs.size)
        for (tab in tabs) {
            assertTrue(tab.label.isNotBlank())
            assertNotEquals("${tab.name} should use distinct active and inactive icons", tab.icon, tab.selectedIcon)
        }
        assertEquals("Each tab must have a unique inactive icon", tabs.size, tabs.map { it.icon }.toSet().size)
        assertEquals("Each tab must have a unique active icon", tabs.size, tabs.map { it.selectedIcon }.toSet().size)
    }
}
