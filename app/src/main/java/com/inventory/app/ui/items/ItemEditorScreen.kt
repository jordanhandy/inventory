package com.inventory.app.ui.items

import android.net.Uri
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.io.File
import java.util.UUID
import kotlinx.coroutines.launch

private fun newId() = UUID.randomUUID().toString()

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

    val context = LocalContext.current
    val resolver = remember(context) { context.applicationContext.contentResolver }
    val isNew = itemId == null

    // Opening the camera can make Android recreate this screen, so what the user entered is saved.
    var isLoading by rememberSaveable(itemId) { mutableStateOf(itemId != null) }
    var loadFailed by remember(itemId) { mutableStateOf(false) }
    var draft by rememberSaveable(itemId) {
        mutableStateOf(if (isNew) ItemDraft(id = newId(), locationId = listState.selectedLocationId) else ItemDraft())
    }
    var files by rememberSaveable(itemId) { mutableStateOf(emptyList<PendingFile>()) }
    var showMore by rememberSaveable(itemId) { mutableStateOf(!isNew) }
    var errors by remember(itemId) { mutableStateOf(ItemValidationErrors()) }
    var isSaving by remember { mutableStateOf(false) }
    var locationExpanded by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    var showNewLabelDialog by remember { mutableStateOf(false) }

    LaunchedEffect(itemId) {
        if (itemId != null && isLoading) {
            val loaded = viewModel.loadItemDraft(itemId)
            if (loaded != null) {
                draft = loaded
            } else {
                loadFailed = true
            }
            isLoading = false
        }
    }

    fun discard(file: PendingFile) {
        // Only photos and videos from the app's own camera are file addresses.
        Uri.parse(file.uri).takeIf { it.scheme == "file" }?.path?.let { File(it).delete() }
    }

    fun showErrors(found: ItemValidationErrors) {
        errors = found
        if (found.priceError != null || found.currencyError != null || found.customFieldsError != null) showMore = true
    }

    fun save(addAnother: Boolean) {
        isSaving = true
        scope.launch {
            try {
                val failure = if (isNew) {
                    when (val result = viewModel.saveNewItem(draft, files) { resolver.openInputStream(Uri.parse(it.uri)) }) {
                        is NewItemResult.NotSaved -> result.reason
                        is NewItemResult.Saved -> {
                            (files - result.failed.toSet()).forEach(::discard)
                            files = result.failed
                            if (files.isNotEmpty()) {
                                ItemSaveResult.Error("Item saved, but these files were not added: ${files.joinToString { it.name }}. Save again to retry.")
                            } else if (addAnother) {
                                draft = draft.next(newId())
                                errors = ItemValidationErrors()
                                showMore = false
                                list.scrollToItem(0)
                                ItemSaveResult.Error("Added ${result.item.name}")
                            } else {
                                return@launch onSaved(result.item.id)
                            }
                        }
                    }
                } else {
                    viewModel.saveItem(draft)
                }
                isSaving = false
                when (failure) {
                    is ItemSaveResult.Saved -> onSaved(failure.item.id)
                    is ItemSaveResult.Invalid -> showErrors(failure.errors)
                    is ItemSaveResult.Error -> snackbarHostState.showSnackbar(failure.message)
                }
            } finally {
                isSaving = false
            }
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
                        onClick = { save(addAnother = false) },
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

                val nameField: @Composable () -> Unit = {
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
                }
                val quantityField: @Composable () -> Unit = {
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
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                val locationField: @Composable () -> Unit = {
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
                }
                val labelsField: @Composable () -> Unit = {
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

                LazyColumn(
                    state = list,
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .imePadding(),
                ) {
                    if (isNew) {
                        item(key = "files") {
                            FilePicker(
                                files = files,
                                enabled = !isSaving,
                                onAdd = { files = files + it },
                                onRemove = {
                                    files = files - it
                                    discard(it)
                                },
                            )
                        }
                    }
                    item(key = "key-fields") {
                        EditorSectionCard("Key details") {
                            nameField()
                            locationField()
                            quantityField()
                            labelsField()
                        }
                    }
                    if (isNew) {
                        item(key = "actions") {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                OutlinedButton(
                                    onClick = { save(addAnother = true) },
                                    enabled = !isSaving,
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text("Save and add another") }
                                TextButton(onClick = { showMore = !showMore }, modifier = Modifier.fillMaxWidth()) {
                                    Text(if (showMore) "Fewer details" else "More details")
                                    Icon(if (showMore) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = null)
                                }
                            }
                        }
                    }
                    if (!showMore) return@LazyColumn

                    item(key = "description") {
                        EditorSectionCard("Description") {
                            OutlinedTextField(
                                value = draft.description,
                                onValueChange = { draft = draft.copy(description = it) },
                                label = { Text("Description") },
                                maxLines = 4,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = draft.assetId,
                                onValueChange = { draft = draft.copy(assetId = it) },
                                label = { Text("Asset ID") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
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
