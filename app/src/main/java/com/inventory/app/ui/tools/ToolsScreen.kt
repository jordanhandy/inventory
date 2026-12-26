package com.inventory.app.ui.tools

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.inventory.app.data.CurrencySettingsStore
import com.inventory.app.model.StorageStats
import com.inventory.app.server.LanServerState
import com.inventory.app.ui.common.CurrencyDropdown
import com.inventory.app.ui.common.PageBar
import com.inventory.app.ui.common.SectionHeading
import com.inventory.app.ui.theme.DisplayMode
import com.inventory.app.ui.theme.DisplaySettings
import java.util.Locale
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolsScreen(
    viewModel: ToolsViewModel,
    serverState: LanServerState,
    onBack: () -> Unit,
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
    val currency by currencySettings.defaultCurrency.collectAsState()
    var sheet by rememberSaveable { mutableStateOf<ToolSheet?>(null) }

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
        topBar = { PageBar("Tools", onBack = onBack) },
    ) { innerPadding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
        ) {
            ToolGroup(
                "Your data",
                ToolRow("Backups", Icons.Outlined.Backup, onClick = onOpenBackups),
                ToolRow("LAN server", Icons.Outlined.Wifi, if (serverState.running) "On" else "Off", onOpenServer),
                ToolRow("Web sync", Icons.Outlined.CloudSync, "Read-only copy", onOpenWebSync),
            )
            ToolGroup(
                "Import/Export",
                ToolRow("Homebox import", Icons.Outlined.FileDownload, "CSV or ZIP", onOpenImportWizard),
                ToolRow("Export for Homebox", Icons.Outlined.FileUpload, "CSV") { exportCsvLauncher.launch("catalogic-homebox-export.csv") },
            )
            ToolGroup(
                "Bulk asset tools",
                ToolRow("Generate missing Asset IDs", Icons.Outlined.QrCode2, "000-001…") {
                    scope.launch {
                        viewModel.ensureAssetIds().fold(
                            onSuccess = { count ->
                                snackbarHostState.showSnackbar(
                                    if (count == 0) "All items already have Asset IDs"
                                    else "Assigned Asset IDs to $count ${if (count == 1) "item" else "items"}",
                                )
                            },
                            onFailure = { error ->
                                snackbarHostState.showSnackbar(error.message ?: "Failed to generate Asset IDs")
                            },
                        )
                    }
                },
                ToolRow("Set missing primary photos", Icons.Outlined.PhotoLibrary, "Oldest photo") {
                    scope.launch {
                        viewModel.ensurePrimaryPhotos().fold(
                            onSuccess = { count ->
                                snackbarHostState.showSnackbar(
                                    if (count == 0) "All items with photos already have a primary photo"
                                    else "Set primary photo on $count ${if (count == 1) "item" else "items"}",
                                )
                            },
                            onFailure = { error ->
                                snackbarHostState.showSnackbar(error.message ?: "Failed to set primary photos")
                            },
                        )
                    }
                },
            )
            ToolGroup(
                "Set up",
                ToolRow("Labels", Icons.AutoMirrored.Outlined.Label, if (state.labelsLoading) "" else state.labels.size.toString(), onOpenLabels),
                ToolRow("AI assistant", Icons.Outlined.AutoAwesome, onClick = onOpenAiSettings),
                ToolRow("Default currency", Icons.Outlined.Payments, currency) { sheet = ToolSheet.CURRENCY },
                ToolRow("Display", Icons.Outlined.Palette, display.mode.label) { sheet = ToolSheet.DISPLAY },
                ToolRow(
                    "Storage",
                    Icons.Outlined.Storage,
                    state.storageStats?.let { "${formatStorageBytes(it.mediaBytes)} used" } ?: if (state.storageError != null) "Could not load" else "",
                ) { sheet = ToolSheet.STORAGE },
                ToolRow("About", Icons.Outlined.Info, "Version, licenses", onOpenAbout),
            )
        }
    }

    sheet?.let { open ->
        ModalBottomSheet(onDismissRequest = { sheet = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (open) {
                    ToolSheet.CURRENCY -> CurrencyControls(currencySettings)
                    ToolSheet.DISPLAY -> DisplayControls(display)
                    ToolSheet.STORAGE -> StorageDetails(state.storageStats, state.storageLoading, state.storageError, viewModel::refreshStorageStats)
                }
            }
        }
    }
}

private enum class ToolSheet { CURRENCY, DISPLAY, STORAGE }

private class ToolRow(
    val name: String,
    val icon: ImageVector,
    val value: String = "",
    val onClick: () -> Unit,
)

@Composable
private fun ToolGroup(title: String, vararg rows: ToolRow) {
    Text(
        title,
        Modifier.padding(top = 14.dp, bottom = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.headlineSmall.copy(fontSize = 15.sp, lineHeight = 20.sp),
    )
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column {
            rows.forEachIndexed { index, row ->
                if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.surfaceVariant)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button, onClick = row.onClick)
                        .heightIn(min = 50.dp)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = row.icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(row.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    if (row.value.isNotEmpty()) {
                        Text(row.value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CurrencyControls(currencySettings: CurrencySettingsStore) {
    val selected by currencySettings.defaultCurrency.collectAsState()
    val scope = rememberCoroutineScope()
    SectionHeading("Default currency")
    CurrencyDropdown(
        selectedCode = selected,
        onSelectCurrency = { code -> scope.launch { currencySettings.save(code) } },
        label = "Default currency for new items",
        modifier = Modifier.fillMaxWidth(),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DisplayControls(display: DisplaySettings) {
    var mode by remember { mutableStateOf(display.mode) }
    SectionHeading("Display")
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

@Composable
private fun StorageDetails(
    stats: StorageStats?,
    isLoading: Boolean,
    errorMessage: String?,
    onRefresh: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionHeading("Storage", Modifier.weight(1f))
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

@Composable
private fun StatTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.small,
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

internal fun formatStorageBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe >= 1_073_741_824L -> String.format(Locale.US, "%.1f GB", safe / 1_073_741_824.0)
        safe >= 1_048_576L -> String.format(Locale.US, "%.1f MB", safe / 1_048_576.0)
        safe >= 1_024L -> String.format(Locale.US, "%.1f KB", safe / 1_024.0)
        else -> "$safe B"
    }
}
