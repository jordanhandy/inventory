package com.inventory.app.ui.tools

import android.Manifest
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.inventory.app.backup.BackupFrequency
import com.inventory.app.backup.BackupLastResult
import com.inventory.app.backup.BackupTarget
import com.inventory.app.backup.FOLDER_ACCESS
import com.inventory.app.backup.SavedBackup
import com.inventory.app.backup.newBackupId
import java.io.IOException
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupsScreen(viewModel: BackupsViewModel, onBack: () -> Unit) {
    val state by viewModel.uiState.collectAsState()
    val resolver = LocalContext.current.contentResolver
    val snackbar = remember { SnackbarHostState() }
    // The ID of a file. It belongs to the destination restoreFrom, or is the URI of a picked file.
    var restoreFile by rememberSaveable { mutableStateOf<String?>(null) }
    var restoreFrom by rememberSaveable { mutableStateOf<String?>(null) }
    var chooseBackup by rememberSaveable { mutableStateOf(false) }
    // The ID of a new server while its form is open. The value stays the same when the form is tested again.
    var newServer by rememberSaveable { mutableStateOf<String?>(null) }
    var newServerKind by rememberSaveable { mutableStateOf(ServerKind.WEBDAV) }
    var confirmRestore by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var movingId by rememberSaveable { mutableStateOf<String?>(null) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    var askNewPassphrase by rememberSaveable { mutableStateOf(false) }
    val busy = state.backingUp != null || state.restore == RestoreState.RUNNING

    LaunchedEffect(Unit) { viewModel.refresh() }
    LaunchedEffect(state.message) { state.message?.let { snackbar.showSnackbar(it); viewModel.clearMessage() } }
    LaunchedEffect(state.restore) { if (state.restore == RestoreState.DONE) { restoreFile = null; viewModel.endRestore() } }
    LaunchedEffect(state.server) { if (state.server == ServerState.SAVED) { newServer = null; editing = null; viewModel.endServer() } }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            resolver.takePersistableUriPermission(uri, FOLDER_ACCESS)
            val id = movingId
            if (id == null) {
                viewModel.addFolder(uri.toString())
            } else {
                viewModel.update { s -> s.copy(destinations = s.destinations.map { if (it.id == id) it.copy(address = uri.toString()) else it }) }
            }
        }
    }
    val pickBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        viewModel.endRestore()
        restoreFrom = null
        restoreFile = it?.toString()
        confirmRestore = it != null
    }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    fun startRestore(passphrase: String?) {
        val file = restoreFile ?: return
        val from = restoreFrom
        val open = if (from != null) {
            viewModel.savedBackup(from, file)
        } else {
            { resolver.openInputStream(Uri.parse(file)) ?: throw IOException("Could not open the backup") }
        }
        viewModel.restore(open, passphrase)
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
            if (settings.destinations.isEmpty()) Text("Add a folder or a server to keep backups in. You can add more than one.")
            settings.destinations.forEach { target ->
                DestinationRow(
                    target, state.last[target.id], running = state.backingUp == target.id, enabled = !busy,
                    onBackUp = { viewModel.backUp(target.id) }, onEdit = { editing = target.id }, onRemove = { removing = target.id },
                )
            }
            Button(onClick = { viewModel.backUp() }, enabled = settings.destinations.isNotEmpty() && !busy, modifier = Modifier.fillMaxWidth()) {
                Text(if (state.backingUp != null) "Backing up…" else if (settings.destinations.size > 1) "Back up all now" else "Back up now")
            }
            AddDestination(
                enabled = !busy,
                onFolder = { movingId = null; pickFolder.launch(null) },
                onServer = { kind -> newServerKind = kind; newServer = newBackupId() },
            )
            HorizontalDivider()
            SettingSwitch("Automatic backups", settings.enabled, settings.destinations.isNotEmpty()) { on ->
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Keep last ${settings.retentionCount} backups" + if (settings.destinations.size > 1) " in each place" else "", Modifier.weight(1f))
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
            OutlinedButton(onClick = { chooseBackup = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text(if (state.restore == RestoreState.RUNNING) "Restoring…" else "Restore from backup")
            }
        }
    }

    val edited = state.settings.destinations.find { it.id == editing }
    val server = newServer?.let { BackupTarget(it, "", "", unmeteredOnly = true) } ?: edited?.takeIf { it.isServer }
    if (server != null) {
        ServerDialog(
            server, kind = newServerKind.takeIf { newServer != null },
            testing = state.server == ServerState.TESTING, error = state.serverError,
            onSave = viewModel::saveServer,
            onDismiss = { newServer = null; editing = null; viewModel.endServer() },
        )
    }
    if (chooseBackup) {
        ChooseBackupDialog(
            state.settings.destinations, state.saved, state.savedError, viewModel::listBackups,
            onChoose = { from, file -> chooseBackup = false; viewModel.endRestore(); restoreFrom = from; restoreFile = file; confirmRestore = true },
            onPickFile = { chooseBackup = false; pickBackup.launch(arrayOf("*/*")) },
            onDismiss = { chooseBackup = false },
        )
    }
    edited?.takeIf { !it.isServer }?.let { target ->
        EditDestinationDialog(
            target,
            onSave = { viewModel.editTarget(it); editing = null },
            onChangeFolder = { movingId = target.id; editing = null; pickFolder.launch(null) },
            onDismiss = { editing = null },
        )
    }
    state.settings.destinations.find { it.id == removing }?.let { target ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove \"${target.name}\"?") },
            text = { Text("New backups no longer go there. The backups that are already there are kept.") },
            confirmButton = { TextButton(onClick = { removing = null; viewModel.removeTarget(target.id) }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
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
    if (restoreFile != null && (state.restore == RestoreState.NEEDS_PASSPHRASE || wrongPassphrase)) {
        PassphraseDialog(
            title = "Enter backup passphrase",
            text = "Use the passphrase that was set when this backup was made.",
            error = if (wrongPassphrase) "Wrong passphrase, or the backup is damaged. Your inventory was not changed." else null,
            confirmTwice = false,
            onConfirm = ::startRestore,
            onDismiss = { restoreFile = null; viewModel.endRestore() },
        )
    }
}

@Composable
private fun DestinationRow(
    target: BackupTarget,
    last: BackupLastResult?,
    running: Boolean,
    enabled: Boolean,
    onBackUp: () -> Unit,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(target.name, style = MaterialTheme.typography.titleMedium)
            if (running) Text("Backing up…") else LastBackup(last)
        }
        Box {
            IconButton(onClick = { open = true }, enabled = enabled) {
                Icon(Icons.Rounded.MoreVert, contentDescription = "Options for ${target.name}")
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                DropdownMenuItem(text = { Text("Back up now") }, onClick = { open = false; onBackUp() })
                DropdownMenuItem(text = { Text("Edit") }, onClick = { open = false; onEdit() })
                DropdownMenuItem(text = { Text("Remove") }, onClick = { open = false; onRemove() })
            }
        }
    }
}

@Composable
private fun AddDestination(enabled: Boolean, onFolder: () -> Unit, onServer: (ServerKind) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.fillMaxWidth()) { Text("Add destination") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Folder on this phone") }, onClick = { open = false; onFolder() })
            ServerKind.entries.forEach { kind ->
                DropdownMenuItem(text = { Text(kind.label) }, onClick = { open = false; onServer(kind) })
            }
        }
    }
}

private enum class ServerKind(val label: String, val example: String, val help: String?, val command: String? = null) {
    WEBDAV("WebDAV server", "https://cloud.example.com/backups", null),
    RCLONE(
        "rclone", "http://192.168.1.10:8080",
        "Run this on a computer that has rclone, with your own names and password. It must be on during backups.",
        "rclone serve webdav remote:backups --addr :8080 --user NAME --pass PASSWORD",
    ),
    FTP(
        "FTP server", "ftps://nas.example.com/backups",
        "ftps:// encrypts the connection. ftp:// does not, and works only on a private network.",
    ),
    SMB(
        "Windows or NAS share (SMB)", "smb://192.168.1.10/share/folder",
        "Works only on a private network. For a Windows domain, enter the user name as DOMAIN\\name.",
    ),
}

/** [kind] is null when a saved server is edited. */
@Composable
private fun ServerDialog(
    target: BackupTarget,
    kind: ServerKind?,
    testing: Boolean,
    error: String?,
    onSave: (BackupTarget, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable(target.id) { mutableStateOf(target.name) }
    var address by rememberSaveable(target.id) { mutableStateOf(target.address) }
    var user by rememberSaveable(target.id) { mutableStateOf(target.user) }
    var password by remember(target.id) { mutableStateOf("") } // Not saveable: Android would write it to disk.
    var unmeteredOnly by rememberSaveable(target.id) { mutableStateOf(target.unmeteredOnly) }
    val scroll = rememberScrollState()
    LaunchedEffect(error) { if (error != null) scroll.animateScrollTo(scroll.maxValue) }
    AlertDialog(
        // Keeps the buttons above the keyboard.
        modifier = Modifier.imePadding(),
        // A tap next to the form must not throw away what was typed.
        properties = DialogProperties(dismissOnClickOutside = false, decorFitsSystemWindows = false),
        onDismissRequest = onDismiss,
        title = { Text(if (kind == null) "Edit destination" else "Add ${kind.label}") },
        text = {
            Column(Modifier.verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                kind?.help?.let { Text(it) }
                kind?.command?.let {
                    SelectionContainer { Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                }
                OutlinedTextField(address, { address = it }, label = { Text("Address") }, singleLine = true, enabled = !testing,
                    placeholder = { Text(kind?.example.orEmpty()) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                OutlinedTextField(user, { user = it }, label = { Text("User name") }, singleLine = true, enabled = !testing,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
                OutlinedTextField(password, { password = it }, label = { Text(if (kind != null) "Password" else "New password") }, singleLine = true,
                    enabled = !testing, supportingText = if (kind != null) null else { { Text("Leave empty to keep the saved one") } },
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                OutlinedTextField(name, { name = it }, label = { Text("Name (optional)") }, singleLine = true, enabled = !testing)
                SettingSwitch("Only on unmetered Wi-Fi", unmeteredOnly, enabled = !testing) { unmeteredOnly = it }
                Text("Each backup is sent and then read back to check it.", style = MaterialTheme.typography.bodySmall)
                if (error != null) Text(error, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(target.copy(name = name.trim(), address = address, user = user.trim(), unmeteredOnly = unmeteredOnly), password) },
                enabled = !testing && address.isNotBlank(),
            ) { Text(if (testing) "Testing…" else "Test and save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun ChooseBackupDialog(
    destinations: List<BackupTarget>,
    saved: List<SavedBackup>?,
    error: String?,
    onOpen: (String) -> Unit,
    onChoose: (from: String, file: String) -> Unit,
    onPickFile: () -> Unit,
    onDismiss: () -> Unit,
) {
    var from by rememberSaveable { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(destinations.find { it.id == from }?.name ?: "Restore from") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (from == null) {
                    destinations.forEach { target -> Choice(target.name) { from = target.id; onOpen(target.id) } }
                    Choice("A file on this phone", onPickFile)
                } else if (error != null) {
                    Text(error, color = MaterialTheme.colorScheme.error)
                } else if (saved == null) {
                    Text("Loading…")
                } else if (saved.isEmpty()) {
                    Text("There are no backups here.")
                } else {
                    saved.forEach { backup ->
                        val date = DateFormat.getDateTimeInstance().format(Date(backup.at))
                        Choice(if (backup.encrypted) "$date, encrypted" else date) { onChoose(from!!, backup.file.id) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun Choice(text: String, onClick: () -> Unit) {
    Text(text, Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(vertical = 14.dp))
}

@Composable
private fun EditDestinationDialog(target: BackupTarget, onSave: (BackupTarget) -> Unit, onChangeFolder: () -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable(target.id) { mutableStateOf(target.name) }
    var unmeteredOnly by rememberSaveable(target.id) { mutableStateOf(target.unmeteredOnly) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit destination") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                Text(Uri.parse(target.address).lastPathSegment.orEmpty(), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = onChangeFolder) { Text("Change folder") }
                SettingSwitch("Only on unmetered Wi-Fi", unmeteredOnly) { unmeteredOnly = it }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(target.copy(name = name.trim(), unmeteredOnly = unmeteredOnly)) }, enabled = name.isNotBlank()) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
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
