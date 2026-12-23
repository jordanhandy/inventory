package com.inventory.app.ui.tools

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.inventory.app.ai.Availability
import com.inventory.app.ai.LocalModel
import java.io.IOException

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiSettingsScreen(viewModel: AiSettingsViewModel, onBack: () -> Unit) {
    val state by viewModel.uiState.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val resolver = LocalContext.current.contentResolver
    var hash by rememberSaveable { mutableStateOf("") }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) { viewModel.refresh() }
    LaunchedEffect(state.model) { hash = "" } // It described the file that was just imported.
    LaunchedEffect(state.message) { state.message?.let { snackbar.showSnackbar(it); viewModel.clearMessage() } }

    val pickModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            val (name, size) = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) to (if (it.isNull(1)) null else it.getLong(1)) else null
            } ?: (null to null)
            viewModel.importModel(
                { resolver.openInputStream(uri) ?: throw IOException("Could not open the file") }, name ?: "Imported model", size, hash,
            )
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("AI assistant") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (!state.loaded) return@Scaffold
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            state.providers.firstOrNull { it.provider.id == "nano" }?.let { nano ->
                Heading("Gemini Nano")
                Text(
                    when (val a = nano.availability) {
                        Availability.Ready -> "Ready. ${nano.provider.privacy}."
                        Availability.Downloadable -> "Android can download this model. ${nano.provider.privacy}."
                        is Availability.Unavailable -> a.reason
                    },
                )
                if (nano.availability == Availability.Downloadable) {
                    OutlinedButton(onClick = viewModel::downloadGeminiNano, enabled = !state.downloading, modifier = Modifier.fillMaxWidth()) {
                        Text(if (state.downloading) "Downloading…" else "Download Gemini Nano")
                    }
                }
                HorizontalDivider()
            }

            Heading("Local model")
            LocalModelInfo(state.model)
            OutlinedTextField(
                hash, { hash = it }, Modifier.fillMaxWidth(), enabled = !state.importing,
                label = { Text("Expected SHA-256 (optional)") }, singleLine = true,
            )
            OutlinedButton(onClick = { pickModel.launch(arrayOf("*/*")) }, enabled = !state.importing, modifier = Modifier.fillMaxWidth()) {
                Text(if (state.importing) "Importing…" else if (state.model == null) "Import model file" else "Replace model file")
            }
            if (state.importing) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (state.model != null) TextButton(onClick = { confirmDelete = true }, enabled = !state.importing) { Text("Delete model") }
            HorizontalDivider()

            Heading("OpenRouter")
            SettingSwitch("Allow cloud AI", state.settings.cloudEnabled, onChange = viewModel::setCloudEnabled)
            if (state.settings.cloudEnabled) CloudSettings(state, viewModel)
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete the model?") },
            text = { Text("You need the original file to import it again.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; viewModel.deleteModel() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Heading(text: String) = Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)

@Composable
private fun LocalModelInfo(model: LocalModel?) {
    if (model == null) {
        Text("Import a .litertlm file, such as Qwen3-0.6B from the LiteRT community on Hugging Face. GGUF files do not work.")
        return
    }
    Text("${model.name}, ${formatStorageBytes(model.sizeBytes)}")
    SelectionContainer { Text("SHA-256: ${model.sha256}", style = MaterialTheme.typography.bodySmall) }
}

@Composable
private fun CloudSettings(state: AiSettingsUiState, viewModel: AiSettingsViewModel) {
    var key by remember { mutableStateOf("") } // Not saveable: a key must not end up in the saved instance state.
    var model by rememberSaveable(state.settings.cloudModel) { mutableStateOf(state.settings.cloudModel) }

    Text(
        "Serial numbers, asset IDs, prices, vendors, locations and private custom fields are replaced before sending, and notes are left out. " +
            "A secret typed into a question, or into an item's name or description, is still sent if it matches none of these. " +
            "Misspelled, shortened or translated versions are not recognized, so check the preview.",
    )
    Text(
        "OpenRouter is asked to use only providers that keep no data. Some may still hold requests for a while to prevent abuse.",
        style = MaterialTheme.typography.bodySmall,
    )
    if (state.hasKey) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("API key saved", Modifier.weight(1f))
            TextButton(onClick = viewModel::removeKey) { Text("Remove key") }
        }
    } else {
        OutlinedTextField(
            key, { key = it }, Modifier.fillMaxWidth(), label = { Text("OpenRouter API key") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        )
        Button(onClick = { viewModel.saveKey(key); key = "" }, enabled = key.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text("Save key") }
    }
    OutlinedTextField(
        model, { model = it }, Modifier.fillMaxWidth(), label = { Text("Model") }, singleLine = true,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
    )
    if (model.trim() != state.settings.cloudModel) {
        OutlinedButton(onClick = { viewModel.setCloudModel(model) }, modifier = Modifier.fillMaxWidth()) { Text("Save model") }
    }
    SettingSwitch("Show the text before sending", state.settings.confirmBeforeSend, onChange = viewModel::setConfirm)
    if (state.fieldNames.isNotEmpty()) {
        Text("Custom fields that may be sent", style = MaterialTheme.typography.titleSmall)
        Text("Field names are always sent. Values are sent only for the fields you turn on.", style = MaterialTheme.typography.bodySmall)
        state.fieldNames.forEach { field ->
            SettingSwitch(field, field.lowercase() in state.settings.shareableFields) { viewModel.setShareable(field, it) }
        }
    }
}
