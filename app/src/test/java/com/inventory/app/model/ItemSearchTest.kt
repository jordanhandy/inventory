package com.inventory.app.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Runs the cases that the web mirror's search has to pass too, so both keep the same rules. */
class ItemSearchTest {
    private val shared = Json.parseToJsonElement(
        listOf("../web-mirror/test/search-cases.json", "web-mirror/test/search-cases.json").map(::File).first { it.isFile }.readText(),
    ).jsonObject

    private fun JsonObject.text(key: String) = this[key]?.jsonPrimitive?.content.orEmpty()

    private val items = shared.getValue("items").jsonArray.map { it.jsonObject }.map { row ->
        ItemDetail(
            item = Item(
                id = row.text("id"), name = row.text("name"), description = row.text("description"),
                manufacturer = row.text("manufacturer"), modelNumber = row.text("modelNumber"), serialNumber = row.text("serialNumber"),
                assetId = row.text("assetId"), purchaseFrom = row.text("purchaseFrom"), notes = row.text("notes"),
                customFields = row["customFields"]?.jsonObject.orEmpty().mapValues { it.value.jsonPrimitive.content },
                createdAt = 1, updatedAt = 1,
            ),
            location = Location(id = "l", name = row.text("location"), createdAt = 1, updatedAt = 1),
            labels = (row["labels"] as? JsonArray).orEmpty().map { Label(id = "x", name = it.jsonPrimitive.content, createdAt = 1, updatedAt = 1) },
        )
    }

    @Test
    fun `search follows the rules shared with the web mirror`() {
        val failures = shared.getValue("cases").jsonArray.map { it.jsonObject }.mapNotNull { case ->
            val fields = case["fields"]?.jsonArray?.map { SearchField.fromKey(it.jsonPrimitive.content)!! }?.toSet() ?: SearchField.STANDARD
            val expected = case.getValue("expected").jsonArray.map { it.jsonPrimitive.content }
            val found = rankItems(items, case.text("q"), fields).map { it.item.id }
            "${case.text("why")}: expected $expected, found $found".takeIf { found != expected }
        }
        assertEquals(emptyList<String>(), failures)
    }
}
