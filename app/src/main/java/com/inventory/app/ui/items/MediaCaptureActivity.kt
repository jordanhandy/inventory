package com.inventory.app.ui.items

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.inventory.app.ui.theme.InventoryTheme
import kotlinx.coroutines.delay
import java.io.File
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MediaCaptureActivity : ComponentActivity() {
    private lateinit var cameraExecutor: ExecutorService

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        cameraExecutor = Executors.newSingleThreadExecutor()
        val initialMode = intent.getStringExtra(EXTRA_CAPTURE_MODE) ?: MODE_PHOTO

        setContent {
            InventoryTheme(darkTheme = true, dynamicColor = false) {
                MediaCaptureScreen(
                    initialMode = initialMode,
                    cameraExecutor = cameraExecutor,
                    onClose = {
                        setResult(RESULT_CANCELED)
                        finish()
                    },
                    onCaptured = { file, mimeType, mode ->
                        val resultIntent = Intent().apply {
                            putExtra(EXTRA_FILE_PATH, file.absolutePath)
                            putExtra(EXTRA_MIME_TYPE, mimeType)
                            putExtra(EXTRA_DISPLAY_NAME, file.name)
                            putExtra(EXTRA_CAPTURE_MODE, mode)
                        }
                        setResult(RESULT_OK, resultIntent)
                        finish()
                    },
                )
            }
        }
    }

    override fun onDestroy() {
        cameraExecutor.shutdown()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_FILE_PATH = "extra_file_path"
        const val EXTRA_CAPTURE_MODE = "extra_capture_mode"
        const val EXTRA_MIME_TYPE = "extra_mime_type"
        const val EXTRA_DISPLAY_NAME = "extra_display_name"
        const val MODE_PHOTO = "photo"
        const val MODE_VIDEO = "video"

        fun createIntent(context: Context, mode: String = MODE_PHOTO): Intent =
            Intent(context, MediaCaptureActivity::class.java).apply {
                putExtra(EXTRA_CAPTURE_MODE, mode)
            }
    }
}

@Composable
private fun MediaCaptureScreen(
    initialMode: String,
    cameraExecutor: ExecutorService,
    onClose: () -> Unit,
    onCaptured: (file: File, mimeType: String, mode: String) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var mode by remember { mutableStateOf(initialMode) }
    var useFrontCamera by remember { mutableStateOf(false) }
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var hasAudioPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var isRecording by remember { mutableStateOf(false) }
    var recordingSeconds by remember { mutableLongStateOf(0L) }
    var isCapturingPhoto by remember { mutableStateOf(false) }

    var activeRecording by remember { mutableStateOf<Recording?>(null) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var videoCapture by remember { mutableStateOf<VideoCapture<Recorder>?>(null) }
    val previewView = remember { PreviewView(context) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        hasCameraPermission = grants[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        hasAudioPermission = grants[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(
                arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO),
            )
        }
    }

    LaunchedEffect(isRecording) {
        if (isRecording) {
            recordingSeconds = 0L
            while (isRecording) {
                delay(1_000L)
                recordingSeconds += 1L
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            activeRecording?.stop()
            activeRecording = null
        }
    }

    DisposableEffect(hasCameraPermission, mode, useFrontCamera) {
        if (!hasCameraPermission) return@DisposableEffect onDispose {}

        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        val mainExecutor = ContextCompat.getMainExecutor(context)
        var providerRef: ProcessCameraProvider? = null

        cameraProviderFuture.addListener(
            {
                try {
                    val provider = cameraProviderFuture.get()
                    providerRef = provider
                    val preview = Preview.Builder().build().also {
                        it.surfaceProvider = previewView.surfaceProvider
                    }
                    val preferred = if (useFrontCamera) {
                        CameraSelector.DEFAULT_FRONT_CAMERA
                    } else {
                        CameraSelector.DEFAULT_BACK_CAMERA
                    }
                    val selector = when {
                        provider.hasCamera(preferred) -> preferred
                        provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> CameraSelector.DEFAULT_BACK_CAMERA
                        provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> CameraSelector.DEFAULT_FRONT_CAMERA
                        else -> {
                            errorMessage = "No camera is available on this device"
                            return@addListener
                        }
                    }

                    provider.unbindAll()
                    if (mode == MediaCaptureActivity.MODE_VIDEO) {
                        val recorder = Recorder.Builder()
                            .setQualitySelector(QualitySelector.from(Quality.HD))
                            .build()
                        val capture = VideoCapture.withOutput(recorder)
                        provider.bindToLifecycle(lifecycleOwner, selector, preview, capture)
                        videoCapture = capture
                        imageCapture = null
                    } else {
                        val capture = ImageCapture.Builder()
                            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                            .build()
                        provider.bindToLifecycle(lifecycleOwner, selector, preview, capture)
                        imageCapture = capture
                        videoCapture = null
                    }
                    errorMessage = null
                } catch (e: Exception) {
                    errorMessage = e.message ?: "Unable to start camera"
                }
            },
            mainExecutor,
        )

        onDispose {
            activeRecording?.stop()
            activeRecording = null
            providerRef?.unbindAll()
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = Color.Black) {
        if (!hasCameraPermission) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .systemBarsPadding()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PhotoCamera,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(48.dp),
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "Camera permission is required to capture photos and videos.",
                    color = Color.White,
                    style = MaterialTheme.typography.bodyLarge,
                )
                Spacer(Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = {
                            permissionLauncher.launch(
                                arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO),
                            )
                        },
                    ) {
                        Text("Allow Camera")
                    }
                    Button(onClick = onClose) {
                        Text("Close")
                    }
                }
            }
            return@Surface
        }

        Box(modifier = Modifier.fillMaxSize()) {
            AndroidView(
                factory = { previewView },
                modifier = Modifier.fillMaxSize(),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .systemBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = {
                        activeRecording?.stop()
                        onClose()
                    },
                    modifier = Modifier.background(Color.Black.copy(alpha = 0.45f), CircleShape),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close camera",
                        tint = Color.White,
                    )
                }

                if (isRecording) {
                    val mins = recordingSeconds / 60
                    val secs = recordingSeconds % 60
                    Surface(
                        color = Color(0xFFD32F2F),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Text(
                            text = String.format(Locale.US, "REC %02d:%02d", mins, secs),
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }

                IconButton(
                    onClick = { if (!isRecording) useFrontCamera = !useFrontCamera },
                    enabled = !isRecording,
                    modifier = Modifier.background(Color.Black.copy(alpha = 0.45f), CircleShape),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Cameraswitch,
                        contentDescription = "Switch camera",
                        tint = Color.White,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .systemBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                errorMessage?.let { msg ->
                    Text(
                        text = msg,
                        color = MaterialTheme.colorScheme.errorContainer,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FilterChip(
                        selected = mode == MediaCaptureActivity.MODE_PHOTO,
                        onClick = { if (!isRecording) mode = MediaCaptureActivity.MODE_PHOTO },
                        label = { Text("Photo") },
                        leadingIcon = { Icon(Icons.Rounded.PhotoCamera, null, Modifier.size(18.dp)) },
                    )
                    FilterChip(
                        selected = mode == MediaCaptureActivity.MODE_VIDEO,
                        onClick = { if (!isRecording) mode = MediaCaptureActivity.MODE_VIDEO },
                        label = { Text("Video") },
                        leadingIcon = { Icon(Icons.Rounded.Videocam, null, Modifier.size(18.dp)) },
                    )
                }

                IconButton(
                    enabled = !isCapturingPhoto,
                    onClick = {
                        val captureDir = File(context.cacheDir, "captures").apply { mkdirs() }
                        if (mode == MediaCaptureActivity.MODE_PHOTO) {
                            val capture = imageCapture ?: return@IconButton
                            val outputFile = File(captureDir, "photo_${System.currentTimeMillis()}.jpg")
                            val options = ImageCapture.OutputFileOptions.Builder(outputFile).build()
                            isCapturingPhoto = true
                            capture.takePicture(
                                options,
                                cameraExecutor,
                                object : ImageCapture.OnImageSavedCallback {
                                    override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                        ContextCompat.getMainExecutor(context).execute {
                                            isCapturingPhoto = false
                                            onCaptured(outputFile, "image/jpeg", MediaCaptureActivity.MODE_PHOTO)
                                        }
                                    }

                                    override fun onError(exception: ImageCaptureException) {
                                        ContextCompat.getMainExecutor(context).execute {
                                            isCapturingPhoto = false
                                            errorMessage = exception.message ?: "Photo capture failed"
                                        }
                                    }
                                },
                            )
                        } else {
                            if (isRecording) {
                                activeRecording?.stop()
                                return@IconButton
                            }
                            val capture = videoCapture ?: return@IconButton
                            val outputFile = File(captureDir, "video_${System.currentTimeMillis()}.mp4")
                            val outputOptions = FileOutputOptions.Builder(outputFile).build()
                            val pending = capture.output.prepareRecording(context, outputOptions).let { rec ->
                                if (hasAudioPermission) rec.withAudioEnabled() else rec
                            }
                            activeRecording = pending.start(ContextCompat.getMainExecutor(context)) { event ->
                                when (event) {
                                    is VideoRecordEvent.Start -> isRecording = true
                                    is VideoRecordEvent.Finalize -> {
                                        isRecording = false
                                        activeRecording = null
                                        if (event.hasError()) {
                                            errorMessage = event.cause?.message ?: "Video capture failed"
                                            outputFile.delete()
                                        } else {
                                            onCaptured(outputFile, "video/mp4", MediaCaptureActivity.MODE_VIDEO)
                                        }
                                    }
                                    else -> Unit
                                }
                            }
                        }
                    },
                    modifier = Modifier
                        .size(76.dp)
                        .border(4.dp, Color.White, CircleShape)
                        .padding(6.dp)
                        .background(
                            color = if (mode == MediaCaptureActivity.MODE_VIDEO) Color(0xFFD32F2F) else Color.White,
                            shape = if (isRecording) RoundedCornerShape(12.dp) else CircleShape,
                        ),
                ) {
                    if (isRecording) {
                        Icon(Icons.Rounded.Stop, contentDescription = "Stop recording", tint = Color.White)
                    } else if (mode == MediaCaptureActivity.MODE_VIDEO) {
                        Icon(Icons.Rounded.Videocam, contentDescription = "Start recording", tint = Color.White)
                    } else {
                        Icon(Icons.Rounded.PhotoCamera, contentDescription = "Take photo", tint = Color.Black)
                    }
                }
            }
        }
    }
}
