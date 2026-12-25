package com.inventory.app.importer

import com.inventory.app.model.Item
import com.inventory.app.model.ItemDetail
import com.inventory.app.model.Label
import com.inventory.app.model.Location
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringReader

class HomeboxCsvExporterTest {
    @Test
    fun exportsValidHomeboxSchemaWithNestedLocationsLabelsAndCustomFields() {
        val root = Location("loc-1", null, "Home", createdAt = 1L, updatedAt = 1L)
        val office = Location("loc-2", "loc-1", "Office", createdAt = 1L, updatedAt = 1L)
        val desk = Location("loc-3", "loc-2", "Desk", createdAt = 1L, updatedAt = 1L)
        val locations = listOf(root, office, desk)

        val l1 = Label("lbl-1", "Electronics", createdAt = 1L, updatedAt = 1L)
        val l2 = Label("lbl-2", "Work", createdAt = 1L, updatedAt = 1L)

        val detail = ItemDetail(
            item = Item(
                id = "item-abc-123",
                locationId = "loc-3",
                assetId = "AST-001",
                name = "ThinkPad \"X1\", Carbon",
                description = "Work laptop\nLine 2",
                quantity = 2,
                manufacturer = "Lenovo",
                modelNumber = "X1G11",
                serialNumber = "SN-999",
                purchasePriceCents = 1499_95L,
                currency = "CAD",
                purchaseFrom = "Lenovo Store",
                purchaseDate = "2025-05-10",
                warrantyExpiresAt = "2028-05-10",
                notes = "Keep receipt",
                customFields = mapOf("RAM" to "32GB", "Color" to "Black"),
                archived = false,
                homeboxId = "hb-ref-42",
                createdAt = 1L,
                updatedAt = 1L,
            ),
            location = desk,
            labels = listOf(l1, l2),
        )

        val csv = HomeboxCsvExporter().exportToString(listOf(detail), locations)
        val headerLine = csv.lineSequence().first()

        // Verify Homebox HB.* headers per official docs
        assertTrue(headerLine.contains("HB.import_ref"))
        assertTrue(headerLine.contains("HB.name"))
        assertTrue(headerLine.contains("HB.location"))
        assertTrue(headerLine.contains("HB.labels"))
        assertTrue(headerLine.contains("HB.quantity"))
        assertTrue(headerLine.contains("HB.purchase_price"))
        assertTrue(headerLine.contains("HB.purchase_time"))
        assertTrue(headerLine.contains("HB.warranty_expires"))
        assertTrue(headerLine.contains("HB.archived"))
        assertTrue(headerLine.contains("HB.field.Currency"))
        assertTrue(headerLine.contains("HB.field.Color"))
        assertTrue(headerLine.contains("HB.field.RAM"))

        // Round-trip through HomeboxCsvParser
        val parsed = HomeboxCsvParser().parse(StringReader(csv))
        assertEquals(emptyList<Any>(), parsed.warnings)
        assertEquals(1, parsed.items.size)
        val item = parsed.items.single()
        assertEquals("ThinkPad \"X1\", Carbon", item.name)
        assertEquals("Work laptop\nLine 2", item.description)
        assertEquals(listOf("Home", "Office", "Desk"), item.locationPath)
        assertEquals(listOf("Electronics", "Work"), item.labels)
        assertEquals("AST-001", item.assetId)
        assertEquals(2, item.quantity)
        assertEquals(1499_95L, item.purchasePriceCents)
        assertEquals("CAD", item.currency)
        assertEquals("Lenovo Store", item.purchaseFrom)
        assertEquals("2025-05-10", item.purchaseDate)
        assertEquals("Lenovo", item.manufacturer)
        assertEquals("X1G11", item.modelNumber)
        assertEquals("SN-999", item.serialNumber)
        assertEquals("Keep receipt", item.notes)
        assertEquals("2028-05-10", item.warrantyExpiresAt)
        assertEquals(false, item.archived)
        assertEquals(mapOf("Color" to "Black", "RAM" to "32GB"), item.customFields)
    }

    @Test
    fun truncatesImportRefToHomebox100CharLimit() {
        val longId = "a".repeat(140)
        val detail = ItemDetail(
            item = Item(
                id = longId,
                name = "Widget",
                createdAt = 1L,
                updatedAt = 1L,
            ),
        )
        val csv = HomeboxCsvExporter().exportToString(listOf(detail), emptyList())
        val dataLine = csv.lineSequence().drop(1).first()
        val firstCol = dataLine.substringBefore(',')
        assertEquals(100, firstCol.length)
    }
}
