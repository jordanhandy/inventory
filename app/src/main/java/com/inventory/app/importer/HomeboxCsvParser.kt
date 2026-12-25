package com.inventory.app.importer

import com.inventory.app.model.ImportRowWarning
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.math.BigDecimal
import java.math.RoundingMode

data class ParsedHomeboxItem(
    val rowNumber: Int,
    val name: String,
    val description: String = "",
    val locationPath: List<String> = emptyList(),
    val labels: List<String> = emptyList(),
    val assetId: String? = null,
    val quantity: Int? = null,
    val purchasePriceCents: Long? = null,
    val currency: String? = null,
    val purchaseFrom: String = "",
    val purchaseDate: String? = null,
    val manufacturer: String = "",
    val modelNumber: String = "",
    val serialNumber: String = "",
    val notes: String = "",
    val warrantyExpiresAt: String? = null,
    val archived: Boolean? = null,
    val customFields: Map<String, String> = emptyMap(),
)

data class HomeboxCsvParseResult(
    val items: List<ParsedHomeboxItem>,
    val warnings: List<ImportRowWarning>,
)

class HomeboxCsvParser {
    fun parse(inputStream: InputStream): HomeboxCsvParseResult =
        InputStreamReader(inputStream, Charsets.UTF_8).use { reader ->
            parse(reader)
        }

    fun parse(reader: Reader): HomeboxCsvParseResult {
        val buffered = reader as? BufferedReader ?: BufferedReader(reader)
        val csvReader = StreamingCsvReader(buffered)
        val headerRecord = csvReader.nextRecord() ?: return HomeboxCsvParseResult(emptyList(), emptyList())
        val headers = headerRecord.fields.map { raw ->
            val trimmed = raw.trim()
            HeaderInfo(rawName = trimmed, normalized = normalizeHeader(trimmed))
        }

        val items = mutableListOf<ParsedHomeboxItem>()
        val warnings = mutableListOf<ImportRowWarning>()

        while (true) {
            val record = csvReader.nextRecord() ?: break
            val fields = record.fields
            val rowNumber = record.rowNumber
            if (fields.all { it.isBlank() }) continue

            var name = ""
            var description = ""
            var locationPath: List<String> = emptyList()
            var labels: List<String> = emptyList()
            var assetId: String? = null
            var quantity: Int? = null
            var purchasePriceCents: Long? = null
            var currency: String? = null
            var purchaseFrom = ""
            var purchaseDate: String? = null
            var manufacturer = ""
            var modelNumber = ""
            var serialNumber = ""
            var notes = ""
            var warrantyExpiresAt: String? = null
            var archived: Boolean? = null
            val customFields = LinkedHashMap<String, String>()

            for (i in headers.indices) {
                val header = headers[i]
                if (header.rawName.isBlank()) continue
                val value = fields.getOrNull(i)?.trim().orEmpty()
                if (value.isEmpty()) continue

                when (header.normalized) {
                    "name" -> name = value
                    "description" -> description = value
                    "location" -> locationPath = parseLocationPath(value)
                    "labels" -> labels = parseLabels(value)
                    "asset_id", "assetid" -> assetId = value
                    "quantity" -> {
                        val parsed = value.toIntOrNull()
                        if (parsed == null || parsed < 0) {
                            warnings.add(
                                ImportRowWarning(
                                    rowNumber = rowNumber,
                                    field = "quantity",
                                    message = "Invalid quantity '$value'",
                                ),
                            )
                        } else {
                            quantity = parsed
                        }
                    }

                    "purchase_price", "purchaseprice" -> {
                        val cents = parsePriceCents(value)
                        if (cents == null) {
                            warnings.add(
                                ImportRowWarning(
                                    rowNumber = rowNumber,
                                    field = "purchase_price",
                                    message = "Invalid purchase_price '$value'",
                                ),
                            )
                        } else {
                            purchasePriceCents = cents
                        }
                    }

                    "currency" -> currency = value.uppercase()
                    "purchase_from", "purchasefrom" -> purchaseFrom = value
                    "purchase_time", "purchasetime", "purchase_date", "purchasedate" -> purchaseDate = value
                    "manufacturer" -> manufacturer = value
                    "model_number", "modelnumber" -> modelNumber = value
                    "serial_number", "serialnumber" -> serialNumber = value
                    "notes" -> notes = value
                    "warranty_expires", "warrantyexpires", "warranty_expires_at", "warrantyexpiresat" -> {
                        warrantyExpiresAt = value
                    }

                    "import_ref", "importref" -> Unit // Homebox deduplication key; not a custom field
                    "archived" -> {
                        val parsed = parseBoolean(value)
                        if (parsed == null) {
                            warnings.add(
                                ImportRowWarning(
                                    rowNumber = rowNumber,
                                    field = "archived",
                                    message = "Invalid archived flag '$value'",
                                ),
                            )
                        } else {
                            archived = parsed
                        }
                    }

                    else -> {
                        if (header.normalized == "field.currency") {
                            if (currency == null) currency = value.uppercase()
                        } else if (header.normalized.startsWith("field.")) {
                            val fieldName = header.rawName
                                .removePrefix("HB.field.")
                                .removePrefix("hb.field.")
                                .removePrefix("field.")
                                .trim()
                            if (fieldName.isNotEmpty()) {
                                customFields[fieldName] = value
                            }
                        } else {
                            customFields[header.rawName] = value
                        }
                    }
                }
            }

            if (name.isBlank()) {
                warnings.add(
                    ImportRowWarning(
                        rowNumber = rowNumber,
                        field = "name",
                        message = "Missing item name; row skipped",
                    ),
                )
                continue
            }

            items.add(
                ParsedHomeboxItem(
                    rowNumber = rowNumber,
                    name = name,
                    description = description,
                    locationPath = locationPath,
                    labels = labels,
                    assetId = assetId,
                    quantity = quantity,
                    purchasePriceCents = purchasePriceCents,
                    currency = currency,
                    purchaseFrom = purchaseFrom,
                    purchaseDate = purchaseDate,
                    manufacturer = manufacturer,
                    modelNumber = modelNumber,
                    serialNumber = serialNumber,
                    notes = notes,
                    warrantyExpiresAt = warrantyExpiresAt,
                    archived = archived,
                    customFields = customFields,
                ),
            )
        }

        return HomeboxCsvParseResult(items = items, warnings = warnings)
    }

    private data class HeaderInfo(
        val rawName: String,
        val normalized: String,
    )

    private data class CsvRecord(
        val rowNumber: Int,
        val fields: List<String>,
    )

    private class StreamingCsvReader(
        private val reader: BufferedReader,
    ) {
        private var pushback: Int = NO_CHAR
        private var bomChecked: Boolean = false
        private var currentRowNumber: Int = 0

        fun nextRecord(): CsvRecord? {
            while (true) {
                val firstChar = readChar()
                if (firstChar == EOF) return null

                // Skip empty unquoted lines while preserving logical row numbering.
                if (firstChar == '\r'.code || firstChar == '\n'.code) {
                    consumeCrLf(firstChar)
                    currentRowNumber++
                    continue
                }

                currentRowNumber++
                val startRow = currentRowNumber
                val fields = mutableListOf<String>()
                val field = StringBuilder()
                var inQuotes = false
                var atFieldStart = true
                var hadQuotes = false
                var ch = firstChar

                while (true) {
                    if (inQuotes) {
                        when (ch) {
                            EOF -> {
                                fields.add(field.toString())
                                return CsvRecord(startRow, fields)
                            }

                            '"'.code -> {
                                val next = readChar()
                                if (next == '"'.code) {
                                    field.append('"')
                                } else {
                                    inQuotes = false
                                    if (next != EOF) {
                                        ch = next
                                        continue
                                    }
                                    fields.add(field.toString())
                                    return CsvRecord(startRow, fields)
                                }
                            }

                            '\r'.code -> {
                                consumeCrLf(ch)
                                field.append('\n')
                            }

                            else -> field.append(ch.toChar())
                        }
                    } else {
                        when (ch) {
                            EOF -> {
                                if (fields.isNotEmpty() || field.isNotEmpty() || hadQuotes) {
                                    fields.add(field.toString())
                                    return CsvRecord(startRow, fields)
                                }
                                return null
                            }

                            '"'.code -> {
                                if (atFieldStart) {
                                    inQuotes = true
                                    hadQuotes = true
                                    atFieldStart = false
                                } else {
                                    field.append('"')
                                }
                            }

                            ','.code -> {
                                fields.add(field.toString())
                                field.setLength(0)
                                atFieldStart = true
                                hadQuotes = false
                            }

                            '\r'.code, '\n'.code -> {
                                consumeCrLf(ch)
                                fields.add(field.toString())
                                return CsvRecord(startRow, fields)
                            }

                            else -> {
                                field.append(ch.toChar())
                                atFieldStart = false
                            }
                        }
                    }

                    ch = readChar()
                }
            }
        }

        private fun consumeCrLf(ch: Int) {
            if (ch == '\r'.code) {
                val next = readChar()
                if (next != '\n'.code && next != EOF) {
                    pushback = next
                }
            }
        }

        private fun readChar(): Int {
            val ch = if (pushback != NO_CHAR) {
                val c = pushback
                pushback = NO_CHAR
                c
            } else {
                reader.read()
            }
            if (!bomChecked) {
                bomChecked = true
                if (ch == UTF8_BOM.code) {
                    return reader.read()
                }
            }
            return ch
        }

        companion object {
            private const val EOF = -1
            private const val NO_CHAR = -2
            private const val UTF8_BOM = '\uFEFF'
        }
    }

    companion object {
        private val LOCATION_SEPARATOR = Regex("[/>]")
        private val LABEL_SEPARATOR = Regex("[,;]")
        private val CURRENCY_SYMBOL_PREFIX = Regex("^[$€£¥]")

        internal fun normalizeHeader(raw: String): String =
            raw.trim().lowercase().removePrefix("hb.").trim()

        internal fun parseLocationPath(raw: String): List<String> =
            raw.split(LOCATION_SEPARATOR)
                .map { it.trim() }
                .filter { it.isNotEmpty() }

        internal fun parseLabels(raw: String): List<String> =
            raw.split(LABEL_SEPARATOR)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase() }

        internal fun parsePriceCents(raw: String): Long? {
            val cleaned = raw.trim()
                .replace(CURRENCY_SYMBOL_PREFIX, "")
                .replace(",", "")
                .trim()
            if (cleaned.isEmpty()) return null
            return try {
                val decimal = BigDecimal(cleaned)
                if (decimal < BigDecimal.ZERO) return null
                decimal.multiply(BigDecimal(100))
                    .setScale(0, RoundingMode.HALF_UP)
                    .longValueExact()
            } catch (_: NumberFormatException) {
                null
            } catch (_: ArithmeticException) {
                null
            }
        }

        internal fun parseBoolean(raw: String): Boolean? =
            when (raw.trim().lowercase()) {
                "true", "1", "yes", "y" -> true
                "false", "0", "no", "n" -> false
                else -> null
            }
    }
}
