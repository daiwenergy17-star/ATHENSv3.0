package com.example.core.protocol

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
enum class ProtocolActionType(val displayLabel: String) {
    TELEMETRY("Device Telemetry"),
    DATETIME("Date & Time"),
    RECALL_DIGEST("Total Recall Digest"),
    MODEL_STATUS("AI Model Status"),
    YOUTUBE_MUSIC("YouTube Music"),
    HTTP_WEBHOOK("HTTP / Webhook"),
    SSH_COMMAND("Termux / SSH"),
    CROSS_APP_AUTOMATION("Cross-App Automation"),
    SPEAK_SUMMARY("Voice Summary (TTS)")
}

@Serializable
data class ProtocolStep(
    val type: ProtocolActionType,
    val label: String = "",
    val queryOrTopic: String = "",
    val isPlaylist: Boolean = false,
    val url: String = "",
    val httpMethod: String = "POST",
    val headersJson: String = "",
    val bodyJson: String = "",
    val sshHost: String = "",
    val sshPort: Int = 8022,
    val sshUsername: String = "",
    val sshPassword: String = "",
    val sshCommand: String = "",
    val speakPrefix: String = "",
    val automationAction: String = "",
    val automationQuery: String = "",
    val automationText: String = "",
    val automationPackageName: String = "",
    val timeoutMs: Long = 10_000L
)

data class ProtocolStepResult(
    val stepType: ProtocolActionType,
    val label: String,
    val success: Boolean,
    val summary: String,
    val rawJson: String,
    val durationMs: Long
)

data class ProtocolExecutionReport(
    val protocolId: String,
    val protocolName: String,
    val success: Boolean,
    val concurrentMode: Boolean,
    val spokenSummary: String,
    val spokenViaTts: Boolean,
    val stepResults: List<ProtocolStepResult>,
    val totalDurationMs: Long,
    val executedAt: Long = System.currentTimeMillis()
)

object ProtocolJsonCodec {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encodeSteps(steps: List<ProtocolStep>): String = json.encodeToString(steps)

    fun decodeSteps(stepsJson: String): List<ProtocolStep> {
        if (stepsJson.isBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<ProtocolStep>>(stepsJson)
        }.getOrDefault(emptyList())
    }
}
