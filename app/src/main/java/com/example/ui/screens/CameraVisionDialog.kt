package com.example.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.SystemClock
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.SovereignAmber
import com.example.ui.theme.TextSecondary
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

@Composable
fun CameraVisionDialog(
    onDismiss: () -> Unit,
    onCapture: (Bitmap) -> Unit,
    onAuditEvent: (String, Boolean, Long, String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val isDisposed = remember { AtomicBoolean(false) }
    var cameraProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var isCapturing by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        onDispose {
            isDisposed.set(true)
            runCatching { cameraProvider?.unbindAll() }
                .onFailure { onAuditEvent("camera_unbind", false, 0L, it.localizedMessage ?: "unbindAll failed") }
            cameraProvider = null
            imageCapture = null
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.94f).padding(vertical = 20.dp),
            shape = RoundedCornerShape(24.dp),
            color = ObsidianVoid,
            border = BorderStroke(1.dp, SovereignAmber)
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text("ATHENS • CAMERA VISION", color = SovereignAmber, style = MaterialTheme.typography.titleMedium)
                Text(
                    "จัดเฟรมภาพที่ต้องการ แล้วกดถ่ายเพื่อส่งให้ Gemini วิเคราะห์",
                    color = TextSecondary,
                    style = MaterialTheme.typography.bodySmall
                )
                AndroidView(
                    factory = { viewContext ->
                        PreviewView(viewContext).apply {
                            scaleType = PreviewView.ScaleType.FILL_CENTER
                            val previewView = this
                            runCatching { ProcessCameraProvider.getInstance(viewContext) }
                                .onSuccess { future ->
                                    runCatching {
                                        future.addListener({
                                            runCatching {
                                                val provider = future.get()
                                                if (!isDisposed.get()) {
                                                    val preview = Preview.Builder().build().also {
                                                        it.setSurfaceProvider(previewView.surfaceProvider)
                                                    }
                                                    val capture = ImageCapture.Builder()
                                                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                                                        .setTargetRotation(previewView.display?.rotation ?: Surface.ROTATION_0)
                                                        .build()
                                                    provider.unbindAll()
                                                    provider.bindToLifecycle(
                                                        lifecycleOwner,
                                                        CameraSelector.DEFAULT_BACK_CAMERA,
                                                        preview,
                                                        capture
                                                    )
                                                    if (isDisposed.get()) {
                                                        provider.unbindAll()
                                                    } else {
                                                        cameraProvider = provider
                                                        imageCapture = capture
                                                        cameraError = null
                                                        onAuditEvent("camera_preview", true, 0L, "CameraX preview bound")
                                                    }
                                                }
                                            }.onFailure { error ->
                                                cameraError = error.localizedMessage ?: "CameraX preview failed"
                                                onAuditEvent("camera_preview", false, 0L, cameraError.orEmpty())
                                            }
                                        }, ContextCompat.getMainExecutor(viewContext))
                                    }.onFailure { error ->
                                        cameraError = error.localizedMessage ?: "CameraX listener failed"
                                        onAuditEvent("camera_preview", false, 0L, cameraError.orEmpty())
                                    }
                                }
                                .onFailure { error ->
                                    cameraError = error.localizedMessage ?: "CameraX provider unavailable"
                                    onAuditEvent("camera_provider", false, 0L, cameraError.orEmpty())
                                }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(300.dp)
                )
                if (cameraError != null) {
                    Text(cameraError.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                        Text("ยกเลิก", color = SovereignAmber)
                    }
                    Button(
                        onClick = {
                            val capture = imageCapture
                            if (capture == null || isCapturing) return@Button
                            isCapturing = true
                            cameraError = null
                            val startedAt = SystemClock.elapsedRealtime()
                            val outputFile = File(context.cacheDir, "athens-vision-${UUID.randomUUID()}.jpg")
                            runCatching {
                                val options = ImageCapture.OutputFileOptions.Builder(outputFile).build()
                                capture.takePicture(
                                    options,
                                    ContextCompat.getMainExecutor(context),
                                    object : ImageCapture.OnImageSavedCallback {
                                        override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                                            val elapsed = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                                            runCatching { decodeCapturedBitmap(outputFile) }
                                                .onSuccess { bitmap ->
                                                    onAuditEvent("camera_capture", true, elapsed, "JPEG frame captured and decoded")
                                                    runCatching { onCapture(bitmap) }
                                                        .onFailure { error ->
                                                            if (!bitmap.isRecycled) bitmap.recycle()
                                                            onAuditEvent("camera_delivery", false, elapsed, error.localizedMessage ?: "Image delivery failed")
                                                        }
                                                }
                                                .onFailure { error ->
                                                    cameraError = error.localizedMessage ?: "Captured image could not be decoded"
                                                    onAuditEvent("camera_decode", false, elapsed, cameraError.orEmpty())
                                                }
                                            runCatching { outputFile.delete() }
                                            isCapturing = false
                                        }

                                        override fun onError(exception: ImageCaptureException) {
                                            val elapsed = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                                            cameraError = exception.localizedMessage ?: "CameraX capture failed"
                                            onAuditEvent("camera_capture", false, elapsed, cameraError.orEmpty())
                                            runCatching { outputFile.delete() }
                                            isCapturing = false
                                        }
                                    }
                                )
                            }.onFailure { error ->
                                val elapsed = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                                cameraError = error.localizedMessage ?: "Unable to start CameraX capture"
                                onAuditEvent("camera_capture", false, elapsed, cameraError.orEmpty())
                                runCatching { outputFile.delete() }
                                isCapturing = false
                            }
                        },
                        enabled = imageCapture != null && !isCapturing,
                        colors = ButtonDefaults.buttonColors(containerColor = SovereignAmber, contentColor = ObsidianVoid),
                        modifier = Modifier.weight(1f)
                    ) {
                        if (isCapturing) CircularProgressIndicator(
                            modifier = Modifier.height(18.dp),
                            color = ObsidianVoid,
                            strokeWidth = 2.dp
                        ) else Text("ถ่ายภาพ")
                    }
                }
            }
        }
    }
}

private fun decodeCapturedBitmap(file: File): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    require(bounds.outWidth > 0 && bounds.outHeight > 0) { "ไฟล์ภาพจากกล้องไม่สมบูรณ์" }
    var sampleSize = 1
    while (maxOf(bounds.outWidth / sampleSize, bounds.outHeight / sampleSize) > 2048) sampleSize *= 2
    val decoded = BitmapFactory.decodeFile(
        file.absolutePath,
        BitmapFactory.Options().apply { inSampleSize = sampleSize }
    ) ?: throw IllegalStateException("ไม่สามารถอ่านภาพจากกล้องได้")
    val orientation = runCatching {
        ExifInterface(file.absolutePath).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        )
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    val degrees = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
        else -> 0f
    }
    if (degrees == 0f) return decoded
    return runCatching {
        val matrix = Matrix().apply { postRotate(degrees) }
        Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            .also { if (it !== decoded) decoded.recycle() }
    }.getOrElse { error ->
        if (!decoded.isRecycled) decoded.recycle()
        throw error
    }
}
