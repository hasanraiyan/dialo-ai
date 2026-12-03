package com.simaigateway.companion.dialer

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlipCameraAndroid
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.simaigateway.companion.dialer.filesystem.FileEntry
import com.simaigateway.companion.dialer.filesystem.VirtualFileSystem
import com.simaigateway.companion.dialer.filesystem.VfsContext
import com.simaigateway.companion.dialer.filesystem.VfsQuotas
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class CameraPhoto(val jpeg: ByteArray, val preview: Bitmap)

internal suspend fun saveCameraPhoto(vfs: VirtualFileSystem, jpeg: ByteArray): FileEntry =
    withContext(Dispatchers.IO) {
        val job = coroutineContext
        vfs.importLibraryImage(
            VfsContext(isUiActor = true, isCancelled = { !job.isActive }),
            "Photo ${java.util.UUID.randomUUID().toString().take(8)}.jpg",
            jpeg,
        )
    }

@Composable
internal fun CameraAttachmentDock(
    vfs: VirtualFileSystem,
    modifier: Modifier,
    onDismiss: () -> Unit,
    onPhoto: (ChatImageReference) -> Unit,
) {
    val context = LocalContext.current
    val colors = LocalDialerColors.current
    val hasCamera = remember(context) { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    var granted by remember(context) {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) {
        if (hasCamera && !granted) permission.launch(Manifest.permission.CAMERA)
    }
    BackHandler(onBack = onDismiss)
    Surface(modifier, color = Color.Black, shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)) {
        if (hasCamera && granted) {
            LibraryCamera(onBack = onDismiss, compact = true) { jpeg ->
                val entry = saveCameraPhoto(vfs, jpeg)
                onPhoto(ChatImageReference(entry.fileId, entry.revision, entry.path.substringAfterLast('/')))
            }
        } else {
            Column(Modifier.fillMaxSize().background(colors.bg).statusBarsPadding().navigationBarsPadding()) {
                PageHeader("Camera", onDismiss)
                Text(
                    if (hasCamera) "Allow camera access to take a photo." else "Camera is unavailable on this device.",
                    Modifier.padding(16.dp), color = colors.subtext,
                )
                if (hasCamera) TextButton(onClick = { permission.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
            }
        }
    }
}

@Composable
internal fun LibraryCamera(
    onBack: () -> Unit,
    compact: Boolean = false,
    savePhoto: suspend (ByteArray) -> Unit,
) {
    val colors = LocalDialerColors.current
    val scope = rememberCoroutineScope()
    var photo by remember { mutableStateOf<CameraPhoto?>(null) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val review = photo

    Column(Modifier.fillMaxSize()) {
        if (!compact) PageHeader(if (review == null) "Camera" else "Review photo", onBack)
        Box(
            Modifier.weight(1f).fillMaxWidth()
                .then(if (compact) Modifier else Modifier.padding(horizontal = 16.dp).clip(RoundedCornerShape(18.dp)))
                .background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            if (review != null) {
                Image(review.preview.asImageBitmap(), "Captured photo", Modifier.fillMaxSize())
            } else {
                CameraViewfinder(
                    modifier = Modifier.fillMaxSize(),
                    working = working,
                    onCaptureStarted = { working = true; error = null },
                    onError = { error = it; working = false },
                    onJpeg = { jpeg, rotation ->
                        scope.launch {
                            try {
                                val job = coroutineContext
                                photo = withContext(Dispatchers.IO) {
                                    val normalized = LibraryImages.normalizeCamera(
                                        jpeg, rotation, VfsContext(isCancelled = { !job.isActive }),
                                    )
                                    val bitmap = BitmapFactory.decodeByteArray(normalized, 0, normalized.size)
                                        ?: error("Preview decode failed.")
                                    CameraPhoto(normalized, bitmap)
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                error = "Couldn’t prepare the photo. Try again."
                            } finally {
                                working = false
                            }
                        }
                    },
                )
            }
            if (working) CircularProgressIndicator(Modifier.size(32.dp))
            if (compact && review == null) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp)
                        .size(40.dp)
                        .clip(CircleShape),
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = Color.Black.copy(alpha = 0.48f),
                        contentColor = Color.White,
                    ),
                ) {
                    Icon(Icons.Filled.Close, contentDescription = "Close camera")
                }
            }
        }
        error?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = colors.red) }
        if (review != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .then(if (compact) Modifier.background(Color.Black).navigationBarsPadding() else Modifier)
                    .padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TextButton(onClick = { photo = null; error = null }, enabled = !working) {
                    Text("Retake", color = if (compact) Color.White else colors.accent)
                }
                Button(onClick = {
                    working = true
                    error = null
                    scope.launch {
                        try {
                            savePhoto(review.jpeg)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e.message ?: "Couldn’t save the photo."
                        } finally {
                            working = false
                        }
                    }
                }, enabled = !working) { Text("Use photo") }
            }
        }
    }
}

@Composable
private fun CameraViewfinder(
    modifier: Modifier,
    working: Boolean,
    onCaptureStarted: () -> Unit,
    onError: (String) -> Unit,
    onJpeg: (ByteArray, Int) -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val executor = remember(context) { ContextCompat.getMainExecutor(context) }
    val view = remember(context) {
        PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
    }
    var facing by remember { mutableStateOf(CameraSelector.LENS_FACING_BACK) }
    var ready by remember { mutableStateOf(false) }
    var canFlip by remember { mutableStateOf(false) }
    var captureIsActive by remember { mutableStateOf(false) }
    val preview = remember { Preview.Builder().build() }
    val capture = remember { ImageCapture.Builder().build() }

    DisposableEffect(lifecycle, facing, view) {
        var disposed = false
        var bound: ProcessCameraProvider? = null
        ready = false
        captureIsActive = true
        val future = ProcessCameraProvider.getInstance(context.applicationContext)
        future.addListener({
            if (!disposed) {
                try {
                    val provider = future.get()
                    val selector = CameraSelector.Builder().requireLensFacing(facing).build()
                    val hasBack = provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)
                    val hasFront = provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)
                    canFlip = hasBack && hasFront
                    val available = when {
                        provider.hasCamera(selector) -> selector
                        hasFront -> CameraSelector.DEFAULT_FRONT_CAMERA
                        hasBack -> CameraSelector.DEFAULT_BACK_CAMERA
                        else -> error("No camera")
                    }
                    preview.setSurfaceProvider(view.surfaceProvider)
                    provider.bindToLifecycle(lifecycle, available, preview, capture)
                    bound = provider
                    ready = true
                } catch (_: Exception) {
                    onError("Camera is unavailable.")
                }
            }
        }, executor)
        onDispose {
            disposed = true
            captureIsActive = false
            bound?.unbind(preview, capture)
        }
    }

    Box(modifier) {
        AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(16.dp),
        ) {
            Button(
                modifier = Modifier.align(Alignment.Center).size(72.dp),
                shape = RoundedCornerShape(24.dp),
                contentPadding = PaddingValues(0.dp),
                enabled = ready && !working,
                onClick = {
                    capture.targetRotation = view.display?.rotation ?: android.view.Surface.ROTATION_0
                    onCaptureStarted()
                    capture.takePicture(executor, object : ImageCapture.OnImageCapturedCallback() {
                        override fun onCaptureSuccess(image: ImageProxy) {
                            try {
                                if (!captureIsActive) return
                                val buffer = image.planes.firstOrNull()?.buffer
                                if (image.format != ImageFormat.JPEG || buffer == null ||
                                    buffer.remaining().toLong() > VfsQuotas.LIBRARY_MAX_FILE_BYTES
                                ) {
                                    onError("The captured image is unsupported or too large.")
                                    return
                                }
                                val jpeg = ByteArray(buffer.remaining()).also { buffer.get(it) }
                                onJpeg(jpeg, image.imageInfo.rotationDegrees)
                            } finally {
                                image.close()
                            }
                        }

                        override fun onError(exception: ImageCaptureException) {
                            if (captureIsActive) onError("Couldn’t take a photo. Try again.")
                        }
                    })
                },
            ) { Icon(Icons.Filled.CameraAlt, contentDescription = "Take photo", modifier = Modifier.size(32.dp)) }
            if (canFlip) IconButton(
                modifier = Modifier.align(Alignment.CenterEnd),
                enabled = ready && !working,
                colors = IconButtonDefaults.iconButtonColors(
                    containerColor = Color.Black.copy(alpha = 0.48f),
                    contentColor = Color.White,
                ),
                onClick = {
                    facing = if (facing == CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT
                        else CameraSelector.LENS_FACING_BACK
                },
            ) { Icon(Icons.Filled.FlipCameraAndroid, contentDescription = "Flip camera") }
        }
    }
}
