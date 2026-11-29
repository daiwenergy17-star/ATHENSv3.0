package com.example.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.AthensApplication
import com.example.MainActivity
import com.example.R
import com.example.core.ai.VisionImageEncoder
import com.example.core.permissions.PermissionHelper
import com.example.ui.components.MarkdownSanitizer
import com.example.core.voice.VoiceCortexCoordinator
import com.example.core.voice.VoiceCortexState
import com.example.core.voice.VoicePhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class AthensAmbientService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var voiceCortex: VoiceCortexCoordinator
    private lateinit var notificationManager: NotificationManager
    private var hudOverlay: FloatingHudOverlay? = null
    private var observerJob: Job? = null
    private var mediaProjection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var mediaProjectionActive = false
    private var captureStartedAtMs = 0L
    private val captureHandler = Handler(Looper.getMainLooper())
    private val captureTimeout = Runnable { finishScreenCapture(null, "FRAME_TIMEOUT") }

    override fun onCreate() {
        super.onCreate()
        val app = application as AthensApplication
        voiceCortex = app.container.voiceCortexCoordinator
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ensureNotificationChannel()

        hudOverlay = FloatingHudOverlay(
            context = this,
            voiceStateFlow = voiceCortex.state,
            onToggleMicOrBargeIn = { voiceCortex.toggleVoiceInput() },
            onStopVoice = { voiceCortex.stopAllVoiceActivity() },
            onSetExpanded = { expanded -> voiceCortex.setHudExpanded(expanded) },
            onCloseHud = { hideHudOverlay() },
            onRequestScreenCapture = { requestScreenCaptureConsent() },
            onOpenApp = {
                val openIntent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(openIntent)
            }
        )

        voiceCortex.setServiceRunning(true)
        startStateObserver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // MEDIA_PROJECTION is added only after MainActivity returns explicit user consent.
        promoteToForeground(voiceCortex.state.value)
        if (intent?.action == ACTION_START_SCREEN_CAPTURE) {
            val resultCode = intent.getIntExtra(EXTRA_PROJECTION_RESULT_CODE, Activity.RESULT_CANCELED)
            val resultData = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(EXTRA_PROJECTION_RESULT_DATA, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(EXTRA_PROJECTION_RESULT_DATA)
            }
            if (resultCode == Activity.RESULT_OK && resultData != null) {
                mediaProjectionActive = true
                runCatching { promoteToForeground(voiceCortex.state.value) }
                    .onFailure { error ->
                        mediaProjectionActive = false
                        recordScreenAudit("SCREEN_FGS_PROMOTION", false, 0L, error.javaClass.simpleName)
                    }
                if (mediaProjectionActive) startScreenCapture(resultCode, resultData)
            } else {
                recordScreenAudit("SCREEN_PERMISSION_DENIED", false, 0L, "Consent denied or data missing")
            }
            return START_NOT_STICKY
        }

        when (intent?.action) {
            ACTION_START_AMBIENT -> {
                val showHud = intent.getBooleanExtra(EXTRA_SHOW_HUD, false)
                if (showHud) {
                    showHudOverlay()
                }
            }
            ACTION_SHOW_HUD -> showHudOverlay()
            ACTION_HIDE_HUD -> hideHudOverlay()
            ACTION_TOGGLE_HUD -> {
                if (hudOverlay?.isShowing == true) hideHudOverlay() else showHudOverlay()
            }
            ACTION_VOICE_LISTEN -> voiceCortex.toggleVoiceInput()
            ACTION_VOICE_STOP -> voiceCortex.stopAllVoiceActivity()
            ACTION_STOP_SERVICE -> {
                voiceCortex.stopAllVoiceActivity()
                hideHudOverlay()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    private fun startStateObserver() {
        observerJob?.cancel()
        observerJob = serviceScope.launch {
            voiceCortex.state.collectLatest { state ->
                promoteToForeground(state)
                notificationManager.notify(NOTIFICATION_ID, buildNotification(state))
            }
        }
    }

    private fun showHudOverlay() {
        val shown = hudOverlay?.show() == true
        voiceCortex.setHudVisible(shown)
        serviceScope.launch(Dispatchers.IO) {
            (application as AthensApplication).container.preferences.setFloatingHudEnabled(shown)
        }
    }

    private fun hideHudOverlay() {
        hudOverlay?.hide()
        voiceCortex.setHudVisible(false)
        voiceCortex.setHudExpanded(false)
        serviceScope.launch(Dispatchers.IO) {
            (application as AthensApplication).container.preferences.setFloatingHudEnabled(false)
        }
    }

    private fun promoteToForeground(state: VoiceCortexState) {
        // HUD visibility alone must never request the microphone foreground-service type.
        val micActive = state.phase == VoicePhase.LISTENING || state.phase == VoicePhase.SPEAKING
        val micReady = micActive && PermissionHelper.hasRecordAudioPermission(this)

        val fgsType = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                    (if (micReady) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0) or
                    (if (mediaProjectionActive) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0)
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                (if (micReady) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0) or
                    (if (mediaProjectionActive) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0)
            }
            else -> 0
        }

        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(state),
            fgsType
        )
    }

    private fun requestScreenCaptureConsent() {
        runCatching {
            startActivity(Intent(this, MainActivity::class.java).apply {
                action = ACTION_REQUEST_SCREEN_CAPTURE
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            })
        }.onFailure { error ->
            recordScreenAudit("SCREEN_CONSENT_LAUNCH", false, 0L, error.javaClass.simpleName)
        }
    }

    private fun startScreenCapture(resultCode: Int, resultData: Intent) {
        captureStartedAtMs = System.currentTimeMillis()
        runCatching {
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = manager.getMediaProjection(resultCode, resultData)
                ?: error("MediaProjection unavailable after user consent")
            mediaProjection = projection
            val metrics = resources.displayMetrics
            val width = metrics.widthPixels.coerceAtLeast(1)
            val height = metrics.heightPixels.coerceAtLeast(1)
            val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            imageReader = reader
            val callback = object : MediaProjection.Callback() {
                override fun onStop() { finishScreenCapture(null, "PROJECTION_STOPPED") }
            }
            projectionCallback = callback
            projection.registerCallback(callback, captureHandler)
            reader.setOnImageAvailableListener({ source ->
                runCatching {
                    val image = source.acquireLatestImage() ?: return@runCatching
                    val bitmap = try { imageToBitmap(image) } finally { image.close() }
                    finishScreenCapture(bitmap, "FRAME_CAPTURED")
                }.onFailure { error ->
                    finishScreenCapture(null, "FRAME_ERROR:" + error.javaClass.simpleName)
                }
            }, captureHandler)
            virtualDisplay = projection.createVirtualDisplay(
                "ATHENS-Screen-Reading",
                width,
                height,
                metrics.densityDpi.coerceAtLeast(1),
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                captureHandler
            )
            captureHandler.removeCallbacks(captureTimeout)
            captureHandler.postDelayed(captureTimeout, SCREEN_CAPTURE_TIMEOUT_MS)
            recordScreenAudit("SCREEN_CAPTURE_STARTED", true, 0L, "Consent granted; awaiting frame")
        }.onFailure { error ->
            recordScreenAudit("SCREEN_CAPTURE_SETUP", false, System.currentTimeMillis() - captureStartedAtMs, error.javaClass.simpleName)
            finishScreenCapture(null, "SETUP_ERROR:" + error.javaClass.simpleName)
        }
    }

    private fun imageToBitmap(image: Image): Bitmap {
        val plane = image.planes.firstOrNull() ?: error("Image plane unavailable")
        val pixelStride = plane.pixelStride.coerceAtLeast(1)
        val rowPadding = (plane.rowStride - pixelStride * image.width).coerceAtLeast(0)
        val paddedWidth = image.width + rowPadding / pixelStride
        val padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
        return try {
            plane.buffer.rewind()
            padded.copyPixelsFromBuffer(plane.buffer)
            if (paddedWidth == image.width) padded else {
                Bitmap.createBitmap(padded, 0, 0, image.width, image.height).also { padded.recycle() }
            }
        } catch (error: Throwable) {
            padded.recycle()
            throw error
        }
    }

    private fun finishScreenCapture(bitmap: Bitmap?, status: String) {
        if (mediaProjection == null && imageReader == null && virtualDisplay == null) {
            runCatching { bitmap?.recycle() }
            return
        }
        val captureDurationMs = if (captureStartedAtMs > 0L) {
            (System.currentTimeMillis() - captureStartedAtMs).coerceAtLeast(0L)
        } else 0L
        captureStartedAtMs = 0L
        captureHandler.removeCallbacks(captureTimeout)
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.setOnImageAvailableListener(null, null) }
        runCatching { imageReader?.close() }
        imageReader = null
        val projection = mediaProjection
        val callback = projectionCallback
        runCatching { if (projection != null && callback != null) projection.unregisterCallback(callback) }
        projectionCallback = null
        mediaProjection = null
        runCatching { projection?.stop() }
        mediaProjectionActive = false
        if (status != "SERVICE_DESTROYED") {
            runCatching { promoteToForeground(voiceCortex.state.value) }
        }
        recordScreenAudit("SCREEN_CAPTURE_" + status, bitmap != null, captureDurationMs, status)
        if (bitmap != null) {
            serviceScope.launch(Dispatchers.IO) {
                val startedAt = System.currentTimeMillis()
                runCatching {
                    val encoded = VisionImageEncoder.encodeBitmap(bitmap)
                    val repository = (application as AthensApplication).container.repository
                    repository.analyzeImage(
                        "วิเคราะห์หน้าจอปัจจุบันให้กระชับครับนายท่าน โดยสรุปข้อมูลที่เห็นและสิ่งที่ควรดำเนินการต่อ",
                        encoded.base64Data
                    ).getOrThrow()
                }.onSuccess { vision ->
                    val spoken = MarkdownSanitizer.stripForDisplay(vision.reply)
                        .replace(Regex("[\\uD83C-\\uDBFF][\\uDC00-\\uDFFF]|[\\u2600-\\u27BF]"), "")
                        .replace(Regex("\\s+"), " ").trim()
                    runCatching { voiceCortex.speakExternalResponse(spoken) }
                    recordScreenAudit("SCREEN_GEMINI_ANALYSIS", true, System.currentTimeMillis() - startedAt, "Gemini response received")
                }.onFailure { error ->
                    recordScreenAudit("SCREEN_GEMINI_ANALYSIS", false, System.currentTimeMillis() - startedAt, error.javaClass.simpleName)
                }
                runCatching { if (!bitmap.isRecycled) bitmap.recycle() }
            }
        }
    }

    private fun recordScreenAudit(action: String, success: Boolean, durationMs: Long, details: String) {
        serviceScope.launch(Dispatchers.IO) {
            runCatching {
                (application as AthensApplication).container.repository.recordVisionAudit(
                    actionName = action,
                    success = success,
                    durationMs = durationMs,
                    details = details
                )
            }
        }
    }

    private fun buildNotification(state: VoiceCortexState): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            100,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val listenAction = PendingIntent.getService(
            this,
            101,
            Intent(this, AthensAmbientService::class.java).setAction(ACTION_VOICE_LISTEN),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleHudAction = PendingIntent.getService(
            this,
            102,
            Intent(this, AthensAmbientService::class.java).setAction(ACTION_TOGGLE_HUD),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopAction = PendingIntent.getService(
            this,
            103,
            Intent(this, AthensAmbientService::class.java).setAction(ACTION_STOP_SERVICE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val statusSummary = buildString {
            append(state.statusDetail)
            if (state.isHudVisible) append(" • HUD Active")
        }

        val listenLabel = when (state.phase) {
            VoicePhase.LISTENING -> "Stop Mic"
            VoicePhase.SPEAKING -> "Barge-in"
            else -> "Speak"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("ATHENS Ambient Core • ${state.phase.name}")
            .setContentText(statusSummary)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openAppIntent)
            .addAction(0, listenLabel, listenAction)
            .addAction(0, if (state.isHudVisible) "Hide HUD" else "Show HUD", toggleHudAction)
            .addAction(0, "Stop", stopAction)
            .build()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "ATHENS Ambient & HUD Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps ATHENS Voice Cortex and Floating Holographic HUD responsive."
                setShowBadge(false)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        observerJob?.cancel()
        captureHandler.removeCallbacks(captureTimeout)
        finishScreenCapture(null, "SERVICE_DESTROYED")
        hudOverlay?.hide()
        voiceCortex.setHudVisible(false)
        voiceCortex.setServiceRunning(false)
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "athens_ambient_channel"
        private const val NOTIFICATION_ID = 2042

        const val ACTION_START_AMBIENT = "com.example.action.START_AMBIENT"
        const val ACTION_SHOW_HUD = "com.example.action.SHOW_HUD"
        const val ACTION_HIDE_HUD = "com.example.action.HIDE_HUD"
        const val ACTION_TOGGLE_HUD = "com.example.action.TOGGLE_HUD"
        const val ACTION_VOICE_LISTEN = "com.example.action.VOICE_LISTEN"
        const val ACTION_VOICE_STOP = "com.example.action.VOICE_STOP"
        const val ACTION_STOP_SERVICE = "com.example.action.STOP_SERVICE"
        const val ACTION_REQUEST_SCREEN_CAPTURE = "com.example.action.REQUEST_SCREEN_CAPTURE"
        const val ACTION_START_SCREEN_CAPTURE = "com.example.action.START_SCREEN_CAPTURE"
        const val EXTRA_PROJECTION_RESULT_CODE = "extra_projection_result_code"
        const val EXTRA_PROJECTION_RESULT_DATA = "extra_projection_result_data"
        private const val SCREEN_CAPTURE_TIMEOUT_MS = 5_000L
        const val EXTRA_SHOW_HUD = "extra_show_hud"

        fun startAmbient(context: Context, showHud: Boolean = false) {
            val intent = Intent(context, AthensAmbientService::class.java).apply {
                action = ACTION_START_AMBIENT
                putExtra(EXTRA_SHOW_HUD, showHud)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun startScreenCapture(context: Context, resultCode: Int, resultData: Intent) {
            val intent = Intent(context, AthensAmbientService::class.java).apply {
                action = ACTION_START_SCREEN_CAPTURE
                putExtra(EXTRA_PROJECTION_RESULT_CODE, resultCode)
                putExtra(EXTRA_PROJECTION_RESULT_DATA, resultData)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun sendAction(context: Context, action: String) {
            val intent = Intent(context, AthensAmbientService::class.java).setAction(action)
            if (action == ACTION_STOP_SERVICE) {
                context.startService(intent)
            } else {
                ContextCompat.startForegroundService(context, intent)
            }
        }
    }
}
