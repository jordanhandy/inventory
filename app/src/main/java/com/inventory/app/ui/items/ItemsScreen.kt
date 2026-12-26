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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FilterListOff
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.inventory.app.model.Attachment
import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.BulkFieldUpdate
import com.inventory.app.model.BulkItemAction
import com.inventory.app.model.ItemDetail
import com.inventory.app.model.Label
import com.inventory.app.model.Location
import com.inventory.app.model.LocationPathIndex
import com.inventory.app.model.MediaBlobStore
import com.inventory.app.model.SearchField
import com.inventory.app.ui.common.AddButton
import com.inventory.app.ui.common.AssetTag
import com.inventory.app.ui.common.Button
import com.inventory.app.ui.common.Chip
import com.inventory.app.ui.common.HeaderButton
import com.inventory.app.ui.common.ItemGroup
import com.inventory.app.ui.common.ItemGrouping
import com.inventory.app.ui.common.ItemSort
import com.inventory.app.ui.common.MutedText
import com.inventory.app.ui.common.PageBar
import com.inventory.app.ui.common.groupItems
import com.inventory.app.ui.common.isLargeText
import com.inventory.app.ui.common.keepTouchesInside
import com.inventory.app.ui.common.sortItems
import com.inventory.app.ui.theme.MonoTag
import java.io.File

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
    var showBulkEditDialog by remember { mutableStateOf(false) }
    var showBulkAssetIdDialog by remember { mutableStateOf(false) }
    var showAddLabelDialog by remember { mutableStateOf(false) }
    var showRemoveLabelDialog by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showLocationFilter by remember { mutableStateOf(false) }
    var showLabelFilter by remember { mutableStateOf(false) }
    var showSortPicker by remember { mutableStateOf(false) }
    var showGroupPicker by remember { mutableStateOf(false) }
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
                PageBar("Items") {
                    if (!state.isLoading && state.errorMessage == null && !isLargeText()) {
                        MutedText(if (state.items.size == 1) "1 item" else "${state.items.size} items", Modifier.padding(end = 12.dp))
                    }
                    if (state.hasActiveFilters) {
                        IconButton(onClick = viewModel::clearFilters) {
                            Icon(Icons.Rounded.FilterListOff, contentDescription = "Clear filters")
                        }
                    }
                    HeaderButton("Select", viewModel::startSelection, enabled = state.items.isNotEmpty())
                }
            }
        },
        floatingActionButton = {
            if (!state.isSelectionMode) {
                AddButton("Add item", onAddItemClick)
            }
        },
        bottomBar = {
            AnimatedVisibility(
                visible = state.isSelectionMode,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
            ) {
                BulkActionBar(
                    enabled = !state.isApplyingBulkAction && state.selectedItemIds.isNotEmpty(),
                    onMoveClick = { showMoveDialog = true },
                    onEditFieldsClick = { showBulkEditDialog = true },
                    onAssetIdsClick = { showBulkAssetIdDialog = true },
                    onAddLabelClick = { showAddLabelDialog = true },
                    onRemoveLabelClick = { showRemoveLabelDialog = true },
                    onArchiveClick = {
                        val selected = state.items.filter { it.item.id in state.selectedItemIds }
                        val shouldArchive = selected.any { !it.item.archived }
                        viewModel.bulkSetArchived(shouldArchive)
                    },
                    archiveLabel = if (
                        state.selectedItemIds.isNotEmpty() &&
                        state.items.filter { it.item.id in state.selectedItemIds }.all { it.item.archived }
                    ) {
                        "Restore"
                    } else {
                        "Archive"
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
            ItemSearchField(
                query = state.searchQuery,
                onQueryChange = viewModel::onSearchQueryChange,
                standardFields = state.searchFields == SearchField.STANDARD,
                onFieldsClick = { showSearchFields = true },
                modifier = Modifier.padding(horizontal = 20.dp).focusRequester(searchFocus),
            )
            Row(
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val location = state.locations.find { it.id == state.selectedLocationId }
                val label = state.labels.find { it.id == state.selectedLabelId }
                Chip(location?.name ?: "Location", state.selectedLocationId != null, { showLocationFilter = true }, Modifier.widthIn(max = 220.dp), menu = true)
                Chip(label?.name ?: "Label", state.selectedLabelId != null, { showLabelFilter = true }, Modifier.widthIn(max = 220.dp), menu = true)
                Chip("Archived", state.showArchived, { viewModel.onShowArchivedChange(!state.showArchived) })
                Chip(
                    if (state.sort == ItemSort.NAME_ASC) "Sort" else state.sort.label,
                    state.sort != ItemSort.NAME_ASC,
                    { showSortPicker = true },
                    Modifier.widthIn(max = 220.dp),
                    menu = true,
                )
                Chip(
                    if (state.grouping == ItemGrouping.LOCATION) "Group" else "Group: ${state.grouping.label}",
                    state.grouping != ItemGrouping.LOCATION,
                    { showGroupPicker = true },
                    Modifier.widthIn(max = 220.dp),
                    menu = true,
                )
            }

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
                    // A search keeps best match first without headings unless the user chose a sort or grouping.
                    val searching = state.searchQuery.isNotBlank()
                    val paths = remember(state.locations) { LocationPathIndex(state.locations) }
                    val effectiveGrouping = if (searching) ItemGrouping.NONE else state.grouping
                    val showHeadings = effectiveGrouping != ItemGrouping.NONE
                    val groups = remember(state.items, state.locations, state.sort, effectiveGrouping, searching) {
                        val ordered = if (searching && state.sort == ItemSort.NAME_ASC) state.items else sortItems(state.items, state.sort)
                        groupItems(ordered, state.locations, effectiveGrouping)
                    }
                    LazyColumn(
                        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 96.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        groups.forEach { group ->
                            if (showHeadings) item(key = "heading-${effectiveGrouping.name}-${group.locationId}") { GroupHeading(group.path) }
                            items(group.items, key = { it.item.id }) { detail ->
                                ItemCard(
                                    detail = detail,
                                    locationPath = if (effectiveGrouping != ItemGrouping.LOCATION) detail.item.locationId?.let(paths::displayPath) else null,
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
    }

    if (showMoveDialog) {
        LocationPickerDialog(
            title = "Move ${state.selectedItemIds.size} selected",
            noneText = "No location",
            locations = state.locations,
            onSelect = { locationId ->
                showMoveDialog = false
                viewModel.bulkMoveLocation(locationId)
            },
            onDismiss = { showMoveDialog = false },
        )
    }

    if (showBulkEditDialog) {
        BulkEditFieldsDialog(
            count = state.selectedItemIds.size,
            onApply = { action ->
                showBulkEditDialog = false
                viewModel.bulkUpdateFields(action)
            },
            onDismiss = { showBulkEditDialog = false },
        )
    }

    if (showBulkAssetIdDialog) {
        BulkAssetIdsDialog(
            count = state.selectedItemIds.size,
            onAssign = { prefix, overwrite ->
                showBulkAssetIdDialog = false
                viewModel.bulkAssignAssetIds(prefix, overwrite)
            },
            onClear = {
                showBulkAssetIdDialog = false
                viewModel.bulkClearAssetIds()
            },
            onDismiss = { showBulkAssetIdDialog = false },
        )
    }

    if (showLocationFilter) {
        LocationPickerDialog(
            title = "Location",
            noneText = "All locations",
            locations = state.locations,
            onSelect = { locationId ->
                showLocationFilter = false
                viewModel.onLocationFilterChange(locationId)
            },
            onDismiss = { showLocationFilter = false },
        )
    }

    if (showLabelFilter) {
        LabelPickerDialog(
            title = "Label",
            labels = state.labels,
            emptyText = "No labels available.",
            onAll = {
                showLabelFilter = false
                viewModel.onLabelFilterChange(null)
            },
            onSelect = { labelId ->
                showLabelFilter = false
                viewModel.onLabelFilterChange(labelId)
            },
            onDismiss = { showLabelFilter = false },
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

    if (showSortPicker) {
        OptionPickerDialog(
            title = "Sort by",
            options = ItemSort.entries,
            selected = state.sort,
            labelOf = { it.label },
            onSelect = {
                showSortPicker = false
                viewModel.onSortChange(it)
            },
            onDismiss = { showSortPicker = false },
        )
    }

    if (showGroupPicker) {
        OptionPickerDialog(
            title = "Group by",
            options = ItemGrouping.entries,
            selected = state.grouping,
            labelOf = { it.label },
            onSelect = {
                showGroupPicker = false
                viewModel.onGroupingChange(it)
            },
            onDismiss = { showGroupPicker = false },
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
private fun ItemSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    standardFields: Boolean,
    onFieldsClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        placeholder = { Text("Search items", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
        trailingIcon = {
            Row {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }) { Icon(Icons.Rounded.Close, contentDescription = "Clear search") }
                }
                IconButton(onClick = onFieldsClick) {
                    Icon(
                        Icons.Rounded.Tune,
                        contentDescription = "Choose searched fields",
                        tint = if (standardFields) LocalContentColor.current else scheme.primary,
                    )
                }
            }
        },
        singleLine = true,
        shape = MaterialTheme.shapes.medium,
        // The field draws its own thin border. The one below is 2 dp in both states.
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = scheme.surfaceContainer,
            unfocusedContainerColor = scheme.surfaceContainer,
            focusedBorderColor = Color.Transparent,
            unfocusedBorderColor = Color.Transparent,
        ),
        modifier = Modifier
            .keepTouchesInside()
            .then(modifier)
            .fillMaxWidth()
            .onFocusChanged { focused = it.hasFocus }
            .border(2.dp, if (focused) scheme.primary else scheme.onSurface, MaterialTheme.shapes.medium),
    )
}

/** Shown in capitals. Screen readers get the normal path, because some spell out capitals. */
@Composable
private fun GroupHeading(path: String) = Row(
    modifier = Modifier
        .fillMaxWidth()
        .padding(top = 4.dp)
        .height(IntrinsicSize.Min)
        .clearAndSetSemantics {
            heading()
            contentDescription = path
        },
    horizontalArrangement = Arrangement.spacedBy(8.dp),
) {
    Box(Modifier.width(4.dp).fillMaxHeight().background(MaterialTheme.colorScheme.tertiaryContainer))
    Text(path.uppercase(), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MonoTag)
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun ItemCard(
    detail: ItemDetail,
    locationPath: String?,
    blobStore: MediaBlobStore,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val item = detail.item
    val scheme = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) scheme.primaryContainer else scheme.surfaceContainer)
            .then(if (selected) Modifier.border(2.dp, scheme.primary, shape) else Modifier)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .semantics { if (selectionMode) this.selected = selected }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier.size(56.dp).clip(RoundedCornerShape(10.dp)).background(scheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            val thumbnail = detail.primaryAttachment()?.let(blobStore::thumbnailFor)
            if (thumbnail != null) {
                AsyncImage(thumbnail, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Icon(Icons.Rounded.Inventory2, contentDescription = null, tint = scheme.onSurfaceVariant)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(item.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (locationPath != null) MutedText(locationPath, maxLines = 2)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val labels = detail.labels.take(2).joinToString { it.name } + if (detail.labels.size > 2) " +${detail.labels.size - 2}" else ""
                val figures = listOfNotNull(
                    "Qty ${item.quantity}",
                    item.purchasePriceCents?.let { ItemsViewModel.formatCurrency(it, item.currency) },
                ).joinToString(" · ")
                // The labels give way, so long names never cut the price.
                if (labels.isNotEmpty() && !isLargeText()) {
                    Row {
                        MutedText(labels, Modifier.weight(1f, fill = false), maxLines = 1)
                        MutedText(" · $figures")
                    }
                } else {
                    if (labels.isNotEmpty()) MutedText(labels, maxLines = 1)
                    MutedText(figures)
                }
                if (detail.attachments.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.AttachFile, contentDescription = "Attachments", tint = scheme.onSurfaceVariant, modifier = Modifier.size(14.dp))
                        MutedText(detail.attachments.size.toString())
                    }
                }
                if (item.archived) ArchivedTag(Modifier.align(Alignment.CenterVertically))
                if (isLargeText()) item.assetId?.takeIf { it.isNotBlank() }?.let { AssetTag(it) }
            }
        }
        if (!isLargeText()) item.assetId?.takeIf { it.isNotBlank() }?.let { AssetTag(it, Modifier.widthIn(max = 110.dp)) }
        if (selectionMode) Checkbox(checked = selected, onCheckedChange = null)
    }
}

@Composable
internal fun ArchivedTag(modifier: Modifier = Modifier) = Surface(
    modifier = modifier,
    shape = RoundedCornerShape(6.dp),
    color = MaterialTheme.colorScheme.surfaceVariant,
    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Text("Archived", Modifier.padding(horizontal = 7.dp, vertical = 3.dp), style = MaterialTheme.typography.labelMedium)
}

/** The attachment that stands for the item: the primary photo, then any photo, then any file. */
internal fun ItemDetail.primaryAttachment(): Attachment? =
    attachments.firstOrNull { it.isPrimary && it.kind == AttachmentKind.PHOTO }
        ?: attachments.firstOrNull { it.kind == AttachmentKind.PHOTO }
        ?: attachments.firstOrNull { it.isPrimary }
        ?: attachments.firstOrNull()

internal fun MediaBlobStore.thumbnailFor(attachment: Attachment): File? =
    thumbFileFor(attachment.sha256).takeIf { it.exists() }
        ?: fileFor(attachment.sha256).takeIf { attachment.kind == AttachmentKind.PHOTO && it.exists() }

@Composable
private fun BulkActionBar(
    enabled: Boolean,
    archiveLabel: String,
    onMoveClick: () -> Unit,
    onEditFieldsClick: () -> Unit,
    onAssetIdsClick: () -> Unit,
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
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BulkIconAction(Icons.AutoMirrored.Rounded.DriveFileMove, "Move", enabled, onMoveClick)
            BulkIconAction(Icons.Rounded.Edit, "Edit", enabled, onEditFieldsClick)
            BulkIconAction(Icons.Rounded.QrCode2, "Asset IDs", enabled, onAssetIdsClick)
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
    noneText: String,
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
                    modifier = Modifier.keepTouchesInside().fillMaxWidth(),
                )
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp)) {
                    item(key = "none") {
                        TextButton(
                            onClick = { onSelect(null) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(noneText, modifier = Modifier.fillMaxWidth())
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
    onAll: (() -> Unit)? = null,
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
                    if (onAll != null) {
                        item(key = "all") {
                            TextButton(onClick = onAll, modifier = Modifier.fillMaxWidth()) {
                                Text("All labels", modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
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

@Composable
private fun <T> OptionPickerDialog(
    title: String,
    options: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                options.forEach { option ->
                    val active = option == selected
                    TextButton(
                        onClick = { onSelect(option) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(labelOf(option))
                            if (active) Icon(Icons.Rounded.Check, contentDescription = "Selected", modifier = Modifier.size(18.dp))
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
private fun BulkEditFieldsDialog(
    count: Int,
    onApply: (BulkItemAction.UpdateFields) -> Unit,
    onDismiss: () -> Unit,
) {
    var manufacturer by remember { mutableStateOf("") }
    var purchaseFrom by remember { mutableStateOf("") }
    var currency by remember { mutableStateOf("") }
    var purchaseDate by remember { mutableStateOf("") }
    var warrantyDate by remember { mutableStateOf("") }
    val hasChanges = listOf(manufacturer, purchaseFrom, currency, purchaseDate, warrantyDate).any { it.isNotBlank() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit $count selected") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MutedText("Filled fields will update all selected items. Blank fields stay unchanged.")
                OutlinedTextField(
                    value = manufacturer,
                    onValueChange = { manufacturer = it },
                    label = { Text("Manufacturer") },
                    singleLine = true,
                    modifier = Modifier.keepTouchesInside().fillMaxWidth(),
                )
                OutlinedTextField(
                    value = purchaseFrom,
                    onValueChange = { purchaseFrom = it },
                    label = { Text("Purchased from") },
                    singleLine = true,
                    modifier = Modifier.keepTouchesInside().fillMaxWidth(),
                )
                OutlinedTextField(
                    value = currency,
                    onValueChange = { currency = it.uppercase().take(3) },
                    label = { Text("Currency (e.g. USD, CAD)") },
                    singleLine = true,
                    modifier = Modifier.keepTouchesInside().fillMaxWidth(),
                )
                OutlinedTextField(
                    value = purchaseDate,
                    onValueChange = { purchaseDate = it },
                    label = { Text("Purchase date (YYYY-MM-DD)") },
                    singleLine = true,
                    modifier = Modifier.keepTouchesInside().fillMaxWidth(),
                )
                OutlinedTextField(
                    value = warrantyDate,
                    onValueChange = { warrantyDate = it },
                    label = { Text("Warranty until (YYYY-MM-DD)") },
                    singleLine = true,
                    modifier = Modifier.keepTouchesInside().fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = hasChanges,
                onClick = {
                    onApply(
                        BulkItemAction.UpdateFields(
                            manufacturer = manufacturer.trim().takeIf { it.isNotEmpty() }?.let { BulkFieldUpdate.Set(it) } ?: BulkFieldUpdate.Unchanged,
                            purchaseFrom = purchaseFrom.trim().takeIf { it.isNotEmpty() }?.let { BulkFieldUpdate.Set(it) } ?: BulkFieldUpdate.Unchanged,
                            currency = currency.trim().takeIf { it.length == 3 }?.let { BulkFieldUpdate.Set(it) } ?: BulkFieldUpdate.Unchanged,
                            purchaseDate = purchaseDate.trim().takeIf { it.isNotEmpty() }?.let { BulkFieldUpdate.Set(it) } ?: BulkFieldUpdate.Unchanged,
                            warrantyExpiresAt = warrantyDate.trim().takeIf { it.isNotEmpty() }?.let { BulkFieldUpdate.Set(it) } ?: BulkFieldUpdate.Unchanged,
                        ),
                    )
                },
            ) { Text("Apply") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun BulkAssetIdsDialog(
    count: Int,
    onAssign: (prefix: String, overwrite: Boolean) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    var prefix by remember { mutableStateOf("") }
    var overwrite by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Asset IDs ($count selected)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MutedText("Assigns sequential IDs (000-001 by default, or prefix + 6 digits) without colliding with existing IDs.")
                OutlinedTextField(
                    value = prefix,
                    onValueChange = { prefix = it },
                    label = { Text("Optional prefix (e.g. A-)") },
                    singleLine = true,
                    modifier = Modifier.keepTouchesInside().fillMaxWidth(),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(overwrite, role = Role.Checkbox) { overwrite = it },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Checkbox(checked = overwrite, onCheckedChange = null)
                    Text("Overwrite existing Asset IDs")
                }
                TextButton(onClick = onClear) {
                    Text("Clear Asset IDs on selected", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onAssign(prefix.trim(), overwrite) }) { Text("Generate") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

internal fun parseHexColor(hex: String, fallback: Color): Color = try {
    Color(android.graphics.Color.parseColor(hex.trim()))
} catch (_: Exception) {
    fallback
}
