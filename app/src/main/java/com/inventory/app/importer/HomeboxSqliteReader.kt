package com.inventory.app.importer

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.inventory.app.model.ImportRowWarning
import java.io.Closeable
import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode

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

class HomeboxSqliteReader {
    fun read(runner: SqliteQueryRunner): HomeboxBackupData {
        val warnings = mutableListOf<ImportRowWarning>()
        val tables = runner.query("SELECT name FROM sqlite_master WHERE type = 'table'")
            .mapNotNull { it.stringOrNull("name") }
            .associateBy { it.lowercase() }

        val locations = readLocations(runner, tables["locations"], warnings)
        val labels = readLabels(runner, tables["labels"], warnings)
        val labelIdsByItem = readItemLabels(runner, tables["items_labels"])
        val customFieldsByItem = readItemFields(runner, tables["item_fields"])
        val items = readItems(runner, tables["items"], labelIdsByItem, customFieldsByItem, warnings)
        val attachments = readAttachments(runner, tables["attachments"], warnings)

        return HomeboxBackupData(
            locations = locations,
            labels = labels,
            items = items,
            attachments = attachments,
            warnings = warnings,
        )
    }

    private fun readLocations(
        runner: SqliteQueryRunner,
        tableName: String?,
        warnings: MutableList<ImportRowWarning>,
    ): List<HomeboxBackupLocation> {
        val rows = queryExistingColumns(
            runner = runner,
            tableName = tableName,
            wantedColumns = listOf("id", "name", "description", "parent_id"),
        )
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
                    parentHomeboxId = row.stringOrNull("parent_id")?.trim()?.takeIf { it.isNotEmpty() },
                    name = name,
                    description = row.stringOrNull("description")?.trim().orEmpty(),
                ),
            )
        }
        return result
    }

    private fun readLabels(
        runner: SqliteQueryRunner,
        tableName: String?,
        warnings: MutableList<ImportRowWarning>,
    ): List<HomeboxBackupLabel> {
        val rows = queryExistingColumns(
            runner = runner,
            tableName = tableName,
            wantedColumns = listOf("id", "name", "description", "color"),
        )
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
        runner: SqliteQueryRunner,
        tableName: String?,
    ): Map<String, List<String>> {
        val rows = queryExistingColumns(
            runner = runner,
            tableName = tableName,
            wantedColumns = listOf("item_id", "label_id"),
        )
        val grouped = LinkedHashMap<String, MutableList<String>>()
        for (row in rows) {
            val itemId = row.stringOrNull("item_id")?.trim().orEmpty()
            val labelId = row.stringOrNull("label_id")?.trim().orEmpty()
            if (itemId.isEmpty() || labelId.isEmpty()) continue
            val list = grouped.getOrPut(itemId) { mutableListOf() }
            if (labelId !in list) {
                list.add(labelId)
            }
        }
        return grouped
    }

    private fun readItemFields(
        runner: SqliteQueryRunner,
        tableName: String?,
    ): Map<String, Map<String, String>> {
        val rows = queryExistingColumns(
            runner = runner,
            tableName = tableName,
            wantedColumns = listOf("item_id", "name", "type", "text_value", "number_value", "boolean_value", "time_value", "value"),
        )
        val grouped = LinkedHashMap<String, LinkedHashMap<String, String>>()
        for (row in rows) {
            val itemId = row.stringOrNull("item_id")?.trim().orEmpty()
            val fieldName = row.stringOrNull("name")?.trim().orEmpty()
            if (itemId.isEmpty() || fieldName.isEmpty()) continue
            val value = extractFieldValue(row) ?: continue
            grouped.getOrPut(itemId) { LinkedHashMap() }[fieldName] = value
        }
        return grouped
    }

    private fun readItems(
        runner: SqliteQueryRunner,
        tableName: String?,
        labelIdsByItem: Map<String, List<String>>,
        customFieldsByItem: Map<String, Map<String, String>>,
        warnings: MutableList<ImportRowWarning>,
    ): List<HomeboxBackupItem> {
        val rows = queryExistingColumns(
            runner = runner,
            tableName = tableName,
            wantedColumns = listOf(
                "id",
                "name",
                "description",
                "location_id",
                "asset_id",
                "quantity",
                "manufacturer",
                "model_number",
                "serial_number",
                "purchase_price",
                "purchase_from",
                "purchase_time",
                "warranty_expires",
                "notes",
                "archived",
            ),
        )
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
                rawQuantity
            }
            result.add(
                HomeboxBackupItem(
                    homeboxId = id,
                    locationHomeboxId = row.stringOrNull("location_id")?.trim()?.takeIf { it.isNotEmpty() },
                    assetId = row.stringOrNull("asset_id")?.trim()?.takeIf { it.isNotEmpty() },
                    name = name,
                    description = row.stringOrNull("description")?.trim().orEmpty(),
                    quantity = quantity,
                    manufacturer = row.stringOrNull("manufacturer")?.trim().orEmpty(),
                    modelNumber = row.stringOrNull("model_number")?.trim().orEmpty(),
                    serialNumber = row.stringOrNull("serial_number")?.trim().orEmpty(),
                    purchasePriceCents = parsePriceCents(row["purchase_price"]),
                    purchaseFrom = row.stringOrNull("purchase_from")?.trim().orEmpty(),
                    purchaseDate = row.stringOrNull("purchase_time")?.trim()?.takeIf { it.isNotEmpty() },
                    warrantyExpiresAt = row.stringOrNull("warranty_expires")?.trim()?.takeIf { it.isNotEmpty() },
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
        runner: SqliteQueryRunner,
        tableName: String?,
        warnings: MutableList<ImportRowWarning>,
    ): List<HomeboxBackupAttachment> {
        val rows = queryExistingColumns(
            runner = runner,
            tableName = tableName,
            wantedColumns = listOf("id", "item_id", "path", "title", "filename", "name", "mime_type", "primary"),
        )
        val result = mutableListOf<HomeboxBackupAttachment>()
        rows.forEachIndexed { idx, row ->
            val itemId = row.stringOrNull("item_id")?.trim().orEmpty()
            val path = row.stringOrNull("path")?.trim().orEmpty()
            if (itemId.isEmpty() || path.isEmpty()) {
                warnings.add(
                    ImportRowWarning(
                        rowNumber = idx + 1,
                        field = "attachments",
                        message = "Skipped attachment with missing item_id or path",
                    ),
                )
                return@forEachIndexed
            }
            val filename = row.stringOrNull("filename")?.trim()?.takeIf { it.isNotEmpty() }
                ?: row.stringOrNull("name")?.trim()?.takeIf { it.isNotEmpty() }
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

    private fun queryExistingColumns(
        runner: SqliteQueryRunner,
        tableName: String?,
        wantedColumns: List<String>,
    ): List<Map<String, Any?>> {
        if (tableName == null) return emptyList()
        val quotedTable = quoteIdentifier(tableName)
        val tableInfo = runner.query("PRAGMA table_info($quotedTable)")
        val existingColumns = tableInfo.mapNotNull { it.stringOrNull("name")?.lowercase() }.toSet()
        val selected = wantedColumns.filter { it in existingColumns }
        if (selected.isEmpty()) return emptyList()
        val columnList = selected.joinToString(", ") { quoteIdentifier(it) }
        return runner.query("SELECT $columnList FROM $quotedTable")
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
        private const val DEFAULT_COLOR = "#607D8B"
        private val HEX_COLOR_REGEX = Regex("^#?([0-9a-fA-F]{6})$")

        internal fun normalizeColorHex(raw: String?): String {
            val trimmed = raw?.trim().orEmpty()
            val match = HEX_COLOR_REGEX.matchEntire(trimmed) ?: return DEFAULT_COLOR
            return "#${match.groupValues[1].uppercase()}"
        }
    }
}
