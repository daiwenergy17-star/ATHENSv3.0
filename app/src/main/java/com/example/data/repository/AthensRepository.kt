package com.example.data.repository

import android.net.Uri
import com.example.core.ai.AmmsModelManager
import com.example.core.ai.GeminiRestClient
import com.example.core.ai.VisionAnalysisResult
import com.example.core.ai.IntelligenceRouter
import com.example.core.ai.LocalEngineState
import com.example.core.ai.LocalInferenceEngine
import com.example.core.ai.ModelDownloadProgress
import com.example.core.ai.RouterStreamEvent
import com.example.core.telemetry.DeviceTelemetryCollector
import com.example.core.telemetry.DeviceTelemetrySnapshot
import com.example.data.local.AthensDatabase
import com.example.data.local.AuditLogEntity
import com.example.data.local.BritishWitLevel
import com.example.data.local.ChatMessageEntity
import com.example.data.local.LocalModelEntity
import com.example.data.local.RoutingPolicy
import com.example.data.local.SovereignPreferences
import com.example.data.local.SovereignSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

class AthensRepository(
    private val database: AthensDatabase,
    private val preferences: SovereignPreferences,
    private val telemetryCollector: DeviceTelemetryCollector,
    private val router: IntelligenceRouter,
    private val ammsModelManager: AmmsModelManager,
    private val localInferenceEngine: LocalInferenceEngine,
    private val geminiRestClient: GeminiRestClient
) {
    val settingsFlow: Flow<SovereignSettings> = preferences.settingsFlow
    val chatMessagesFlow: Flow<List<ChatMessageEntity>> = database.chatDao().observeMessages()
    val modelsFlow: Flow<List<LocalModelEntity>> = ammsModelManager.modelsFlow
    val auditLogsFlow: Flow<List<AuditLogEntity>> = database.auditLogDao().observeAuditLogs()
    val localEngineState: StateFlow<LocalEngineState> = localInferenceEngine.state
    val downloadProgress: StateFlow<ModelDownloadProgress?> = ammsModelManager.downloadProgress

    suspend fun initializeDefaults() {
        ammsModelManager.ensureSeedCatalog(AthensDatabase.defaultCatalogModels)
    }

    fun captureTelemetry(): DeviceTelemetrySnapshot = telemetryCollector.capture()

    suspend fun setRoutingPolicy(policy: RoutingPolicy) = preferences.setRoutingPolicy(policy)
    suspend fun setGeminiModelId(modelId: String) = preferences.setGeminiModelId(modelId)
    suspend fun setCustomGeminiApiKey(apiKey: String) = preferences.setCustomGeminiApiKey(apiKey)
    suspend fun setPreferredBackend(backend: String) = preferences.setPreferredBackend(backend)
    suspend fun setWitLevel(level: BritishWitLevel) = preferences.setWitLevel(level)
    suspend fun setVoiceAutoSpeak(enabled: Boolean) = preferences.setVoiceAutoSpeak(enabled)
    suspend fun setHandsFreeBargeIn(enabled: Boolean) = preferences.setHandsFreeBargeIn(enabled)
    suspend fun setVoiceLanguageTag(tag: String) = preferences.setVoiceLanguageTag(tag)
    suspend fun setFloatingHudEnabled(enabled: Boolean) = preferences.setFloatingHudEnabled(enabled)

    suspend fun testGeminiConnection(): Result<String> {
        val settings = preferences.currentSettings()
        return geminiRestClient.testConnection(
            apiKey = settings.resolveEffectiveApiKey(),
            modelId = settings.geminiModelId
        )
    }

    suspend fun sendUserMessageAndStream(prompt: String): Flow<RouterStreamEvent> {
        val history = database.chatDao().getRecentMessages(14).reversed()
        database.chatDao().insertMessage(
            ChatMessageEntity(
                role = "user",
                content = prompt,
                engineSource = "SYSTEM"
            )
        )
        return router.dispatch(prompt, history)
    }

    suspend fun persistModelResponse(
        content: String,
        engineSource: String,
        toolCallsJson: String,
        latencyMs: Long
    ) {
        database.chatDao().insertMessage(
            ChatMessageEntity(
                role = "model",
                content = content,
                engineSource = engineSource,
                toolCallsJson = toolCallsJson,
                latencyMs = latencyMs
            )
        )
    }


    suspend fun analyzeImage(prompt: String, imageBase64: String): Result<VisionAnalysisResult> {
        val cleanPrompt = prompt.trim().ifBlank { GeminiRestClient.DEFAULT_VISION_PROMPT }
        val settings = preferences.currentSettings()
        database.chatDao().insertMessage(
            ChatMessageEntity(role = "user", content = "📷 $cleanPrompt", engineSource = "SYSTEM")
        )
        val result = geminiRestClient.generateContentWithImage(
            apiKey = settings.resolveEffectiveApiKey(),
            modelId = settings.geminiModelId,
            witLevel = settings.witLevel,
            userPrompt = cleanPrompt,
            imageBase64 = imageBase64
        )
        result.onSuccess { vision ->
            database.chatDao().insertMessage(
                ChatMessageEntity(
                    role = "model",
                    content = vision.reply,
                    engineSource = "CLOUD_GEMINI",
                    latencyMs = vision.latencyMs
                )
            )
        }
        return result
    }

    suspend fun recordVisionAudit(actionName: String, success: Boolean, durationMs: Long, details: String) {
        database.auditLogDao().insertLog(
            AuditLogEntity(
                category = "VISION",
                actionName = actionName.take(120),
                inputPayload = "",
                outputPayload = details.take(500),
                success = success,
                durationMs = durationMs.coerceAtLeast(0L)
            )
        )
    }

    suspend fun clearChatHistory() = database.chatDao().clearMessages()

    suspend fun importLocalModel(uri: Uri, expectedSha256: String, backend: String) =
        ammsModelManager.importModelFromUri(uri, expectedSha256, backend)

    suspend fun downloadModel(
        modelId: String,
        customName: String? = null,
        url: String,
        expectedSha256: String = "",
        backend: String = "CPU"
    ) = ammsModelManager.downloadAndVerifyModel(modelId, customName, url, expectedSha256, backend)

    suspend fun loadModel(modelId: String, backendOverride: String? = null) =
        ammsModelManager.loadModel(modelId, backendOverride)

    suspend fun unloadModel() = ammsModelManager.unloadActiveModel()

    suspend fun deleteLocalModel(modelId: String) = ammsModelManager.deleteLocalFile(modelId)

    suspend fun clearAuditLogs() = database.auditLogDao().clearLogs()
}
