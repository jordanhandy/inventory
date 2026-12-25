package com.inventory.app.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.inventory.app.model.CurrencyTotal
import com.inventory.app.model.InventoryReport
import com.inventory.app.model.LocationReportRow
import com.inventory.app.model.PriceTierSummary
import com.inventory.app.model.TopValuedItem
import com.inventory.app.model.formatMoney

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    onAddItemClick: () -> Unit,
    onBrowseItemsClick: () -> Unit,
    onItemClick: (String) -> Unit,
    onLocationClick: (String?) -> Unit,
    onImportClick: () -> Unit,
) {
    val state by viewModel.uiState.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Catalogic") },
                actions = {
                    IconButton(onClick = onAddItemClick) {
                        Icon(Icons.Rounded.Add, contentDescription = "Add item")
                    }
                },
            )
        },
    ) { innerPadding ->
        when {
            state.isLoading -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }

            state.errorMessage != null -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(state.errorMessage.orEmpty(), color = MaterialTheme.colorScheme.error)
                }
            }

            state.report != null -> {
                val report = state.report!!
                if (report.totalItems == 0 && report.archivedItems == 0) {
                    EmptyHomeState(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                        onAddItemClick = onAddItemClick,
                        onImportClick = onImportClick,
                    )
                } else {
                    HomeReportContent(
                        report = report,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                        onAddItemClick = onAddItemClick,
                        onBrowseItemsClick = onBrowseItemsClick,
                        onItemClick = onItemClick,
                        onLocationClick = onLocationClick,
                    )
                }
            }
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
private fun HomeReportContent(
    report: InventoryReport,
    modifier: Modifier,
    onAddItemClick: () -> Unit,
    onBrowseItemsClick: () -> Unit,
    onItemClick: (String) -> Unit,
    onLocationClick: (String?) -> Unit,
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "asset-summary") {
            AssetAccountsCard(
                report = report,
                onAddItemClick = onAddItemClick,
                onBrowseItemsClick = onBrowseItemsClick,
            )
        }

        item(key = "currency-valuation") {
            CurrencyValuationCard(
                totals = report.currencyTotals,
                defaultCurrency = report.defaultCurrency,
            )
        }

        item(key = "pricing-tiers") {
            PricingStructureCard(
                tiers = report.priceTiers,
                totalItems = report.totalItems,
                topItems = report.topValuedItems,
                onItemClick = onItemClick,
            )
        }

        item(key = "locations-breakdown") {
            LocationsBreakdownCard(
                rows = report.locationSummaries,
                defaultCurrency = report.defaultCurrency,
                onLocationClick = onLocationClick,
            )
        }
    }
}

@Composable
private fun AssetAccountsCard(
    report: InventoryReport,
    onAddItemClick: () -> Unit,
    onBrowseItemsClick: () -> Unit,
) {
    ReportCard(title = "Asset Overview") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MetricTile("Items", report.totalItems.toString(), Modifier.weight(1f))
            MetricTile("Units", report.totalUnits.toString(), Modifier.weight(1f))
            MetricTile("Locations", report.totalLocations.toString(), Modifier.weight(1f))
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MetricTile("Priced", report.pricedItems.toString(), Modifier.weight(1f))
            MetricTile("Unpriced", report.unpricedItems.toString(), Modifier.weight(1f))
            MetricTile("Archived", report.archivedItems.toString(), Modifier.weight(1f))
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(onClick = onAddItemClick, modifier = Modifier.weight(1f)) {
                Text("Add item")
            }
            OutlinedButton(onClick = onBrowseItemsClick, modifier = Modifier.weight(1f)) {
                Text("Browse items")
            }
        }
    }
}

@Composable
private fun MetricTile(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        modifier = modifier,
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun CurrencyValuationCard(
    totals: List<CurrencyTotal>,
    defaultCurrency: String,
) {
    ReportCard(title = "Valuation by Currency") {
        if (totals.isEmpty()) {
            Text(
                "No priced items yet. Add purchase prices to track inventory value (default: $defaultCurrency).",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            totals.forEachIndexed { index, row ->
                if (index > 0) HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = if (row.currency == defaultCurrency) "${row.currency} (Default)" else row.currency,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = "${row.itemCount} ${if (row.itemCount == 1) "item" else "items"} · ${row.unitCount} ${if (row.unitCount == 1) "unit" else "units"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = formatMoney(row.totalValueCents, row.currency),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun PricingStructureCard(
    tiers: List<PriceTierSummary>,
    totalItems: Int,
    topItems: List<TopValuedItem>,
    onItemClick: (String) -> Unit,
) {
    ReportCard(title = "Pricing Structure") {
        tiers.forEach { summary ->
            val fraction = if (totalItems > 0) summary.itemCount.toFloat() / totalItems.toFloat() else 0f
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(summary.tier.label, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = "${summary.itemCount} ${if (summary.itemCount == 1) "item" else "items"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                )
            }
        }

        if (topItems.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text("Highest Value Assets", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            topItems.forEachIndexed { index, item ->
                if (index > 0) HorizontalDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onItemClick(item.itemId) }
                        .padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = item.name,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val sub = buildString {
                            if (item.locationPath != null) append(item.locationPath)
                            if (item.quantity > 1) {
                                if (isNotEmpty()) append(" · ")
                                append("×${item.quantity}")
                            }
                        }
                        if (sub.isNotEmpty()) {
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Text(
                        text = formatMoney(item.lineValueCents, item.currency),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Icon(
                        Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun LocationsBreakdownCard(
    rows: List<LocationReportRow>,
    defaultCurrency: String,
    onLocationClick: (String?) -> Unit,
) {
    ReportCard(title = "Locations Breakdown") {
        if (rows.isEmpty()) {
            Text(
                "No locations assigned yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            rows.forEachIndexed { index, row ->
                if (index > 0) HorizontalDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = row.locationId != null) { onLocationClick(row.locationId) }
                        .padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Rounded.FolderOpen,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = row.displayPath,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${row.itemCount} ${if (row.itemCount == 1) "item" else "items"} · ${row.unitCount} ${if (row.unitCount == 1) "unit" else "units"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (row.totalsByCurrency.isNotEmpty()) {
                        val formatted = row.totalsByCurrency.entries
                            .sortedByDescending { it.key == defaultCurrency }
                            .joinToString(" · ") { (curr, cents) -> formatMoney(cents, curr) }
                        Text(
                            text = formatted,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    if (row.locationId != null) {
                        Icon(
                            Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}
