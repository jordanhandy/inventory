package com.inventory.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssetIdsTest {
    @Test
    fun `isUnassignedAssetId matches blank and Homebox zero placeholders`() {
        for (raw in listOf(null, "", "   ", "0", "000-000")) {
            assertTrue("Expected unassigned for '$raw'", isUnassignedAssetId(raw))
        }
        for (raw in listOf("000-001", "A-000001", "1", "LAB-42")) {
            assertFalse("Expected assigned for '$raw'", isUnassignedAssetId(raw))
        }
    }

    @Test
    fun `formatAssetId uses Homebox NNN-NNN format by default and padded suffix with prefix`() {
        assertEquals("000-001", formatAssetId(1))
        assertEquals("000-142", formatAssetId(142))
        assertEquals("012-345", formatAssetId(12345))
        assertEquals("1000-000", formatAssetId(1_000_000))
        assertEquals("A-000001", formatAssetId(1, "A-"))
        assertEquals("A-000142", formatAssetId(142, "A-"))
    }

    @Test
    fun `generateAssetIds continues after highest existing number and never collides`() {
        val existing = listOf("000-001", "000-010", "custom-text", null, "0")
        assertEquals(listOf("000-011", "000-012", "000-013"), generateAssetIds(existing, 3))

        val prefixed = listOf("A-000005", "B-000999", "A-000002")
        assertEquals(listOf("A-000006", "A-000007"), generateAssetIds(prefixed, 2, "A-"))
    }
}
