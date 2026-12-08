package com.example.core.ai

import android.os.SystemClock
import com.example.core.memory.TotalRecallMemoryManager
import com.example.core.telemetry.DeviceTelemetryCollector
import com.example.core.tools.ToolExecutionEvent
import com.example.core.vision.SensoryCortexManager
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.ChatMessageEntity
import com.example.data.local.RoutingPolicy
import com.example.data.local.SovereignPreferences
import com.example.data.local.SovereignSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

enum class ResolvedEngine {
    CLOUD_GEMINI,
    LOCAL_LITERT
}

sealed interface RouterStreamEvent {
    data class RouteSelected(val engine: ResolvedEngine, val reason: String) : RouterStreamEvent
    data class StatusPhase(val badge: String, val message: String, val role: String = "SYSTEM") : RouterStreamEvent
    data class Retrying(val attempt: Int, val maxRetries: Int, val message: String) : RouterStreamEvent
    data class ToolExecuted(val event: ToolExecutionEvent) : RouterStreamEvent
    data class TextDelta(val chunk: String) : RouterStreamEvent
    data class Completed(
        val engine: ResolvedEngine,
        val fullText: String,
        val toolsUsed: List<ToolExecutionEvent>,
        val latencyMs: Long
    ) : RouterStreamEvent
    data class Failed(val errorMessage: String) : RouterStreamEvent
}

class IntelligenceRouter(
    private val preferences: SovereignPreferences,
    private val telemetryCollector: DeviceTelemetryCollector,
    private val geminiRestClient: GeminiRestClient,
    private val localInferenceEngine: LocalInferenceEngine,
    private val auditLogDao: AuditLogDao,
    private val totalRecallMemoryManager: TotalRecallMemoryManager? = null,
    private val sensoryCortexManager: SensoryCortexManager? = null
) {
    fun decideRoute(
        settings: SovereignSettings,
        isOnline: Boolean,
        isLocalLoaded: Boolean,
        @Suppress("UNUSED_PARAMETER") prompt: String
    ): Pair<ResolvedEngine?, String> {
        val hasCloudKey = settings.hasValidGeminiKey
        return when (settings.routingPolicy) {
            RoutingPolicy.LOCAL_ONLY -> {
                if (isLocalLoaded) {
                    ResolvedEngine.LOCAL_LITERT to "Forced LOCAL_ONLY policy via LiteRT-LM"
                } else {
                    null to "โหมด LOCAL_ONLY ถูกเลือกไว้ แต่ยังไม่มีโมเดล LiteRT-LM โหลดอยู่ในหน่วยความจำครับนายท่าน (กรุณาโหลดโมเดลในหน้า AMMS)"
                }
            }
            RoutingPolicy.CLOUD_ONLY -> {
                when {
                    !isOnline ->
                        null to "โหมด CLOUD_ONLY ต้องการการเชื่อมต่ออินเทอร์เน็ต แต่ขณะนี้อุปกรณ์ Offline อยู่ครับนายท่าน"
                    !hasCloudKey ->
                        null to "โหมด CLOUD_ONLY ต้องการ Gemini API Key ครับนายท่าน กรุณาตั้งค่าใน Secrets Panel หรือป้อนในหน้า Model Manager (AMMS)"
                    else ->
                        ResolvedEngine.CLOUD_GEMINI to "Forced CLOUD_ONLY policy via Gemini REST (${settings.geminiModelId})"
                }
            }
            RoutingPolicy.AUTO -> {
                when {
                    !isOnline && isLocalLoaded ->
                        ResolvedEngine.LOCAL_LITERT to "AUTO routed to Local LiteRT-LM (Device Offline)"
                    isOnline && hasCloudKey ->
                        ResolvedEngine.CLOUD_GEMINI to "AUTO routed to Gemini REST (${settings.geminiModelId})"
                    isLocalLoaded ->
                        ResolvedEngine.LOCAL_LITERT to "AUTO fallback to Local LiteRT-LM (${if (!isOnline) "Offline" else "No Cloud Key"})"
                    !isOnline ->
                        null to "อุปกรณ์ Offline และยังไม่มีโมเดล Local LiteRT-LM โหลดอยู่ครับนายท่าน"
                    else ->
                        null to "ยังไม่มี Gemini API Key และยังไม่มีโมเดล Local LiteRT-LM โหลดอยู่ครับนายท่าน กรุณาป้อน API Key หรือโหลดโมเดลในหน้า AMMS"
                }
            }
        }
    }

    fun dispatch(
        prompt: String,
        history: List<ChatMessageEntity>
    ): Flow<RouterStreamEvent> = flow {
        val start = SystemClock.elapsedRealtime()
        val settings = preferences.currentSettings()
        val telemetry = telemetryCollector.capture()
        val localState = localInferenceEngine.state.value

        val (resolvedEngine, reason) = decideRoute(
            settings = settings,
            isOnline = telemetry.isOnline,
            isLocalLoaded = localState.isLoaded,
            prompt = prompt
        )

        if (resolvedEngine == null) {
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "ROUTER",
                    actionName = "route_blocked",
                    inputPayload = prompt.take(200),
                    outputPayload = reason,
                    success = false,
                    durationMs = SystemClock.elapsedRealtime() - start
                )
            )
            emit(RouterStreamEvent.Failed(reason))
            return@flow
        }

        auditLogDao.insertLog(
            AuditLogEntity(
                category = "ROUTER",
                actionName = "route_${resolvedEngine.name}",
                inputPayload = prompt.take(200),
                outputPayload = reason,
                success = true,
                durationMs = 1L
            )
        )
        emit(RouterStreamEvent.RouteSelected(resolvedEngine, reason))
        val phaseBadge = if (resolvedEngine == ResolvedEngine.CLOUD_GEMINI) "GEMINI ANALYST" else "QWEN CODER"
        val phaseText = if (resolvedEngine == ResolvedEngine.CLOUD_GEMINI) {
            "GEMINI ANALYST กำลังคิดและวิเคราะห์..."
        } else {
            "QWEN CODER (Local) กำลังประมวลผล..."
        }
        emit(RouterStreamEvent.StatusPhase(badge = phaseBadge, message = phaseText, role = resolvedEngine.name))

        try {
            when (resolvedEngine) {
                ResolvedEngine.CLOUD_GEMINI -> {
                    val pendingVisual = sensoryCortexManager?.peekPendingAttachment()
                    val lastVisualSummary = sensoryCortexManager?.snapshot?.value?.lastVisualSummary.orEmpty()
                    val memoryContext = runCatching {
                        totalRecallMemoryManager?.buildCrossContextBlock(
                            userPrompt = prompt,
                            activeVisualSummary = lastVisualSummary,
                            pendingVisualSource = pendingVisual?.sourceType
                        ).orEmpty()
                    }.getOrDefault("")

                    geminiRestClient.streamConversation(
                        apiKey = settings.resolveEffectiveApiKey(),
                        modelId = settings.geminiModelId,
                        witLevel = settings.witLevel,
                        history = history,
                        userPrompt = prompt,
                        automaticToolCalling = settings.automaticToolCalling,
                        memoryContext = memoryContext,
                        visualAttachment = pendingVisual
                    ).collect { ev ->
                        when (ev) {
                            is CloudStreamEvent.Retrying -> emit(
                                RouterStreamEvent.Retrying(ev.attempt, ev.maxRetries, ev.message)
                            )
                            is CloudStreamEvent.TextDelta -> emit(RouterStreamEvent.TextDelta(ev.chunk))
                            is CloudStreamEvent.ToolInvoked -> emit(RouterStreamEvent.ToolExecuted(ev.event))
                            is CloudStreamEvent.Completed -> {
                                if (pendingVisual != null) {
                                    sensoryCortexManager?.let { sensoryManager ->
                                        sensoryManager.clearPendingAttachmentIfMatches(pendingVisual.capturedAtMs)
                                        sensoryManager.recordVisualAnalysisSummary(
                                            sourceType = pendingVisual.sourceType,
                                            userPrompt = prompt,
                                            modelSummary = ev.fullText
                                        )
                                    }
                                }
                                val elapsed = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                                emit(
                                    RouterStreamEvent.Completed(
                                        engine = ResolvedEngine.CLOUD_GEMINI,
                                        fullText = ev.fullText,
                                        toolsUsed = ev.toolsUsed,
                                        latencyMs = elapsed
                                    )
                                )
                            }
                        }
                    }
                }
                ResolvedEngine.LOCAL_LITERT -> {
                    // LOCAL receives bounded text history (max 2 turns x 250 chars) and constructs ChatML in Kotlin.
                    // No Conversation/Jinja rendering occurs at the LiteRT-LM boundary.
                    val localMemoryContext = runCatching {
                        totalRecallMemoryManager?.buildCrossContextBlock(
                            userPrompt = prompt,
                            activeVisualSummary = sensoryCortexManager?.snapshot?.value?.lastVisualSummary.orEmpty(),
                            maxChars = 300
                        ).orEmpty()
                    }.getOrDefault("")
                    val localPlainTextPrompt = runCatching { prompt.trim() }.getOrDefault("")
                    val localHistory = history
                        .filter { message ->
                            message.role.equals("user", ignoreCase = true) ||
                                message.role.equals("model", ignoreCase = true) ||
                                message.role.equals("assistant", ignoreCase = true)
                        }
                        .takeLast(LocalInferenceEngine.MAX_LOCAL_HISTORY_TURNS)
                        .map { message ->
                            LocalChatTurn(
                                role = message.role,
                                content = message.content.trim().take(LocalInferenceEngine.MAX_LOCAL_HISTORY_CHARS)
                            )
                        }

                    localInferenceEngine.streamPrompt(
                        prompt = localPlainTextPrompt,
                        witLevel = settings.witLevel,
                        automaticToolCalling = settings.automaticToolCalling,
                        memoryContext = localMemoryContext,
                        history = localHistory
                    ).collect { ev ->
                        when (ev) {
                            is LocalStreamEvent.TextDelta -> emit(RouterStreamEvent.TextDelta(ev.chunk))
                            is LocalStreamEvent.ToolInvoked -> emit(RouterStreamEvent.ToolExecuted(ev.event))
                            is LocalStreamEvent.Completed -> {
                                val elapsed = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                                emit(
                                    RouterStreamEvent.Completed(
                                        engine = ResolvedEngine.LOCAL_LITERT,
                                        fullText = ev.fullText,
                                        toolsUsed = ev.toolsUsed,
                                        latencyMs = elapsed
                                    )
                                )
                            }
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val errMsg = e.localizedMessage ?: "Hybrid AI execution error"
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "ROUTER",
                    actionName = "execution_error",
                    inputPayload = prompt.take(200),
                    outputPayload = errMsg,
                    success = false,
                    durationMs = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                )
            )
            emit(RouterStreamEvent.Failed(errMsg))
        }
    }
}
