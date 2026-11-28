package com.example.core.ai

import android.os.SystemClock
import com.example.core.telemetry.DeviceTelemetryCollector
import com.example.core.tools.ToolExecutionEvent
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
    private val auditLogDao: AuditLogDao
) {
    fun decideRoute(
        settings: SovereignSettings,
        isOnline: Boolean,
        isLocalLoaded: Boolean,
        prompt: String
    ): Pair<ResolvedEngine?, String> {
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
                    !isOnline -> null to "โหมด CLOUD_ONLY ต้องการการเชื่อมต่ออินเทอร์เน็ต แต่ขณะนี้อุปกรณ์ Offline อยู่ครับนายท่าน"
                    !settings.hasValidGeminiKey -> null to "ยังไม่ได้กำหนด Gemini API Key ครับนายท่าน กรุณาเพิ่ม Key ใน Secrets Panel หรือในหน้า AMMS Settings"
                    else -> ResolvedEngine.CLOUD_GEMINI to "Forced CLOUD_ONLY policy via ${settings.geminiModelId}"
                }
            }
            RoutingPolicy.AUTO -> {
                val prefersOffline = !isOnline
                val quickLocalCue = isLocalLoaded && prompt.length < 120 && !settings.hasValidGeminiKey
                when {
                    prefersOffline && isLocalLoaded ->
                        ResolvedEngine.LOCAL_LITERT to "AUTO routed to Local LiteRT-LM (Device Offline)"
                    quickLocalCue ->
                        ResolvedEngine.LOCAL_LITERT to "AUTO routed to Local LiteRT-LM (Cloud Key absent)"
                    isOnline && settings.hasValidGeminiKey ->
                        ResolvedEngine.CLOUD_GEMINI to "AUTO routed to Cloud Gemini (${settings.geminiModelId})"
                    isLocalLoaded ->
                        ResolvedEngine.LOCAL_LITERT to "AUTO fallback to Local LiteRT-LM"
                    else ->
                        null to "ทั้ง Cloud Gemini (ไม่มี API Key/Offline) และ Local LiteRT-LM (ยังไม่โหลดโมเดล) ยังไม่พร้อมใช้งานครับนายท่าน"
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

        try {
            when (resolvedEngine) {
                ResolvedEngine.CLOUD_GEMINI -> {
                    geminiRestClient.streamConversation(
                        apiKey = settings.resolveEffectiveApiKey(),
                        modelId = settings.geminiModelId,
                        witLevel = settings.witLevel,
                        history = history,
                        userPrompt = prompt,
                        automaticToolCalling = settings.automaticToolCalling
                    ).collect { ev ->
                        when (ev) {
                            is CloudStreamEvent.TextDelta -> emit(RouterStreamEvent.TextDelta(ev.chunk))
                            is CloudStreamEvent.ToolInvoked -> emit(RouterStreamEvent.ToolExecuted(ev.event))
                            is CloudStreamEvent.Completed -> {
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
                    localInferenceEngine.streamPrompt(
                        prompt = prompt,
                        witLevel = settings.witLevel,
                        automaticToolCalling = settings.automaticToolCalling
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
