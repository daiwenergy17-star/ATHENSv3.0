package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.AthensApplication
import com.example.MainActivity
import com.example.R
import com.example.core.permissions.PermissionHelper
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
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val micReady = PermissionHelper.hasRecordAudioPermission(this)
            val micActive = state.phase == VoicePhase.LISTENING || state.phase == VoicePhase.SPEAKING
            if (micReady && micActive) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (PermissionHelper.hasRecordAudioPermission(this)) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                0
            }
        } else {
            0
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
        const val EXTRA_SHOW_HUD = "extra_show_hud"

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
    }
}
