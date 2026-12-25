package com.inventory.app.importer

import com.inventory.app.model.ItemDetail
import com.inventory.app.model.Location
import com.inventory.app.model.LocationPathIndex
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.StringWriter
import java.io.Writer
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Exports Catalogic items into Homebox-compatible RFC 4180 CSV (`HB.*` column schema).
 *
 * Validated against Homebox (`sysadminsmedia/homebox` / `homebox.software`) CSV import docs:
 * - Case-sensitive `HB.<field>` headers.
 * - `HB.import_ref` (max 100 chars) for idempotent re-import / deduplication.
 * - `HB.location` using ` / ` hierarchical path separator.
 * - `HB.labels` using `;` separator.
 * - Custom fields emitted as `HB.field.<FieldName>` (plus `HB.field.Currency` to preserve per-item currency).
 */
class HomeboxCsvExporter {
    fun export(items: List<ItemDetail>, locations: List<Location>, outputStream: OutputStream) {
        OutputStreamWriter(outputStream, Charsets.UTF_8).use { writer ->
            export(items, locations, writer)
            writer.flush()
        }
    }

    fun exportToString(items: List<ItemDetail>, locations: List<Location>): String =
        StringWriter().also { export(items, locations, it) }.toString()

    fun export(items: List<ItemDetail>, locations: List<Location>, writer: Writer) {
        val pathIndex = LocationPathIndex(locations)
        val customKeys = items
            .flatMap { it.item.customFields.keys }
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals("Currency", ignoreCase = true) }
            .distinct()
            .sorted()

        val headers = STANDARD_HEADERS + "HB.field.Currency" + customKeys.map { "HB.field.$it" }
        writeCsvRow(writer, headers)

        for (detail in items) {
            val item = detail.item
            val importRef = (item.homeboxId?.takeIf { it.isNotBlank() } ?: item.id).take(MAX_IMPORT_REF_LEN)
            val locationPath = item.locationId?.let(pathIndex::homeboxPath) ?: detail.location?.name.orEmpty()
            val labelsText = detail.labels.map { it.name.trim() }.filter { it.isNotEmpty() }.joinToString(";")
            val priceText = item.purchasePriceCents?.let { cents ->
                BigDecimal(cents).divide(BigDecimal(100), 2, RoundingMode.HALF_UP).toPlainString()
            }.orEmpty()

            val row = buildList(headers.size) {
                add(importRef)
                add(item.name)
                add(locationPath)
                add(labelsText)
                add(item.quantity.toString())
                add(item.description)
                add(item.assetId.orEmpty())
                add(item.manufacturer)
                add(item.modelNumber)
                add(item.serialNumber)
                add(priceText)
                add(item.purchaseFrom)
                add(item.purchaseDate.orEmpty())
                add(item.warrantyExpiresAt.orEmpty())
                add(item.notes)
                add(item.archived.toString())
                add(item.currency)
                for (key in customKeys) {
                    add(item.customFields[key].orEmpty())
                }
            }
            writeCsvRow(writer, row)
        }
    }

    private fun writeCsvRow(writer: Writer, fields: List<String>) {
        fields.forEachIndexed { index, value ->
            if (index > 0) writer.write(",")
            writer.write(escapeCsvField(value))
        }
        writer.write("\r\n")
    }

    private fun escapeCsvField(value: String): String {
        val needsQuoting = value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        if (!needsQuoting) return value
        return buildString(value.length + 2) {
            append('"')
            for (ch in value) {
                if (ch == '"') append("\"\"") else append(ch)
            }
            append('"')
        }
    }

    companion object {
        private const val MAX_IMPORT_REF_LEN = 100

        private val STANDARD_HEADERS = listOf(
            "HB.import_ref",
            "HB.name",
            "HB.location",
            "HB.labels",
            "HB.quantity",
            "HB.description",
            "HB.asset_id",
            "HB.manufacturer",
            "HB.model_number",
            "HB.serial_number",
            "HB.purchase_price",
            "HB.purchase_from",
            "HB.purchase_time",
            "HB.warranty_expires",
            "HB.notes",
            "HB.archived",
        )
    }
}
