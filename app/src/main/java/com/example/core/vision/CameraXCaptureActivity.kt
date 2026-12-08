package com.example.core.vision

import android.Manifest
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.example.AthensApplication
import com.example.AthensServiceContainer
import com.example.MainActivity
import com.example.core.permissions.PermissionHelper
import com.example.core.studio.StudioCaptureBus
import com.example.core.studio.StudioIncomingCapture
import com.example.core.studio.StudioWebGenerator
import com.example.ui.theme.AthensTheme
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.DeepNavySurface
import com.example.ui.theme.HolographicCyan
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.SovereignAmber
import com.example.ui.theme.TextSecondary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class CameraXCaptureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val autoAnalyze = intent?.getBooleanExtra(EXTRA_AUTO_ANALYZE, true) ?: true
        val targetStudio = intent?.getBooleanExtra(EXTRA_TARGET_STUDIO, false) ?: false
        val app = application as AthensApplication
        setContent {
            AthensTheme {
                CameraXViewfinderScreen(
                    activity = this@CameraXCaptureActivity,
                    autoAnalyzeDefault = autoAnalyze,
                    targetStudio = targetStudio,
                    onCaptured = { bitmap, prompt, shouldAnalyzeNow, onFailure ->
                        dispatchCapturedBitmap(app.container, bitmap, prompt, shouldAnalyzeNow, targetStudio, onFailure)
                    },
                    onClose = { if (isCameraActivityUsable(this@CameraXCaptureActivity)) finish() }
                )
            }
        }
    }

    private fun dispatchCapturedBitmap(
        container: AthensServiceContainer,
        bitmap: Bitmap,
        prompt: String,
        shouldAnalyzeNow: Boolean,
        targetStudio: Boolean,
        onFailure: (String) -> Unit
    ) {
        val processingJob = lifecycleScope.launch(Dispatchers.IO) {
            try {
                if (!isCameraActivityUsable(this@CameraXCaptureActivity)) return@launch
                if (targetStudio) {
                    val encoded = StudioWebGenerator.encodeBitmapForStudio(bitmap)
                    withContext(Dispatchers.Main.immediate) {
                        if (!isCameraActivityUsable(this@CameraXCaptureActivity)) return@withContext
                        StudioCaptureBus.emitCapture(
                            StudioIncomingCapture(
                                sourceType = "CAMERA",
                                imageBase64 = encoded,
                                mimeType = "image/jpeg",
                                prompt = prompt.trim()
                            )
                        )
                        val studioIntent = Intent(this@CameraXCaptureActivity, MainActivity::class.java).apply {
                            putExtra(MainActivity.EXTRA_OPEN_STUDIO, true)
                            addFlags(
                                Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                    Intent.FLAG_ACTIVITY_CLEAR_TOP
                            )
                        }
                        if (isCameraActivityUsable(this@CameraXCaptureActivity)) {
                            startActivity(studioIntent)
                            finish()
                        }
                    }
                } else {
                    container.sensoryCortexManager.attachCapturedBitmap(
                        bitmap = bitmap,
                        sourceType = "CAMERA",
                        label = "CameraX Live Frame"
                    )
                    if (shouldAnalyzeNow) {
                        container.voiceCortexCoordinator.dispatchVoicePrompt(
                            prompt.ifBlank { DEFAULT_CAMERA_PROMPT }
                        )
                    }
                    withContext(Dispatchers.Main.immediate) {
                        if (isCameraActivityUsable(this@CameraXCaptureActivity)) finish()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                withContext(Dispatchers.Main.immediate) {
                    if (isCameraActivityUsable(this@CameraXCaptureActivity)) {
                        onFailure(error.localizedMessage ?: "Camera capture processing failed")
                    }
                }
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        }
        processingJob.invokeOnCompletion {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    companion object {
        const val EXTRA_AUTO_ANALYZE = "extra_auto_analyze"
        const val EXTRA_TARGET_STUDIO = "extra_target_studio"
        const val DEFAULT_CAMERA_PROMPT = "ช่วยวิเคราะห์สิ่งที่กล้องมองเห็นตอนนี้ และบันทึกสาระสำคัญลง Total Recall Memory ให้ด้วยครับ"
        const val DEFAULT_STUDIO_CAMERA_PROMPT = "แปลงภาพที่ถ่ายให้เป็นหน้าเว็บ HTML5 ที่โต้ตอบได้จริง สวยงาม และรองรับจอมือถือ"

        fun createIntent(
            context: Context,
            autoAnalyze: Boolean = true,
            targetStudio: Boolean = false
        ): Intent = Intent(context, CameraXCaptureActivity::class.java).apply {
            putExtra(EXTRA_AUTO_ANALYZE, autoAnalyze)
            putExtra(EXTRA_TARGET_STUDIO, targetStudio)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
@Composable
private fun CameraXViewfinderScreen(
    activity: CameraXCaptureActivity,
    autoAnalyzeDefault: Boolean,
    targetStudio: Boolean,
    onCaptured: (Bitmap, String, Boolean, (String) -> Unit) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasCameraPerm by remember { mutableStateOf(PermissionHelper.hasCameraPermission(context)) }
    var useFrontCamera by remember { mutableStateOf(false) }
    var promptText by remember {
        mutableStateOf(
            if (targetStudio) CameraXCaptureActivity.DEFAULT_STUDIO_CAMERA_PROMPT
            else CameraXCaptureActivity.DEFAULT_CAMERA_PROMPT
        )
    }
    var isCapturing by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPerm = granted
        if (!granted) {
            errorMessage = "ไม่ได้รับสิทธิ์ CAMERA ครับนายท่าน กรุณาอนุญาตสิทธิ์กล้องก่อนใช้งาน"
        }
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPerm) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    Scaffold(
        containerColor = ObsidianVoid,
        contentWindowInsets = WindowInsets.safeDrawing
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (targetStudio) "ATHENS STUDIO • CAMERAX" else "ATHENS • CAMERAX CORTEX",
                    style = MaterialTheme.typography.titleMedium,
                    color = SovereignAmber
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton(onClick = { useFrontCamera = !useFrontCamera }) {
                        Icon(
                            imageVector = Icons.Default.Cameraswitch,
                            contentDescription = "Switch camera lens",
                            tint = HolographicCyan
                        )
                    }
                    IconButton(onClick = onClose) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close CameraX",
                            tint = CrimsonAlert
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(DeepNavySurface, RoundedCornerShape(16.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (hasCameraPerm) {
                    val previewView = remember { PreviewView(context) }
                    DisposableEffect(lifecycleOwner, useFrontCamera) {
                        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
                        val executor = ContextCompat.getMainExecutor(context)
                        cameraProviderFuture.addListener({
                            runCatching {
                                val cameraProvider = cameraProviderFuture.get()
                                val preview = Preview.Builder().build().also {
                                    it.surfaceProvider = previewView.surfaceProvider
                                }
                                val selector = if (useFrontCamera) {
                                    CameraSelector.DEFAULT_FRONT_CAMERA
                                } else {
                                    CameraSelector.DEFAULT_BACK_CAMERA
                                }
                                cameraProvider.unbindAll()
                                cameraProvider.bindToLifecycle(
                                    lifecycleOwner,
                                    selector,
                                    preview,
                                    imageCapture
                                )
                            }.onFailure { err ->
                                if (isCameraActivityUsable(activity)) errorMessage = "ไม่สามารถเปิด CameraX ได้: ${err.localizedMessage}"
                            }
                        }, executor)

                        onDispose {
                            runCatching {
                                if (cameraProviderFuture.isDone) {
                                    cameraProviderFuture.get().unbindAll()
                                }
                            }
                        }
                    }

                    AndroidView(
                        factory = { previewView },
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(24.dp)
                    ) {
                        Text(
                            text = "ต้องการสิทธิ์กล้อง (CAMERA) เพื่อวิเคราะห์ภาพแบบเรียลไทม์ครับนายท่าน",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary
                        )
                        Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                            Text("Grant Camera Permission")
                        }
                    }
                }
            }

            if (errorMessage != null) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = CrimsonAlert.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, CrimsonAlert),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = errorMessage.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = CrimsonAlert,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            OutlinedTextField(
                value = promptText,
                onValueChange = { promptText = it },
                label = { Text("คำสั่งวิเคราะห์ภาพ (Cross-Context Recall)") },
                maxLines = 2,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("camerax_prompt_input")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    enabled = hasCameraPerm && !isCapturing,
                    onClick = {
                        isCapturing = true
                        captureCameraXBitmap(
                            activity = activity,
                            imageCapture = imageCapture,
                            onSuccess = { bmp ->
                                if (isCameraActivityUsable(activity)) {
                                    onCaptured(bmp, promptText, autoAnalyzeDefault) { message ->
                                        isCapturing = false
                                        errorMessage = message
                                    }
                                } else if (!bmp.isRecycled) bmp.recycle()
                            },
                            onError = { msg ->
                                if (isCameraActivityUsable(activity)) {
                                    isCapturing = false
                                    errorMessage = msg
                                }
                            }
                        )
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HolographicCyan,
                        contentColor = ObsidianVoid
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("camerax_capture_analyze_button")
                ) {
                    Icon(Icons.Default.PhotoCamera, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        when {
                            isCapturing -> "Capturing..."
                            targetStudio -> "Scan to Studio"
                            autoAnalyzeDefault -> "Capture & Analyze"
                            else -> "Attach to Chat"
                        }
                    )
                }

                if (autoAnalyzeDefault && !targetStudio) {
                    OutlinedButton(
                        enabled = hasCameraPerm && !isCapturing,
                        onClick = {
                            isCapturing = true
                            captureCameraXBitmap(
                                activity = activity,
                                imageCapture = imageCapture,
                                onSuccess = { bmp ->
                                    if (isCameraActivityUsable(activity)) {
                                        onCaptured(bmp, promptText, false) { message ->
                                            isCapturing = false
                                            errorMessage = message
                                        }
                                    } else if (!bmp.isRecycled) bmp.recycle()
                                },
                                onError = { msg ->
                                    if (isCameraActivityUsable(activity)) {
                                        isCapturing = false
                                        errorMessage = msg
                                    }
                                }
                            )
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("camerax_attach_only_button")
                    ) {
                        Text("Attach")
                    }
                }
            }
        }
    }
}

internal data class CameraXImageData(val compressedBytes: ByteArray, val rotationDegrees: Int)
internal data class CameraXDecodedBitmap(val bitmap: Bitmap, val decodeThread: Thread)

internal fun isCameraActivityUsable(activity: ComponentActivity): Boolean =
    !activity.isFinishing && !activity.isDestroyed

internal fun extractCameraXImageData(image: ImageProxy): CameraXImageData? {
    try {
        val buffer = image.planes.firstOrNull()?.buffer ?: return null
        val duplicate = buffer.duplicate()
        val bytes = ByteArray(duplicate.remaining())
        duplicate.get(bytes)
        return CameraXImageData(bytes, image.imageInfo.rotationDegrees)
    } finally {
        image.close()
    }
}

internal suspend fun decodeAndRotateCameraXImage(imageData: CameraXImageData): CameraXDecodedBitmap? =
    withContext(Dispatchers.IO) {
        val decoded = BitmapFactory.decodeByteArray(
            imageData.compressedBytes, 0, imageData.compressedBytes.size
        ) ?: return@withContext null
        val rotation = ((imageData.rotationDegrees % 360) + 360) % 360
        if (rotation == 0) {
            CameraXDecodedBitmap(decoded, Thread.currentThread())
        } else {
            val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
            try {
                val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
                if (rotated !== decoded) decoded.recycle()
                CameraXDecodedBitmap(rotated, Thread.currentThread())
            } catch (error: Exception) {
                if (!decoded.isRecycled) decoded.recycle()
                throw error
            }
        }
    }

internal fun launchCameraXBitmapProcessing(
    activity: ComponentActivity,
    imageData: CameraXImageData,
    decoder: suspend (CameraXImageData) -> CameraXDecodedBitmap? = ::decodeAndRotateCameraXImage,
    onSuccess: (Bitmap) -> Unit,
    onError: (String) -> Unit
): Job = activity.lifecycleScope.launch {
    var decodedBitmap: Bitmap? = null
    var delivered = false
    try {
        val decoded = decoder(imageData)
            ?: throw IllegalStateException("ไม่สามารถแปลงภาพจาก CameraX ได้ครับนายท่าน")
        decodedBitmap = decoded.bitmap
        withContext(Dispatchers.Main.immediate) {
            if (isCameraActivityUsable(activity)) {
                onSuccess(decoded.bitmap)
                delivered = true
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        withContext(Dispatchers.Main.immediate) {
            if (isCameraActivityUsable(activity)) onError(error.localizedMessage ?: "Camera capture error")
        }
    } finally {
        if (!delivered) decodedBitmap?.let { if (!it.isRecycled) it.recycle() }
    }
}

internal fun processCameraXCapturedImage(
    activity: ComponentActivity,
    image: ImageProxy,
    onSuccess: (Bitmap) -> Unit,
    onError: (String) -> Unit
): Job? {
    val imageData = try {
        extractCameraXImageData(image)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        if (isCameraActivityUsable(activity)) {
            onError(error.localizedMessage ?: "Camera capture error")
        }
        return null
    }

    if (imageData == null) {
        if (isCameraActivityUsable(activity)) {
            onError("ไม่สามารถอ่านข้อมูลภาพจาก CameraX ได้ครับนายท่าน")
        }
        return null
    }

    return launchCameraXBitmapProcessing(
        activity = activity,
        imageData = imageData,
        onSuccess = onSuccess,
        onError = onError
    )
}

private fun captureCameraXBitmap(
    activity: CameraXCaptureActivity,
    imageCapture: ImageCapture,
    onSuccess: (Bitmap) -> Unit,
    onError: (String) -> Unit
) {
    imageCapture.takePicture(
        ContextCompat.getMainExecutor(activity),
        object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                processCameraXCapturedImage(
                    activity = activity,
                    image = image,
                    onSuccess = onSuccess,
                    onError = onError
                )
            }

            override fun onError(exception: ImageCaptureException) {
                if (isCameraActivityUsable(activity)) onError(exception.localizedMessage ?: "CameraX capture failed")
            }
        }
    )
}
