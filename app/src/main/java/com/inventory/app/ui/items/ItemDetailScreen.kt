package com.inventory.app.ui.items

import android.app.Activity
import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.inventory.app.model.Attachment
import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.ItemDetail
import com.inventory.app.model.MediaBlobStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private sealed interface DetailLoadState {
    data object Loading : DetailLoadState
    data class Loaded(val detail: ItemDetail?) : DetailLoadState
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ItemDetailScreen(
    itemId: String,
    viewModel: ItemsViewModel,
    onBack: () -> Unit,
    onEditClick: (String) -> Unit,
    onLocationClick: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val listState by viewModel.uiState.collectAsState()
    val isImportingMedia = listState.isImportingMedia
    val detailFlow = remember(itemId, viewModel) {
        viewModel.observeItemDetail(itemId).map<ItemDetail?, DetailLoadState> { DetailLoadState.Loaded(it) }
    }
    val loadState by detailFlow.collectAsState(initial = DetailLoadState.Loading)

    var viewerAttachment by remember { mutableStateOf<Attachment?>(null) }
    var deleteItemConfirm by remember { mutableStateOf(false) }
    var deleteAttachmentTarget by remember { mutableStateOf<Attachment?>(null) }

    LaunchedEffect(listState.statusMessage) {
        val message = listState.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.dismissStatus()
    }

    val appResolver = remember(context) { context.applicationContext.contentResolver }

    fun importUri(uri: Uri) {
        val meta = resolveUriMetadata(appResolver, uri)
        val mimeType = appResolver.getType(uri) ?: inferMimeFromName(meta.displayName)
        val displayName = meta.displayName ?: uri.lastPathSegment ?: "attachment"
        viewModel.importMediaStream(
            itemId = itemId,
            originalFilename = displayName,
            mimeType = mimeType,
            expectedSizeBytes = meta.sizeBytes,
            openInputStream = { appResolver.openInputStream(uri) },
        )
    }

    val captureLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data ?: return@rememberLauncherForActivityResult
            val filePath = data.getStringExtra(MediaCaptureActivity.EXTRA_FILE_PATH)
                ?.takeIf { it.isNotBlank() }
                ?: return@rememberLauncherForActivityResult
            val file = File(filePath)
            val mimeType = data.getStringExtra(MediaCaptureActivity.EXTRA_MIME_TYPE)
                ?: inferMimeFromName(file.name)
            val displayName = data.getStringExtra(MediaCaptureActivity.EXTRA_DISPLAY_NAME)
                ?: file.name
            viewModel.importCapturedFile(
                itemId = itemId,
                file = file,
                mimeType = mimeType,
                displayName = displayName,
            )
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            importUri(uri)
        }
    }

    val documentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            importUri(uri)
        }
    }

    val detail = (loadState as? DetailLoadState.Loaded)?.detail

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = detail?.item?.name ?: "Item",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (detail != null) {
                        IconButton(onClick = { onEditClick(itemId) }) {
                            Icon(Icons.Rounded.Edit, contentDescription = "Edit item")
                        }
                        IconButton(onClick = { deleteItemConfirm = true }) {
                            Icon(
                                Icons.Rounded.Delete,
                                contentDescription = "Delete item",
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        when {
            loadState is DetailLoadState.Loading -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }
            detail == null -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text("Item not found", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = onBack) { Text("Back to Items") }
                }
            }
            else -> {
                val item = detail.item
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    item(key = "header") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                detail.location?.let { loc ->
                                    AssistChip(
                                        onClick = { onLocationClick(loc.id) },
                                        label = { Text(loc.name) },
                                        leadingIcon = { Icon(Icons.Rounded.LocationOn, null, Modifier.size(16.dp)) },
                                    )
                                }
                                if (item.archived) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.tertiaryContainer,
                                        shape = RoundedCornerShape(8.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(Icons.Rounded.Archive, null, Modifier.size(14.dp))
                                            Text("Archived", style = MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                }
                            }
                            if (item.description.isNotBlank()) {
                                Text(
                                    text = item.description,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (detail.labels.isNotEmpty()) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    detail.labels.forEach { label ->
                                        Surface(
                                            color = MaterialTheme.colorScheme.surfaceVariant,
                                            shape = RoundedCornerShape(10.dp),
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(8.dp)
                                                        .clip(CircleShape)
                                                        .background(
                                                            parseHexColor(label.colorHex, MaterialTheme.colorScheme.primary),
                                                        ),
                                                )
                                                Text(label.name, style = MaterialTheme.typography.labelMedium)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item(key = "media") {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text("Media (${detail.attachments.size})", style = MaterialTheme.typography.titleMedium)
                                    if (isImportingMedia) {
                                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                    }
                                }

                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedButton(
                                        enabled = !isImportingMedia,
                                        onClick = {
                                            captureLauncher.launch(
                                                MediaCaptureActivity.createIntent(context, MediaCaptureActivity.MODE_PHOTO),
                                            )
                                        },
                                    ) {
                                        Icon(Icons.Rounded.PhotoCamera, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Photo")
                                    }
                                    OutlinedButton(
                                        enabled = !isImportingMedia,
                                        onClick = {
                                            captureLauncher.launch(
                                                MediaCaptureActivity.createIntent(context, MediaCaptureActivity.MODE_VIDEO),
                                            )
                                        },
                                    ) {
                                        Icon(Icons.Rounded.Videocam, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Video")
                                    }
                                    OutlinedButton(
                                        enabled = !isImportingMedia,
                                        onClick = {
                                            photoPickerLauncher.launch(
                                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
                                            )
                                        },
                                    ) {
                                        Icon(Icons.Rounded.PhotoLibrary, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Gallery")
                                    }
                                    OutlinedButton(
                                        enabled = !isImportingMedia,
                                        onClick = {
                                            documentLauncher.launch(arrayOf("image/*", "video/*", "application/pdf"))
                                        },
                                    ) {
                                        Icon(Icons.Rounded.FolderOpen, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("File / PDF")
                                    }
                                }

                                if (detail.attachments.isEmpty()) {
                                    Text(
                                        text = "No attachments yet. Add photos, videos, or PDF manuals.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    LazyRow(
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        items(detail.attachments, key = { it.id }) { attachment ->
                                            AttachmentTile(
                                                attachment = attachment,
                                                blobStore = viewModel.blobStore,
                                                onOpen = { viewerAttachment = attachment },
                                                onSetPrimary = {
                                                    scope.launch {
                                                        viewModel.setPrimaryAttachment(itemId, attachment.id)
                                                            .onSuccess {
                                                                snackbarHostState.showSnackbar("Set as primary photo")
                                                            }
                                                            .onFailure {
                                                                snackbarHostState.showSnackbar(
                                                                    it.message ?: "Failed to update primary photo",
                                                                )
                                                            }
                                                    }
                                                },
                                                onDelete = { deleteAttachmentTarget = attachment },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item(key = "metadata") {
                        MetadataSection(
                            title = "Details",
                            rows = buildList {
                                add("Quantity" to item.quantity.toString())
                                item.assetId?.takeIf { it.isNotBlank() }?.let { add("Asset ID" to it) }
                                if (item.manufacturer.isNotBlank()) add("Manufacturer" to item.manufacturer)
                                if (item.modelNumber.isNotBlank()) add("Model" to item.modelNumber)
                                if (item.serialNumber.isNotBlank()) add("Serial number" to item.serialNumber)
                                item.purchasePriceCents?.let {
                                    add("Purchase price" to ItemsViewModel.formatCurrency(it, item.currency))
                                }
                                if (item.purchaseFrom.isNotBlank()) add("Purchased from" to item.purchaseFrom)
                                item.purchaseDate?.takeIf { it.isNotBlank() }?.let { add("Purchase date" to it) }
                                item.warrantyExpiresAt?.takeIf { it.isNotBlank() }?.let { add("Warranty expires" to it) }
                            },
                        )
                    }

                    if (item.notes.isNotBlank()) {
                        item(key = "notes") {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text("Notes", style = MaterialTheme.typography.titleMedium)
                                    Text(item.notes, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }

                    if (item.customFields.isNotEmpty()) {
                        item(key = "custom-fields") {
                            MetadataSection(
                                title = "Custom fields",
                                rows = item.customFields.entries.map { it.key to it.value },
                            )
                        }
                    }
                }
            }
        }
    }

    viewerAttachment?.let { snapshot ->
        val attachment = detail?.attachments?.firstOrNull { it.id == snapshot.id } ?: snapshot
        val file = viewModel.blobStore.fileFor(attachment.sha256)
        when {
            attachment.kind == AttachmentKind.PHOTO -> {
                ZoomablePhotoDialog(
                    attachment = attachment,
                    file = file,
                    onDismiss = { viewerAttachment = null },
                    onSetPrimary = {
                        scope.launch {
                            viewModel.setPrimaryAttachment(itemId, attachment.id)
                                .onSuccess { snackbarHostState.showSnackbar("Set as primary photo") }
                        }
                    },
                    onDelete = {
                        viewerAttachment = null
                        deleteAttachmentTarget = attachment
                    },
                )
            }
            attachment.kind == AttachmentKind.VIDEO -> {
                VideoPlayerDialog(
                    attachment = attachment,
                    file = file,
                    onDismiss = { viewerAttachment = null },
                )
            }
            attachment.mimeType.equals("application/pdf", ignoreCase = true) ||
                attachment.originalFilename.endsWith(".pdf", ignoreCase = true) -> {
                PdfViewerDialog(
                    attachment = attachment,
                    file = file,
                    onDismiss = { viewerAttachment = null },
                )
            }
            else -> {
                AlertDialog(
                    onDismissRequest = { viewerAttachment = null },
                    title = { Text(attachment.originalFilename) },
                    text = {
                        Text(
                            "Type: ${attachment.mimeType}\nSize: ${formatBytes(attachment.sizeBytes)}",
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = { viewerAttachment = null }) { Text("Close") }
                    },
                )
            }
        }
    }

    if (deleteItemConfirm) {
        AlertDialog(
            onDismissRequest = { deleteItemConfirm = false },
            title = { Text("Delete item?") },
            text = { Text("This item will be removed from your active inventory.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteItemConfirm = false
                        scope.launch {
                            viewModel.deleteItem(itemId)
                                .onSuccess { onBack() }
                                .onFailure { snackbarHostState.showSnackbar(it.message ?: "Delete failed") }
                        }
                    },
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleteItemConfirm = false }) { Text("Cancel") } },
        )
    }

    deleteAttachmentTarget?.let { att ->
        AlertDialog(
            onDismissRequest = { deleteAttachmentTarget = null },
            title = { Text("Delete attachment?") },
            text = { Text("Remove ${att.originalFilename} from this item?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteAttachmentTarget = null
                        scope.launch {
                            viewModel.deleteAttachment(att.id)
                                .onSuccess { snackbarHostState.showSnackbar("Attachment deleted") }
                                .onFailure { snackbarHostState.showSnackbar(it.message ?: "Delete failed") }
                        }
                    },
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleteAttachmentTarget = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun AttachmentTile(
    attachment: Attachment,
    blobStore: MediaBlobStore,
    onOpen: () -> Unit,
    onSetPrimary: () -> Unit,
    onDelete: () -> Unit,
) {
    val thumb = blobStore.thumbFileFor(attachment.sha256)
    val model = when {
        thumb.exists() -> thumb
        attachment.kind == AttachmentKind.PHOTO -> blobStore.fileFor(attachment.sha256).takeIf { it.exists() }
        else -> null
    }
    Column(
        modifier = Modifier.width(136.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(width = 136.dp, height = 104.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .border(
                    width = if (attachment.isPrimary) 2.dp else 1.dp,
                    color = if (attachment.isPrimary) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    },
                    shape = RoundedCornerShape(10.dp),
                )
                .clickable(onClick = onOpen),
            contentAlignment = Alignment.Center,
        ) {
            if (model != null) {
                AsyncImage(
                    model = model,
                    contentDescription = attachment.originalFilename,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = when {
                        attachment.kind == AttachmentKind.VIDEO -> Icons.Rounded.Videocam
                        attachment.mimeType.equals("application/pdf", ignoreCase = true) -> Icons.Rounded.PictureAsPdf
                        else -> Icons.Rounded.Description
                    },
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(32.dp),
                )
            }

            if (attachment.kind == AttachmentKind.VIDEO) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = "Play video", tint = Color.White)
                }
                attachment.durationMs?.let { duration ->
                    Surface(
                        color = Color.Black.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(4.dp),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp),
                    ) {
                        Text(
                            text = formatDuration(duration),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                }
            }

            if (attachment.isPrimary) {
                Surface(
                    color = MaterialTheme.colorScheme.primary,
                    shape = RoundedCornerShape(4.dp),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp),
                ) {
                    Text(
                        text = "Primary",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                    )
                }
            }
        }

        Text(
            text = attachment.originalFilename,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (attachment.kind == AttachmentKind.PHOTO) {
                IconButton(
                    onClick = onSetPrimary,
                    enabled = !attachment.isPrimary,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = if (attachment.isPrimary) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                        contentDescription = "Set primary photo",
                        tint = if (attachment.isPrimary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            } else {
                Spacer(Modifier.size(48.dp))
            }
            IconButton(
                onClick = onDelete,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Delete,
                    contentDescription = "Delete attachment",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun MetadataSection(
    title: String,
    rows: List<Pair<String, String>>,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(10.dp))
            rows.forEachIndexed { index, (label, value) ->
                if (index > 0) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(0.4f),
                    )
                    Text(
                        text = value,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        modifier = Modifier.weight(0.6f),
                    )
                }
            }
        }
    }
}

@Composable
private fun ZoomablePhotoDialog(
    attachment: Attachment,
    file: File,
    onDismiss: () -> Unit,
    onSetPrimary: () -> Unit,
    onDelete: () -> Unit,
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        val nextScale = (scale * zoomChange).coerceIn(1f, 5f)
        scale = nextScale
        offset = if (nextScale <= 1.01f) Offset.Zero else offset + panChange
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            AsyncImage(
                model = file,
                contentDescription = attachment.originalFilename,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onDoubleTap = {
                                if (scale > 1.2f) {
                                    scale = 1f
                                    offset = Offset.Zero
                                } else {
                                    scale = 2.5f
                                }
                            },
                        )
                    }
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y,
                    )
                    .transformable(state = transformState),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .background(Color.Black.copy(alpha = 0.5f))
                    .padding(horizontal = 8.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close", tint = Color.White)
                }
                Text(
                    text = attachment.originalFilename,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (!attachment.isPrimary) {
                    IconButton(onClick = onSetPrimary) {
                        Icon(Icons.Rounded.StarBorder, contentDescription = "Set primary photo", tint = Color.White)
                    }
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Rounded.Delete, contentDescription = "Delete attachment", tint = Color(0xFFFFB4AB))
                }
            }
        }
    }
}

@Composable
private fun VideoPlayerDialog(
    attachment: Attachment,
    file: File,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val player = remember(file.absolutePath) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            prepare()
            playWhenReady = true
        }
    }

    DisposableEffect(player) {
        onDispose {
            player.release()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close video", tint = Color.White)
                }
                Text(
                    text = attachment.originalFilename,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        this.player = player
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            )
        }
    }
}

@Composable
private fun PdfViewerDialog(
    attachment: Attachment,
    file: File,
    onDismiss: () -> Unit,
) {
    val lock = remember { Any() }
    var pfd by remember(file.absolutePath) { mutableStateOf<ParcelFileDescriptor?>(null) }
    var renderer by remember(file.absolutePath) { mutableStateOf<PdfRenderer?>(null) }
    var isClosed by remember(file.absolutePath) { mutableStateOf(false) }
    var pageCount by remember(file.absolutePath) { mutableIntStateOf(0) }
    var currentPage by remember(file.absolutePath) { mutableIntStateOf(0) }
    var bitmap by remember(file.absolutePath) { mutableStateOf<Bitmap?>(null) }
    var error by remember(file.absolutePath) { mutableStateOf<String?>(null) }

    LaunchedEffect(file.absolutePath) {
        try {
            val opened = withContext(Dispatchers.IO) {
                var descriptor: ParcelFileDescriptor? = null
                try {
                    val desc = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                    descriptor = desc
                    val pdfRenderer = PdfRenderer(desc)
                    desc to pdfRenderer
                } catch (e: Exception) {
                    descriptor?.close()
                    throw e
                }
            }
            val shouldCloseImmediately = synchronized(lock) {
                if (isClosed) {
                    true
                } else {
                    pfd = opened.first
                    renderer = opened.second
                    pageCount = opened.second.pageCount
                    false
                }
            }
            if (shouldCloseImmediately) {
                withContext(Dispatchers.IO) {
                    opened.second.close()
                    opened.first.close()
                }
            }
        } catch (e: Exception) {
            error = e.message ?: "Unable to open PDF"
        }
    }

    DisposableEffect(file.absolutePath) {
        onDispose {
            val toClose = synchronized(lock) {
                isClosed = true
                val pair = renderer to pfd
                renderer = null
                pfd = null
                bitmap = null
                pair
            }
            if (toClose.first != null || toClose.second != null) {
                CoroutineScope(Dispatchers.IO).launch {
                    synchronized(lock) {
                        toClose.first?.close()
                        toClose.second?.close()
                    }
                }
            }
        }
    }

    LaunchedEffect(renderer, currentPage) {
        val activeRenderer = renderer ?: return@LaunchedEffect
        if (pageCount <= 0) return@LaunchedEffect
        try {
            val rendered = withContext(Dispatchers.IO) {
                synchronized(lock) {
                    if (isClosed || renderer !== activeRenderer) return@synchronized null
                    activeRenderer.openPage(currentPage).use { page ->
                        val scale = (1600f / maxOf(page.width, page.height).coerceAtLeast(1)).coerceIn(1f, 3f)
                        val w = (page.width * scale).toInt().coerceAtLeast(1)
                        val h = (page.height * scale).toInt().coerceAtLeast(1)
                        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        out.eraseColor(AndroidColor.WHITE)
                        page.render(out, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        out
                    }
                }
            }
            if (rendered != null) {
                bitmap = rendered
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            error = e.message ?: "Could not render PDF page"
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            color = MaterialTheme.colorScheme.background,
            modifier = Modifier.fillMaxSize(),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close PDF")
                    }
                    Text(
                        text = attachment.originalFilename,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    val renderedBitmap = bitmap
                    when {
                        error != null -> Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                        renderedBitmap != null -> Image(
                            bitmap = renderedBitmap.asImageBitmap(),
                            contentDescription = "PDF page ${currentPage + 1}",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(12.dp),
                        )
                        else -> CircularProgressIndicator()
                    }
                }

                if (pageCount > 0) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = { currentPage = (currentPage - 1).coerceAtLeast(0) },
                            enabled = currentPage > 0,
                        ) {
                            Icon(Icons.Rounded.ChevronLeft, contentDescription = null)
                            Text("Prev")
                        }
                        Text(
                            text = "Page ${currentPage + 1} of $pageCount",
                            style = MaterialTheme.typography.labelLarge,
                        )
                        OutlinedButton(
                            onClick = { currentPage = (currentPage + 1).coerceAtMost(pageCount - 1) },
                            enabled = currentPage < pageCount - 1,
                        ) {
                            Text("Next")
                            Icon(Icons.Rounded.ChevronRight, contentDescription = null)
                        }
                    }
                }
            }
        }
    }
}

internal data class UriMetadata(val displayName: String?, val sizeBytes: Long?)

internal fun resolveUriMetadata(resolver: ContentResolver, uri: Uri): UriMetadata {
    if (uri.scheme == "file") {
        val file = uri.path?.let { File(it) }
        return UriMetadata(file?.name, file?.length())
    }
    return try {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    val name = if (nameIdx >= 0 && !cursor.isNull(nameIdx)) cursor.getString(nameIdx) else null
                    val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else null
                    UriMetadata(name, size)
                } else {
                    UriMetadata(null, null)
                }
            } ?: UriMetadata(null, null)
    } catch (_: Exception) {
        UriMetadata(null, null)
    }
}

internal fun inferMimeFromName(name: String?): String =
    when (name?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "mp4" -> "video/mp4"
        "mov" -> "video/quicktime"
        "pdf" -> "application/pdf"
        else -> "application/octet-stream"
    }

private fun formatDuration(durationMs: Long): String {
    val totalSeconds = (durationMs / 1000L).coerceAtLeast(0L)
    val mins = totalSeconds / 60L
    val secs = totalSeconds % 60L
    return String.format(Locale.US, "%d:%02d", mins, secs)
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1_048_576L -> String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0)
    bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}
