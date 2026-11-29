package com.example.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.core.ai.LocalEngineState
import com.example.core.ai.ModelDownloadProgress
import com.example.core.ai.ResolvedEngine
import com.example.core.ai.RouterStreamEvent
import com.example.core.ai.GeminiRestClient
import com.example.core.ai.VisionImageEncoder
import com.example.core.telemetry.DeviceTelemetrySnapshot
import com.example.core.tools.ToolExecutionEvent
import com.example.core.voice.VoiceCortexCoordinator
import com.example.core.voice.VoiceCortexState
import com.example.data.local.AuditLogEntity
import com.example.data.local.BritishWitLevel
import com.example.data.local.ChatMessageEntity
import com.example.data.local.LocalModelEntity
import com.example.data.local.RoutingPolicy
import com.example.data.local.SovereignSettings
import com.example.data.repository.AthensRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

sealed interface ChatStreamUiState {
    data object Idle : ChatStreamUiState
    data class Routing(val message: String) : ChatStreamUiState
    data class ExecutingTool(val toolName: String, val toolsSoFar: List<ToolExecutionEvent>) : ChatStreamUiState
    data class Streaming(
        val engine: ResolvedEngine,
        val partialText: String,
        val toolsUsed: List<ToolExecutionEvent>
    ) : ChatStreamUiState
    data class Error(val message: String) : ChatStreamUiState
}

sealed interface ConnectionTestState {
    data object Idle : ConnectionTestState
    data object Testing : ConnectionTestState
    data class Success(val reply: String) : ConnectionTestState
    data class Failure(val error: String) : ConnectionTestState
}

data class AmmsFeedback(
    val message: String,
    val isError: Boolean
)

class AthensViewModel(
    private val repository: AthensRepository,
    private val voiceCortexCoordinator: VoiceCortexCoordinator
) : ViewModel() {

    val voiceState: StateFlow<VoiceCortexState> = voiceCortexCoordinator.state

    private var activeGenerationJob: Job? = null
    private var activeDownloadJob: Job? = null

    private val _telemetry = MutableStateFlow(repository.captureTelemetry())
    val telemetry: StateFlow<DeviceTelemetrySnapshot> = _telemetry.asStateFlow()

    val settings: StateFlow<SovereignSettings> = repository.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SovereignSettings())

    val chatMessages: StateFlow<List<ChatMessageEntity>> = repository.chatMessagesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val models: StateFlow<List<LocalModelEntity>> = repository.modelsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val localEngineState: StateFlow<LocalEngineState> = repository.localEngineState
    val downloadProgress: StateFlow<ModelDownloadProgress?> = repository.downloadProgress

    private val _auditFilter = MutableStateFlow("ALL")
    val auditFilter: StateFlow<String> = _auditFilter.asStateFlow()

    val auditLogs: StateFlow<List<AuditLogEntity>> = combine(
        repository.auditLogsFlow,
        _auditFilter
    ) { logs, filter ->
        if (filter == "ALL") logs else logs.filter { it.category == filter }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _chatStreamState = MutableStateFlow<ChatStreamUiState>(ChatStreamUiState.Idle)
    val chatStreamState: StateFlow<ChatStreamUiState> = _chatStreamState.asStateFlow()

    private val _connectionTestState = MutableStateFlow<ConnectionTestState>(ConnectionTestState.Idle)
    val connectionTestState: StateFlow<ConnectionTestState> = _connectionTestState.asStateFlow()

    private val _ammsFeedback = MutableStateFlow<AmmsFeedback?>(null)
    val ammsFeedback: StateFlow<AmmsFeedback?> = _ammsFeedback.asStateFlow()

    init {
        viewModelScope.launch {
            while (isActive) {
                delay(4000L)
                _telemetry.value = repository.captureTelemetry()
            }
        }
    }

    fun refreshTelemetry() {
        _telemetry.value = repository.captureTelemetry()
    }

    fun setRoutingPolicy(policy: RoutingPolicy) {
        viewModelScope.launch { repository.setRoutingPolicy(policy) }
    }

    fun setGeminiModelId(modelId: String) {
        viewModelScope.launch { repository.setGeminiModelId(modelId) }
    }

    fun saveCustomGeminiApiKey(apiKey: String) {
        viewModelScope.launch {
            repository.setCustomGeminiApiKey(apiKey)
            _ammsFeedback.value = if (apiKey.trim().isBlank()) {
                AmmsFeedback("ล้าง Custom API Key แล้ว (กลับไปใช้ค่าจาก Secrets Panel หากมี)", false)
            } else {
                AmmsFeedback("บันทึก Gemini API Key แล้วครับนายท่าน", false)
            }
        }
    }

    fun setPreferredBackend(backend: String) {
        viewModelScope.launch { repository.setPreferredBackend(backend) }
    }

    fun setWitLevel(level: BritishWitLevel) {
        viewModelScope.launch { repository.setWitLevel(level) }
    }

    fun setVoiceAutoSpeak(enabled: Boolean) {
        viewModelScope.launch { repository.setVoiceAutoSpeak(enabled) }
    }

    fun setHandsFreeBargeIn(enabled: Boolean) {
        viewModelScope.launch { repository.setHandsFreeBargeIn(enabled) }
    }

    fun setVoiceLanguageTag(tag: String) {
        viewModelScope.launch { repository.setVoiceLanguageTag(tag) }
    }

    fun toggleVoiceInput() {
        voiceCortexCoordinator.toggleVoiceInput()
    }

    fun stopVoiceActivity() {
        voiceCortexCoordinator.stopAllVoiceActivity()
    }

    fun testGeminiConnection() {
        viewModelScope.launch {
            _connectionTestState.value = ConnectionTestState.Testing
            val result = repository.testGeminiConnection()
            _connectionTestState.value = result.fold(
                onSuccess = { ConnectionTestState.Success(it) },
                onFailure = { ConnectionTestState.Failure(it.localizedMessage ?: "Connection failed") }
            )
        }
    }

    fun sendPrompt(prompt: String) {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty()) return

        activeGenerationJob?.cancel()
        voiceCortexCoordinator.stopSpeakingOnly()
        activeGenerationJob = viewModelScope.launch {
            _chatStreamState.value = ChatStreamUiState.Routing("กำลังประเมิน Intelligence Router...")
            val toolsUsed = mutableListOf<ToolExecutionEvent>()
            val accumulatedText = StringBuilder()
            var resolvedEngine = ResolvedEngine.CLOUD_GEMINI

            try {
                repository.sendUserMessageAndStream(trimmed).collect { event ->
                    when (event) {
                        is RouterStreamEvent.RouteSelected -> {
                            resolvedEngine = event.engine
                            _chatStreamState.value = ChatStreamUiState.Routing(event.reason)
                        }
                        is RouterStreamEvent.Retrying -> {
                            _chatStreamState.value = ChatStreamUiState.Routing(event.message)
                        }
                        is RouterStreamEvent.ToolExecuted -> {
                            toolsUsed.add(event.event)
                            _chatStreamState.value = ChatStreamUiState.ExecutingTool(
                                toolName = event.event.toolName,
                                toolsSoFar = toolsUsed.toList()
                            )
                        }
                        is RouterStreamEvent.TextDelta -> {
                            accumulatedText.append(event.chunk)
                            _chatStreamState.value = ChatStreamUiState.Streaming(
                                engine = resolvedEngine,
                                partialText = accumulatedText.toString(),
                                toolsUsed = toolsUsed.toList()
                            )
                        }
                        is RouterStreamEvent.Completed -> {
                            val summaryJson = if (event.toolsUsed.isEmpty()) {
                                ""
                            } else {
                                Json.encodeToString(event.toolsUsed.map { "${it.toolName} (${it.durationMs}ms)" })
                            }
                            repository.persistModelResponse(
                                content = event.fullText,
                                engineSource = event.engine.name,
                                toolCallsJson = summaryJson,
                                latencyMs = event.latencyMs
                            )
                            _chatStreamState.value = ChatStreamUiState.Idle
                        }
                        is RouterStreamEvent.Failed -> {
                            _chatStreamState.value = ChatStreamUiState.Error(event.errorMessage)
                        }
                    }
                }
            } catch (e: CancellationException) {
                _chatStreamState.value = ChatStreamUiState.Idle
                throw e
            } catch (e: Exception) {
                _chatStreamState.value = ChatStreamUiState.Error(
                    e.localizedMessage ?: "เกิดข้อผิดพลาดในการประมวลผลครับนายท่าน"
                )
            }
        }
    }


    fun analyzeImage(prompt: String, bitmap: Bitmap) {
        val cleanPrompt = prompt.trim().ifBlank { GeminiRestClient.DEFAULT_VISION_PROMPT }
        activeGenerationJob?.cancel()
        voiceCortexCoordinator.stopSpeakingOnly()
        activeGenerationJob = viewModelScope.launch {
            _chatStreamState.value = ChatStreamUiState.Routing("กำลังเตรียมภาพสำหรับ Gemini Vision...")
            try {
                val encoded = withContext(Dispatchers.Default) { VisionImageEncoder.encodeBitmap(bitmap) }
                _chatStreamState.value = ChatStreamUiState.Routing("กำลังวิเคราะห์ภาพด้วย Gemini...")
                repository.analyzeImage(cleanPrompt, encoded.base64Data).fold(
                    onSuccess = { vision ->
                        _chatStreamState.value = ChatStreamUiState.Idle
                        voiceCortexCoordinator.speakExternalResponse(vision.reply)
                    },
                    onFailure = { error ->
                        _chatStreamState.value = ChatStreamUiState.Error(
                            error.localizedMessage ?: "วิเคราะห์ภาพไม่สำเร็จครับนายท่าน"
                        )
                    }
                )
            } catch (e: CancellationException) {
                _chatStreamState.value = ChatStreamUiState.Idle
                throw e
            } catch (e: Exception) {
                _chatStreamState.value = ChatStreamUiState.Error(
                    e.localizedMessage ?: "เตรียมภาพเพื่อวิเคราะห์ไม่สำเร็จครับนายท่าน"
                )
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        }
    }

    fun recordCameraAudit(actionName: String, success: Boolean, durationMs: Long, details: String) {
        viewModelScope.launch {
            runCatching { repository.recordVisionAudit(actionName, success, durationMs, details) }
        }
    }

    fun stopGeneration() {
        activeGenerationJob?.cancel()
        activeGenerationJob = null
        _chatStreamState.value = ChatStreamUiState.Idle
    }

    fun dismissChatError() {
        if (_chatStreamState.value is ChatStreamUiState.Error) {
            _chatStreamState.value = ChatStreamUiState.Idle
        }
    }

    fun clearChatHistory() {
        viewModelScope.launch { repository.clearChatHistory() }
    }

    fun importLocalModel(uri: Uri, expectedSha256: String, backend: String) {
        viewModelScope.launch {
            _ammsFeedback.value = AmmsFeedback("กำลังนำเข้าและคำนวณ SHA-256...", false)
            val result = repository.importLocalModel(uri, expectedSha256, backend)
            _ammsFeedback.value = result.fold(
                onSuccess = { AmmsFeedback("นำเข้า ${it.name} สำเร็จ และยืนยัน SHA-256 ผ่านแล้วครับนายท่าน", false) },
                onFailure = { AmmsFeedback(it.localizedMessage ?: "นำเข้าโมเดลไม่สำเร็จ", true) }
            )
        }
    }

    fun downloadModel(
        modelId: String,
        customName: String?,
        url: String,
        expectedSha256: String,
        backend: String
    ) {
        activeDownloadJob?.cancel()
        activeDownloadJob = viewModelScope.launch {
            val result = repository.downloadModel(modelId, customName, url, expectedSha256, backend)
            _ammsFeedback.value = result.fold(
                onSuccess = { AmmsFeedback("ดาวน์โหลดและตรวจสอบ SHA-256 ของ ${it.name} เสร็จสมบูรณ์", false) },
                onFailure = { AmmsFeedback(it.localizedMessage ?: "ดาวน์โหลดโมเดลไม่สำเร็จ", true) }
            )
        }
    }

    fun cancelDownload() {
        activeDownloadJob?.cancel()
        activeDownloadJob = null
    }

    fun loadModel(modelId: String, backendOverride: String? = null) {
        viewModelScope.launch {
            val result = repository.loadModel(modelId, backendOverride)
            _ammsFeedback.value = result.fold(
                onSuccess = { AmmsFeedback("โหลดโมเดลพร้อมใช้งาน: $it", false) },
                onFailure = { AmmsFeedback(it.localizedMessage ?: "โหลดโมเดลไม่สำเร็จ", true) }
            )
        }
    }

    fun unloadModel() {
        viewModelScope.launch {
            repository.unloadModel()
            _ammsFeedback.value = AmmsFeedback("ปลดปล่อยหน่วยความจำ Local Engine แล้วครับนายท่าน", false)
        }
    }

    fun deleteLocalModel(modelId: String) {
        viewModelScope.launch {
            repository.deleteLocalModel(modelId)
            _ammsFeedback.value = AmmsFeedback("ลบไฟล์โมเดลเรียบร้อยแล้ว", false)
        }
    }

    fun clearAmmsFeedback() {
        _ammsFeedback.value = null
    }

    fun setAuditFilter(category: String) {
        _auditFilter.value = category
    }

    fun clearAuditLogs() {
        viewModelScope.launch { repository.clearAuditLogs() }
    }

    companion object {
        fun provideFactory(
            repository: AthensRepository,
            voiceCortexCoordinator: VoiceCortexCoordinator
        ): ViewModelProvider.Factory {
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return AthensViewModel(repository, voiceCortexCoordinator) as T
                }
            }
        }
    }
}
