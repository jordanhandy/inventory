package com.inventory.app.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.inventory.app.model.InventoryReport
import com.inventory.app.model.LocationReportRow
import com.inventory.app.model.PriceTierSummary
import com.inventory.app.model.TopValuedItem
import com.inventory.app.model.formatMoney
import com.inventory.app.ui.common.AddButton
import com.inventory.app.ui.common.BluePanel
import com.inventory.app.ui.common.Button
import com.inventory.app.ui.common.FitText
import com.inventory.app.ui.common.OutlinedButton
import com.inventory.app.ui.common.PageBar
import com.inventory.app.ui.common.Panel
import com.inventory.app.ui.common.SectionHeading
import com.inventory.app.ui.theme.MonoTag

@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    onAddItemClick: () -> Unit,
    onSearchClick: () -> Unit,
    onItemClick: (String) -> Unit,
    onLocationClick: (String?) -> Unit,
    onAllLocationsClick: () -> Unit,
    onImportClick: () -> Unit,
    onOpenTools: () -> Unit,
) {
    val state by viewModel.uiState.collectAsState()
    val isEmpty = state.report?.let { it.totalItems == 0 && it.archivedItems == 0 } == true

    Scaffold(
        topBar = {
            PageBar("Catalogic") {
                Surface(onOpenTools, Modifier.size(44.dp), shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainer) {
                    Icon(Icons.Rounded.Tune, contentDescription = "Tools and settings", modifier = Modifier.padding(11.dp))
                }
            }
        },
        floatingActionButton = { if (!state.isLoading && !isEmpty) AddButton("Add item", onAddItemClick) },
    ) { innerPadding ->
        val modifier = Modifier.fillMaxSize().padding(innerPadding)
        val report = state.report
        when {
            state.isLoading -> Box(modifier, contentAlignment = Alignment.Center) { CircularProgressIndicator() }

            state.errorMessage != null -> Box(modifier.padding(24.dp), contentAlignment = Alignment.Center) {
                Text(state.errorMessage.orEmpty(), color = MaterialTheme.colorScheme.error)
            }

            isEmpty -> EmptyHomeState(modifier, onAddItemClick, onImportClick)

            report != null -> HomeReport(report, modifier, onSearchClick, onItemClick, onLocationClick, onAllLocationsClick)
        }
    }
}

@Composable
private fun EmptyHomeState(
    modifier: Modifier,
    onAddItemClick: () -> Unit,
    onImportClick: () -> Unit,
) {
    Column(
        modifier = modifier.padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Rounded.Inventory2,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(56.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text("Your inventory is empty", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        Text(
            "Add items or import a Homebox export to see asset counts, valuation, and location reports here.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))
        Button(onClick = onAddItemClick, modifier = Modifier.fillMaxWidth()) {
            Text("Add first item")
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onImportClick, modifier = Modifier.fillMaxWidth()) {
            Text("Import from Homebox")
        }
    }
}

@Composable
private fun HomeReport(
    report: InventoryReport,
    modifier: Modifier,
    onSearchClick: () -> Unit,
    onItemClick: (String) -> Unit,
    onLocationClick: (String?) -> Unit,
    onAllLocationsClick: () -> Unit,
) {
    val topLocations = report.locationSummaries.filter { it.isTopLevel && it.locationId != null }.take(4)
    // Two tiles side by side have no room for large text.
    val columns = if (isLargeText()) 1 else 2
    LazyColumn(
        modifier = modifier,
        // Room for the add button at the end.
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "search") { SearchButton(onSearchClick) }
        item(key = "value") { ValueCard(report) }

        item(key = "locations-heading") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionHeading("Storage locations", Modifier.weight(1f))
                TextButton(onAllLocationsClick, contentPadding = PaddingValues(0.dp)) {
                    Text("All locations", fontWeight = FontWeight.SemiBold)
                }
            }
        }
        if (topLocations.isEmpty()) {
            item(key = "no-locations") { MutedText("No locations assigned yet.") }
        }
        items(topLocations.chunked(columns), key = { "locations-${it.first().locationId}" }) { pair ->
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                pair.forEach { row -> LocationTile(row, report.defaultCurrency, Modifier.weight(1f).fillMaxHeight()) { onLocationClick(row.locationId) } }
                if (pair.size < columns) Spacer(Modifier.weight(1f))
            }
        }

        if (report.topValuedItems.isNotEmpty()) {
            item(key = "top-heading") { SectionHeading("Highest value") }
            items(report.topValuedItems, key = { "top-${it.itemId}" }) { item -> TopItem(item) { onItemClick(item.itemId) } }
        }

        item(key = "more-heading") { SectionHeading("More figures") }
        item(key = "counts") {
            Panel {
                FigureRow("Units", report.totalUnits.toString())
                FigureRow("Items with a price", report.pricedItems.toString())
                FigureRow("Items without a price", report.unpricedItems.toString())
                FigureRow("Archived items", report.archivedItems.toString())
            }
        }
        item(key = "price-ranges") { PriceRanges(report.priceTiers, report.totalItems) }
        if (report.locationSummaries.isNotEmpty()) {
            item(key = "all-locations") { LocationList(report.locationSummaries, report.defaultCurrency, onLocationClick) }
        }
    }
}

@Composable
private fun SearchButton(onClick: () -> Unit) = Surface(
    onClick = onClick,
    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Search items" },
    shape = MaterialTheme.shapes.medium,
    color = MaterialTheme.colorScheme.surfaceContainer,
    border = BorderStroke(2.dp, MaterialTheme.colorScheme.onSurface),
) {
    Row(
        Modifier.heightIn(min = 52.dp).padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Search, contentDescription = null)
        Text("Where did I put…", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
    }
}

/** The default currency is shown large. Other currencies get their own line, because amounts in different currencies cannot be added. */
@Composable
private fun ValueCard(report: InventoryReport) = BluePanel(shape = MaterialTheme.shapes.large, padding = 18.dp) {
    val main = report.currencyTotals.find { it.currency == report.defaultCurrency }?.totalValueCents ?: 0L
    val amount = formatMoney(main, report.defaultCurrency, wholeUnits = true)

    Text("Total value", style = MaterialTheme.typography.bodySmall)
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FitText(amount, Modifier.weight(1f, fill = false).alignByBaseline(), MaterialTheme.typography.displaySmall)
        Text(report.defaultCurrency, Modifier.alignByBaseline(), style = MonoTag.copy(fontSize = 13.sp))
    }
    report.currencyTotals.filter { it.currency != report.defaultCurrency }.forEach {
        Text("+ ${formatMoney(it.totalValueCents, it.currency, wholeUnits = true)} ${it.currency}", style = MaterialTheme.typography.bodyMedium)
    }
    if (report.currencyTotals.isEmpty()) {
        Text("Add purchase prices to track inventory value.", style = MaterialTheme.typography.bodyMedium)
    }
    HorizontalDivider(Modifier.padding(vertical = 12.dp), color = LocalContentColor.current.copy(alpha = 0.35f))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Count(report.totalItems, "item", "items", Modifier.weight(1f))
        Count(report.totalLocations, "location", "locations", Modifier.weight(1f))
        Count(report.totalLabels, "label", "labels", Modifier.weight(1f))
    }
}

@Composable
private fun Count(value: Int, one: String, many: String, modifier: Modifier) =
    Column(modifier.semantics(mergeDescendants = true) {}) {
        FitText(value.toString(), style = MaterialTheme.typography.titleMedium.copy(fontSize = 20.sp, lineHeight = 26.sp))
        FitText(if (value == 1) one else many, style = MaterialTheme.typography.labelMedium)
    }

@Composable
private fun LocationTile(row: LocationReportRow, defaultCurrency: String, modifier: Modifier, onClick: () -> Unit) =
    Surface(onClick, modifier, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column {
            Box(Modifier.fillMaxWidth().height(6.dp).background(MaterialTheme.colorScheme.tertiaryContainer))
            Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                Text(row.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                MutedText(listOf(itemCount(row.itemCount), amounts(row, defaultCurrency)).filter { it.isNotEmpty() }.joinToString(" · "))
            }
        }
    }

@Composable
private fun isLargeText() = LocalDensity.current.fontScale > 1.3f

@Composable
private fun TopItem(item: TopValuedItem, onClick: () -> Unit) {
    val price = formatMoney(item.lineValueCents, item.currency)
    Surface(onClick, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(item.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val sub = listOfNotNull(item.locationPath, "×${item.quantity}".takeIf { item.quantity > 1 }).joinToString(" · ")
                if (sub.isNotEmpty()) MutedText(sub, maxLines = 1)
                if (isLargeText()) FitText(price, style = MaterialTheme.typography.titleMedium)
            }
            if (!isLargeText()) Text(price, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun FigureRow(name: String, value: String) = Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    Text(value, style = MaterialTheme.typography.titleSmall)
}

@Composable
private fun PriceRanges(tiers: List<PriceTierSummary>, totalItems: Int) = Panel {
    Text("Price ranges", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
    tiers.forEach { tier ->
        Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FigureRow(tier.tier.label, itemCount(tier.itemCount))
            LinearProgressIndicator(
                progress = { if (totalItems > 0) tier.itemCount.toFloat() / totalItems else 0f },
                // The count beside the name says the same.
                modifier = Modifier.fillMaxWidth().height(6.dp).clearAndSetSemantics {},
                drawStopIndicator = {},
            )
        }
    }
}

@Composable
private fun LocationList(rows: List<LocationReportRow>, defaultCurrency: String, onLocationClick: (String?) -> Unit) = Panel {
    Text("Items and value by location", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
    Column {
        rows.forEachIndexed { index, row ->
            if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
            Column(
                Modifier
                    .fillMaxWidth()
                    .clickable(enabled = row.locationId != null, role = Role.Button) { onLocationClick(row.locationId) }
                    .heightIn(min = 48.dp)
                    .padding(vertical = 8.dp),
            ) {
                Text(row.displayPath, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                val units = "${row.unitCount} ${if (row.unitCount == 1) "unit" else "units"}"
                MutedText(listOf(itemCount(row.itemCount), units, amounts(row, defaultCurrency)).filter { it.isNotEmpty() }.joinToString(" · "))
            }
        }
    }
}

@Composable
private fun MutedText(text: String, maxLines: Int = Int.MAX_VALUE) = Text(
    text,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    style = MaterialTheme.typography.bodySmall,
    maxLines = maxLines,
    overflow = TextOverflow.Ellipsis,
)

private fun itemCount(count: Int) = "$count ${if (count == 1) "item" else "items"}"

private fun amounts(row: LocationReportRow, defaultCurrency: String) = row.totalsByCurrency.entries
    .sortedByDescending { it.key == defaultCurrency }
    .joinToString(" · ") { (currency, cents) -> formatMoney(cents, currency, wholeUnits = true) }
