package com.inventory.app.ai

import java.lang.Character.UnicodeScript
import java.text.Normalizer
import java.util.Currency

/** Replaces private inventory values with placeholders such as `[SERIAL_1]`, and remembers what they stood for. */
internal class Redactor(source: Retrieval, shareableFields: Set<String>) {
    enum class Kind(val label: String) {
        SERIAL("serial numbers"), ASSET("asset IDs"), PRICE("prices"), TOTAL("totals"),
        VENDOR("vendors"), LOCATION("locations"), FIELD("custom fields"), NOTE("notes"),
    }

    /** [key] is what to look for in [Folded.chars]. [fits] then checks the characters around and between. */
    private class Known(val kind: Kind, val value: String, val key: String, val fits: (text: Folded, at: Int) -> Boolean)

    private class Match(val start: Int, val end: Int, val kind: Kind, val value: String)

    private val shareable = shareableFields.mapTo(mutableSetOf()) { it.trim().lowercase() }
    private val placeholders = linkedMapOf<Pair<Kind, String>, String>()

    /** By the first two characters, so a text is compared with few values, however large the inventory is. */
    private val known: Map<String, List<Known>>
    private val money: Regex

    /** Placeholder name, without brackets, to the original value. */
    val originals = mutableMapOf<String, String>()

    init {
        val found = linkedMapOf<Pair<Kind, String>, List<Known>>()
        fun add(kind: Kind, raw: String?) {
            val value = normalize(raw.orEmpty())
            if (value.isNotEmpty()) found.getOrPut(kind to value.lowercase()) { spellings(kind, value) }
        }
        source.allLocations.forEach { add(Kind.LOCATION, it.name) }
        val currencies = Currency.getAvailableCurrencies().mapTo(mutableSetOf()) { it.currencyCode }
        for (item in source.allItems.map { it.item }) {
            add(Kind.SERIAL, item.serialNumber)
            add(Kind.ASSET, item.assetId)
            add(Kind.VENDOR, item.purchaseFrom)
            add(Kind.NOTE, item.notes)
            item.customFields.forEach { (key, value) -> if (!isShareable(key)) add(Kind.FIELD, value) }
            item.purchasePriceCents?.let { cents -> found.getOrPut(Kind.PRICE to "$cents") { amounts(cents) } }
            item.currency.trim().uppercase().takeIf { c -> c.length == 3 && c.all { it in 'A'..'Z' } }?.let(currencies::add)
        }
        known = found.values.flatten().groupBy { it.key.take(2) }

        val number = """\p{N}(?:[\p{N}$POINTS$GROUPS]*\p{N})?(?: \p{N}{3}(?!\p{N}))*(?:[$POINTS]\p{N}{1,2}(?!\p{N}))?"""
        val code = "(?-i:${currencies.joinToString("|")})"
        val before = """(?<![\p{L}\p{N}])"""
        money = Regex(
            """\p{Sc}\s?$number|$before(?:$code|rs\.?|kr\.?)\s?$number|(?<![\p{L}\p{N}.,])$number\s?""" +
                """(?:\p{Sc}|(?:$code|dollars?|euros?|pounds?|bucks|quid|cents|kr|rupees|francs|yen)(?![\p{L}\p{N}]))""",
            RegexOption.IGNORE_CASE,
        )
    }

    fun isShareable(field: String) = field.trim().lowercase() in shareable

    /** The placeholder for a value that is private as a whole. */
    fun value(kind: Kind, raw: String): String {
        val value = normalize(raw)
        return "[" + placeholders.getOrPut(kind to value.lowercase()) {
            "${kind.name}_${placeholders.keys.count { it.first == kind } + 1}".also { originals[it] = value }
        } + "]"
    }

    /** Replaces every known private value and every amount of money inside free text. */
    fun text(raw: String, decimalsAreMoney: Boolean = false): String {
        val text = normalize(raw)
        val folded = Folded(text)
        val matches = mutableListOf<Match>()
        for (at in 0 until folded.chars.length - 1) {
            known[folded.chars.substring(at, at + 2)]?.forEach {
                if (folded.chars.startsWith(it.key, at) && it.fits(folded, at)) {
                    matches += Match(folded.starts[at], folded.ends[at + it.key.length - 1], it.kind, it.value)
                }
            }
        }
        for (regex in if (decimalsAreMoney) listOf(money, DECIMAL) else listOf(money)) {
            regex.findAll(text).mapTo(matches) { Match(it.range.first, it.range.last + 1, Kind.PRICE, it.value) }
        }

        // Longest first, so "Garage Shelf" wins over "Garage". Values that overlap are both replaced, so no part of either stays.
        matches.sortWith(compareBy({ it.start }, { -it.end }))
        return buildString {
            var done = 0
            for (match in matches) {
                if (match.end <= done) continue
                append(if (match.start < done) " " else text.substring(done, match.start))
                append(value(match.kind, match.value))
                done = match.end
            }
            append(text, done, text.length)
        }
    }

    /** The value itself and its irregular English plurals. */
    private fun spellings(kind: Kind, value: String): List<Known> {
        val folded = Folded(value)
        val key = folded.chars
        // A single letter or a yes/no value says nothing on its own, and replacing it would blank out normal words.
        if (key.length < 2 || value.lowercase() in PLAIN_ANSWERS) return emptyList()
        // A long serial number is found inside other text and with other groups, as in "SN1234 5678".
        val glued = (kind == Kind.SERIAL || kind == Kind.ASSET) && key.length >= 6
        val breaks = key.indices.filterTo(mutableSetOf()) {
            it > 0 && (folded.gap(it) > 0 || key[it].isDigit() != key[it - 1].isDigit())
        }
        val widest = maxOf(3, breaks.maxOfOrNull(folded::gap) ?: 0)
        val plurals = when {
            key.endsWith("y") -> listOf(key.dropLast(1) + "ies")
            key.endsWith("f") -> listOf(key.dropLast(1) + "ves")
            key.endsWith("fe") -> listOf(key.dropLast(2) + "ves")
            else -> emptyList()
        }
        return (listOf(key) + plurals).map { spelling ->
            Known(kind, value, spelling) { text, at ->
                val end = at + spelling.length
                (glued || text.isEdge(at) && text.endsWord(end)) &&
                    (at + 1 until end).all { text.gap(it) == 0 || (glued || it - at in breaks) && text.gap(it) <= widest }
            }
        }
    }

    /** Amounts written with a currency are caught by [money]. This finds a bare "1299", "1,299.00", "49.99" or "49.9". */
    private fun amounts(cents: Long): List<Known> {
        if (cents <= 0) return emptyList()
        val whole = (cents / 100).toString()
        val fraction = (cents % 100).toString().padStart(2, '0')
        val fractions = buildList {
            add(fraction)
            // A bare "20" is more often a size than a price.
            if (whole.length > 2) add("")
            if (fraction[1] == '0' && (fraction != "00" || whole.length > 2)) add(fraction.take(1))
        }
        return fractions.filter { (whole + it).length > 1 }.map { digits ->
            Known(Kind.PRICE, "$whole.$fraction", whole + digits) { text, at ->
                val point = at + whole.length
                val end = point + digits.length
                text.isEdge(at) && !text.isPoint(at) && text.isEdge(end) && !text.isPoint(end) && (at + 1 until end).all {
                    if (it == point) text.isPoint(it) else text.gap(it) == 0 || it < point && text.gap(it) == 1 && text.before(it) in "$POINTS$GROUPS "
                }
            }
        }
    }

    /**
     * The letters and digits of [source] in lower case and without accents, each with its place in [source]. Everything
     * between them is a gap, so "ABC-123", "abc 123" and "ABC123" all read as "abc123".
     */
    private class Folded(private val source: String) {
        val chars: String
        val starts: IntArray
        val ends: IntArray

        init {
            val text = StringBuilder()
            val from = mutableListOf<Int>()
            val to = mutableListOf<Int>()
            var at = 0
            while (at < source.length) {
                val point = source.codePointAt(at)
                val next = at + Character.charCount(point)
                if (Character.isLetterOrDigit(point)) {
                    fold(point).forEach { text.append(it); from += at; to += next }
                } else if (Character.getType(point) in MARKS && to.lastOrNull() == at) {
                    var last = to.size - 1
                    while (last >= 0 && to[last] == at) to[last--] = next // The mark belongs to the letter before it.
                }
                at = next
            }
            chars = text.toString()
            starts = from.toIntArray()
            ends = to.toIntArray()
        }

        /** How many other characters stand before this one. */
        fun gap(at: Int) = if (at == 0) 0 else maxOf(0, starts[at] - ends[at - 1])

        fun before(at: Int) = source[starts[at] - 1]

        /** Whether a word can start or end here. Scripts without spaces, and endings joined to a name, count as an edge. */
        fun isEdge(at: Int) = at == 0 || at == chars.length || gap(at) > 0 || isUnspaced(chars[at]) || isUnspaced(chars[at - 1])

        /** Also allows a plural ending. */
        fun endsWord(at: Int) = isEdge(at) || listOf("s", "es").any {
            chars.startsWith(it, at) && isEdge(at + it.length) && (at until at + it.length).all { i -> gap(i) == 0 }
        }

        /** Whether a decimal point or comma joins the digits on both sides. */
        fun isPoint(at: Int) = at in 1 until chars.length && gap(at) == 1 && before(at) in POINTS && chars[at].isDigit() && chars[at - 1].isDigit()

        private fun fold(point: Int): String {
            if (Character.isDigit(point)) return Character.digit(point, 10).toString()
            val bare = Normalizer.normalize(String(Character.toChars(point)), Normalizer.Form.NFKD)
                .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
            // Upper case first turns "ß" into "ss". Composing again keeps Korean syllables whole.
            return Normalizer.normalize(bare, Normalizer.Form.NFC).uppercase().lowercase()
        }

        private fun isUnspaced(char: Char) = UnicodeScript.of(char.code) in UNSPACED
    }

    private companion object {
        /** Decimal separators, with the Arabic one. */
        const val POINTS = ".,\u066B"
        const val GROUPS = "'\u2019\u066C"
        val DECIMAL = Regex("""(?<![\p{L}\p{N}.,])\p{N}[\p{N},.']*[.,]\p{N}{2}(?!\p{N})""")
        val PLAIN_ANSWERS = setOf("yes", "no", "true", "false", "none", "n/a", "na")
        val MARKS = setOf(Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK).map { it.toInt() }
        val UNSPACED = setOf(
            UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA, UnicodeScript.THAI, UnicodeScript.HANGUL,
        )
    }
}

private val INVISIBLE = Regex("""\p{Cf}""")
private val SPACE = Regex("""[\s\p{Z}\p{Cc}]+""")

/** One line, without look-alike or invisible characters that would hide a match. */
internal fun normalize(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFKC).replace(INVISIBLE, "").replace(SPACE, " ").trim()
