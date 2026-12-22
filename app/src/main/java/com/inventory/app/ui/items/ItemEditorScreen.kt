package com.inventory.app.ui.items

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ItemEditorScreen(
    itemId: String?,
    viewModel: ItemsViewModel,
    onCancel: () -> Unit,
    onSaved: (String) -> Unit,
) {
    val listState by viewModel.uiState.collectAsState()
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var isLoading by remember(itemId) { mutableStateOf(itemId != null) }
    var loadFailed by remember(itemId) { mutableStateOf(false) }
    var draft by remember(itemId) { mutableStateOf(ItemDraft()) }
    var errors by remember(itemId) { mutableStateOf(ItemValidationErrors()) }
    var isSaving by remember { mutableStateOf(false) }
    var locationExpanded by remember { mutableStateOf(false) }
    var showNewLabelDialog by remember { mutableStateOf(false) }

    LaunchedEffect(itemId) {
        if (itemId != null) {
            val loaded = viewModel.loadItemDraft(itemId)
            if (loaded != null) {
                draft = loaded
            } else {
                loadFailed = true
            }
            isLoading = false
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(if (itemId == null) "New Item" else "Edit Item") },
                navigationIcon = {
                    IconButton(onClick = onCancel) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close editor")
                    }
                },
                actions = {
                    Button(
                        enabled = !isLoading && !loadFailed && !isSaving,
                        onClick = {
                            scope.launch {
                                isSaving = true
                                when (val result = viewModel.saveItem(draft)) {
                                    is ItemSaveResult.Saved -> onSaved(result.item.id)
                                    is ItemSaveResult.Invalid -> {
                                        errors = result.errors
                                        isSaving = false
                                    }
                                    is ItemSaveResult.Error -> {
                                        isSaving = false
                                        snackbarHostState.showSnackbar(result.message)
                                    }
                                }
                            }
                        },
                        modifier = Modifier.padding(end = 12.dp),
                    ) {
                        Text(if (isSaving) "Saving…" else "Save")
                    }
                },
            )
        },
    ) { innerPadding ->
        when {
            isLoading -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }
            loadFailed -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text("Item not found", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.size(12.dp))
                    Button(onClick = onCancel) { Text("Back") }
                }
            }
            else -> {
                val selectedLocationName = listState.locations
                    .firstOrNull { it.id == draft.locationId }
                    ?.name
                    ?: "None"

                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .imePadding(),
                ) {
                    item(key = "basics") {
                        EditorSectionCard("Basics") {
                            OutlinedTextField(
                                value = draft.name,
                                onValueChange = {
                                    draft = draft.copy(name = it)
                                    errors = errors.copy(nameError = null)
                                },
                                label = { Text("Name *") },
                                isError = errors.nameError != null,
                                supportingText = errors.nameError?.let { msg -> { Text(msg) } },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = draft.description,
                                onValueChange = { draft = draft.copy(description = it) },
                                label = { Text("Description") },
                                maxLines = 4,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                OutlinedTextField(
                                    value = draft.quantityText,
                                    onValueChange = {
                                        draft = draft.copy(quantityText = it)
                                        errors = errors.copy(quantityError = null)
                                    },
                                    label = { Text("Quantity") },
                                    isError = errors.quantityError != null,
                                    supportingText = errors.quantityError?.let { msg -> { Text(msg) } },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true,
                                    modifier = Modifier.weight(0.45f),
                                )
                                OutlinedTextField(
                                    value = draft.assetId,
                                    onValueChange = { draft = draft.copy(assetId = it) },
                                    label = { Text("Asset ID") },
                                    singleLine = true,
                                    modifier = Modifier.weight(0.55f),
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("Archived", style = MaterialTheme.typography.bodyLarge)
                                Switch(
                                    checked = draft.archived,
                                    onCheckedChange = { draft = draft.copy(archived = it) },
                                )
                            }
                        }
                    }

                    item(key = "organization") {
                        EditorSectionCard("Location & Labels") {
                            ExposedDropdownMenuBox(
                                expanded = locationExpanded,
                                onExpandedChange = { locationExpanded = it },
                            ) {
                                OutlinedTextField(
                                    value = selectedLocationName,
                                    onValueChange = {},
                                    readOnly = true,
                                    label = { Text("Location") },
                                    trailingIcon = {
                                        ExposedDropdownMenuDefaults.TrailingIcon(expanded = locationExpanded)
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .menuAnchor(MenuAnchorType.PrimaryNotEditable),
                                )
                                ExposedDropdownMenu(
                                    expanded = locationExpanded,
                                    onDismissRequest = { locationExpanded = false },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("None") },
                                        onClick = {
                                            draft = draft.copy(locationId = null)
                                            locationExpanded = false
                                        },
                                    )
                                    listState.locations.forEach { loc ->
                                        DropdownMenuItem(
                                            text = { Text(loc.name) },
                                            onClick = {
                                                draft = draft.copy(locationId = loc.id)
                                                locationExpanded = false
                                            },
                                        )
                                    }
                                }
                            }

                            Text("Labels", style = MaterialTheme.typography.labelLarge)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                listState.labels.forEach { label ->
                                    val selected = label.id in draft.labelIds
                                    FilterChip(
                                        selected = selected,
                                        onClick = {
                                            val next = if (selected) {
                                                draft.labelIds - label.id
                                            } else {
                                                draft.labelIds + label.id
                                            }
                                            draft = draft.copy(labelIds = next)
                                        },
                                        label = { Text(label.name) },
                                        leadingIcon = {
                                            Box(
                                                modifier = Modifier
                                                    .size(10.dp)
                                                    .clip(CircleShape)
                                                    .background(
                                                        parseHexColor(label.colorHex, MaterialTheme.colorScheme.primary),
                                                    ),
                                            )
                                        },
                                    )
                                }
                                AssistChip(
                                    onClick = { showNewLabelDialog = true },
                                    label = { Text("New label") },
                                    leadingIcon = { Icon(Icons.Rounded.Add, null, Modifier.size(16.dp)) },
                                )
                            }
                        }
                    }

                    item(key = "hardware") {
                        EditorSectionCard("Hardware") {
                            OutlinedTextField(
                                value = draft.manufacturer,
                                onValueChange = { draft = draft.copy(manufacturer = it) },
                                label = { Text("Manufacturer") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = draft.modelNumber,
                                onValueChange = { draft = draft.copy(modelNumber = it) },
                                label = { Text("Model number") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = draft.serialNumber,
                                onValueChange = { draft = draft.copy(serialNumber = it) },
                                label = { Text("Serial number") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    item(key = "purchase") {
                        EditorSectionCard("Purchase & Warranty") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                OutlinedTextField(
                                    value = draft.purchasePriceText,
                                    onValueChange = {
                                        draft = draft.copy(purchasePriceText = it)
                                        errors = errors.copy(priceError = null)
                                    },
                                    label = { Text("Price") },
                                    isError = errors.priceError != null,
                                    supportingText = errors.priceError?.let { msg -> { Text(msg) } },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    singleLine = true,
                                    modifier = Modifier.weight(0.65f),
                                )
                                OutlinedTextField(
                                    value = draft.currency,
                                    onValueChange = {
                                        draft = draft.copy(currency = it)
                                        errors = errors.copy(currencyError = null)
                                    },
                                    label = { Text("Currency") },
                                    isError = errors.currencyError != null,
                                    supportingText = errors.currencyError?.let { msg -> { Text(msg) } },
                                    singleLine = true,
                                    modifier = Modifier.weight(0.35f),
                                )
                            }
                            OutlinedTextField(
                                value = draft.purchaseFrom,
                                onValueChange = { draft = draft.copy(purchaseFrom = it) },
                                label = { Text("Purchased from") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                OutlinedTextField(
                                    value = draft.purchaseDate,
                                    onValueChange = { draft = draft.copy(purchaseDate = it) },
                                    label = { Text("Purchase date") },
                                    placeholder = { Text("YYYY-MM-DD") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedTextField(
                                    value = draft.warrantyExpiresAt,
                                    onValueChange = { draft = draft.copy(warrantyExpiresAt = it) },
                                    label = { Text("Warranty expires") },
                                    placeholder = { Text("YYYY-MM-DD") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }

                    item(key = "notes") {
                        EditorSectionCard("Notes") {
                            OutlinedTextField(
                                value = draft.notes,
                                onValueChange = { draft = draft.copy(notes = it) },
                                label = { Text("Notes") },
                                minLines = 3,
                                maxLines = 6,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    item(key = "custom-fields") {
                        EditorSectionCard("Custom fields") {
                            draft.customFields.forEachIndexed { index, (key, value) ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedTextField(
                                        value = key,
                                        onValueChange = { nextKey ->
                                            val updated = draft.customFields.toMutableList()
                                            updated[index] = nextKey to value
                                            draft = draft.copy(customFields = updated)
                                            errors = errors.copy(customFieldsError = null)
                                        },
                                        label = { Text("Key") },
                                        singleLine = true,
                                        modifier = Modifier.weight(0.45f),
                                    )
                                    OutlinedTextField(
                                        value = value,
                                        onValueChange = { nextValue ->
                                            val updated = draft.customFields.toMutableList()
                                            updated[index] = key to nextValue
                                            draft = draft.copy(customFields = updated)
                                            errors = errors.copy(customFieldsError = null)
                                        },
                                        label = { Text("Value") },
                                        singleLine = true,
                                        modifier = Modifier.weight(0.55f),
                                    )
                                    IconButton(
                                        onClick = {
                                            val updated = draft.customFields.toMutableList()
                                            updated.removeAt(index)
                                            draft = draft.copy(customFields = updated)
                                            errors = errors.copy(customFieldsError = null)
                                        },
                                    ) {
                                        Icon(
                                            Icons.Rounded.Delete,
                                            contentDescription = "Remove custom field",
                                            tint = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                }
                            }
                            errors.customFieldsError?.let { msg ->
                                Text(
                                    text = msg,
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    draft = draft.copy(customFields = draft.customFields + ("" to ""))
                                },
                            ) {
                                Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Add field")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showNewLabelDialog) {
        var newLabelName by remember { mutableStateOf("") }
        var labelError by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showNewLabelDialog = false },
            title = { Text("New label") },
            text = {
                OutlinedTextField(
                    value = newLabelName,
                    onValueChange = {
                        newLabelName = it
                        labelError = null
                    },
                    label = { Text("Label name") },
                    isError = labelError != null,
                    supportingText = labelError?.let { msg -> { Text(msg) } },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            viewModel.createLabel(newLabelName)
                                .onSuccess { created ->
                                    draft = draft.copy(labelIds = draft.labelIds + created.id)
                                    showNewLabelDialog = false
                                }
                                .onFailure { err ->
                                    labelError = err.message ?: "Invalid label"
                                }
                        }
                    },
                ) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(onClick = { showNewLabelDialog = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun EditorSectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}
