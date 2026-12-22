package com.example.core.cloud

import android.content.Context
import android.util.Log
import com.example.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

enum class CloudConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING
}

data class CloudRealtimeAlert(
    val type: String,
    val message: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val isCritical: Boolean = true
)

data class CloudMessageEnvelope(
    val msgId: String = UUID.randomUUID().toString(),
    val ts: Long = System.currentTimeMillis(),
    val src: String = DEFAULT_CLIENT_SOURCE,
    val dst: String = DEFAULT_CLOUD_DESTINATION,
    val type: String,
    val payload: JSONObject = JSONObject(),
    val seq: Long = 0L,
    val correlationId: String? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("msg_id", msgId)
        put("ts", ts)
        put("src", src)
        put("dst", dst)
        put("type", type)
        put("payload", payload)
        put("seq", seq)
        if (!correlationId.isNullOrBlank()) {
            put("correlation_id", correlationId)
        } else {
            put("correlation_id", JSONObject.NULL)
        }
    }

    companion object {
        const val DEFAULT_CLIENT_SOURCE = "athens-android"
        const val DEFAULT_CLOUD_DESTINATION = "athens-engine"

        fun fromJson(json: JSONObject): CloudMessageEnvelope {
            val payloadObj = json.optJSONObject("payload") ?: JSONObject().apply {
                json.keys().forEach { key ->
                    if (key !in ENVELOPE_KEYS) {
                        put(key, json.opt(key))
                    }
                }
            }
            val rawCorrelation = if (json.isNull("correlation_id")) null else json.optString("correlation_id", "").ifBlank { null }
            return CloudMessageEnvelope(
                msgId = json.optString("msg_id").ifBlank { UUID.randomUUID().toString() },
                ts = json.optLong("ts", System.currentTimeMillis()),
                src = json.optString("src").ifBlank { DEFAULT_CLOUD_DESTINATION },
                dst = json.optString("dst").ifBlank { DEFAULT_CLIENT_SOURCE },
                type = json.optString("type").ifBlank { "unknown" },
                payload = payloadObj,
                seq = json.optLong("seq", 0L),
                correlationId = rawCorrelation
            )
        }

        private val ENVELOPE_KEYS = setOf(
            "msg_id", "ts", "src", "dst", "type", "payload", "seq", "correlation_id"
        )
    }
}

class CloudSyncService(
    private val wsBaseUrl: String,
    private val defaultClientId: String = "android-${UUID.randomUUID().toString().take(8)}",
    private val okHttpClient: OkHttpClient = defaultOkHttpClient()
) {
    constructor(
        context: Context,
        defaultClientId: String = "android-${context.packageName.substringAfterLast('.')}",
        okHttpClient: OkHttpClient = defaultOkHttpClient()
    ) : this(
        wsBaseUrl = context.getString(R.string.athens_cloud_ws_url),
        defaultClientId = defaultClientId,
        okHttpClient = okHttpClient
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sequenceCounter = AtomicLong(0L)
    private val shouldReconnect = AtomicBoolean(false)
    private val dropAlertEmitted = AtomicBoolean(false)

    @Volatile
    private var activeClientId: String = defaultClientId

    @Volatile
    private var activeWebSocket: WebSocket? = null

    @Volatile
    private var heartbeatJob: Job? = null

    @Volatile
    private var reconnectJob: Job? = null

    @Volatile
    private var reconnectAttempts: Int = 0

    @Volatile
    var lastPongTimestampMs: Long = 0L
        private set

    private val _connectionState = MutableStateFlow(CloudConnectionState.DISCONNECTED)
    val connectionState: StateFlow<CloudConnectionState> = _connectionState.asStateFlow()

    private val _isCloudActive = MutableStateFlow(false)
    val isCloudActive: StateFlow<Boolean> = _isCloudActive.asStateFlow()

    private val _incomingMessages = MutableSharedFlow<CloudMessageEnvelope>(extraBufferCapacity = 64)
    val incomingMessages: SharedFlow<CloudMessageEnvelope> = _incomingMessages.asSharedFlow()

    private val _realtimeAlerts = MutableSharedFlow<CloudRealtimeAlert>(extraBufferCapacity = 32)
    val realtimeAlerts: SharedFlow<CloudRealtimeAlert> = _realtimeAlerts.asSharedFlow()

    fun connect(clientId: String = activeClientId) {
        val sanitizedClientId = clientId.trim().ifBlank { defaultClientId }
        activeClientId = sanitizedClientId
        shouldReconnect.set(true)
        reconnectJob?.cancel()
        reconnectJob = null
        openSocket(sanitizedClientId, isReconnect = false)
    }

    fun disconnect() {
        shouldReconnect.set(false)
        dropAlertEmitted.set(false)
        heartbeatJob?.cancel()
        heartbeatJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        activeWebSocket?.close(NORMAL_CLOSURE_STATUS, "Client disconnect")
        activeWebSocket = null
        reconnectAttempts = 0
        _isCloudActive.value = false
        _connectionState.value = CloudConnectionState.DISCONNECTED
    }

    fun sendEnvelope(
        type: String,
        payload: JSONObject = JSONObject(),
        dst: String = CloudMessageEnvelope.DEFAULT_CLOUD_DESTINATION,
        correlationId: String? = null
    ): Boolean {
        val socket = activeWebSocket ?: return false
        val envelope = CloudMessageEnvelope(
            msgId = UUID.randomUUID().toString(),
            ts = System.currentTimeMillis(),
            src = activeClientId,
            dst = dst,
            type = type,
            payload = payload,
            seq = sequenceCounter.incrementAndGet(),
            correlationId = correlationId
        )
        return runCatching { socket.send(envelope.toJson().toString()) }.getOrDefault(false)
    }

    fun sendRawJson(json: JSONObject): Boolean {
        val socket = activeWebSocket ?: return false
        return runCatching { socket.send(json.toString()) }.getOrDefault(false)
    }

    private fun openSocket(clientId: String, isReconnect: Boolean) {
        activeWebSocket?.cancel()
        activeWebSocket = null
        _connectionState.value = if (isReconnect) {
            CloudConnectionState.RECONNECTING
        } else {
            CloudConnectionState.CONNECTING
        }

        val targetUrl = "${wsBaseUrl.trimEnd('/')}/$clientId"
        val request = Request.Builder().url(targetUrl).build()

        activeWebSocket = okHttpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                reconnectAttempts = 0
                dropAlertEmitted.set(false)
                lastPongTimestampMs = System.currentTimeMillis()
                _isCloudActive.value = true
                _connectionState.value = CloudConnectionState.CONNECTED
                startHeartbeatLoop()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val parsed = runCatching { JSONObject(text) }.getOrNull() ?: return
                val envelope = CloudMessageEnvelope.fromJson(parsed)
                when (envelope.type.lowercase()) {
                    TYPE_PONG, TYPE_SYSTEM_HEARTBEAT -> {
                        lastPongTimestampMs = System.currentTimeMillis()
                        _isCloudActive.value = true
                    }
                    TYPE_PRE_SHUTDOWN_ALERT -> {
                        _isCloudActive.value = false
                        val alertMessage = envelope.payload.optString("message")
                            .ifBlank { "Cloud Engine กำลังจะปิดตัวหรือสเกลลง" }
                        _realtimeAlerts.tryEmit(
                            CloudRealtimeAlert(
                                type = TYPE_PRE_SHUTDOWN_ALERT,
                                message = alertMessage,
                                timestampMs = System.currentTimeMillis(),
                                isCritical = true
                            )
                        )
                    }
                }
                _incomingMessages.tryEmit(envelope)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (shouldReconnect.get()) {
                    emitConnectionLostAlert("closing ($code: $reason)")
                }
                webSocket.close(NORMAL_CLOSURE_STATUS, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                handleSocketTermination("closed ($code: $reason)")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.w(TAG, "Cloud WebSocket failure: ${t.message}")
                handleSocketTermination("failure (${t.message ?: "unknown"})")
            }
        })
    }

    private fun emitConnectionLostAlert(reason: String) {
        _isCloudActive.value = false
        if (dropAlertEmitted.compareAndSet(false, true)) {
            _realtimeAlerts.tryEmit(
                CloudRealtimeAlert(
                    type = TYPE_CONNECTION_LOST,
                    message = "ขาดการเชื่อมต่อกับ Cloud Engine ($reason) กำลังสลับเป็นโหมดสำรองในเครื่อง",
                    timestampMs = System.currentTimeMillis(),
                    isCritical = true
                )
            )
        }
    }

    private fun startHeartbeatLoop() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive && _connectionState.value == CloudConnectionState.CONNECTED) {
                delay(HEARTBEAT_INTERVAL_MS)
                if (_connectionState.value == CloudConnectionState.CONNECTED) {
                    sendEnvelope(
                        type = "ping",
                        payload = JSONObject().put("client_id", activeClientId)
                    )
                }
            }
        }
    }

    private fun handleSocketTermination(reason: String) {
        heartbeatJob?.cancel()
        heartbeatJob = null
        activeWebSocket = null

        if (!shouldReconnect.get()) {
            _isCloudActive.value = false
            _connectionState.value = CloudConnectionState.DISCONNECTED
            return
        }

        emitConnectionLostAlert(reason)
        _connectionState.value = CloudConnectionState.RECONNECTING
        scheduleReconnect(reason)
    }

    private fun scheduleReconnect(reason: String) {
        if (reconnectJob?.isActive == true) return
        val attempt = (++reconnectAttempts).coerceAtMost(MAX_BACKOFF_EXPONENT)
        val delayMs = (BASE_RECONNECT_DELAY_MS * (1L shl (attempt - 1))).coerceAtMost(MAX_RECONNECT_DELAY_MS)
        Log.d(TAG, "Scheduling WebSocket reconnect in ${delayMs}ms after $reason")
        reconnectJob = scope.launch {
            delay(delayMs)
            if (isActive && shouldReconnect.get()) {
                openSocket(activeClientId, isReconnect = true)
            }
        }
    }

    companion object {
        private const val TAG = "CloudSyncService"
        private const val NORMAL_CLOSURE_STATUS = 1000
        const val HEARTBEAT_INTERVAL_MS = 15_000L
        const val TYPE_PONG = "pong"
        const val TYPE_SYSTEM_HEARTBEAT = "system.heartbeat"
        const val TYPE_PRE_SHUTDOWN_ALERT = "system.pre_shutdown_alert"
        const val TYPE_CONNECTION_LOST = "system.connection_lost"
        private const val BASE_RECONNECT_DELAY_MS = 3_000L
        private const val MAX_RECONNECT_DELAY_MS = 30_000L
        private const val MAX_BACKOFF_EXPONENT = 4

        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
