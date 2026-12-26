package com.inventory.app.ui.items

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import java.io.File

/** Collects files for an item that does not exist yet. */
@Composable
internal fun FilePicker(
    files: List<PendingFile>,
    enabled: Boolean,
    onAdd: (List<PendingFile>) -> Unit,
    onRemove: (PendingFile) -> Unit,
) {
    val context = LocalContext.current
    val resolver = context.applicationContext.contentResolver

    fun describe(uri: Uri): PendingFile {
        val meta = resolveUriMetadata(resolver, uri)
        val name = meta.displayName ?: uri.lastPathSegment ?: "attachment"
        return PendingFile(uri.toString(), name, resolver.getType(uri) ?: inferMimeFromName(name), meta.sizeBytes)
    }

    val camera = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val path = result.data?.getStringExtra(MediaCaptureActivity.EXTRA_FILE_PATH)
        if (result.resultCode == Activity.RESULT_OK && !path.isNullOrBlank()) onAdd(listOf(describe(Uri.fromFile(File(path)))))
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { onAdd(it.map(::describe)) }
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { onAdd(it.map(::describe)) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val button = Modifier.weight(1f)
            PickButton("Camera", Icons.Rounded.PhotoCamera, enabled, button) {
                camera.launch(MediaCaptureActivity.createIntent(context, MediaCaptureActivity.MODE_PHOTO))
            }
            PickButton("Photos", Icons.Rounded.PhotoLibrary, enabled, button) {
                gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            }
            PickButton("Files", Icons.Rounded.AttachFile, enabled, button) { documents.launch(arrayOf("*/*")) }
        }
        if (files.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(files) { file ->
                    Box(
                        Modifier.size(104.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
                    ) {
                        if (file.mimeType.startsWith("image/")) {
                            AsyncImage(file.uri, contentDescription = file.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        } else {
                            Text(
                                file.name,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.align(Alignment.BottomStart).padding(8.dp),
                            )
                        }
                        IconButton(onClick = { onRemove(file) }, enabled = enabled, modifier = Modifier.align(Alignment.TopEnd)) {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = "Remove ${file.name}",
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f))
                                    .padding(4.dp)
                                    .size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PickButton(label: String, icon: ImageVector, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) =
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.heightIn(min = 88.dp),
    ) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(28.dp))
            Text(label, maxLines = 1)
        }
    }
