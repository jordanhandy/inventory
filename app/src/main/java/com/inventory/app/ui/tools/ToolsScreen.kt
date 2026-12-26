package com.inventory.app.ui.tools

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Label
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.inventory.app.data.CurrencySettingsStore
import com.inventory.app.model.StorageStats
import com.inventory.app.server.LanServerState
import com.inventory.app.ui.common.CurrencyDropdown
import com.inventory.app.ui.theme.DisplayMode
import com.inventory.app.ui.theme.DisplaySettings
import java.util.Locale
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolsScreen(
    viewModel: ToolsViewModel,
    serverState: LanServerState,
    onOpenServer: () -> Unit,
    onOpenLabels: () -> Unit,
    onOpenImportWizard: () -> Unit,
    onOpenBackups: () -> Unit,
    onOpenWebSync: () -> Unit,
    onOpenAiSettings: () -> Unit,
    onOpenAbout: () -> Unit,
    display: DisplaySettings,
    currencySettings: CurrencySettingsStore,
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val exportCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val out = context.contentResolver.openOutputStream(uri)
            if (out == null) {
                snackbarHostState.showSnackbar("Could not open export file")
                return@launch
            }
            val result = viewModel.exportHomeboxCsv(out)
            result.fold(
                onSuccess = { count ->
                    snackbarHostState.showSnackbar("Exported $count ${if (count == 1) "item" else "items"} for Homebox")
                },
                onFailure = { error ->
                    snackbarHostState.showSnackbar(error.message ?: "Export failed")
                },
            )
        }
    }

    LaunchedEffect(Unit) {
        viewModel.refreshStorageStats()
        currencySettings.load()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(title = { Text("Tools") })
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "storage-card") {
                StorageSummaryCard(
                    stats = state.storageStats,
                    isLoading = state.storageLoading,
                    errorMessage = state.storageError,
                    onRefresh = viewModel::refreshStorageStats,
                )
            }

            item(key = "manage-header") {
                Text(
                    text = "Manage & Import",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }

            item(key = "server-card") {
                val serverSubtitle = if (serverState.running && serverState.url != null) {
                    "Running at ${serverState.url}"
                } else if (serverState.running) {
                    "Running on local Wi-Fi"
                } else {
                    "Stopped — access your inventory from a desktop browser"
                }
                ToolNavigationCard(
                    icon = Icons.Rounded.Wifi,
                    title = "LAN Server",
                    subtitle = serverSubtitle,
                    onClick = onOpenServer,
                )
            }

            item(key = "labels-card") {
                ToolNavigationCard(
                    icon = Icons.AutoMirrored.Rounded.Label,
                    title = "Labels Manager",
                    subtitle = "${state.labels.size} ${if (state.labels.size == 1) "label" else "labels"} — organize items with color-coded tags",
                    onClick = onOpenLabels,
                )
            }

            item(key = "backups-card") {
                ToolNavigationCard(
                    icon = Icons.Rounded.Backup,
                    title = "Backups",
                    subtitle = "Automatic backups, encryption and restore",
                    onClick = onOpenBackups,
                )
            }

            item(key = "web-sync-card") {
                ToolNavigationCard(
                    icon = Icons.Rounded.CloudSync,
                    title = "Web Sync",
                    subtitle = "Read-only copy on your own server",
                    onClick = onOpenWebSync,
                )
            }

            item(key = "ai-card") {
                ToolNavigationCard(
                    icon = Icons.Rounded.AutoAwesome,
                    title = "AI assistant",
                    subtitle = "On-device models and optional cloud AI",
                    onClick = onOpenAiSettings,
                )
            }

            item(key = "import-card") {
                ToolNavigationCard(
                    icon = Icons.Rounded.FileUpload,
                    title = "Homebox Import Wizard",
                    subtitle = "Import CSV exports, ZIP backups, or backup folders with dry-run preview",
                    onClick = onOpenImportWizard,
                )
            }

            item(key = "export-homebox-card") {
                ToolNavigationCard(
                    icon = Icons.Rounded.FileDownload,
                    title = "Export for Homebox (CSV)",
                    subtitle = "Save a Homebox-compatible CSV with locations, labels, prices, and custom fields",
                    onClick = { exportCsvLauncher.launch("catalogic-homebox-export.csv") },
                )
            }

            item(key = "currency-card") { DefaultCurrencyCard(currencySettings) }

            item(key = "display-card") { DisplayCard(display) }

            item(key = "about-card") {
                ToolNavigationCard(
                    icon = Icons.Rounded.Info,
                    title = "About",
                    subtitle = "Version, copyright and licenses",
                    onClick = onOpenAbout,
                )
            }
        }
    }
}

@Composable
private fun DefaultCurrencyCard(currencySettings: CurrencySettingsStore) {
    val selected by currencySettings.defaultCurrency.collectAsState()
    val scope = rememberCoroutineScope()
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Default Currency", style = MaterialTheme.typography.titleMedium)
            CurrencyDropdown(
                selectedCode = selected,
                onSelectCurrency = { code ->
                    scope.launch { currencySettings.save(code) }
                },
                label = "Default currency for new items",
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DisplayCard(display: DisplaySettings) {
    var mode by remember { mutableStateOf(display.mode) }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Display", style = MaterialTheme.typography.titleMedium)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                DisplayMode.entries.forEachIndexed { index, option ->
                    SegmentedButton(
                        selected = option == mode,
                        onClick = {
                            mode = option
                            display.mode = option
                        },
                        shape = SegmentedButtonDefaults.itemShape(index, DisplayMode.entries.size),
                    ) { Text(option.label) }
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(display.wallpaperColors, role = Role.Switch) { display.wallpaperColors = it },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Use wallpaper colours", Modifier.weight(1f))
                Switch(checked = display.wallpaperColors, onCheckedChange = null)
            }
        }
    }
}

@Composable
private fun StorageSummaryCard(
    stats: StorageStats?,
    isLoading: Boolean,
    errorMessage: String?,
    onRefresh: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        ),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Storage,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = "Storage Usage",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    IconButton(onClick = onRefresh) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh storage stats")
                    }
                }
            }

            if (errorMessage != null && stats == null) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = errorMessage,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onRefresh) {
                            Text("Retry", color = MaterialTheme.colorScheme.onErrorContainer)
                        }
                    }
                }
            } else if (stats != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatTile(label = "Items", value = stats.itemCount.toString(), modifier = Modifier.weight(1f))
                    StatTile(label = "Locations", value = stats.locationCount.toString(), modifier = Modifier.weight(1f))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatTile(label = "Labels", value = stats.labelCount.toString(), modifier = Modifier.weight(1f))
                    StatTile(label = "Attachments", value = stats.attachmentCount.toString(), modifier = Modifier.weight(1f))
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                StorageByteRow(label = "Media stored", value = formatStorageBytes(stats.mediaBytes))
                StorageByteRow(label = "Available space", value = formatStorageBytes(stats.availableStorageBytes))
            }
        }
    }
}

@Composable
private fun StatTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun StorageByteRow(
    label: String,
    value: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
        )
    }
}

@Composable
private fun ToolNavigationCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        ),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

internal fun formatStorageBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe >= 1_073_741_824L -> String.format(Locale.US, "%.1f GB", safe / 1_073_741_824.0)
        safe >= 1_048_576L -> String.format(Locale.US, "%.1f MB", safe / 1_048_576.0)
        safe >= 1_024L -> String.format(Locale.US, "%.1f KB", safe / 1_024.0)
        else -> "$safe B"
    }
}
