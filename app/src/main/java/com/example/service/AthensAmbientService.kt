package com.example.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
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
import com.example.core.persona.AthensPersona
import com.example.core.proactive.ProactiveAlertBus
import com.example.core.studio.StudioCaptureBus
import com.example.core.studio.StudioIncomingCapture
import com.example.core.studio.StudioWebGenerator
import com.example.service.FloatingHudOverlay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import com.example.core.vision.CameraXCaptureActivity
import com.example.core.vision.ScreenCaptureConsentActivity
import com.example.core.vision.ScreenCaptureController
import com.example.core.vision.SensoryCortexManager
import com.example.core.voice.VoiceCortexCoordinator
import com.example.core.voice.VoiceCortexState
import com.example.core.voice.VoicePhase
import com.example.core.voice.GeminiLiveConnectionStatus
import com.example.core.voice.GeminiLiveSessionState
import com.example.core.voice.GeminiLiveWebSocketClient
import com.example.core.voice.LiveAudioRecordManager
import com.example.core.voice.LiveAudioPlayback
import com.example.core.voice.LiveAudioTrackPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    private val proactiveAlertRevision = MutableStateFlow(0L)
    private var proactiveAutoDismissJob: Job? = null
    private var liveClient: GeminiLiveWebSocketClient? = null
    private var liveStartupJob: Job? = null
    private var liveAudioJob: Job? = null
    private var liveStateObserverJob: Job? = null
    @Volatile
    private var liveSessionRequested = false
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) stopLiveSession()
        }
    }

    override fun onCreate() {
        super.onCreate()
        isServiceActive = true
        val app = application as AthensApplication
        voiceCortex = app.container.voiceCortexCoordinator
        sensoryCortexManager = app.container.sensoryCortexManager
        screenCaptureController = app.container.screenCaptureController
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ensureNotificationChannel()
        hudOverlay = FloatingHudOverlay(
            context = this,
            voiceStateFlow = voiceCortex.state,
            sensoryStateFlow = sensoryCortexManager.snapshot,
            proactiveAlertFlow = proactiveAlertText,
            liveSessionFlow = liveSessionState,
            liveAmplitudeFlow = liveMicAmplitude,
            onToggleLiveSession = { toggleLiveSession() },
            proactiveAlertRevisionFlow = proactiveAlertRevision,
            onDismissProactiveAlert = {
                proactiveAutoDismissJob?.cancel()
                proactiveAlertText.value = null
            },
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
                    prompt = ScreenCaptureConsentActivity.DEFAULT_SCREEN_PROMPT,
                    targetStudio = false
                )
            },
            onCloneToStudio = {
                handleScreenCaptureRequest(
                    autoAnalyze = false,
                    prompt = "",
                    targetStudio = true
                )
            }
        )

        ContextCompat.registerReceiver(
            this,
            screenOffReceiver,
            IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        voiceCortex.setServiceRunning(true)
        serviceScope.launch {
            ProactiveAlertBus.events.collectLatest { alert ->
                val settings = try {
                    withContext(Dispatchers.IO) {
                        (application as AthensApplication).container.preferences.currentSettings()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    null
                } ?: return@collectLatest
                if (settings.proactiveAlertsEnabled) {
                    proactiveAlertText.value = alert.message
                    proactiveAlertRevision.value = proactiveAlertRevision.value + 1L
                    proactiveAutoDismissJob?.cancel()
                    proactiveAutoDismissJob = serviceScope.launch {
                        delay(PROACTIVE_BANNER_AUTO_DISMISS_MS)
                        proactiveAlertText.value = null
                    }
                    if (alert.speak && settings.voiceAutoSpeak) voiceCortex.speakAnnouncement(alert.message)
                }
            }
        }
        startStateObserver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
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
            ACTION_LIVE_START -> startLiveSession()
            ACTION_LIVE_STOP -> stopLiveSession()
            ACTION_LIVE_TOGGLE -> toggleLiveSession()
            ACTION_LAUNCH_CAMERAX -> {
                val autoAnalyze = intent.getBooleanExtra(EXTRA_AUTO_ANALYZE, true)
                launchCameraXScreen(autoAnalyze)
            }
            ACTION_CAPTURE_SCREEN -> {
                val autoAnalyze = intent.getBooleanExtra(EXTRA_AUTO_ANALYZE, true)
                val targetStudio = intent.getBooleanExtra(EXTRA_TARGET_STUDIO, false)
                val prompt = intent.getStringExtra(EXTRA_PROMPT)
                    ?: if (targetStudio) "" else ScreenCaptureConsentActivity.DEFAULT_SCREEN_PROMPT
                handleScreenCaptureRequest(
                    autoAnalyze = autoAnalyze,
                    prompt = prompt,
                    targetStudio = targetStudio
                )
            }
            ACTION_ATTACH_MEDIA_PROJECTION -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val projectionData = IntentCompat.getParcelableExtra(
                    intent,
                    EXTRA_PROJECTION_DATA,
                    Intent::class.java
                )
                val autoAnalyze = intent.getBooleanExtra(EXTRA_AUTO_ANALYZE, true)
                val targetStudio = intent.getBooleanExtra(EXTRA_TARGET_STUDIO, false)
                val prompt = intent.getStringExtra(EXTRA_PROMPT)
                    ?: if (targetStudio) "" else ScreenCaptureConsentActivity.DEFAULT_SCREEN_PROMPT
                val attached = attachProjectionWithForegroundGuard(
                    resultCode = resultCode,
                    projectionData = projectionData,
                    requestMediaProjectionForeground = {
                        mediaProjectionFgsRequested = true
                        promoteToForeground(voiceCortex.state.value)
                    },
                    attachProjection = screenCaptureController::attachProjection,
                    resetMediaProjectionForeground = {
                        mediaProjectionFgsRequested = false
                        promoteToForeground(voiceCortex.state.value)
                    }
                )
                if (attached) {
                    captureAndAnalyzeScreenFrame(
                        initialDelayMs = 200L,
                        autoAnalyze = autoAnalyze,
                        prompt = prompt,
                        targetStudio = targetStudio
                    )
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

    private fun handleScreenCaptureRequest(
        autoAnalyze: Boolean,
        prompt: String,
        targetStudio: Boolean = false
    ) {
        if (screenCaptureController.isActive) {
            captureAndAnalyzeScreenFrame(
                initialDelayMs = 80L,
                autoAnalyze = autoAnalyze,
                prompt = prompt,
                targetStudio = targetStudio
            )
        } else {
            if (hudOverlay?.isShowing == true) {
                voiceCortex.setHudExpanded(false)
            }
            startActivity(
                ScreenCaptureConsentActivity.createIntent(
                    context = this,
                    autoAnalyze = autoAnalyze,
                    prompt = prompt,
                    targetStudio = targetStudio
                )
            )
        }
    }

    private fun captureAndAnalyzeScreenFrame(
        initialDelayMs: Long,
        autoAnalyze: Boolean,
        prompt: String,
        targetStudio: Boolean = false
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
                if (targetStudio) {
                    val encoded = kotlinx.coroutines.withContext(Dispatchers.IO) {
                        try {
                            StudioWebGenerator.encodeBitmapForStudio(bitmap)
                        } finally {
                            if (!bitmap.isRecycled) {
                                bitmap.recycle()
                            }
                        }
                    }
                    StudioCaptureBus.emitCapture(
                        StudioIncomingCapture(
                            sourceType = "SCREEN",
                            imageBase64 = encoded,
                            mimeType = "image/jpeg",
                            prompt = prompt.trim()
                        )
                    )
                    val openStudioIntent = Intent(this@AthensAmbientService, MainActivity::class.java).apply {
                        putExtra(MainActivity.EXTRA_OPEN_STUDIO, true)
                        addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                Intent.FLAG_ACTIVITY_CLEAR_TOP
                        )
                    }
                    startActivity(openStudioIntent)
                    return@launch
                }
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

    private fun promoteToForeground(state: VoiceCortexState, liveMicActive: Boolean = liveSessionRequested) {
        // HUD visibility alone must never request microphone or mediaProjection foreground-service types.
        val micActive = liveMicActive || state.phase == VoicePhase.LISTENING || state.phase == VoicePhase.SPEAKING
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

    private fun toggleLiveSession() {
        when (_liveSessionState.value.status) {
            GeminiLiveConnectionStatus.Disconnected,
            GeminiLiveConnectionStatus.Error -> startLiveSession()
            else -> stopLiveSession()
        }
    }

    private fun startLiveSession() {
        if (liveClient != null || liveStartupJob?.isActive == true) return
        if (!PermissionHelper.hasRecordAudioPermission(this)) {
            _liveSessionState.value = GeminiLiveSessionState(
                status = GeminiLiveConnectionStatus.Error,
                errorMessage = "Microphone permission is required for Live Mode."
            )
            return
        }

        // LAZY ensures the job reference is assigned before Main.immediate can run the body.
        var startupJob: Job? = null
        startupJob = serviceScope.launch(start = CoroutineStart.LAZY) {
            var startupClient: GeminiLiveWebSocketClient? = null
            try {
                val app = application as AthensApplication
                val startupData = withContext(Dispatchers.IO) {
                    val settings = app.container.preferences.currentSettings()
                    val apiKey = settings.resolveEffectiveApiKey()
                    check(apiKey.isNotBlank()) { "Gemini API key is not configured." }
                    val liveContext = try {
                        app.container.totalRecallMemoryManager.buildLiveSessionContextBlock(
                            limit = 5,
                            activeVisualSummary = app.container.sensoryCortexManager.snapshot.value.lastVisualSummary
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        ""
                    }
                    val liveInstruction = AthensPersona.buildLiveSystemInstruction(
                        witLevel = settings.witLevel,
                        memoryContext = liveContext
                    )
                    Triple(settings, apiKey, liveInstruction to LiveAudioTrackPlayer())
                }
                val settings = startupData.first
                val apiKey = startupData.second
                val liveInstruction = startupData.third.first
                val playback = startupData.third.second

                // Service state and foreground promotion remain on Main.immediate.
                liveSessionRequested = true
                promoteToForeground(voiceCortex.state.value, liveMicActive = true)
                val client = withLiveAudioPlaybackOwnership(
                    playback = playback,
                    onTransferFailure = {
                        if (isCurrentLiveStartupJob(liveStartupJob, startupJob)) {
                            liveSessionRequested = false
                            promoteToForeground(voiceCortex.state.value, liveMicActive = false)
                        }
                    }
                ) { ownedPlayback ->
                    GeminiLiveWebSocketClient(
                        apiKey = apiKey,
                        audioPlayback = ownedPlayback,
                        model = settings.liveModelId,
                        systemInstruction = liveInstruction,
                        toolRegistry = if (settings.automaticToolCalling) app.container.toolRegistry else null
                    )
                }
                startupClient = client
                liveClient = client
                liveStateObserverJob = serviceScope.launch {
                    client.state.collect { state -> _liveSessionState.value = state }
                }
                client.connect()

                val readyState = client.state.first {
                    it.isSetupComplete ||
                        it.status == GeminiLiveConnectionStatus.Error ||
                        it.status == GeminiLiveConnectionStatus.Disconnected
                }
                check(readyState.isSetupComplete) {
                    readyState.errorMessage ?: "Gemini Live setup did not complete."
                }

                liveAudioJob = serviceScope.launch(Dispatchers.IO) {
                    LiveAudioRecordManager().audioChunks().collect { pcmChunk ->
                        _liveMicAmplitude.value = calculateNormalizedRms(pcmChunk)
                        client.sendAudioChunk(pcmChunk)
                    }
                }
            } catch (cancelled: CancellationException) {
                if (isCurrentLiveStartupJob(liveStartupJob, startupJob)) {
                    if (liveClient === startupClient) {
                        liveClient = null
                        startupClient?.release()
                    }
                    liveSessionRequested = false
                    _liveMicAmplitude.value = 0f
                    runCatching {
                        promoteToForeground(voiceCortex.state.value, liveMicActive = false)
                    }
                } else if (startupClient != null && liveClient !== startupClient) {
                    startupClient?.release()
                }
                throw cancelled
            } catch (error: Throwable) {
                if (isCurrentLiveStartupJob(liveStartupJob, startupJob)) {
                    _liveSessionState.value = GeminiLiveSessionState(
                        status = GeminiLiveConnectionStatus.Error,
                        errorMessage = error.message ?: "Unable to start Live Mode."
                    )
                    liveAudioJob?.cancel()
                    if (liveClient === startupClient) liveClient = null
                    startupClient?.release()
                    liveSessionRequested = false
                    liveStateObserverJob?.cancel()
                    liveStateObserverJob = null
                    _liveMicAmplitude.value = 0f
                    promoteToForeground(voiceCortex.state.value, liveMicActive = false)
                } else if (startupClient != null && liveClient !== startupClient) {
                    startupClient?.release()
                }
            } finally {
                if (isCurrentLiveStartupJob(liveStartupJob, startupJob)) {
                    liveStartupJob = null
                }
            }
        }
        liveStartupJob = startupJob
        startupJob?.start()
    }

    private fun stopLiveSession(updateForeground: Boolean = true) {
        liveStartupJob?.cancel()
        liveStartupJob = null
        liveAudioJob?.cancel()
        liveAudioJob = null
        liveStateObserverJob?.cancel()
        liveStateObserverJob = null
        liveClient?.release()
        liveClient = null
        liveSessionRequested = false
        _liveMicAmplitude.value = 0f
        _liveSessionState.value = GeminiLiveSessionState()
        if (updateForeground) {
            promoteToForeground(voiceCortex.state.value, liveMicActive = false)
        }
    }

    private fun calculateNormalizedRms(pcm16: ByteArray): Float {
        if (pcm16.size < 2) return 0f
        var sumSquares = 0.0
        var samples = 0
        var index = 0
        while (index + 1 < pcm16.size) {
            val sample = ((pcm16[index + 1].toInt() shl 8) or
                (pcm16[index].toInt() and 0xFF)).toShort().toInt()
            val normalized = sample / 32768.0
            sumSquares += normalized * normalized
            samples++
            index += 2
        }
        if (samples == 0) return 0f
        return (kotlin.math.sqrt(sumSquares / samples) * 3.5)
            .toFloat()
            .coerceIn(0f, 1f)
    }

    override fun onDestroy() {
        isServiceActive = false
        proactiveAutoDismissJob?.cancel()
        stopLiveSession(updateForeground = false)
        runCatching { unregisterReceiver(screenOffReceiver) }
        observerJob?.cancel()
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
        @Volatile
        var isServiceActive: Boolean = false
            internal set
        private val _liveSessionState = MutableStateFlow(GeminiLiveSessionState())
        val liveSessionState: StateFlow<GeminiLiveSessionState> = _liveSessionState.asStateFlow()
        private val _liveMicAmplitude = MutableStateFlow(0f)
        val liveMicAmplitude: StateFlow<Float> = _liveMicAmplitude.asStateFlow()

        const val ACTION_START_AMBIENT = "com.example.action.START_AMBIENT"
        const val ACTION_SHOW_HUD = "com.example.action.SHOW_HUD"
        const val ACTION_HIDE_HUD = "com.example.action.HIDE_HUD"
        const val ACTION_TOGGLE_HUD = "com.example.action.TOGGLE_HUD"
        const val ACTION_VOICE_LISTEN = "com.example.action.VOICE_LISTEN"
        const val ACTION_VOICE_STOP = "com.example.action.VOICE_STOP"
        const val ACTION_LIVE_START = "com.example.action.LIVE_START"
        const val ACTION_LIVE_STOP = "com.example.action.LIVE_STOP"
        const val ACTION_LIVE_TOGGLE = "com.example.action.LIVE_TOGGLE"
        const val ACTION_LAUNCH_CAMERAX = "com.example.action.LAUNCH_CAMERAX"
        const val ACTION_CAPTURE_SCREEN = "com.example.action.CAPTURE_SCREEN"
        const val ACTION_ATTACH_MEDIA_PROJECTION = "com.example.action.ATTACH_MEDIA_PROJECTION"
        const val ACTION_STOP_SERVICE = "com.example.action.STOP_SERVICE"
        const val EXTRA_SHOW_HUD = "extra_show_hud"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_PROJECTION_DATA = "extra_projection_data"
        const val EXTRA_AUTO_ANALYZE = "extra_auto_analyze"
        const val EXTRA_PROMPT = "extra_prompt"
        const val EXTRA_TARGET_STUDIO = "extra_target_studio"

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
            prompt: String = ScreenCaptureConsentActivity.DEFAULT_SCREEN_PROMPT,
            targetStudio: Boolean = false
        ) {
            val intent = Intent(context, AthensAmbientService::class.java).apply {
                action = ACTION_CAPTURE_SCREEN
                putExtra(EXTRA_AUTO_ANALYZE, autoAnalyze)
                putExtra(EXTRA_PROMPT, prompt)
                putExtra(EXTRA_TARGET_STUDIO, targetStudio)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun captureScreenForStudio(context: Context, prompt: String = "") {
            captureScreenOrRequestConsent(
                context = context,
                autoAnalyze = false,
                prompt = prompt,
                targetStudio = true
            )
        }

        fun attachMediaProjection(
            context: Context,
            resultCode: Int,
            projectionData: Intent,
            autoAnalyze: Boolean = true,
            prompt: String = ScreenCaptureConsentActivity.DEFAULT_SCREEN_PROMPT,
            targetStudio: Boolean = false
        ) {
            val intent = Intent(context, AthensAmbientService::class.java).apply {
                action = ACTION_ATTACH_MEDIA_PROJECTION
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_PROJECTION_DATA, projectionData)
                putExtra(EXTRA_AUTO_ANALYZE, autoAnalyze)
                putExtra(EXTRA_PROMPT, prompt)
                putExtra(EXTRA_TARGET_STUDIO, targetStudio)
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }
}


internal fun isCurrentLiveStartupJob(currentJob: Job?, startupJob: Job?): Boolean =
    startupJob != null && currentJob === startupJob

internal fun attachProjectionWithForegroundGuard(
    resultCode: Int,
    projectionData: Intent?,
    requestMediaProjectionForeground: () -> Unit,
    attachProjection: (Int, Intent) -> Boolean,
    resetMediaProjectionForeground: () -> Unit
): Boolean {
    if (resultCode != Activity.RESULT_OK || projectionData == null) {
        resetMediaProjectionForeground()
        return false
    }

    val attached = try {
        requestMediaProjectionForeground()
        attachProjection(resultCode, projectionData)
    } catch (error: Throwable) {
        runCatching(resetMediaProjectionForeground)
            .exceptionOrNull()
            ?.takeIf { it !== error }
            ?.let(error::addSuppressed)
        throw error
    }
    if (!attached) resetMediaProjectionForeground()
    return attached
}

internal inline fun <T : LiveAudioPlayback, R> withLiveAudioPlaybackOwnership(
    playback: T,
    onTransferFailure: () -> Unit,
    transfer: (T) -> R
): R {
    return try {
        transfer(playback)
    } catch (error: Throwable) {
        runCatching { playback.release() }
            .exceptionOrNull()
            ?.takeIf { it !== error }
            ?.let(error::addSuppressed)
        runCatching(onTransferFailure)
            .exceptionOrNull()
            ?.takeIf { it !== error }
            ?.let(error::addSuppressed)
        throw error
    }
}
