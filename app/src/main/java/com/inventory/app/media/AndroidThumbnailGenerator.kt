package com.inventory.app.media

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.os.ParcelFileDescriptor
import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.MediaMetadata
import com.inventory.app.model.ThumbnailGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import kotlin.math.roundToInt

class AndroidThumbnailGenerator(
    private val maxDimensionPx: Int = DEFAULT_MAX_DIMENSION_PX,
    private val jpegQuality: Int = DEFAULT_JPEG_QUALITY,
) : ThumbnailGenerator {
    init {
        require(maxDimensionPx > 0) { "maxDimensionPx must be positive" }
        require(jpegQuality in 1..100) { "jpegQuality must be in 1..100" }
    }

    override suspend fun generate(
        sourceFile: File,
        thumbOutputFile: File,
        kind: AttachmentKind,
        mimeType: String,
    ): MediaMetadata = withContext(Dispatchers.IO) {
        when (kind) {
            AttachmentKind.PHOTO -> generatePhotoThumbnail(sourceFile, thumbOutputFile)
            AttachmentKind.VIDEO -> generateVideoThumbnail(sourceFile, thumbOutputFile)
            AttachmentKind.DOCUMENT -> generateDocumentThumbnail(sourceFile, thumbOutputFile, mimeType)
        }
    }

    private fun generatePhotoThumbnail(sourceFile: File, thumbOutputFile: File): MediaMetadata {
        var origWidth: Int? = null
        var origHeight: Int? = null
        var bitmap: Bitmap? = null
        return try {
            val source = ImageDecoder.createSource(sourceFile)
            val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                origWidth = info.size.width
                origHeight = info.size.height
                val (targetW, targetH) = computeScaledSize(info.size.width, info.size.height, maxDimensionPx)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize(targetW, targetH)
            }
            bitmap = decoded
            writeJpegAtomically(decoded, thumbOutputFile)
            MediaMetadata(
                thumbnailFile = thumbOutputFile,
                width = origWidth,
                height = origHeight,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            MediaMetadata(width = origWidth, height = origHeight)
        } finally {
            bitmap?.recycle()
        }
    }

    private fun generateVideoThumbnail(sourceFile: File, thumbOutputFile: File): MediaMetadata {
        val retriever = MediaMetadataRetriever()
        var width: Int? = null
        var height: Int? = null
        var durationMs: Long? = null
        var frame: Bitmap? = null
        var scaled: Bitmap? = null
        return try {
            retriever.setDataSource(sourceFile.absolutePath)
            val rawWidth = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
            val rawHeight = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rotation == 90 || rotation == 270) {
                width = rawHeight
                height = rawWidth
            } else {
                width = rawWidth
                height = rawHeight
            }
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()

            frame = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime()
                ?: return MediaMetadata(width = width, height = height, durationMs = durationMs)

            val (targetW, targetH) = computeScaledSize(frame.width, frame.height, maxDimensionPx)
            val outputBitmap = if (targetW == frame.width && targetH == frame.height) {
                frame
            } else {
                Bitmap.createScaledBitmap(frame, targetW, targetH, true).also { scaled = it }
            }
            writeJpegAtomically(outputBitmap, thumbOutputFile)
            MediaMetadata(
                thumbnailFile = thumbOutputFile,
                width = width,
                height = height,
                durationMs = durationMs,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            MediaMetadata(width = width, height = height, durationMs = durationMs)
        } finally {
            if (scaled != null && scaled !== frame) {
                scaled?.recycle()
            }
            frame?.recycle()
            retriever.release()
        }
    }

    private fun generateDocumentThumbnail(
        sourceFile: File,
        thumbOutputFile: File,
        mimeType: String,
    ): MediaMetadata {
        if (!isPdf(sourceFile, mimeType)) {
            return MediaMetadata()
        }
        var bitmap: Bitmap? = null
        return try {
            ParcelFileDescriptor.open(sourceFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    if (renderer.pageCount <= 0) return MediaMetadata()
                    renderer.openPage(0).use { page ->
                        val origWidth = page.width
                        val origHeight = page.height
                        val (targetW, targetH) = computeScaledSize(origWidth, origHeight, maxDimensionPx)
                        val rendered = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888).apply {
                            eraseColor(Color.WHITE)
                        }
                        bitmap = rendered
                        page.render(rendered, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        writeJpegAtomically(rendered, thumbOutputFile)
                        MediaMetadata(
                            thumbnailFile = thumbOutputFile,
                            width = origWidth,
                            height = origHeight,
                        )
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            MediaMetadata()
        } finally {
            bitmap?.recycle()
        }
    }

    private fun writeJpegAtomically(bitmap: Bitmap, outputFile: File) {
        val parent = outputFile.parentFile
            ?: throw IOException("Thumbnail output file has no parent directory: $outputFile")
        if (!parent.exists() && !parent.mkdirs() && !parent.exists()) {
            throw IOException("Failed to create thumbnail directory: $parent")
        }
        val tempFile = File(parent, ".${outputFile.name}.${UUID.randomUUID()}.tmp")
        var moved = false
        try {
            FileOutputStream(tempFile).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, out)) {
                    throw IOException("Failed to compress thumbnail bitmap to JPEG")
                }
                out.flush()
                out.fd.sync()
            }
            moveAtomically(tempFile, outputFile)
            moved = true
        } finally {
            if (!moved && tempFile.exists()) {
                tempFile.delete()
            }
        }
    }

    private fun isPdf(sourceFile: File, mimeType: String): Boolean =
        mimeType.trim().equals("application/pdf", ignoreCase = true) ||
            sourceFile.extension.equals("pdf", ignoreCase = true)

    companion object {
        const val DEFAULT_MAX_DIMENSION_PX = 512
        const val DEFAULT_JPEG_QUALITY = 82
    }
}

internal fun computeScaledSize(width: Int, height: Int, maxDimension: Int): Pair<Int, Int> {
    require(maxDimension > 0) { "maxDimension must be positive" }
    if (width <= 0 || height <= 0) return 1 to 1
    val longest = maxOf(width, height)
    if (longest <= maxDimension) return width to height
    val scale = maxDimension.toDouble() / longest.toDouble()
    val scaledWidth = (width * scale).roundToInt().coerceIn(1, maxDimension)
    val scaledHeight = (height * scale).roundToInt().coerceIn(1, maxDimension)
    return scaledWidth to scaledHeight
}
