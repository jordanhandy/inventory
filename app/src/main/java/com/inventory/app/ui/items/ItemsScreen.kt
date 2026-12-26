package com.inventory.app.ui.items

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.Label
import androidx.compose.material.icons.automirrored.rounded.LabelOff
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FilterListOff
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.ItemDetail
import com.inventory.app.model.Label
import com.inventory.app.model.Location
import com.inventory.app.model.MediaBlobStore
import com.inventory.app.model.SearchField
import com.inventory.app.ui.common.Button
import com.inventory.app.ui.common.Chip

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ItemsScreen(
    viewModel: ItemsViewModel,
    onItemClick: (String) -> Unit,
    onAddItemClick: () -> Unit,
    focusSearch: Boolean,
    onSearchFocused: () -> Unit,
) {
    val state by viewModel.uiState.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    var showMoveDialog by remember { mutableStateOf(false) }
    var showAddLabelDialog by remember { mutableStateOf(false) }
    var showRemoveLabelDialog by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showSearchFields by remember { mutableStateOf(false) }

    val searchFocus = remember { FocusRequester() }
    LaunchedEffect(focusSearch) {
        if (focusSearch) {
            searchFocus.requestFocus()
            onSearchFocused()
        }
    }

    LaunchedEffect(state.statusMessage) {
        val message = state.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.dismissStatus()
    }

    LaunchedEffect(state.errorMessage, state.items.isNotEmpty()) {
        val message = state.errorMessage ?: return@LaunchedEffect
        if (state.items.isNotEmpty()) {
            snackbarHostState.showSnackbar(message)
            viewModel.dismissError()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            if (state.isSelectionMode) {
                TopAppBar(
                    title = { Text("${state.selectedItemIds.size} selected") },
                    navigationIcon = {
                        IconButton(onClick = viewModel::clearSelection) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear selection")
                        }
                    },
                    actions = {
                        IconButton(onClick = viewModel::selectAllVisible) {
                            Icon(Icons.Rounded.SelectAll, contentDescription = "Select all visible")
                        }
                    },
                )
            } else {
                TopAppBar(
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("Items")
                            if (!state.isLoading && state.errorMessage == null) {
                                Surface(
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Text(
                                        text = state.items.size.toString(),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                    },
                    actions = {
                        if (state.hasActiveFilters) {
                            IconButton(onClick = viewModel::clearFilters) {
                                Icon(Icons.Rounded.FilterListOff, contentDescription = "Clear filters")
                            }
                        }
                    },
                )
            }
        },
        floatingActionButton = {
            if (!state.isSelectionMode) {
                FloatingActionButton(onClick = onAddItemClick) {
                    Icon(Icons.Rounded.Add, contentDescription = "Add item")
                }
            }
        },
        bottomBar = {
            AnimatedVisibility(
                visible = state.isSelectionMode,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
            ) {
                BulkActionBar(
                    enabled = !state.isApplyingBulkAction,
                    onMoveClick = { showMoveDialog = true },
                    onAddLabelClick = { showAddLabelDialog = true },
                    onRemoveLabelClick = { showRemoveLabelDialog = true },
                    onArchiveClick = {
                        val selected = state.items.filter { it.item.id in state.selectedItemIds }
                        val shouldArchive = selected.any { !it.item.archived }
                        viewModel.bulkSetArchived(shouldArchive)
                    },
                    archiveLabel = if (
                        state.items.filter { it.item.id in state.selectedItemIds }.any { !it.item.archived }
                    ) {
                        "Archive"
                    } else {
                        "Restore"
                    },
                    onDeleteClick = { showDeleteConfirm = true },
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            OutlinedTextField(
                value = state.searchQuery,
                onValueChange = viewModel::onSearchQueryChange,
                placeholder = { Text("Search items") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    Row {
                        if (state.searchQuery.isNotEmpty()) {
                            IconButton(onClick = { viewModel.onSearchQueryChange("") }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                            }
                        }
                        IconButton(onClick = { showSearchFields = true }) {
                            Icon(
                                Icons.Rounded.Tune,
                                contentDescription = "Choose searched fields",
                                tint = if (state.searchFields == SearchField.STANDARD) LocalContentColor.current else MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                },
                singleLine = true,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .focusRequester(searchFocus),
            )

            FilterChipStrip(
                locations = state.locations,
                labels = state.labels,
                selectedLocationId = state.selectedLocationId,
                selectedLabelId = state.selectedLabelId,
                showArchived = state.showArchived,
                onLocationSelected = { id ->
                    viewModel.onLocationFilterChange(if (state.selectedLocationId == id) null else id)
                },
                onLabelSelected = { id ->
                    viewModel.onLabelFilterChange(if (state.selectedLabelId == id) null else id)
                },
                onToggleArchived = { viewModel.onShowArchivedChange(!state.showArchived) },
            )

            when {
                state.isLoading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                state.errorMessage != null && state.items.isEmpty() -> {
                    ItemsErrorState(
                        message = state.errorMessage.orEmpty(),
                        onRetry = viewModel::retry,
                    )
                }
                state.items.isEmpty() -> {
                    ItemsEmptyState(
                        hasFilters = state.hasActiveFilters,
                        onClearFilters = viewModel::clearFilters,
                        onAddItem = onAddItemClick,
                    )
                }
                else -> {
                    LazyColumn(
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(state.items, key = { it.item.id }) { detail ->
                            ItemCard(
                                detail = detail,
                                blobStore = viewModel.blobStore,
                                selected = detail.item.id in state.selectedItemIds,
                                selectionMode = state.isSelectionMode,
                                onClick = {
                                    if (state.isSelectionMode) {
                                        viewModel.toggleItemSelection(detail.item.id)
                                    } else {
                                        onItemClick(detail.item.id)
                                    }
                                },
                                onLongClick = { viewModel.toggleItemSelection(detail.item.id) },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showMoveDialog) {
        LocationPickerDialog(
            title = "Move ${state.selectedItemIds.size} selected",
            locations = state.locations,
            onSelect = { locationId ->
                showMoveDialog = false
                viewModel.bulkMoveLocation(locationId)
            },
            onDismiss = { showMoveDialog = false },
        )
    }

    if (showAddLabelDialog) {
        LabelPickerDialog(
            title = "Add label",
            labels = state.labels,
            emptyText = "No labels exist yet. Add one while editing an item.",
            onSelect = { labelId ->
                showAddLabelDialog = false
                viewModel.bulkAddLabel(labelId)
            },
            onDismiss = { showAddLabelDialog = false },
        )
    }

    if (showRemoveLabelDialog) {
        LabelPickerDialog(
            title = "Remove label",
            labels = state.labels,
            emptyText = "No labels available.",
            onSelect = { labelId ->
                showRemoveLabelDialog = false
                viewModel.bulkRemoveLabel(labelId)
            },
            onDismiss = { showRemoveLabelDialog = false },
        )
    }

    if (showSearchFields) {
        SearchFieldsDialog(state.searchFields, viewModel::onSearchFieldsChange) { showSearchFields = false }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Delete ${state.selectedItemIds.size} items?") },
            text = { Text("Deleted items are moved out of your active inventory.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        viewModel.bulkDelete()
                    },
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun FilterChipStrip(
    locations: List<Location>,
    labels: List<Label>,
    selectedLocationId: String?,
    selectedLabelId: String?,
    showArchived: Boolean,
    onLocationSelected: (String) -> Unit,
    onLabelSelected: (String) -> Unit,
    onToggleArchived: () -> Unit,
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "archived") {
            Chip(
                selected = showArchived,
                onClick = onToggleArchived,
                text = "Show archived",
                leading = { Icon(Icons.Rounded.Archive, null, Modifier.size(16.dp)) },
            )
        }
        items(locations, key = { "loc-${it.id}" }) { location ->
            Chip(
                selected = selectedLocationId == location.id,
                onClick = { onLocationSelected(location.id) },
                text = location.name,
                leading = { Icon(Icons.Rounded.LocationOn, null, Modifier.size(16.dp)) },
            )
        }
        items(labels, key = { "lbl-${it.id}" }) { label ->
            Chip(
                selected = selectedLabelId == label.id,
                onClick = { onLabelSelected(label.id) },
                text = label.name,
                leading = {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(parseHexColor(label.colorHex, MaterialTheme.colorScheme.primary)),
                    )
                },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ItemCard(
    detail: ItemDetail,
    blobStore: MediaBlobStore,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val item = detail.item
    val primaryAttachment = detail.attachments.firstOrNull { it.isPrimary && it.kind == AttachmentKind.PHOTO }
        ?: detail.attachments.firstOrNull { it.kind == AttachmentKind.PHOTO }
        ?: detail.attachments.firstOrNull { it.isPrimary }
        ?: detail.attachments.firstOrNull()
    val thumbModel = primaryAttachment?.let { att ->
        val thumb = blobStore.thumbFileFor(att.sha256)
        when {
            thumb.exists() -> thumb
            att.kind == AttachmentKind.PHOTO -> blobStore.fileFor(att.sha256).takeIf { it.exists() }
            else -> null
        }
    }
    val imageBorderColor = if (isSystemInDarkTheme()) {
        Color.White.copy(alpha = 0.1f)
    } else {
        Color.Black.copy(alpha = 0.1f)
    }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                },
                shape = MaterialTheme.shapes.medium,
            )
            .clip(MaterialTheme.shapes.medium)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .border(1.dp, imageBorderColor, RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (thumbModel != null) {
                    AsyncImage(
                        model = thumbModel,
                        contentDescription = item.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Inventory2,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(28.dp),
                    )
                }
                if (selected) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = "Selected",
                            tint = Color.White,
                        )
                    }
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (item.archived) {
                        Surface(
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(
                                text = "Archived",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    detail.location?.let { loc ->
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.LocationOn,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(12.dp),
                                )
                                Text(
                                    text = loc.name,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    Text(
                        text = "Qty ${item.quantity}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    item.purchasePriceCents?.let { cents ->
                        Text(
                            text = ItemsViewModel.formatCurrency(cents, item.currency),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (detail.attachments.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AttachFile,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = detail.attachments.size.toString(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                if (detail.labels.isNotEmpty() || item.manufacturer.isNotBlank() || item.modelNumber.isNotBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val subtitle = listOf(item.manufacturer, item.modelNumber)
                            .filter { it.isNotBlank() }
                            .joinToString(" ")
                        if (subtitle.isNotBlank()) {
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                        detail.labels.take(2).forEach { label ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(parseHexColor(label.colorHex, MaterialTheme.colorScheme.primary)),
                                )
                                Text(
                                    text = label.name,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                        if (detail.labels.size > 2) {
                            Text(
                                text = "+${detail.labels.size - 2}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            if (selectionMode) {
                Checkbox(checked = selected, onCheckedChange = { onClick() })
            }
        }
    }
}

@Composable
private fun BulkActionBar(
    enabled: Boolean,
    archiveLabel: String,
    onMoveClick: () -> Unit,
    onAddLabelClick: () -> Unit,
    onRemoveLabelClick: () -> Unit,
    onArchiveClick: () -> Unit,
    onDeleteClick: () -> Unit,
) {
    Surface(
        tonalElevation = 6.dp,
        shadowElevation = 4.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BulkIconAction(Icons.AutoMirrored.Rounded.DriveFileMove, "Move", enabled, onMoveClick)
            BulkIconAction(Icons.AutoMirrored.Rounded.Label, "Add", enabled, onAddLabelClick)
            BulkIconAction(Icons.AutoMirrored.Rounded.LabelOff, "Remove", enabled, onRemoveLabelClick)
            BulkIconAction(
                if (archiveLabel == "Archive") Icons.Rounded.Archive else Icons.Rounded.Unarchive,
                archiveLabel,
                enabled,
                onArchiveClick,
            )
            BulkIconAction(
                Icons.Rounded.Delete,
                "Delete",
                enabled,
                onDeleteClick,
                tint = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun BulkIconAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    tint: Color = MaterialTheme.colorScheme.onSurface,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        IconButton(onClick = onClick, enabled = enabled) {
            Icon(icon, contentDescription = label, tint = if (enabled) tint else tint.copy(alpha = 0.4f))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (enabled) tint else tint.copy(alpha = 0.4f),
        )
    }
}

@Composable
private fun ItemsEmptyState(
    hasFilters: Boolean,
    onClearFilters: () -> Unit,
    onAddItem: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = if (hasFilters) Icons.Rounded.FilterListOff else Icons.Rounded.Inventory2,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(48.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = if (hasFilters) "No items match these filters" else "No items yet",
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (hasFilters) {
                "Try a different search term or clear active filters."
            } else {
                "Add items manually or import a Homebox backup from Tools."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = if (hasFilters) onClearFilters else onAddItem) {
            Text(if (hasFilters) "Clear filters" else "Add item")
        }
    }
}

@Composable
private fun SearchFieldsDialog(selected: Set<SearchField>, onChange: (Set<SearchField>) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Search in") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SearchField.entries.forEach { field ->
                    val checked = field in selected
                    // The last field stays on, because a search in no fields finds nothing.
                    val enabled = !checked || selected.size > 1
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox) {
                                onChange(if (it) selected + field else selected - field)
                            }
                            .heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
                        Text(field.label)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        dismissButton = {
            TextButton(onClick = { onChange(SearchField.STANDARD) }, enabled = selected != SearchField.STANDARD) { Text("Use defaults") }
        },
    )
}

@Composable
private fun ItemsErrorState(
    message: String,
    onRetry: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(48.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text("Could not load items", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(16.dp))
        Button(onClick = onRetry) { Text("Retry") }
    }
}

@Composable
private fun LocationPickerDialog(
    title: String,
    locations: List<Location>,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val options = remember(locations) { com.inventory.app.model.buildLocationOptions(locations) }
    val filtered = remember(options, query) { com.inventory.app.model.filterLocationOptions(options, query) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search locations…") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp)) {
                    item(key = "none") {
                        TextButton(
                            onClick = { onSelect(null) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("No location", modifier = Modifier.fillMaxWidth())
                        }
                    }
                    items(filtered, key = { it.id }) { opt ->
                        TextButton(
                            onClick = { onSelect(opt.id) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(opt.displayPath, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun LabelPickerDialog(
    title: String,
    labels: List<Label>,
    emptyText: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            if (labels.isEmpty()) {
                Text(emptyText)
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth()) {
                    items(labels, key = { it.id }) { label ->
                        TextButton(
                            onClick = { onSelect(label.id) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(parseHexColor(label.colorHex, MaterialTheme.colorScheme.primary)),
                                )
                                Text(label.name)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

internal fun parseHexColor(hex: String, fallback: Color): Color = try {
    Color(android.graphics.Color.parseColor(hex.trim()))
} catch (_: Exception) {
    fallback
}
