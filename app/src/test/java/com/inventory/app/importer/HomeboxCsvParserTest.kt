package com.inventory.app.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class HomeboxCsvParserTest {
    private val parser = HomeboxCsvParser()

    @Test
    fun `parses standard Homebox CSV with hb prefix headers, hierarchical location, multiple labels, and custom fields`() {
        val csv = """
            HB.name,HB.location,HB.labels,HB.asset_id,HB.quantity,HB.purchase_price,HB.purchase_from,HB.purchase_time,HB.manufacturer,HB.model_number,HB.serial_number,HB.notes,HB.warranty_expires,HB.archived,HB.description,voltage,room_color
            Hammer Drill,Home / Garage / Shelf B,"Tools, Power Tools; Masonry",ASSET-42,2,199.99,Hardware Depot,2024-03-15,Makita,XPH14,SN-12345,Keep dry,2027-03-15,true,Brushless cordless drill,18V,Slate
        """.trimIndent()

        val result = parser.parse(csv.byteInputStream(Charsets.UTF_8))

        assertTrue(result.warnings.isEmpty())
        assertEquals(1, result.items.size)
        val item = result.items.single()
        assertEquals(2, item.rowNumber)
        assertEquals("Hammer Drill", item.name)
        assertEquals(listOf("Home", "Garage", "Shelf B"), item.locationPath)
        assertEquals(listOf("Tools", "Power Tools", "Masonry"), item.labels)
        assertEquals("ASSET-42", item.assetId)
        assertEquals(2, item.quantity)
        assertEquals(19999L, item.purchasePriceCents)
        assertEquals("Hardware Depot", item.purchaseFrom)
        assertEquals("2024-03-15", item.purchaseDate)
        assertEquals("Makita", item.manufacturer)
        assertEquals("XPH14", item.modelNumber)
        assertEquals("SN-12345", item.serialNumber)
        assertEquals("Keep dry", item.notes)
        assertEquals("2027-03-15", item.warrantyExpiresAt)
        assertEquals(true, item.archived)
        assertEquals("Brushless cordless drill", item.description)
        assertEquals(mapOf("voltage" to "18V", "room_color" to "Slate"), item.customFields)
    }

    @Test
    fun `handles UTF-8 BOM and quoted multiline descriptions and escaped quotes`() {
        val csv = "\uFEFF" +
            "name,description,notes\r\n" +
            "\"Camera, Pro\",\"Line 1\r\nLine 2 with \"\"quotes\"\"\",\"Stored in \"\"A\"\" case\"\r\n" +
            "Tripod,Carbon fiber,\r\n"

        val result = parser.parse(ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))

        assertTrue(result.warnings.isEmpty())
        assertEquals(2, result.items.size)
        assertEquals("Camera, Pro", result.items[0].name)
        assertEquals("Line 1\nLine 2 with \"quotes\"", result.items[0].description)
        assertEquals("Stored in \"A\" case", result.items[0].notes)
        assertEquals("Tripod", result.items[1].name)
        assertEquals("Carbon fiber", result.items[1].description)
    }

    @Test
    fun `reports row warning for missing item name without aborting valid rows`() {
        val csv = """
            name,location,notes
            Valid First,Office,First note
            ,Office,No name here
               ,Kitchen,Whitespace only name
            Valid Second,Garage,Second note
        """.trimIndent()

        val result = parser.parse(csv.byteInputStream(Charsets.UTF_8))

        assertEquals(listOf("Valid First", "Valid Second"), result.items.map { it.name })
        assertEquals(2, result.warnings.size)
        assertEquals(3, result.warnings[0].rowNumber)
        assertEquals("name", result.warnings[0].field)
        assertEquals(4, result.warnings[1].rowNumber)
        assertEquals("name", result.warnings[1].field)
    }

    @Test
    fun `handles plain headers in arbitrary order with gt locations currency prices and invalid numbers`() {
        val csv = """
            notes,location,quantity,purchase_price,archived,name,labels,custom_tag
            Check blade,House > Shed > Wall,bad,$$1,234.50,no,Table Saw,"Wood; Shop",
            Second,House > Shed,-2,not-a-price,yes,Chisel,Wood,sharp
        """.trimIndent().replace("$$1,234.50", "\"$1,234.50\"")

        val result = parser.parse(csv.byteInputStream(Charsets.UTF_8))

        assertEquals(2, result.items.size)
        val saw = result.items[0]
        assertEquals(listOf("House", "Shed", "Wall"), saw.locationPath)
        assertNull(saw.quantity)
        assertEquals(123450L, saw.purchasePriceCents)
        assertEquals(false, saw.archived)
        assertEquals(listOf("Wood", "Shop"), saw.labels)
        assertTrue(saw.customFields.isEmpty())

        val chisel = result.items[1]
        assertNull(chisel.quantity)
        assertNull(chisel.purchasePriceCents)
        assertEquals(true, chisel.archived)
        assertEquals(mapOf("custom_tag" to "sharp"), chisel.customFields)
        assertFalse(result.warnings.isEmpty())
        assertTrue(result.warnings.any { it.rowNumber == 2 && it.field == "quantity" })
        assertTrue(result.warnings.any { it.rowNumber == 3 && it.field == "quantity" })
        assertTrue(result.warnings.any { it.rowNumber == 3 && it.field == "purchase_price" })
    }

    @Test
    fun `empty CSV returns empty result`() {
        val result = parser.parse(ByteArrayInputStream(ByteArray(0)))
        assertTrue(result.items.isEmpty())
        assertTrue(result.warnings.isEmpty())
    }

    @Test
    fun `omitted currency stays null instead of defaulting to USD`() {
        val csv = """
            name,currency
            Camera,
            Lens,EUR
        """.trimIndent()

        val result = parser.parse(csv.byteInputStream(Charsets.UTF_8))

        assertEquals(2, result.items.size)
        assertNull(result.items[0].currency)
        assertEquals("EUR", result.items[1].currency)
    }
}
