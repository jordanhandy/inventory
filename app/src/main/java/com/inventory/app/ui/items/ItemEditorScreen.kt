package com.inventory.app.ui.items

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.inventory.app.ui.common.Button
import com.inventory.app.ui.common.Chip
import com.inventory.app.ui.common.CurrencyDropdown
import com.inventory.app.ui.common.FilledTonalButton
import com.inventory.app.ui.common.LabeledField
import com.inventory.app.ui.common.LocationCombobox
import com.inventory.app.ui.common.PageBar
import com.inventory.app.ui.common.isLargeText
import java.io.File
import java.util.UUID
import kotlinx.coroutines.launch
import androidx.compose.material3.Button as MaterialButton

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
        mutableStateOf(
            if (isNew) {
                ItemDraft(
                    id = newId(),
                    locationId = listState.selectedLocationId,
                    currency = listState.defaultCurrency,
                )
            } else {
                ItemDraft()
            },
        )
    }
    var files by rememberSaveable(itemId) { mutableStateOf(emptyList<PendingFile>()) }
    var open by rememberSaveable(itemId) { mutableStateOf(if (isNew) emptySet() else EditorSection.entries.toSet()) }
    var errors by remember(itemId) { mutableStateOf(ItemValidationErrors()) }
    var isSaving by remember { mutableStateOf(false) }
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

    fun toggle(section: EditorSection) {
        open = if (section in open) open - section else open + section
    }

    suspend fun showErrors(found: ItemValidationErrors) {
        errors = found
        open = open + found.sections
        // The sections follow the fields that are always visible, and those follow the files of a new item.
        val fields = if (isNew) 1 else 0
        val inFields = found.nameError != null || found.quantityError != null
        list.animateScrollToItem(if (inFields) fields else fields + 1 + found.sections.minOf { it.ordinal })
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
                                open = emptySet()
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

    // On a low screen the keyboard and a fixed bar would leave no room for the form.
    val barInList = LocalConfiguration.current.screenHeightDp < 480
    val saveBar = @Composable { modifier: Modifier ->
        SaveBar(isSaving, onSave = { save(addAnother = false) }, onSaveAndAdd = { save(addAnother = true) }.takeIf { isNew }, modifier)
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            PageBar(if (isNew) "New item" else "Edit item", onCancel)
        },
        bottomBar = {
            if (!isLoading && !loadFailed && !barInList) saveBar(Modifier.imePadding().padding(horizontal = 20.dp, vertical = 10.dp))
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
                LazyColumn(
                    state = list,
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .consumeWindowInsets(innerPadding)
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
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            LabeledField(
                                value = draft.name,
                                onValueChange = {
                                    draft = draft.copy(name = it)
                                    errors = errors.copy(nameError = null)
                                },
                                label = "Name *",
                                error = errors.nameError,
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            LocationCombobox(
                                locations = listState.locations,
                                selectedLocationId = draft.locationId,
                                onSelectLocation = { draft = draft.copy(locationId = it) },
                                label = "Location",
                                noneLabel = "None",
                                modifier = Modifier.fillMaxWidth(),
                            )
                            FieldPair({ field ->
                                LabeledField(
                                    value = draft.quantityText,
                                    onValueChange = {
                                        draft = draft.copy(quantityText = it)
                                        errors = errors.copy(quantityError = null)
                                    },
                                    label = "Quantity",
                                    error = errors.quantityError,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true,
                                    modifier = field,
                                )
                            }) { field ->
                                LabeledField(
                                    value = draft.assetId,
                                    onValueChange = { draft = draft.copy(assetId = it) },
                                    label = "Asset ID",
                                    singleLine = true,
                                    modifier = field,
                                )
                            }
                        }
                    }
                    item(key = EditorSection.DESCRIPTION) {
                        Section(EditorSection.DESCRIPTION, EditorSection.DESCRIPTION in open, { toggle(EditorSection.DESCRIPTION) }) {
                            LabeledField(
                                value = draft.description,
                                onValueChange = { draft = draft.copy(description = it) },
                                label = "Description",
                                maxLines = 4,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text("Labels", style = MaterialTheme.typography.labelLarge)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                listState.labels.forEach { label ->
                                    val selected = label.id in draft.labelIds
                                    Chip(
                                        selected = selected,
                                        onClick = {
                                            val next = if (selected) {
                                                draft.labelIds - label.id
                                            } else {
                                                draft.labelIds + label.id
                                            }
                                            draft = draft.copy(labelIds = next)
                                        },
                                        text = label.name,
                                        leading = {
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
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("Archived", style = MaterialTheme.typography.bodyLarge)
                                Switch(
                                    modifier = Modifier.semantics { contentDescription = "Archived" },
                                    checked = draft.archived,
                                    onCheckedChange = { draft = draft.copy(archived = it) },
                                )
                            }
                        }
                    }
                    item(key = EditorSection.MAKER) {
                        Section(EditorSection.MAKER, EditorSection.MAKER in open, { toggle(EditorSection.MAKER) }) {
                            LabeledField(
                                value = draft.manufacturer,
                                onValueChange = { draft = draft.copy(manufacturer = it) },
                                label = "Manufacturer",
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            LabeledField(
                                value = draft.modelNumber,
                                onValueChange = { draft = draft.copy(modelNumber = it) },
                                label = "Model number",
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            LabeledField(
                                value = draft.serialNumber,
                                onValueChange = { draft = draft.copy(serialNumber = it) },
                                label = "Serial number",
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    item(key = EditorSection.PURCHASE) {
                        Section(EditorSection.PURCHASE, EditorSection.PURCHASE in open, { toggle(EditorSection.PURCHASE) }) {
                            FieldPair({ field ->
                                LabeledField(
                                    value = draft.purchasePriceText,
                                    onValueChange = {
                                        draft = draft.copy(purchasePriceText = it)
                                        errors = errors.copy(priceError = null)
                                    },
                                    label = "Price",
                                    error = errors.priceError,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    singleLine = true,
                                    modifier = field,
                                )
                            }) { field ->
                                CurrencyDropdown(
                                    selectedCode = draft.currency,
                                    onSelectCurrency = {
                                        draft = draft.copy(currency = it)
                                        errors = errors.copy(currencyError = null)
                                    },
                                    compact = true,
                                    isError = errors.currencyError != null,
                                    errorText = errors.currencyError,
                                    modifier = field,
                                )
                            }
                            LabeledField(
                                value = draft.purchaseFrom,
                                onValueChange = { draft = draft.copy(purchaseFrom = it) },
                                label = "Purchased from",
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            FieldPair({ field ->
                                LabeledField(
                                    value = draft.purchaseDate,
                                    onValueChange = { draft = draft.copy(purchaseDate = it) },
                                    label = "Purchase date",
                                    placeholder = "YYYY-MM-DD",
                                    singleLine = true,
                                    modifier = field,
                                )
                            }) { field ->
                                LabeledField(
                                    value = draft.warrantyExpiresAt,
                                    onValueChange = { draft = draft.copy(warrantyExpiresAt = it) },
                                    label = "Warranty expires",
                                    placeholder = "YYYY-MM-DD",
                                    singleLine = true,
                                    modifier = field,
                                )
                            }
                        }
                    }
                    item(key = EditorSection.NOTES) {
                        Section(EditorSection.NOTES, EditorSection.NOTES in open, { toggle(EditorSection.NOTES) }) {
                            LabeledField(
                                value = draft.notes,
                                onValueChange = { draft = draft.copy(notes = it) },
                                label = "Notes",
                                minLines = 3,
                                maxLines = 6,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text("Custom fields", style = MaterialTheme.typography.titleSmall)
                            errors.customFieldsError?.let { msg ->
                                Text(
                                    text = msg,
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            draft.customFields.forEachIndexed { index, (key, value) ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.Bottom,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    LabeledField(
                                        value = key,
                                        onValueChange = { nextKey ->
                                            val updated = draft.customFields.toMutableList()
                                            updated[index] = nextKey to value
                                            draft = draft.copy(customFields = updated)
                                            errors = errors.copy(customFieldsError = null)
                                        },
                                        label = "Key",
                                        singleLine = true,
                                        modifier = Modifier.weight(0.45f),
                                    )
                                    LabeledField(
                                        value = value,
                                        onValueChange = { nextValue ->
                                            val updated = draft.customFields.toMutableList()
                                            updated[index] = key to nextValue
                                            draft = draft.copy(customFields = updated)
                                            errors = errors.copy(customFieldsError = null)
                                        },
                                        label = "Value",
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
                            FilledTonalButton(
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
                    if (barInList) item(key = "save") { saveBar(Modifier.padding(top = 6.dp)) }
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
                LabeledField(
                    value = newLabelName,
                    onValueChange = {
                        newLabelName = it
                        labelError = null
                    },
                    label = "Label name",
                    error = labelError,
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
private fun Section(section: EditorSection, open: Boolean, onToggle: () -> Unit, content: @Composable ColumnScope.() -> Unit) = Surface(
    modifier = Modifier.fillMaxWidth(),
    shape = MaterialTheme.shapes.medium,
    color = MaterialTheme.colorScheme.surfaceContainer,
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onToggle)
                .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
                .heightIn(min = 48.dp)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(section.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Icon(if (open) Icons.Rounded.Remove else Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(20.dp))
        }
        if (open) {
            Column(
                modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
        }
    }
}

/** Two fields side by side, or below each other for large text. */
@Composable
private fun FieldPair(first: @Composable (Modifier) -> Unit, second: @Composable (Modifier) -> Unit) {
    if (isLargeText()) {
        first(Modifier.fillMaxWidth())
        second(Modifier.fillMaxWidth())
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            first(Modifier.weight(1f))
            second(Modifier.weight(1f))
        }
    }
}

/** [onSaveAndAdd] is null when an existing item is edited. */
@Composable
private fun SaveBar(isSaving: Boolean, onSave: () -> Unit, onSaveAndAdd: (() -> Unit)?, modifier: Modifier) = Row(
    modifier = modifier
        .fillMaxWidth()
        .height(IntrinsicSize.Min),
    horizontalArrangement = Arrangement.spacedBy(10.dp),
) {
    val button = Modifier.heightIn(min = 52.dp).fillMaxHeight()
    val padding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
    if (onSaveAndAdd != null) {
        OutlinedButton(
            onClick = onSaveAndAdd,
            modifier = button.weight(if (isLargeText()) 1.5f else 1f),
            enabled = !isSaving,
            shape = MaterialTheme.shapes.medium,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface),
            contentPadding = padding,
        ) { Text("Save and add another", textAlign = TextAlign.Center) }
    }
    MaterialButton(onSave, button.weight(1f), enabled = !isSaving, shape = MaterialTheme.shapes.medium, contentPadding = padding) {
        Text(if (isSaving) "Saving…" else "Save item", textAlign = TextAlign.Center)
    }
}
