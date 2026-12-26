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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.rounded.Close
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.inventory.app.ui.common.FitText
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
            PickButton("Photo", Icons.Outlined.PhotoCamera, enabled, button) {
                camera.launch(MediaCaptureActivity.createIntent(context, MediaCaptureActivity.MODE_PHOTO))
            }
            PickButton("Video", Icons.Outlined.Videocam, enabled, button) {
                camera.launch(MediaCaptureActivity.createIntent(context, MediaCaptureActivity.MODE_VIDEO))
            }
            PickButton("Gallery", Icons.Outlined.PhotoLibrary, enabled, button) {
                gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            }
            PickButton("Files", Icons.Outlined.AttachFile, enabled, button) { documents.launch(arrayOf("*/*")) }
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
private fun PickButton(label: String, icon: ImageVector, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val outline = MaterialTheme.colorScheme.primary
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = modifier
            .height(76.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .drawWithContent {
                drawContent()
                val width = 2.dp.toPx()
                drawRoundRect(
                    color = outline,
                    topLeft = Offset(width / 2, width / 2),
                    size = Size(size.width - width, size.height - width),
                    cornerRadius = CornerRadius(14.dp.toPx() - width / 2),
                    style = Stroke(width, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))),
                )
            },
    ) {
        Column(
            Modifier.padding(horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
            FitText(label, style = MaterialTheme.typography.titleSmall)
        }
    }
}
