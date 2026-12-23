package com.inventory.app.ui.tools

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.inventory.app.backup.BackupFrequency
import com.inventory.app.backup.BackupLastResult
import java.io.IOException
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupsScreen(viewModel: BackupsViewModel, onBack: () -> Unit) {
    val state by viewModel.uiState.collectAsState()
    val resolver = LocalContext.current.contentResolver
    val snackbar = remember { SnackbarHostState() }
    var restoreUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    var confirmRestore by rememberSaveable { mutableStateOf(false) }
    var askNewPassphrase by rememberSaveable { mutableStateOf(false) }
    val busy = state.backingUp || state.restore == RestoreState.RUNNING

    LaunchedEffect(Unit) { viewModel.refresh() }
    LaunchedEffect(state.message) { state.message?.let { snackbar.showSnackbar(it); viewModel.clearMessage() } }
    LaunchedEffect(state.restore) { if (state.restore == RestoreState.DONE) { restoreUri = null; viewModel.endRestore() } }

    val access = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val previous = state.settings.folderUri
            resolver.takePersistableUriPermission(uri, access)
            viewModel.update { it.copy(folderUri = uri.toString()) }
            if (previous != null && previous != uri.toString()) {
                runCatching { resolver.releasePersistableUriPermission(Uri.parse(previous), access) }
            }
        }
    }
    val pickBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        viewModel.endRestore()
        restoreUri = it
        confirmRestore = it != null
    }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    fun startRestore(passphrase: String?) {
        val uri = restoreUri ?: return
        viewModel.restore({ resolver.openInputStream(uri) ?: throw IOException("Could not open the backup") }, passphrase)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Backups") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val settings = state.settings
            LastBackup(state.last)
            Button(onClick = viewModel::backUpNow, enabled = settings.folderUri != null && !busy, modifier = Modifier.fillMaxWidth()) {
                Text(if (state.backingUp) "Backing up…" else "Back up now")
            }
            OutlinedButton(onClick = { pickFolder.launch(null) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text(if (settings.folderUri == null) "Choose backup folder" else "Change backup folder")
            }
            settings.folderUri?.let {
                Text(Uri.parse(it).lastPathSegment.orEmpty(), style = MaterialTheme.typography.bodySmall)
            }
            HorizontalDivider()
            SettingSwitch("Automatic backups", settings.enabled, settings.folderUri != null) { on ->
                if (on && Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                viewModel.update { it.copy(enabled = on) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BackupFrequency.entries.forEach { f ->
                    FilterChip(
                        selected = settings.frequency == f,
                        onClick = { viewModel.update { it.copy(frequency = f) } },
                        label = { Text(if (f == BackupFrequency.DAILY) "Daily" else "Weekly") },
                    )
                }
            }
            SettingSwitch("Only while charging", settings.chargingOnly) { on -> viewModel.update { it.copy(chargingOnly = on) } }
            SettingSwitch("Only on unmetered Wi-Fi", settings.unmeteredOnly) { on -> viewModel.update { it.copy(unmeteredOnly = on) } }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Keep last ${settings.retentionCount} backups", Modifier.weight(1f))
                IconButton(onClick = { viewModel.update { it.copy(retentionCount = (it.retentionCount - 1).coerceAtLeast(1)) } }) {
                    Icon(Icons.Rounded.Remove, contentDescription = "Keep fewer backups")
                }
                IconButton(onClick = { viewModel.update { it.copy(retentionCount = (it.retentionCount + 1).coerceAtMost(100)) } }) {
                    Icon(Icons.Rounded.Add, contentDescription = "Keep more backups")
                }
            }
            SettingSwitch("Encrypt backups", settings.encrypt) { on -> if (on) askNewPassphrase = true else viewModel.disableEncryption() }
            if (settings.encrypt) TextButton(onClick = { askNewPassphrase = true }) { Text("Change passphrase") }
            HorizontalDivider()
            OutlinedButton(onClick = { pickBackup.launch(arrayOf("*/*")) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text(if (state.restore == RestoreState.RUNNING) "Restoring…" else "Restore from backup")
            }
        }
    }

    if (askNewPassphrase) {
        PassphraseDialog(
            title = "Set backup passphrase",
            text = "You need this passphrase to restore. If you lose it, encrypted backups cannot be opened. Older backups keep their old passphrase.",
            confirmTwice = true,
            onConfirm = { viewModel.setPassphrase(it); askNewPassphrase = false },
            onDismiss = { askNewPassphrase = false },
        )
    }
    if (confirmRestore) {
        AlertDialog(
            onDismissRequest = { confirmRestore = false },
            title = { Text("Replace the whole inventory?") },
            text = { Text("Every item, location, label and attachment is replaced with this backup, and all paired browsers are signed out. This cannot be undone.") },
            confirmButton = { TextButton(onClick = { confirmRestore = false; startRestore(null) }) { Text("Restore and replace") } },
            dismissButton = { TextButton(onClick = { confirmRestore = false }) { Text("Cancel") } },
        )
    }
    val wrongPassphrase = state.restore == RestoreState.WRONG_PASSPHRASE
    if (restoreUri != null && (state.restore == RestoreState.NEEDS_PASSPHRASE || wrongPassphrase)) {
        PassphraseDialog(
            title = "Enter backup passphrase",
            text = "Use the passphrase that was set when this backup was made.",
            error = if (wrongPassphrase) "Wrong passphrase, or the backup is damaged. Your inventory was not changed." else null,
            confirmTwice = false,
            onConfirm = ::startRestore,
            onDismiss = { restoreUri = null; viewModel.endRestore() },
        )
    }
}

@Composable
private fun LastBackup(last: BackupLastResult?) {
    val text = when {
        last == null -> "No backup yet"
        last.success -> "Last backup: ${DateFormat.getDateTimeInstance().format(Date(last.at))}, ${formatStorageBytes(last.sizeBytes ?: 0)}"
        else -> "Last backup failed: ${last.error}"
    }
    Text(text, color = if (last?.success == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
    if (last != null && last.missingFiles > 0) {
        Text("${last.missingFiles} media files were missing or damaged and are not in the backup.", color = MaterialTheme.colorScheme.error)
    }
}

@Composable
internal fun SettingSwitch(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun PassphraseDialog(
    title: String,
    text: String,
    confirmTwice: Boolean,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    error: String? = null,
) {
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    val options = KeyboardOptions(keyboardType = KeyboardType.Password)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text)
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
                OutlinedTextField(first, { first = it }, label = { Text("Passphrase") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = options)
                if (confirmTwice) {
                    OutlinedTextField(second, { second = it }, label = { Text("Repeat passphrase") }, singleLine = true,
                        isError = second.isNotEmpty() && second != first,
                        visualTransformation = PasswordVisualTransformation(), keyboardOptions = options)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(first) },
                enabled = if (confirmTwice) first.length >= 8 && first == second else first.isNotEmpty(),
            ) { Text("Continue") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
