package com.example.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.example.AthensApplication
import com.example.MainActivity
import com.example.R
import com.example.core.permissions.PermissionHelper
import com.example.core.proactive.ProactiveAlertBus
import kotlinx.coroutines.flow.MutableStateFlow
import com.example.core.vision.CameraXCaptureActivity
import com.example.core.vision.ScreenCaptureConsentActivity
import com.example.core.vision.ScreenCaptureController
import com.example.core.vision.SensoryCortexManager
import com.example.core.voice.VoiceCortexCoordinator
import com.example.core.voice.VoiceCortexState
import com.example.core.voice.VoicePhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class AthensAmbientService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var voiceCortex: VoiceCortexCoordinator
    private lateinit var sensoryCortexManager: SensoryCortexManager
    private lateinit var screenCaptureController: ScreenCaptureController
    private lateinit var notificationManager: NotificationManager
    private var hudOverlay: FloatingHudOverlay? = null
    private var observerJob: Job? = null
    private var mediaProjectionFgsRequested = false
    private val proactiveAlertText = MutableStateFlow<String?>(null)
    private val proactiveSystemReceiver = com.example.core.proactive.ProactiveSystemReceiver()
    private var proactiveReceiverRegistered = false

    override fun onCreate() {
        super.onCreate()
        val app = application as AthensApplication
        voiceCortex = app.container.voiceCortexCoordinator
        sensoryCortexManager = app.container.sensoryCortexManager
        screenCaptureController = app.container.screenCaptureController
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ensureNotificationChannel()
        val proactiveFilter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_LOW)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction("android.net.conn.CONNECTIVITY_CHANGE")
        }
        runCatching {
            ContextCompat.registerReceiver(this, proactiveSystemReceiver, proactiveFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
            proactiveReceiverRegistered = true
        }

        hudOverlay = FloatingHudOverlay(
            context = this,
            voiceStateFlow = voiceCortex.state,
            sensoryStateFlow = sensoryCortexManager.snapshot,
            proactiveAlertFlow = proactiveAlertText,
            onToggleMicOrBargeIn = { voiceCortex.toggleVoiceInput() },
            onStopVoice = { voiceCortex.stopAllVoiceActivity() },
            onSetExpanded = { expanded -> voiceCortex.setHudExpanded(expanded) },
            onCloseHud = { hideHudOverlay() },
            onOpenApp = {
                val openIntent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(openIntent)
            },
            onLaunchCameraX = { launchCameraXScreen(autoAnalyze = true) },
            onCaptureScreen = {
                handleScreenCaptureRequest(
                    autoAnalyze = true,
                    prompt = ScreenCaptureConsentActivity.DEFAULT_SCREEN_PROMPT
                )
            }
        )

        voiceCortex.setServiceRunning(true)
        serviceScope.launch {
            ProactiveAlertBus.alerts.collectLatest { alert ->
                val settings = runCatching {
                    (application as AthensApplication).container.preferences.currentSettings()
                }.getOrNull() ?: return@collectLatest
                if (settings.proactiveAlertsEnabled) {
                    proactiveAlertText.value = alert.message
                    if (alert.speak && settings.voiceAutoSpeak) voiceCortex.speakAnnouncement(alert.message)
                }
            }
        }
        startStateObserver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_ATTACH_MEDIA_PROJECTION) {
            mediaProjectionFgsRequested = true
        }
        promoteToForeground(voiceCortex.state.value)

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
            ACTION_LAUNCH_CAMERAX -> {
                val autoAnalyze = intent.getBooleanExtra(EXTRA_AUTO_ANALYZE, true)
                launchCameraXScreen(autoAnalyze)
            }
            ACTION_CAPTURE_SCREEN -> {
                val autoAnalyze = intent.getBooleanExtra(EXTRA_AUTO_ANALYZE, true)
                val prompt = intent.getStringExtra(EXTRA_PROMPT)
                    ?: ScreenCaptureConsentActivity.DEFAULT_SCREEN_PROMPT
                handleScreenCaptureRequest(autoAnalyze = autoAnalyze, prompt = prompt)
            }
            ACTION_ATTACH_MEDIA_PROJECTION -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val projectionData = IntentCompat.getParcelableExtra(
                    intent,
                    EXTRA_PROJECTION_DATA,
                    Intent::class.java
                )
                val autoAnalyze = intent.getBooleanExtra(EXTRA_AUTO_ANALYZE, true)
                val prompt = intent.getStringExtra(EXTRA_PROMPT)
                    ?: ScreenCaptureConsentActivity.DEFAULT_SCREEN_PROMPT
                if (resultCode == Activity.RESULT_OK && projectionData != null) {
                    val attached = screenCaptureController.attachProjection(resultCode, projectionData)
                    if (attached) {
                        captureAndAnalyzeScreenFrame(
                            initialDelayMs = 200L,
                            autoAnalyze = autoAnalyze,
                            prompt = prompt
                        )
                    } else {
                        mediaProjectionFgsRequested = false
                        promoteToForeground(voiceCortex.state.value)
                    }
                } else {
                    mediaProjectionFgsRequested = false
                    promoteToForeground(voiceCortex.state.value)
                }
            }
            ACTION_STOP_SERVICE -> {
                mediaProjectionFgsRequested = false
                screenCaptureController.release()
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

    private fun launchCameraXScreen(autoAnalyze: Boolean) {
        if (hudOverlay?.isShowing == true) {
            voiceCortex.setHudExpanded(false)
        }
        startActivity(CameraXCaptureActivity.createIntent(this, autoAnalyze = autoAnalyze))
    }

    private fun handleScreenCaptureRequest(autoAnalyze: Boolean, prompt: String) {
        if (screenCaptureController.isActive) {
            captureAndAnalyzeScreenFrame(
                initialDelayMs = 80L,
                autoAnalyze = autoAnalyze,
                prompt = prompt
            )
        } else {
            if (hudOverlay?.isShowing == true) {
                voiceCortex.setHudExpanded(false)
            }
            startActivity(
                ScreenCaptureConsentActivity.createIntent(
                    context = this,
                    autoAnalyze = autoAnalyze,
                    prompt = prompt
                )
            )
        }
    }

    private fun captureAndAnalyzeScreenFrame(
        initialDelayMs: Long,
        autoAnalyze: Boolean,
        prompt: String
    ) {
        serviceScope.launch {
            val wasHudVisible = hudOverlay?.isShowing == true
            if (wasHudVisible) {
                hudOverlay?.hide()
            }
            if (initialDelayMs > 0L) {
                delay(initialDelayMs)
            }
            val bitmap = screenCaptureController.captureSingleFrame()
            if (wasHudVisible) {
                hudOverlay?.show()
            }
            if (bitmap != null) {
                try {
                    sensoryCortexManager.attachCapturedBitmap(
                        bitmap = bitmap,
                        sourceType = "SCREEN",
                        label = "MediaProjection Screen Frame"
                    )
                } finally {
                    if (!bitmap.isRecycled) {
                        bitmap.recycle()
                    }
                }
                if (autoAnalyze) {
                    voiceCortex.dispatchVoicePrompt(prompt)
                }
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
        // HUD visibility alone must never request microphone or mediaProjection foreground-service types.
        val micActive = state.phase == VoicePhase.LISTENING || state.phase == VoicePhase.SPEAKING
        val micReady = micActive && PermissionHelper.hasRecordAudioPermission(this)
        val projectionReady = mediaProjectionFgsRequested || screenCaptureController.isActive

        val fgsType = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                    (if (micReady) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0) or
                    (if (projectionReady) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0)
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                (if (micReady) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0) or
                    (if (projectionReady) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0)
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                if (projectionReady) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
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
            if (screenCaptureController.isActive) append(" • Screen Live")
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
        if (proactiveReceiverRegistered) runCatching { unregisterReceiver(proactiveSystemReceiver) }
        proactiveReceiverRegistered = false
        mediaProjectionFgsRequested = false
        screenCaptureController.release()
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
        const val ACTION_LAUNCH_CAMERAX = "com.example.action.LAUNCH_CAMERAX"
        const val ACTION_CAPTURE_SCREEN = "com.example.action.CAPTURE_SCREEN"
        const val ACTION_ATTACH_MEDIA_PROJECTION = "com.example.action.ATTACH_MEDIA_PROJECTION"
        const val ACTION_STOP_SERVICE = "com.example.action.STOP_SERVICE"
        const val EXTRA_SHOW_HUD = "extra_show_hud"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_PROJECTION_DATA = "extra_projection_data"
        const val EXTRA_AUTO_ANALYZE = "extra_auto_analyze"
        const val EXTRA_PROMPT = "extra_prompt"

        fun startAmbient(context: Context, showHud: Boolean = false) {
            val intent = Intent(context, AthensAmbientService::class.java).apply {
                action = ACTION_START_AMBIENT
                putExtra(EXTRA_SHOW_HUD, showHud)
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

        fun launchCameraX(context: Context, autoAnalyze: Boolean = true) {
            val intent = Intent(context, AthensAmbientService::class.java).apply {
                action = ACTION_LAUNCH_CAMERAX
                putExtra(EXTRA_AUTO_ANALYZE, autoAnalyze)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun captureScreenOrRequestConsent(
            context: Context,
            autoAnalyze: Boolean = true,
            prompt: String = ScreenCaptureConsentActivity.DEFAULT_SCREEN_PROMPT
        ) {
            val intent = Intent(context, AthensAmbientService::class.java).apply {
                action = ACTION_CAPTURE_SCREEN
                putExtra(EXTRA_AUTO_ANALYZE, autoAnalyze)
                putExtra(EXTRA_PROMPT, prompt)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun attachMediaProjection(
            context: Context,
            resultCode: Int,
            projectionData: Intent,
            autoAnalyze: Boolean = true,
            prompt: String = ScreenCaptureConsentActivity.DEFAULT_SCREEN_PROMPT
        ) {
            val intent = Intent(context, AthensAmbientService::class.java).apply {
                action = ACTION_ATTACH_MEDIA_PROJECTION
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_PROJECTION_DATA, projectionData)
                putExtra(EXTRA_AUTO_ANALYZE, autoAnalyze)
                putExtra(EXTRA_PROMPT, prompt)
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
