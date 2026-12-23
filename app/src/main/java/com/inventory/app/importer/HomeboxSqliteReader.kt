package com.inventory.app.importer

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.inventory.app.model.ImportRowWarning
import java.io.Closeable
import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import kotlin.math.ceil

interface SqliteQueryRunner : Closeable {
    fun query(sql: String, args: List<String> = emptyList()): List<Map<String, Any?>>
}

class AndroidSqliteQueryRunner(dbFile: File) : SqliteQueryRunner {
    private val database: SQLiteDatabase = SQLiteDatabase.openDatabase(
        dbFile.absolutePath,
        null,
        SQLiteDatabase.OPEN_READONLY,
    )

    override fun query(sql: String, args: List<String>): List<Map<String, Any?>> {
        database.rawQuery(sql, args.toTypedArray()).use { cursor ->
            val columnCount = cursor.columnCount
            val columnNames = Array(columnCount) { idx -> cursor.getColumnName(idx).lowercase() }
            val rows = mutableListOf<Map<String, Any?>>()
            while (cursor.moveToNext()) {
                val row = LinkedHashMap<String, Any?>(columnCount)
                for (i in 0 until columnCount) {
                    row[columnNames[i]] = when (cursor.getType(i)) {
                        Cursor.FIELD_TYPE_NULL -> null
                        Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(i)
                        Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(i)
                        Cursor.FIELD_TYPE_STRING -> cursor.getString(i)
                        Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(i)
                        else -> null
                    }
                }
                rows.add(row)
            }
            return rows
        }
    }

    override fun close() {
        database.close()
    }
}

data class HomeboxBackupLocation(
    val homeboxId: String,
    val parentHomeboxId: String? = null,
    val name: String,
    val description: String = "",
)

data class HomeboxBackupLabel(
    val homeboxId: String,
    val name: String,
    val description: String = "",
    val colorHex: String = "#607D8B",
)

data class HomeboxBackupAttachment(
    val homeboxId: String? = null,
    val itemHomeboxId: String,
    val relativePath: String,
    val title: String = "",
    val originalFilename: String = "",
    val mimeType: String = "",
    val isPrimary: Boolean = false,
)

data class HomeboxBackupItem(
    val homeboxId: String,
    val locationHomeboxId: String? = null,
    val assetId: String? = null,
    val name: String,
    val description: String = "",
    val quantity: Int = 1,
    val manufacturer: String = "",
    val modelNumber: String = "",
    val serialNumber: String = "",
    val purchasePriceCents: Long? = null,
    val purchaseFrom: String = "",
    val purchaseDate: String? = null,
    val warrantyExpiresAt: String? = null,
    val notes: String = "",
    val archived: Boolean = false,
    val labelHomeboxIds: List<String> = emptyList(),
    val customFields: Map<String, String> = emptyMap(),
)

data class HomeboxBackupData(
    val locations: List<HomeboxBackupLocation> = emptyList(),
    val labels: List<HomeboxBackupLabel> = emptyList(),
    val items: List<HomeboxBackupItem> = emptyList(),
    val attachments: List<HomeboxBackupAttachment> = emptyList(),
    val warnings: List<ImportRowWarning> = emptyList(),
)

/** Rows of a Homebox table by name, or null if the table does not exist. Column names are lower case. */
internal typealias HomeboxTables = (table: String) -> List<Map<String, Any?>>?

/**
 * Reads the three layouts Homebox has used: `items` and `locations` with `labels`, the same with `tags`, and one
 * `entities` table for both since version 0.26. A current database and Homebox's own export share the last one.
 */
class HomeboxSqliteReader {
    fun read(runner: SqliteQueryRunner): HomeboxBackupData {
        val tables = runner.query("SELECT name FROM sqlite_master WHERE type = 'table'")
            .mapNotNull { it.stringOrNull("name") }
            .associateBy { it.lowercase() }
        return read { name -> tables[name]?.let { runner.query("SELECT * FROM ${quoteIdentifier(it)}") } }
    }

    internal fun read(tables: HomeboxTables): HomeboxBackupData {
        val warnings = mutableListOf<ImportRowWarning>()
        fun rows(vararg names: String) = names.firstNotNullOfOrNull(tables).orEmpty()

        val entities = tables("entities")
        val locationRows: List<Map<String, Any?>>
        val itemRows: List<Map<String, Any?>>
        if (entities == null) {
            locationRows = rows("locations")
            itemRows = rows("items")
        } else {
            val locationTypes = rows("entity_types").filter { it.booleanOrDefault("is_location", false) }.map { it.text("id") }.toSet()
            val (places, things) = entities.partition { it.text("entity_type_entities") in locationTypes }
            locationRows = places
            itemRows = things
        }

        val labelIdsByItem = readItemLabels(rows("tag_entities", "tag_items", "label_items", "items_labels"))
        val customFieldsByItem = readItemFields(rows("entity_fields", "item_fields"))
        val locations = readLocations(locationRows, warnings)
        val labels = readLabels(rows("tags", "labels"), warnings)
        val items = readItems(itemRows, locationOf(itemRows, locationRows), labelIdsByItem, customFieldsByItem, warnings)
        val attachments = readAttachments(rows("attachments"), warnings)
        val maintenance = rows("maintenance_entries").size
        if (maintenance > 0) {
            warnings.add(ImportRowWarning(0, "maintenance_entries", "$maintenance maintenance entries are not imported: this app has no maintenance log"))
        }
        return HomeboxBackupData(locations, labels, items, attachments, warnings)
    }

    /** An item can be inside another item. Then it is where that item is, unless it names a location itself. */
    private fun locationOf(items: List<Map<String, Any?>>, locations: List<Map<String, Any?>>): (Map<String, Any?>) -> String? {
        val itemById = items.associateBy { it.text("id") }
        val locationIds = locations.map { it.text("id") }.toSet()
        return { item ->
            val visited = HashSet<String>()
            var current: Map<String, Any?>? = item
            var found: String? = null
            while (current != null && found == null && visited.add(current.text("id"))) {
                val parent = current.text(*ITEM_PARENT)
                found = current.text(*ITEM_LOCATION).ifEmpty { parent.takeIf { it in locationIds } }
                current = itemById[parent]
            }
            found
        }
    }

    private fun readLocations(
        rows: List<Map<String, Any?>>,
        warnings: MutableList<ImportRowWarning>,
    ): List<HomeboxBackupLocation> {
        val result = mutableListOf<HomeboxBackupLocation>()
        rows.forEachIndexed { idx, row ->
            val id = row.stringOrNull("id")?.trim().orEmpty()
            val name = row.stringOrNull("name")?.trim().orEmpty()
            if (id.isEmpty() || name.isEmpty()) {
                warnings.add(
                    ImportRowWarning(
                        rowNumber = idx + 1,
                        field = if (id.isEmpty()) "locations.id" else "locations.name",
                        message = "Skipped location with missing id or name",
                    ),
                )
                return@forEachIndexed
            }
            result.add(
                HomeboxBackupLocation(
                    homeboxId = id,
                    parentHomeboxId = row.text("parent_id", "location_children", "entity_children").ifEmpty { null },
                    name = name,
                    description = row.stringOrNull("description")?.trim().orEmpty(),
                ),
            )
        }
        return result
    }

    private fun readLabels(
        rows: List<Map<String, Any?>>,
        warnings: MutableList<ImportRowWarning>,
    ): List<HomeboxBackupLabel> {
        val result = mutableListOf<HomeboxBackupLabel>()
        rows.forEachIndexed { idx, row ->
            val id = row.stringOrNull("id")?.trim().orEmpty()
            val name = row.stringOrNull("name")?.trim().orEmpty()
            if (id.isEmpty() || name.isEmpty()) {
                warnings.add(
                    ImportRowWarning(
                        rowNumber = idx + 1,
                        field = if (id.isEmpty()) "labels.id" else "labels.name",
                        message = "Skipped label with missing id or name",
                    ),
                )
                return@forEachIndexed
            }
            result.add(
                HomeboxBackupLabel(
                    homeboxId = id,
                    name = name,
                    description = row.stringOrNull("description")?.trim().orEmpty(),
                    colorHex = normalizeColorHex(row.stringOrNull("color")),
                ),
            )
        }
        return result
    }

    private fun readItemLabels(
        rows: List<Map<String, Any?>>,
    ): Map<String, List<String>> {
        val grouped = LinkedHashMap<String, MutableList<String>>()
        for (row in rows) {
            val itemId = row.text("item_id", "entity_id")
            val labelId = row.text("label_id", "tag_id")
            if (itemId.isEmpty() || labelId.isEmpty()) continue
            val list = grouped.getOrPut(itemId) { mutableListOf() }
            if (labelId !in list) {
                list.add(labelId)
            }
        }
        return grouped
    }

    private fun readItemFields(
        rows: List<Map<String, Any?>>,
    ): Map<String, Map<String, String>> {
        val grouped = LinkedHashMap<String, LinkedHashMap<String, String>>()
        for (row in rows) {
            val itemId = row.text("item_id", "item_fields", "entity_fields")
            val fieldName = row.stringOrNull("name")?.trim().orEmpty()
            if (itemId.isEmpty() || fieldName.isEmpty()) continue
            val value = extractFieldValue(row) ?: continue
            grouped.getOrPut(itemId) { LinkedHashMap() }[fieldName] = value
        }
        return grouped
    }

    private fun readItems(
        rows: List<Map<String, Any?>>,
        locationOf: (Map<String, Any?>) -> String?,
        labelIdsByItem: Map<String, List<String>>,
        customFieldsByItem: Map<String, Map<String, String>>,
        warnings: MutableList<ImportRowWarning>,
    ): List<HomeboxBackupItem> {
        val result = mutableListOf<HomeboxBackupItem>()
        rows.forEachIndexed { idx, row ->
            val id = row.stringOrNull("id")?.trim().orEmpty()
            val name = row.stringOrNull("name")?.trim().orEmpty()
            if (id.isEmpty() || name.isEmpty()) {
                warnings.add(
                    ImportRowWarning(
                        rowNumber = idx + 1,
                        field = if (id.isEmpty()) "items.id" else "items.name",
                        message = "Skipped item with missing id or name",
                    ),
                )
                return@forEachIndexed
            }
            val rawQuantity = row.intOrNull("quantity")
            val quantity = if (rawQuantity == null || rawQuantity < 0) {
                if (rawQuantity != null) {
                    warnings.add(
                        ImportRowWarning(
                            rowNumber = idx + 1,
                            field = "items.quantity",
                            message = "Negative quantity $rawQuantity for '$name'; defaulted to 1",
                        ),
                    )
                }
                1
            } else {
                (row["quantity"] as? Double)?.takeIf { it % 1.0 != 0.0 }?.let { exact ->
                    warnings.add(ImportRowWarning(idx + 1, "entities.quantity", "Quantity $exact of '$name' was rounded up"))
                    ceil(exact).toInt()
                } ?: rawQuantity
            }
            result.add(
                HomeboxBackupItem(
                    homeboxId = id,
                    locationHomeboxId = locationOf(row),
                    assetId = assetId(row["asset_id"]),
                    name = name,
                    description = row.stringOrNull("description")?.trim().orEmpty(),
                    quantity = quantity,
                    manufacturer = row.stringOrNull("manufacturer")?.trim().orEmpty(),
                    modelNumber = row.stringOrNull("model_number")?.trim().orEmpty(),
                    serialNumber = row.stringOrNull("serial_number")?.trim().orEmpty(),
                    purchasePriceCents = parsePriceCents(row["purchase_price"]),
                    purchaseFrom = row.stringOrNull("purchase_from")?.trim().orEmpty(),
                    purchaseDate = date(row.text("purchase_date", "purchase_time")),
                    warrantyExpiresAt = date(row.text("warranty_expires")),
                    notes = row.stringOrNull("notes")?.trim().orEmpty(),
                    archived = row.booleanOrDefault("archived", false),
                    labelHomeboxIds = labelIdsByItem[id].orEmpty(),
                    customFields = customFieldsByItem[id].orEmpty(),
                ),
            )
        }
        return result
    }

    private fun readAttachments(
        rows: List<Map<String, Any?>>,
        warnings: MutableList<ImportRowWarning>,
    ): List<HomeboxBackupAttachment> {
        val result = mutableListOf<HomeboxBackupAttachment>()
        // Homebox exports rows in no useful order. The oldest photo has to come first.
        rows.withIndex().sortedBy { it.value.text("created_at") }.forEach { (idx, row) ->
            if (row.text("type") == "thumbnail") return@forEach
            val itemId = row.text("item_id", "item_attachments", "entity_attachments")
            val path = row.stringOrNull("path")?.trim().orEmpty()
            if (itemId.isEmpty() || path.isEmpty()) {
                warnings.add(
                    ImportRowWarning(
                        rowNumber = idx + 1,
                        field = "attachments",
                        message = "Skipped attachment with missing item_id or path",
                    ),
                )
                return@forEach
            }
            val filename = row.stringOrNull("filename")?.trim()?.takeIf { it.isNotEmpty() }
                ?: row.stringOrNull("name")?.trim()?.takeIf { it.isNotEmpty() }
                ?: row.text("title").takeIf { '.' in it }
                ?: path.replace('\\', '/').substringAfterLast('/')
            result.add(
                HomeboxBackupAttachment(
                    homeboxId = row.stringOrNull("id")?.trim()?.takeIf { it.isNotEmpty() },
                    itemHomeboxId = itemId,
                    relativePath = path,
                    title = row.stringOrNull("title")?.trim().orEmpty(),
                    originalFilename = filename,
                    mimeType = row.stringOrNull("mime_type")?.trim().orEmpty(),
                    isPrimary = row.booleanOrDefault("primary", false),
                ),
            )
        }
        return result
    }

    private fun quoteIdentifier(name: String): String =
        "\"${name.replace("\"", "\"\"")}\""

    private fun extractFieldValue(row: Map<String, Any?>): String? {
        when (row.stringOrNull("type")?.trim()?.lowercase()) {
            "text" -> return row.stringOrNull("text_value")?.trim()?.takeIf { it.isNotEmpty() }
            "number" -> return row["number_value"]?.let(::formatNumber)
            "boolean" -> return row["boolean_value"]?.let { parseBoolean(it)?.toString() }
            "time" -> return row.stringOrNull("time_value")?.trim()?.takeIf { it.isNotEmpty() }
        }
        row.stringOrNull("text_value")?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        row["number_value"]?.let { raw -> formatNumber(raw)?.let { return it } }
        row.stringOrNull("time_value")?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        row["boolean_value"]?.let { raw -> parseBoolean(raw)?.let { return it.toString() } }
        return row.stringOrNull("value")?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun formatNumber(raw: Any): String? =
        when (raw) {
            is Int, is Long, is Short, is Byte -> raw.toString()
            is Number -> {
                val decimal = BigDecimal.valueOf(raw.toDouble()).stripTrailingZeros()
                decimal.toPlainString()
            }

            is String -> raw.trim().takeIf { it.isNotEmpty() }
            else -> null
        }

    private fun parsePriceCents(raw: Any?): Long? {
        val decimal = when (raw) {
            null -> return null
            is Number -> try {
                BigDecimal.valueOf(raw.toDouble())
            } catch (_: NumberFormatException) {
                return null
            }

            is String -> {
                val trimmed = raw.trim()
                if (trimmed.isEmpty()) return null
                return HomeboxCsvParser.parsePriceCents(trimmed)
            }

            else -> return null
        }
        return if (decimal < BigDecimal.ZERO) {
            null
        } else {
            try {
                decimal.multiply(BigDecimal(100))
                    .setScale(0, RoundingMode.HALF_UP)
                    .longValueExact()
            } catch (_: ArithmeticException) {
                null
            }
        }
    }

    private fun parseBoolean(raw: Any?): Boolean? =
        when (raw) {
            is Boolean -> raw
            is Number -> raw.toLong() != 0L
            is String -> HomeboxCsvParser.parseBoolean(raw)
            else -> null
        }

    /** Homebox numbers assets, prints them as 001-042 and uses 0 for none. */
    private fun assetId(raw: Any?): String? = when (raw) {
        null, is ByteArray -> null
        is Number -> raw.toLong().takeIf { it > 0 }?.let { "%06d".format(Locale.ROOT, it) }?.let { it.take(3) + "-" + it.drop(3) }
        else -> raw.toString().trim().ifEmpty { null }
    }

    /** Drops the time of day. Year 1 is how Homebox writes "no date". */
    private fun date(raw: String): String? = when {
        raw.isEmpty() || raw.startsWith("0001-01-01") -> null
        ISO_DATE.containsMatchIn(raw) -> raw.take(10)
        else -> raw
    }

    /** The first of [keys] that has a value, or an empty string. */
    private fun Map<String, Any?>.text(vararg keys: String): String =
        keys.firstNotNullOfOrNull { key -> stringOrNull(key)?.trim()?.ifEmpty { null } }.orEmpty()

    private fun Map<String, Any?>.stringOrNull(key: String): String? =
        when (val value = this[key]) {
            null -> null
            is String -> value
            is ByteArray -> null
            else -> value.toString()
        }

    private fun Map<String, Any?>.intOrNull(key: String): Int? =
        when (val value = this[key]) {
            is Number -> value.toInt()
            is String -> value.trim().toIntOrNull()
            else -> null
        }

    private fun Map<String, Any?>.booleanOrDefault(key: String, default: Boolean): Boolean =
        parseBoolean(this[key]) ?: default

    companion object {
        private val ITEM_PARENT = arrayOf("item_children", "entity_children")
        private val ITEM_LOCATION = arrayOf("location_id", "location_items", "entity_location_entities")
        private val ISO_DATE = Regex("^\\d{4}-\\d{2}-\\d{2}(?=$|[T ])")
        private const val DEFAULT_COLOR = "#607D8B"
        private val HEX_COLOR_REGEX = Regex("^#?([0-9a-fA-F]{6})$")

        internal fun normalizeColorHex(raw: String?): String {
            val trimmed = raw?.trim().orEmpty()
            val match = HEX_COLOR_REGEX.matchEntire(trimmed) ?: return DEFAULT_COLOR
            return "#${match.groupValues[1].uppercase()}"
        }
    }
}
