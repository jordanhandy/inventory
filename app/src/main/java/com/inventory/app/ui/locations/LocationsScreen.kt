package com.inventory.app.ui.locations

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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.inventory.app.model.Location
import com.inventory.app.ui.common.Button
import com.inventory.app.ui.common.HeaderButton
import com.inventory.app.ui.common.LabeledField
import com.inventory.app.ui.common.MutedText
import com.inventory.app.ui.common.PageBar
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocationsScreen(
    viewModel: LocationsViewModel,
    onLocationClick: (String) -> Unit,
) {
    val state by viewModel.uiState.collectAsState()
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var editorTarget by remember { mutableStateOf<LocationEditorTarget?>(null) }
    var editorError by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<LocationTreeRow?>(null) }

    var open by rememberSaveable { mutableStateOf(emptySet<String>()) }

    LaunchedEffect(state.statusMessage) {
        val message = state.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.dismissStatus()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            PageBar("Locations") {
                HeaderButton("+ Location", { editorTarget = LocationEditorTarget.Create(parentId = null) }, Modifier.semantics { contentDescription = "Add location" })
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            state.errorMessage?.let { error ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Text(
                            text = error,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = viewModel::dismissError) {
                            Text("Dismiss", color = MaterialTheme.colorScheme.onErrorContainer)
                        }
                    }
                }
            }

            when {
                state.isLoading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                state.errorMessage != null && state.treeRows.isEmpty() -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text("Could not load locations", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = viewModel::retry) { Text("Retry") }
                    }
                }
                state.treeRows.isEmpty() -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FolderOpen,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(48.dp),
                        )
                        Spacer(Modifier.height(12.dp))
                        Text("No locations yet", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "Organize items into rooms, shelves, and bins.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = { editorTarget = LocationEditorTarget.Create(parentId = null) }) {
                            Text("Add location")
                        }
                    }
                }
                else -> {
                    val rows = remember(state.treeRows, open) { LocationsViewModel.visibleRows(state.treeRows, open) }
                    LazyColumn(
                        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        item(key = "count") {
                            val count = state.locations.size
                            MutedText("$count ${if (count == 1) "location" else "locations"} · tap one to see its items")
                        }
                        items(rows, key = { "location-${it.location.id}" }) { row ->
                            val id = row.location.id
                            LocationRow(
                                row = row,
                                open = id in open,
                                onToggle = { open = if (id in open) open - id else open + id },
                                onClick = { onLocationClick(id) },
                                onAddChild = { editorTarget = LocationEditorTarget.Create(parentId = id) },
                                onEdit = { editorTarget = LocationEditorTarget.Edit(row.location) },
                                onDelete = { deleteTarget = row },
                            )
                        }
                    }
                }
            }
        }
    }

    editorTarget?.let { target ->
        val editing = (target as? LocationEditorTarget.Edit)?.location
        val availableParents = remember(state.locations, editing?.id) {
            viewModel.availableParentsFor(editing?.id)
        }
        LocationEditorDialog(
            title = if (editing == null) "New location" else "Edit location",
            initialName = editing?.name.orEmpty(),
            initialDescription = editing?.description.orEmpty(),
            initialParentId = when (target) {
                is LocationEditorTarget.Create -> target.parentId
                is LocationEditorTarget.Edit -> target.location.parentId
            },
            availableParents = availableParents,
            errorMessage = editorError,
            onClearError = { editorError = null },
            onDismiss = {
                editorError = null
                editorTarget = null
            },
            onSave = { name, description, parentId ->
                scope.launch {
                    val result = if (editing == null) {
                        viewModel.createLocation(name, description, parentId)
                    } else {
                        viewModel.updateLocation(editing.id, name, description, parentId)
                    }
                    if (result.isSuccess) {
                        if (editing == null) {
                            // Open the branch down to the new location. The limit ends a parent cycle.
                            open = open + generateSequence(parentId) { id -> state.locations.find { it.id == id }?.parentId }.take(state.locations.size)
                        }
                        editorError = null
                        editorTarget = null
                    } else {
                        editorError = result.exceptionOrNull()?.message ?: "Failed to save location"
                        viewModel.dismissError()
                    }
                }
            },
        )
    }

    deleteTarget?.let { row ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete ${row.location.name}?") },
            text = {
                Text("Locations with active child locations or active items cannot be deleted.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val id = row.location.id
                        deleteTarget = null
                        scope.launch { viewModel.deleteLocation(id) }
                    },
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Cancel") }
            },
        )
    }
}

private sealed interface LocationEditorTarget {
    data class Create(val parentId: String?) : LocationEditorTarget
    data class Edit(val location: Location) : LocationEditorTarget
}

@Composable
private fun LocationRow(
    row: LocationTreeRow,
    open: Boolean,
    onToggle: () -> Unit,
    onClick: () -> Unit,
    onAddChild: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val hasChildren = row.childCount > 0

    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = (row.depth.coerceAtMost(6) * 24).dp),
    ) {
        val stripe = MaterialTheme.colorScheme.tertiaryContainer
        Row(
            modifier = Modifier
                .drawBehind { if (open && hasChildren) drawRect(stripe, size = Size(5.dp.toPx(), size.height)) }
                .heightIn(min = 52.dp)
                .padding(start = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (hasChildren) {
                IconButton(onClick = onToggle) {
                    Icon(
                        if (open) Icons.Rounded.KeyboardArrowDown else Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = "${if (open) "Close" else "Open"} ${row.location.name}",
                    )
                }
            } else {
                Spacer(Modifier.width(48.dp))
            }
            Icon(
                imageVector = if (open && hasChildren) Icons.Rounded.FolderOpen else Icons.Outlined.Folder,
                contentDescription = null,
                tint = if (open && hasChildren) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 10.dp).size(18.dp),
            )
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(row.location.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (row.location.description.isNotBlank()) MutedText(row.location.description, maxLines = 1)
                if (row.totalItemCount != row.directItemCount) MutedText("${row.directItemCount} here · ${row.totalItemCount} total")
            }
            MutedText(
                row.totalItemCount.toString(),
                Modifier
                    .padding(start = 8.dp)
                    .semantics { contentDescription = if (row.totalItemCount == 1) "1 item" else "${row.totalItemCount} items" },
            )

            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = "Location actions")
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = { Text("View items") },
                        onClick = {
                            menuExpanded = false
                            onClick()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Add child location") },
                        onClick = {
                            menuExpanded = false
                            onAddChild()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Edit / Move") },
                        onClick = {
                            menuExpanded = false
                            onEdit()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LocationEditorDialog(
    title: String,
    initialName: String,
    initialDescription: String,
    initialParentId: String?,
    availableParents: List<Location>,
    errorMessage: String?,
    onClearError: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (name: String, description: String, parentId: String?) -> Unit,
) {
    var name by remember { mutableStateOf(initialName) }
    var description by remember { mutableStateOf(initialDescription) }
    var parentId by remember { mutableStateOf(initialParentId) }
    var parentExpanded by remember { mutableStateOf(false) }
    var nameError by remember { mutableStateOf<String?>(null) }

    val selectedParentName = availableParents.firstOrNull { it.id == parentId }?.name ?: "None (top level)"

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                errorMessage?.let { msg ->
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = msg,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        )
                    }
                }
                LabeledField(
                    value = name,
                    onValueChange = {
                        name = it
                        nameError = null
                        onClearError()
                    },
                    label = "Name",
                    error = nameError,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                LabeledField(
                    value = description,
                    onValueChange = {
                        description = it
                        onClearError()
                    },
                    label = "Description",
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                com.inventory.app.ui.common.LocationCombobox(
                    locations = availableParents,
                    selectedLocationId = parentId,
                    onSelectLocation = {
                        parentId = it
                        onClearError()
                    },
                    label = "Parent location",
                    noneLabel = "None (top level)",
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (name.isBlank()) {
                        nameError = "Location name is required"
                    } else {
                        onSave(name, description, parentId)
                    }
                },
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
