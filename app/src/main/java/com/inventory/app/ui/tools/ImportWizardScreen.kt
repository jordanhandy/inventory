package com.inventory.app.ui.tools

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.inventory.app.model.ConflictMode
import com.inventory.app.model.ImportFormat
import com.inventory.app.model.ImportRowWarning
import java.io.File
import java.io.IOException
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportWizardScreen(
    viewModel: ToolsViewModel,
    onBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val contentResolver = context.contentResolver

    val csvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val name = resolveDisplayName(contentResolver, uri, "homebox.csv")
        viewModel.previewCsv(name) {
            contentResolver.openInputStream(uri)
                ?: throw IOException("Could not open selected CSV file")
        }
    }

    val zipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val name = resolveDisplayName(contentResolver, uri, "homebox-backup.zip")
        viewModel.previewZip(name) {
            contentResolver.openInputStream(uri)
                ?: throw IOException("Could not open selected ZIP archive")
        }
    }

    val treeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        if (treeUri == null) return@rememberLauncherForActivityResult
        val name = resolveTreeDisplayName(treeUri)
        val tempDir = File(context.cacheDir, "saf-import-tree-${UUID.randomUUID()}")
        viewModel.previewDirectory(
            sourceLabel = name,
            loadDirectory = { copyDocumentTreeToTempDir(context, treeUri, tempDir) },
            cleanupDir = tempDir,
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Homebox Import") },
                navigationIcon = {
                    IconButton(
                        enabled = state.importState !is ImportWizardState.Importing,
                        onClick = onBack,
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { innerPadding ->
        when (val wizardState = state.importState) {
            ImportWizardState.Idle -> {
                ImportIdleContent(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    onPickCsv = { csvLauncher.launch(arrayOf("*/*")) },
                    onPickZip = { zipLauncher.launch(arrayOf("*/*")) },
                    onPickFolder = { treeLauncher.launch(null) },
                )
            }
            is ImportWizardState.LoadingPreview -> {
                ImportProgressContent(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    title = "Analyzing backup…",
                    subtitle = wizardState.sourceLabel,
                )
            }
            is ImportWizardState.PreviewReady -> {
                ImportPreviewContent(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    state = wizardState,
                    onConflictModeChange = viewModel::setConflictMode,
                    onCancel = viewModel::resetImport,
                    onImport = viewModel::commitImport,
                )
            }
            is ImportWizardState.Importing -> {
                ImportProgressContent(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    title = "Importing items…",
                    subtitle = "${wizardState.sourceLabel} · ${conflictModeLabel(wizardState.conflictMode)}",
                )
            }
            is ImportWizardState.Completed -> {
                ImportCompletedContent(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    state = wizardState,
                    onImportAnother = viewModel::resetImport,
                    onDone = onBack,
                )
            }
            is ImportWizardState.Error -> {
                ImportErrorContent(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    state = wizardState,
                    onReset = viewModel::resetImport,
                )
            }
        }
    }
}

@Composable
private fun ImportIdleContent(
    modifier: Modifier,
    onPickCsv: () -> Unit,
    onPickZip: () -> Unit,
    onPickFolder: () -> Unit,
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(
                text = "Import your Homebox data with a safe dry-run preview before anything is written to your inventory.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
        }
        item {
            ImportSourceCard(
                icon = Icons.Rounded.Description,
                title = "Import CSV File",
                subtitle = "Select a Homebox items .csv export",
                onClick = onPickCsv,
            )
        }
        item {
            ImportSourceCard(
                icon = Icons.Rounded.FolderZip,
                title = "Import ZIP Backup",
                subtitle = "Select a Homebox export or a backup .zip",
                onClick = onPickZip,
            )
        }
        item {
            ImportSourceCard(
                icon = Icons.Rounded.FolderOpen,
                title = "Import Backup Folder",
                subtitle = "Select an extracted backup folder including attachments",
                onClick = onPickFolder,
            )
        }
    }
}

@Composable
private fun ImportSourceCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        ),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ImportProgressContent(
    modifier: Modifier,
    title: String,
    subtitle: String,
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(32.dp),
        ) {
            CircularProgressIndicator()
            Spacer(Modifier.height(4.dp))
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ImportPreviewContent(
    modifier: Modifier,
    state: ImportWizardState.PreviewReady,
    onConflictModeChange: (ConflictMode) -> Unit,
    onCancel: () -> Unit,
    onImport: () -> Unit,
) {
    val preview = state.preview
    Column(modifier = modifier) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "preview-header") {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                    ),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = formatLabel(preview.format),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Text(
                            text = state.sourceLabel,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
            }

            item(key = "preview-counts") {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                    ),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Preview Summary", style = MaterialTheme.typography.titleMedium)
                        MetricRow("Locations to create", preview.locationsToCreate)
                        MetricRow("Labels to create", preview.labelsToCreate)
                        MetricRow("Items to create", preview.itemsToCreate)
                        MetricRow("Existing items matched", preview.itemsExisting)
                        MetricRow("Attachments to import", preview.attachmentsToImport)
                    }
                }
            }

            item(key = "conflict-mode") {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                    ),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text("Conflict Handling", style = MaterialTheme.typography.titleMedium)
                        ConflictModeOption(
                            title = "Skip existing items (default)",
                            subtitle = "Keep local records untouched when matched",
                            selected = state.conflictMode == ConflictMode.SKIP,
                            onClick = { onConflictModeChange(ConflictMode.SKIP) },
                        )
                        ConflictModeOption(
                            title = "Update existing items",
                            subtitle = "Merge imported fields and labels into matched items",
                            selected = state.conflictMode == ConflictMode.UPDATE,
                            onClick = { onConflictModeChange(ConflictMode.UPDATE) },
                        )
                    }
                }
            }

            if (preview.warnings.isNotEmpty()) {
                item(key = "warnings-header") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.tertiary,
                        )
                        Text(
                            text = "Warnings (${preview.warnings.size})",
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
                itemsIndexed(preview.warnings) { _, warning ->
                    WarningRowCard(warning)
                }
            }
        }

        Surface(tonalElevation = 3.dp) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Cancel")
                }
                Button(
                    onClick = onImport,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Import Now")
                }
            }
        }
    }
}

@Composable
private fun ImportCompletedContent(
    modifier: Modifier,
    state: ImportWizardState.Completed,
    onImportAnother: () -> Unit,
    onDone: () -> Unit,
) {
    val report = state.report
    Column(modifier = modifier) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "completed-header") {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                    ),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(32.dp),
                        )
                        Column {
                            Text(
                                text = "Import Complete",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            Text(
                                text = "${formatLabel(report.format)} · ${conflictModeLabel(report.conflictMode)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                            )
                        }
                    }
                }
            }

            item(key = "completed-counts") {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                    ),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Import Report", style = MaterialTheme.typography.titleMedium)
                        MetricRow("Locations created", report.locationsCreated)
                        MetricRow("Labels created", report.labelsCreated)
                        MetricRow("Items created", report.itemsCreated)
                        MetricRow("Items updated", report.itemsUpdated)
                        MetricRow("Items skipped", report.itemsSkipped)
                        MetricRow("Attachments imported", report.attachmentsImported)
                    }
                }
            }

            if (report.errors.isNotEmpty()) {
                item(key = "errors-header") {
                    Text(
                        text = "Row Warnings & Errors (${report.errors.size})",
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                itemsIndexed(report.errors) { _, warning ->
                    WarningRowCard(warning)
                }
            } else {
                item(key = "no-errors") {
                    Text(
                        text = "No row warnings or errors reported.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Surface(tonalElevation = 3.dp) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = onImportAnother,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Import Another")
                }
                Button(
                    onClick = onDone,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Done")
                }
            }
        }
    }
}

@Composable
private fun ImportErrorContent(
    modifier: Modifier,
    state: ImportWizardState.Error,
    onReset: () -> Unit,
) {
    Column(
        modifier = modifier.padding(24.dp),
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
        Text("Import Failed", style = MaterialTheme.typography.titleLarge)
        state.sourceLabel?.let { label ->
            Spacer(Modifier.height(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = state.message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))
        Button(onClick = onReset) { Text("Try Again") }
    }
}

@Composable
private fun ConflictModeOption(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MetricRow(
    label: String,
    count: Int,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
        )
    }
}

@Composable
private fun WarningRowCard(warning: ImportRowWarning) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            val locationTag = buildString {
                if (warning.rowNumber > 0) append("Row ${warning.rowNumber}")
                if (!warning.field.isNullOrBlank()) {
                    if (isNotEmpty()) append(" · ")
                    append(warning.field)
                }
            }
            if (locationTag.isNotEmpty()) {
                Text(
                    text = locationTag,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
            Text(text = warning.message, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun formatLabel(format: ImportFormat): String = when (format) {
    ImportFormat.HOMEBOX_CSV -> "Homebox CSV"
    ImportFormat.HOMEBOX_SQLITE_BACKUP -> "Homebox SQLite Backup"
    ImportFormat.HOMEBOX_EXPORT -> "Homebox Export"
}

private fun conflictModeLabel(mode: ConflictMode): String = when (mode) {
    ConflictMode.SKIP -> "Skip existing"
    ConflictMode.UPDATE -> "Update existing"
}

private fun resolveDisplayName(
    contentResolver: ContentResolver,
    uri: Uri,
    fallback: String,
): String = try {
    contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0) cursor.getString(index)?.takeIf { it.isNotBlank() } else null
        } else {
            null
        }
    } ?: fallback
} catch (_: Exception) {
    fallback
}

private fun resolveTreeDisplayName(treeUri: Uri): String = try {
    val docId = DocumentsContract.getTreeDocumentId(treeUri)
    docId.substringAfterLast(':').substringAfterLast('/').takeIf { it.isNotBlank() } ?: "Backup folder"
} catch (_: Exception) {
    "Backup folder"
}

private const val MAX_SAF_TREE_FILES = 10_000
private const val MAX_SAF_TREE_BYTES = 512L * 1024L * 1024L

private fun copyDocumentTreeToTempDir(
    context: Context,
    treeUri: Uri,
    destinationRoot: File,
): File {
    val resolver = context.contentResolver
    val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
    destinationRoot.deleteRecursively()
    if (!destinationRoot.mkdirs()) {
        throw IOException("Could not create temporary staging directory")
    }
    var fileCount = 0
    var totalBytes = 0L

    fun copyChildren(parentDocId: String, targetDir: File) {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val canonicalRoot = targetDir.canonicalPath
        resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
            while (cursor.moveToNext()) {
                val childId = cursor.getString(idCol) ?: continue
                val rawName = cursor.getString(nameCol)?.takeIf { it.isNotBlank() } ?: continue
                val mimeType = cursor.getString(mimeCol).orEmpty()
                if (rawName == "." || rawName == ".." || rawName.contains('/') || rawName.contains('\\')) {
                    continue
                }
                val childTarget = File(targetDir, rawName)
                if (!childTarget.canonicalPath.startsWith(canonicalRoot + File.separator)) {
                    throw SecurityException("Folder entry escapes staging directory: $rawName")
                }
                if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                    childTarget.mkdirs()
                    copyChildren(childId, childTarget)
                } else {
                    fileCount++
                    if (fileCount > MAX_SAF_TREE_FILES) {
                        throw IOException("Folder exceeds maximum file count ($MAX_SAF_TREE_FILES)")
                    }
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                    resolver.openInputStream(docUri)?.use { input ->
                        childTarget.outputStream().use { output ->
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                totalBytes += read
                                if (totalBytes > MAX_SAF_TREE_BYTES) {
                                    throw IOException("Folder exceeds maximum import size (512 MB)")
                                }
                                output.write(buffer, 0, read)
                            }
                        }
                    } ?: throw IOException("Could not read file: $rawName")
                }
            }
        } ?: throw IOException("Could not read selected backup folder")
    }

    return try {
        copyChildren(rootDocId, destinationRoot)
        destinationRoot
    } catch (t: Throwable) {
        destinationRoot.deleteRecursively()
        throw t
    }
}
