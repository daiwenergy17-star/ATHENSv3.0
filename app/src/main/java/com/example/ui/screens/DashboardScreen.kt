package com.example.ui.screens

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.example.core.telemetry.DeviceTelemetrySnapshot
import com.example.core.voice.VoiceCortexState
import com.example.core.voice.GeminiLiveSessionState
import com.example.core.voice.VoicePhase
import com.example.data.local.ProtocolEntity
import com.example.data.local.SovereignSettings
import com.example.ui.components.AthensOrbDashboard
import com.example.ui.components.OrbDashboardState

@androidx.compose.runtime.Composable
fun DashboardScreen(
    telemetry: DeviceTelemetrySnapshot,
    settings: SovereignSettings,
    voiceState: VoiceCortexState,
    liveSessionState: GeminiLiveSessionState = GeminiLiveSessionState(),
    liveMicAmplitude: Float = 0f,
    latencyMs: Long,
    onOrbClick: () -> Unit,
    onToggleAmbientService: () -> Unit,
    onToggleFloatingHud: () -> Unit,
    onToggleLiveSession: () -> Unit = {},
    quickProtocols: List<ProtocolEntity> = emptyList(),
    activeProtocolId: String? = null,
    protocolFeedback: String? = null,
    onRunProtocol: (String) -> Unit = {},
    onDismissProtocolFeedback: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val phase = voiceState.phase
    val statusTitle = when (phase) {
        VoicePhase.LISTENING -> "Listening..."
        VoicePhase.THINKING, VoicePhase.RETRYING_CLOUD -> "Thinking..."
        VoicePhase.SPEAKING -> "Speaking..."
        VoicePhase.ERROR -> voiceState.errorMessage ?: "Unable to continue"
        VoicePhase.IDLE -> "Ready to assist."
    }

    val networkLabel = when (telemetry.networkStatus) {
        "CELLULAR_5G_LTE" -> "5G"
        "WIFI" -> "WIFI"
        "ETHERNET" -> "LAN"
        else -> if (telemetry.isOnline) telemetry.networkStatus.take(6) else "OFF"
    }

    AthensOrbDashboard(
        state = OrbDashboardState(
            networkBars = if (telemetry.isOnline) 4 else 0,
            networkLabel = networkLabel,
            latencyMs = latencyMs,
            bottomLeftTitle = "BATTERY",
            bottomLeftValue = "${telemetry.batteryPercent}%",
            modelName = settings.geminiModelId,
            apiStatus = if (settings.hasValidGeminiKey) "SECURED" else "NO KEY",
            ramPercent = telemetry.ramUsagePercent,
            statusTitle = statusTitle,
            statusSubtitle = voiceState.errorMessage ?: voiceState.statusDetail,
            isListening = phase == VoicePhase.LISTENING,
            isThinking = phase == VoicePhase.THINKING || phase == VoicePhase.RETRYING_CLOUD,
            isSpeaking = phase == VoicePhase.SPEAKING,
            isError = phase == VoicePhase.ERROR,
            rmsNormalized = voiceState.rmsNormalized,
            isAmbientActive = voiceState.isServiceRunning,
            isHudVisible = voiceState.isHudVisible,
            liveSessionState = liveSessionState,
            liveMicAmplitude = liveMicAmplitude
        ),
        onOrbClick = onOrbClick,
        onToggleAmbient = onToggleAmbientService,
        onToggleHud = onToggleFloatingHud,
        onToggleLiveSession = onToggleLiveSession,
        quickProtocols = quickProtocols,
        activeProtocolId = activeProtocolId,
        protocolFeedback = protocolFeedback,
        onRunProtocol = onRunProtocol,
        onDismissProtocolFeedback = onDismissProtocolFeedback,
        modifier = modifier
            .fillMaxSize()
            .testTag("athens_orb_dashboard")
    )
}
