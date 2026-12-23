package com.inventory.app.ai

import com.inventory.app.model.InventoryRepository
import com.inventory.app.model.Item
import com.inventory.app.model.ItemDetail
import com.inventory.app.model.ItemQuery
import com.inventory.app.model.Location
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.time.LocalDate

const val MAX_CONTEXT_ITEMS = 12
const val WARRANTY_WINDOW_DAYS = 90L
private const val MAX_GROUPS = 5

/** [path] is the item's location from the outermost place inwards. */
data class ItemContext(val detail: ItemDetail, val path: List<String>)

/** Exact figures worked out by the app. Totals are price times quantity, per currency. */
data class Facts(val items: Int, val units: Long, val totals: Map<String, BigDecimal>, val unpriced: Int)

data class LocationFacts(val path: List<String>, val facts: Facts)

data class LabelFacts(val name: String, val facts: Facts)

enum class Ranking { WARRANTY, PRICIEST, CHEAPEST }

data class Retrieval(
    val items: List<ItemContext>,
    val matchCount: Int,
    val overall: Facts,
    val archivedItems: Int,
    /** Items that match every search word, or null when the question had no search words. */
    val matchingAll: Facts?,
    val locations: List<LocationFacts>,
    val labels: List<LabelFacts>,
    val warrantiesExpiringSoon: Int,
    val warrantiesExpired: Int,
    /** What the question asks to rank by, or null for how well items match. */
    val ranking: Ranking?,
    /** The whole inventory, so that redaction knows every private value and not only those of the matches. */
    val allItems: List<ItemDetail>,
    val allLocations: List<Location>,
)

class InventoryRetriever(
    private val repository: InventoryRepository,
    private val today: () -> LocalDate = LocalDate::now,
) {
    private class Candidate(val context: ItemContext, val nameWords: Set<String>, val words: Set<String>) {
        val item: Item get() = context.detail.item
        fun matches(term: String) = words.any { it.startsWith(term) }
        fun nameMatches(term: String) = nameWords.any { it.startsWith(term) }
    }

    /** [previousQuestion] is used only when [question] names nothing itself, as in "How much did it cost?". */
    suspend fun retrieve(question: String, previousQuestion: String? = null): Retrieval = withContext(Dispatchers.Default) {
        // ponytail: scans the whole inventory for each question. Exact totals need it anyway; use SQL sums past ~50k items.
        val allItems = repository.listItems(ItemQuery(limit = Int.MAX_VALUE))
        val allLocations = repository.listLocations()
        val byId = allLocations.associateBy { it.id }
        val chains = allLocations.associate { it.id to chain(it, byId) }
        val candidates = allItems.map { detail ->
            val path = detail.item.locationId?.let(chains::get).orEmpty().map { it.name }
            val item = detail.item
            val searchable = listOf(
                item.description, item.notes, item.manufacturer, item.modelNumber, item.serialNumber,
                item.assetId.orEmpty(), item.purchaseFrom,
            ) + item.customFields.flatMap { listOf(it.key, it.value) } + path + detail.labels.map { it.name }
            val nameWords = words(item.name).toSet()
            Candidate(ItemContext(detail, path), nameWords, nameWords + searchable.flatMap(::words))
        }

        val asked = words(question)
        val ranking = when {
            asked.any { it.startsWith("warrant") || it.startsWith("expir") } -> Ranking.WARRANTY
            asked.any { it == "expensive" || it == "valuable" || it == "priciest" || it == "highest" } -> Ranking.PRICIEST
            asked.any { it.startsWith("cheap") || it == "lowest" } -> Ranking.CHEAPEST
            else -> null
        }
        val byPrice = ranking == Ranking.PRICIEST || ranking == Ranking.CHEAPEST
        val now = today()
        val tieBreak = when (ranking) {
            Ranking.WARRANTY -> compareBy<Candidate> { it.item.warranty()?.takeIf { d -> d >= now } ?: LocalDate.MAX }
            Ranking.PRICIEST -> compareByDescending { it.item.purchasePriceCents ?: -1 }
            Ranking.CHEAPEST -> compareBy { it.item.purchasePriceCents ?: Long.MAX_VALUE }
            null -> compareBy { it.item.archived }
        }.thenBy { it.item.archived }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.item.name }

        fun search(terms: List<String>): List<Candidate> = candidates
            .map { c -> Triple(c, terms.count(c::matches), terms.count(c::nameMatches)) }
            .filter { it.second > 0 }
            .sortedWith(
                compareByDescending<Triple<Candidate, Int, Int>> { it.second }.thenByDescending { it.third }
                    .thenBy(tieBreak) { it.first },
            )
            .map { it.first }

        val terms = searchTerms(asked)
        var matches = search(terms)
        if (matches.isEmpty() && !byPrice && previousQuestion != null) {
            matches = search(searchTerms(words(previousQuestion)))
        }
        if (matches.isEmpty()) {
            matches = when {
                ranking == Ranking.WARRANTY -> candidates.filter { !it.item.archived && it.item.warranty()?.let { d -> d >= now } == true }
                byPrice -> candidates.filter { !it.item.archived && it.item.purchasePriceCents != null }
                else -> emptyList()
            }.sortedWith(tieBreak)
        }

        val active = candidates.filter { !it.item.archived }
        val warranties = active.mapNotNull { it.item.warranty() }
        Retrieval(
            items = matches.take(MAX_CONTEXT_ITEMS).map { it.context },
            matchCount = matches.size,
            overall = facts(active),
            archivedItems = candidates.size - active.size,
            matchingAll = terms.takeIf { it.isNotEmpty() }?.let { all -> facts(active.filter { c -> all.all(c::matches) }) },
            locations = bestNamed(allLocations, terms) { it.name }.map { place ->
                LocationFacts(
                    chains.getValue(place.id).map { it.name },
                    facts(active.filter { c -> c.item.locationId?.let(chains::get).orEmpty().any { it.id == place.id } }),
                )
            },
            labels = bestNamed(repository.listLabels(), terms) { it.name }.map { label ->
                LabelFacts(label.name, facts(active.filter { c -> c.context.detail.labels.any { it.id == label.id } }))
            },
            warrantiesExpiringSoon = warranties.count { it in now..now.plusDays(WARRANTY_WINDOW_DAYS) },
            warrantiesExpired = warranties.count { it < now },
            ranking = ranking,
            allItems = allItems,
            allLocations = allLocations,
        )
    }

    private fun chain(start: Location, byId: Map<String, Location>): List<Location> {
        val seen = linkedMapOf<String, Location>()
        var next: Location? = start
        while (next != null && next.id !in seen) {
            seen[next.id] = next
            next = next.parentId?.let(byId::get)
        }
        return seen.values.reversed()
    }

    /** The entries whose names contain the most search words. */
    private fun <T> bestNamed(all: List<T>, terms: List<String>, name: (T) -> String): List<T> {
        val scored = all.map { entry -> entry to words(name(entry)).let { w -> terms.count { t -> w.any { it.startsWith(t) } } } }
        val best = scored.maxOfOrNull { it.second } ?: 0
        return if (best == 0) emptyList() else scored.filter { it.second == best }.take(MAX_GROUPS).map { it.first }
    }

    private fun facts(of: List<Candidate>): Facts {
        val totals = sortedMapOf<String, BigDecimal>()
        for (c in of) {
            val cents = c.item.purchasePriceCents ?: continue
            totals.merge(c.item.currency.uppercase(), BigDecimal.valueOf(cents, 2) * c.item.quantity.toBigDecimal(), BigDecimal::add)
        }
        return Facts(of.size, of.sumOf { it.item.quantity.toLong() }, totals, of.count { it.item.purchasePriceCents == null })
    }

    private fun Item.warranty(): LocalDate? =
        warrantyExpiresAt?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }

    private companion object {
        val WORD = Regex("[\\p{L}\\p{N}]+")

        fun words(text: String): List<String> = WORD.findAll(text.lowercase()).map { it.value }.toList()

        fun searchTerms(words: List<String>): List<String> =
            words.filter { it !in STOP_WORDS && (it.length > 1 || !it[0].isLetter() || it[0].code > 0x7F) }.map(::stem).distinct()

        /** Matching is by prefix, so cutting a plural ending is enough: "batteries" becomes "batter". */
        fun stem(word: String): String = when {
            word.length < 4 || word.endsWith("ss") -> word
            word.endsWith("ies") && word.length > 4 -> word.dropLast(3)
            word.endsWith("es") -> word.dropLast(2)
            word.endsWith("s") -> word.dropLast(1)
            else -> word
        }

        // ponytail: English only, like the on-device models this app supports. Other languages just rank less precisely.
        val STOP_WORDS = """
            a an and any anything are as at be been bought buy by can could did do does everything find for from get give
            got had has have how i in inside into is it its keep kept list located location look many me most much my need of on
            or our out own owned please put show some something store stored stuff tell than that the their them there these
            they thing things this those to under us was we were what when where which who whose why will with would you your
            all altogether amount asset average cheap cheapest cost costs count currently collection each entire every expensive expire expired expires
            expiring highest inventory item items left lowest model money next number overall owns paid pay price priced prices priciest
            quantity serial soon spend spent sum total totals valuable value values warranties warranty whole worth
        """.trim().split(Regex("\\s+")).toSet()
    }
}
