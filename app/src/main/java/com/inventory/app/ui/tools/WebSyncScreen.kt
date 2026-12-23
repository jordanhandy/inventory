package com.inventory.app.ui.tools

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.inventory.app.sync.SyncResult
import java.text.DateFormat
import java.util.Date

private enum class Confirm(val title: String, val text: String, val action: String) {
    RECOVER(
        "Replace the inventory on this phone?",
        "Every item, location, label and attachment on this phone is replaced with the copy on the mirror, and all paired browsers are " +
            "signed out. Changes that the mirror does not have are lost. This cannot be undone.",
        "Restore and replace",
    ),
    REPLACE(
        "Replace the inventory on the mirror?",
        "Everything on the mirror is deleted and replaced with the inventory on this phone. This cannot be undone.",
        "Replace mirror",
    ),
    DISCONNECT(
        "Disconnect the mirror?",
        "The address and token are removed from this phone. A running sync and automatic sync stop. The mirror keeps its copy.",
        "Disconnect",
    ),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebSyncScreen(viewModel: WebSyncViewModel, onBack: () -> Unit) {
    val state by viewModel.uiState.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    var confirm by rememberSaveable { mutableStateOf<Confirm?>(null) }

    LaunchedEffect(Unit) { viewModel.refresh() }
    LaunchedEffect(state.message) { state.message?.let { snackbar.showSnackbar(it); viewModel.clearMessage() } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Web Sync") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (!state.loaded) return@Scaffold
        val connected = state.settings.url != null
        val idle = !state.running
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (connected) {
                LastSync(state.last)
                if (state.running) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    OutlinedButton(onClick = viewModel::stop, modifier = Modifier.fillMaxWidth()) { Text("Stop") }
                }
                if (state.last?.conflict == true) {
                    Text("Choose which copy to keep. The other one is replaced.")
                    OutlinedButton(onClick = { confirm = Confirm.REPLACE }, enabled = idle, modifier = Modifier.fillMaxWidth()) { Text("Replace Mirror") }
                } else {
                    Button(onClick = { viewModel.sync() }, enabled = idle, modifier = Modifier.fillMaxWidth()) {
                        Text(if (idle) "Sync Now" else "Working…")
                    }
                }
                OutlinedButton(onClick = { confirm = Confirm.RECOVER }, enabled = idle, modifier = Modifier.fillMaxWidth()) { Text("Restore from Mirror") }
                HorizontalDivider()
            } else {
                Text("Keep a read-only copy of the inventory on your own server, for when this phone is lost or offline. The web-mirror folder of the project explains the setup.")
                if (state.running) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Connection(state.settings.url, idle, viewModel::connect)
            if (connected) {
                SettingSwitch("Only on unmetered Wi-Fi", state.settings.wifiOnly, idle, viewModel::setWifiOnly)
                Text("Runs every 6 hours.", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { confirm = Confirm.DISCONNECT }) { Text("Disconnect") }
            }
        }
    }

    confirm?.let { choice ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(choice.title) },
            text = { Text(choice.text) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    when (choice) {
                        Confirm.RECOVER -> viewModel.recover()
                        Confirm.REPLACE -> viewModel.sync(replaceMirror = true)
                        Confirm.DISCONNECT -> viewModel.disconnect()
                    }
                }) { Text(choice.action) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Connection(savedUrl: String?, enabled: Boolean, onConnect: (String, String) -> Unit) {
    var address by rememberSaveable(savedUrl) { mutableStateOf(savedUrl.orEmpty()) }
    var token by remember(savedUrl) { mutableStateOf("") } // Not saveable: a token must not end up in the saved instance state.

    OutlinedTextField(
        address, { address = it }, Modifier.fillMaxWidth(), label = { Text("Mirror address") }, singleLine = true,
        placeholder = { Text("https://mirror.example.com") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
    )
    if (address.trim().startsWith("http://", ignoreCase = true)) {
        Text(
            "Plain HTTP is not encrypted. Others on the same network can read the token and your inventory. It works only for private addresses.",
            color = MaterialTheme.colorScheme.error,
        )
    }
    OutlinedTextField(
        token, { token = it }, Modifier.fillMaxWidth(), label = { Text("Sync token") }, singleLine = true,
        supportingText = if (savedUrl != null) ({ Text("Saved. Leave empty to keep it.") }) else null,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
    )
    OutlinedButton(
        onClick = { onConnect(address, token) },
        enabled = enabled && address.isNotBlank() && (savedUrl != null || token.isNotBlank()),
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Test Connection and Save") }
}

@Composable
private fun LastSync(last: SyncResult?) {
    val time = last?.let { DateFormat.getDateTimeInstance().format(Date(it.at)) }
    Text(
        when {
            last == null -> "No sync yet"
            last.success -> "Last sync: $time"
            else -> "Last sync failed, $time: ${last.error}"
        },
        color = if (last?.success == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
    )
    if (last != null && last.skippedFiles > 0) {
        Text("${last.skippedFiles} media files were missing, damaged or too large and were left out.", color = MaterialTheme.colorScheme.error)
    }
}
