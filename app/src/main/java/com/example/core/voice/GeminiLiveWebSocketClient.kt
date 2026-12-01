package com.example.core.voice

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.Base64

fun interface GeminiLiveSocketFactory {
    fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket
}

/**
 * Raw Gemini Live API WebSocket transport.
 *
 * The API key is sent in x-goog-api-key rather than in the URL, keeping it out
 * of request URLs and common URL-based diagnostics. The first client frame is
 * always the setup message; microphone frames are gated on setupComplete.
 */
class GeminiLiveWebSocketClient(
    private val apiKey: String,
    private val audioPlayback: LiveAudioPlayback,
    private val model: String = DEFAULT_MODEL,
    private val voiceName: String = DEFAULT_VOICE_NAME,
    private val systemInstruction: String = DEFAULT_SYSTEM_INSTRUCTION,
    private val okHttpClient: OkHttpClient = OkHttpClient(),
    private val socketFactory: GeminiLiveSocketFactory =
        GeminiLiveSocketFactory { request, listener ->
            okHttpClient.newWebSocket(request, listener)
        },
    private val coroutineDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val scope = CoroutineScope(SupervisorJob() + coroutineDispatcher)
    private val audioQueue = Channel<ByteArray>(Channel.UNLIMITED)

    init {
        // A single consumer preserves the exact order of streamed PCM frames.
        scope.launch {
            for (pcmChunk in audioQueue) {
                runCatching { audioPlayback.play(pcmChunk) }
                    .onFailure { error ->
                        setError(error.message ?: "Audio playback failed.")
                    }
            }
        }
    }
    private val _state = MutableStateFlow(GeminiLiveSessionState())
    val state: StateFlow<GeminiLiveSessionState> = _state.asStateFlow()

    @Volatile
    private var webSocket: WebSocket? = null

    fun connect() {
        if (apiKey.isBlank()) {
            setError("Gemini API key is missing.")
            return
        }
        if (_state.value.status == GeminiLiveConnectionStatus.Connecting ||
            _state.value.isSetupComplete
        ) {
            return
        }

        _state.value = GeminiLiveSessionState(status = GeminiLiveConnectionStatus.Connecting)

        val request = Request.Builder()
            .url(WEBSOCKET_ENDPOINT)
            .header("x-goog-api-key", apiKey)
            .build()

        try {
            webSocket = socketFactory.newWebSocket(request, createListener())
        } catch (error: Throwable) {
            setError(error.message ?: "Unable to create Gemini Live WebSocket.")
        }
    }

    /**
     * Sends one PCM16 mono 16 kHz microphone frame.
     * The caller should collect LiveAudioRecordManager.audioChunks() and pass
     * each emitted frame here.
     */
    fun sendAudioChunk(pcm16Mono16k: ByteArray): Boolean {
        if (pcm16Mono16k.isEmpty()) return true
        if (!_state.value.isSetupComplete) return false

        val payload = buildJsonObject {
            put(
                "realtimeInput",
                buildJsonObject {
                    put(
                        "audio",
                        buildJsonObject {
                            put("mimeType", INPUT_AUDIO_MIME_TYPE)
                            put("data", Base64.getEncoder().encodeToString(pcm16Mono16k))
                        }
                    )
                }
            )
        }

        val sent = webSocket?.send(payload.toString()) == true
        if (sent && _state.value.status != GeminiLiveConnectionStatus.Speaking) {
            _state.update {
                it.copy(
                    status = GeminiLiveConnectionStatus.Listening,
                    turnComplete = false,
                    errorMessage = null,
                    outputAmplitude = 0f
                )
            }
        }
        return sent
    }

    /**
     * Signals that microphone capture has stopped while automatic VAD is used.
     */
    fun sendAudioStreamEnd(): Boolean {
        if (!_state.value.isSetupComplete) return false
        val payload = buildJsonObject {
            put("realtimeInput", buildJsonObject { put("audioStreamEnd", true) })
        }
        return webSocket?.send(payload.toString()) == true
    }

    fun sendRealtimeText(text: String): Boolean {
        if (text.isBlank() || !_state.value.isSetupComplete) return false
        val payload = buildJsonObject {
            put("realtimeInput", buildJsonObject { put("text", text) })
        }
        return webSocket?.send(payload.toString()) == true
    }

    fun disconnect() {
        val current = webSocket
        webSocket = null
        current?.close(NORMAL_CLOSE_CODE, "ATHENS session closed")
        clearPendingAudio()
        _state.value = GeminiLiveSessionState(status = GeminiLiveConnectionStatus.Disconnected)
    }

    private fun createListener() = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            // Gemini requires setup to be the first frame sent by the client.
            val sent = webSocket.send(buildSetupMessage())
            if (!sent) {
                setError("Unable to send Gemini Live setup frame.")
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            handleServerMessage(text)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            clearPendingAudio()
            setError(t.message ?: "Gemini Live WebSocket connection failed.")
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            this@GeminiLiveWebSocketClient.webSocket = null
            clearPendingAudio()
            _state.value = GeminiLiveSessionState(status = GeminiLiveConnectionStatus.Disconnected)
        }
    }

    private fun buildSetupMessage(): String {
        val setup = buildJsonObject {
            put("model", model)
            put(
                "generationConfig",
                buildJsonObject {
                    put("responseModalities", buildJsonArray { add(JsonPrimitive("AUDIO")) })
                    put(
                        "speechConfig",
                        buildJsonObject {
                            put(
                                "voiceConfig",
                                buildJsonObject {
                                    put(
                                        "prebuiltVoiceConfig",
                                        buildJsonObject { put("voiceName", voiceName) }
                                    )
                                }
                            )
                        }
                    )
                }
            )
            put(
                "systemInstruction",
                buildJsonObject {
                    put("parts", buildJsonArray { add(buildJsonObject { put("text", systemInstruction) }) })
                }
            )
            put("inputAudioTranscription", buildJsonObject {})
            put("outputAudioTranscription", buildJsonObject {})
        }

        return buildJsonObject { put("setup", setup) }.toString()
    }

    private fun handleServerMessage(rawMessage: String) {
        val message = runCatching {
            Json.parseToJsonElement(rawMessage).jsonObject
        }.getOrNull() ?: return

        if (message.containsKey("setupComplete")) {
            _state.update {
                it.copy(
                    status = GeminiLiveConnectionStatus.Idle,
                    isSetupComplete = true,
                    turnComplete = false,
                    errorMessage = null,
                    outputAmplitude = 0f
                )
            }
            return
        }

        val serverContent = message["serverContent"] as? JsonObject ?: return

        val inputText = serverContent.objectText("inputTranscription")
        val outputText = serverContent.objectText("outputTranscription")
        if (inputText != null || outputText != null) {
            _state.update {
                it.copy(
                    inputTranscription = inputText ?: it.inputTranscription,
                    outputTranscription = outputText ?: it.outputTranscription
                )
            }
        }

        if (serverContent.booleanValue("interrupted")) {
            clearPendingAudio()
            _state.update {
                it.copy(
                    status = GeminiLiveConnectionStatus.Interrupted,
                    turnComplete = false,
                    outputAmplitude = 0f
                )
            }
            return
        }

        val parts: JsonArray? = serverContent["modelTurn"]
            ?.let { it as? JsonObject }
            ?.get("parts")
            ?.let { it as? JsonArray }

        parts?.forEach { partElement ->
            val inlineData = (partElement as? JsonObject)
                ?.get("inlineData") as? JsonObject ?: return@forEach
            val mimeType = inlineData["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val encodedData = inlineData["data"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (!mimeType.startsWith("audio/pcm") || encodedData.isBlank()) return@forEach

            val pcmBytes = runCatching {
                Base64.getDecoder().decode(encodedData)
            }.getOrNull() ?: return@forEach

            _state.update {
                it.copy(
                    status = GeminiLiveConnectionStatus.Speaking,
                    turnComplete = false,
                    errorMessage = null,
                    outputAmplitude = calculateNormalizedRms(pcmBytes)
                )
            }
            val queued = audioQueue.trySend(pcmBytes)
            if (queued.isFailure) {
                setError("Unable to queue Gemini Live audio output.")
                return
            }
        }

        if (serverContent.booleanValue("turnComplete")) {
            _state.update {
                it.copy(
                    status = GeminiLiveConnectionStatus.Idle,
                    turnComplete = true,
                    outputAmplitude = 0f
                )
            }
        }
    }

    private fun JsonObject.objectText(key: String): String? {
        val value = this[key] as? JsonObject ?: return null
        return value["text"]?.jsonPrimitive?.contentOrNull
    }

    private fun JsonObject.booleanValue(key: String): Boolean {
        return this[key]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false
    }

    private fun clearPendingAudio() {
        while (audioQueue.tryReceive().isSuccess) {
            // Discard queued frames when the server interrupts or the session ends.
        }
        audioPlayback.interrupt()
    }

    /** Call when the owner permanently disposes this client instance. */
    fun release() {
        disconnect()
        audioQueue.close()
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        audioPlayback.release()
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

    private fun setError(message: String) {
        _state.update {
            it.copy(
                status = GeminiLiveConnectionStatus.Error,
                errorMessage = message,
                isSetupComplete = false,
                outputAmplitude = 0f
            )
        }
    }

    companion object {
        const val WEBSOCKET_ENDPOINT =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        const val DEFAULT_MODEL = "models/gemini-3.8-live"
        const val DEFAULT_VOICE_NAME = "Fenrir"
        const val INPUT_AUDIO_MIME_TYPE = "audio/pcm;rate=16000"
        const val NORMAL_CLOSE_CODE = 1000

        const val DEFAULT_SYSTEM_INSTRUCTION =
            "You are ATHENS, a sovereign personal AI butler. Address the user as นายท่าน. " +
                "Speak in a calm, concise, courteous British gentleman style. " +
                "Thai is the primary language; use English when appropriate. " +
                "Be accurate, distinguish facts from uncertainty, and never claim an action was completed unless it was."
    }
}
