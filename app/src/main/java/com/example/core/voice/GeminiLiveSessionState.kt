package com.example.core.voice

/**
 * Connection and turn state for a Gemini Live API session.
 *
 * The state is intentionally independent from VoiceCortexCoordinator so the
 * realtime transport can be integrated without changing the existing voice flow.
 */
enum class GeminiLiveConnectionStatus {
    Disconnected,
    Connecting,
    Idle,
    Listening,
    Speaking,
    Interrupted,
    Error
}

data class GeminiLiveSessionState(
    val status: GeminiLiveConnectionStatus = GeminiLiveConnectionStatus.Disconnected,
    val isSetupComplete: Boolean = false,
    val inputTranscription: String? = null,
    val outputTranscription: String? = null,
    val turnComplete: Boolean = false,
    val errorMessage: String? = null,
    val outputAmplitude: Float = 0f,
    val activeToolName: String? = null
)
