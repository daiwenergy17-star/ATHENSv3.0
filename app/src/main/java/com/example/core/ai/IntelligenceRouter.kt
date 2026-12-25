package com.example.core.ai

import android.os.SystemClock
import kotlin.text.Regex
import com.example.core.memory.TotalRecallMemoryManager
import com.example.core.ai.CloudChatMessage
import com.example.core.ai.CloudChatRequest
import com.example.core.ai.CloudProviderPreset
import com.example.core.ai.CloudRoutingPriority
import com.example.core.ai.UniversalCloudRestClient
import com.example.core.persona.AthensPersona
import com.example.core.telemetry.DeviceTelemetryCollector
import com.example.core.telemetry.DeviceTelemetrySnapshot
import com.example.core.tools.SovereignToolRegistry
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
import java.util.Locale

enum class ResolvedEngine {
    CLOUD_GEMINI,
    CLOUD_UNIVERSAL,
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
    private val sensoryCortexManager: SensoryCortexManager? = null,
    private val toolRegistry: SovereignToolRegistry? = null,
    private val universalCloudRestClient: UniversalCloudRestClient? = null
) {
    // Failover client carries the tool registry so Universal Cloud requests keep full tool access.
    private val resolvedUniversalCloudClient: UniversalCloudRestClient by lazy {
        universalCloudRestClient ?: UniversalCloudRestClient(toolRegistry = toolRegistry)
    }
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
                val failoverOrder = cloudFailoverOrder(settings)
                when {
                    !isOnline ->
                        null to "โหมด CLOUD_ONLY ต้องการการเชื่อมต่ออินเทอร์เน็ต แต่ขณะนี้อุปกรณ์ Offline อยู่ครับนายท่าน"
                    failoverOrder.firstOrNull() == "LITERT" ->
                        null to "โหมด CLOUD_ONLY ต้องการ Cloud Provider ที่ตั้งค่าพร้อมใช้งาน"
                    failoverOrder.firstOrNull() == "GEMINI" && settings.hasValidGeminiKey ->
                        ResolvedEngine.CLOUD_GEMINI to "Forced CLOUD_ONLY policy via Gemini (primary cloud provider with valid key)"
                    else ->
                        ResolvedEngine.CLOUD_UNIVERSAL to "Forced CLOUD_ONLY policy via configured cloud failover"
                }
            }
            RoutingPolicy.AUTO -> {
                val failoverOrder = cloudFailoverOrder(settings)
                val firstFailover = failoverOrder.firstOrNull()
                when {
                    !isOnline && isLocalLoaded ->
                        ResolvedEngine.LOCAL_LITERT to "AUTO routed to Local LiteRT-LM (Device Offline)"
                    isOnline && firstFailover == "GEMINI" && settings.hasValidGeminiKey ->
                        ResolvedEngine.CLOUD_GEMINI to "AUTO routed to Gemini (primary cloud provider with valid key)"
                    isOnline && firstFailover != null && firstFailover != "LITERT" ->
                        ResolvedEngine.CLOUD_UNIVERSAL to "AUTO routed via cloud failover (hub: $firstFailover)"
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

        if (isDeviceStatusQuery(prompt)) {
            val answer = buildDeterministicDeviceAnswer(telemetry)
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "ROUTER",
                    actionName = "route_local_engine",
                    inputPayload = prompt.take(200),
                    outputPayload = "deterministic_device_telemetry",
                    success = true,
                    durationMs = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                )
            )
            emit(RouterStreamEvent.RouteSelected(ResolvedEngine.LOCAL_LITERT, "Deterministic device telemetry (local pre-execution)"))
            emit(RouterStreamEvent.StatusPhase(badge = "LOCAL_ENGINE", message = "อ่านค่า Telemetry จริงจากอุปกรณ์...", role = "TELEMETRY"))
            emit(RouterStreamEvent.TextDelta(answer))
            emit(RouterStreamEvent.Completed(ResolvedEngine.LOCAL_LITERT, answer, emptyList(), (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)))
            return@flow
        }
        if (isCapabilityQuestion(prompt)) {
            val report = buildCapabilityReport(toolRegistry?.registeredToolNames().orEmpty())
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "ROUTER",
                    actionName = "route_local_engine",
                    inputPayload = prompt.take(200),
                    outputPayload = "deterministic_capability_report",
                    success = true,
                    durationMs = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                )
            )
            emit(RouterStreamEvent.RouteSelected(ResolvedEngine.LOCAL_LITERT, "Deterministic capability report (tool registry)"))
            emit(RouterStreamEvent.StatusPhase(badge = "LOCAL_ENGINE", message = "อ่านรายการ Tool ที่ลงทะเบียนจริง...", role = "TOOL REGISTRY"))
            emit(RouterStreamEvent.TextDelta(report))
            emit(RouterStreamEvent.Completed(ResolvedEngine.LOCAL_LITERT, report, emptyList(), (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)))
            return@flow
        }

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
        val phaseBadge = when (resolvedEngine) {
            ResolvedEngine.CLOUD_GEMINI -> "GEMINI ANALYST"
            ResolvedEngine.CLOUD_UNIVERSAL -> "UNIVERSAL CLOUD"
            ResolvedEngine.LOCAL_LITERT -> "LOCAL_ENGINE"
        }
        val phaseText = when (resolvedEngine) {
            ResolvedEngine.CLOUD_GEMINI -> "GEMINI ANALYST กำลังคิดและวิเคราะห์..."
            ResolvedEngine.CLOUD_UNIVERSAL -> "UNIVERSAL CLOUD กำลังเลือก Provider สำรอง..."
            ResolvedEngine.LOCAL_LITERT -> "LOCAL_ENGINE กำลังประมวลผลด้วย Local Qwen บนเครื่อง..."
        }
        emit(RouterStreamEvent.StatusPhase(badge = phaseBadge, message = phaseText, role = resolvedEngine.name))

        try {
            when (resolvedEngine) {
                ResolvedEngine.CLOUD_GEMINI -> {
                    val pendingVisual = sensoryCortexManager?.peekPendingAttachment()
                    val lastVisualSummary = sensoryCortexManager?.snapshot?.value?.lastVisualSummary.orEmpty()
                    // Suppress memory context for trivial greetings/pings (short-prompt guard)
                    val memoryContext = if (AthensPersona.shouldSuppressMemoryContext(prompt)) {
                        ""
                    } else {
                        runCatching {
                            totalRecallMemoryManager?.buildCrossContextBlock(
                                userPrompt = prompt,
                                activeVisualSummary = lastVisualSummary,
                                pendingVisualSource = pendingVisual?.sourceType
                            ).orEmpty()
                        }.getOrDefault("")
                    }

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
                ResolvedEngine.CLOUD_UNIVERSAL -> {
                    val (response, servedEngine) = executeUniversalFailover(prompt, history, settings)
                    if (servedEngine == ResolvedEngine.LOCAL_LITERT) {
                        emit(
                            RouterStreamEvent.StatusPhase(
                                badge = "LOCAL_FALLBACK",
                                message = "Cloud ไม่พร้อม — ตอบด้วย Local Qwen บนเครื่อง (LOCAL_FALLBACK)...",
                                role = "LOCAL_FALLBACK"
                            )
                        )
                    }
                    emit(RouterStreamEvent.TextDelta(response))
                    emit(RouterStreamEvent.Completed(servedEngine, response, emptyList(), (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)))
                }
                ResolvedEngine.LOCAL_LITERT -> {
                    // LOCAL receives bounded text history (max 2 turns x 250 chars) and constructs ChatML in Kotlin.
                    // No Conversation/Jinja rendering occurs at the LiteRT-LM boundary.
                    // Suppress memory context for trivial greetings/pings (short-prompt guard)
                    val localMemoryContext = if (AthensPersona.shouldSuppressMemoryContext(prompt)) {
                        ""
                    } else {
                        runCatching {
                            totalRecallMemoryManager?.buildCrossContextBlock(
                                userPrompt = prompt,
                                activeVisualSummary = sensoryCortexManager?.snapshot?.value?.lastVisualSummary.orEmpty(),
                                maxChars = 300
                            ).orEmpty()
                        }.getOrDefault("")
                    }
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

    private suspend fun executeUniversalFailover(prompt: String, history: List<ChatMessageEntity>, settings: SovereignSettings): Pair<String, ResolvedEngine> {
        val pendingVisual = sensoryCortexManager?.peekPendingAttachment()
        val lastVisualSummary = sensoryCortexManager?.snapshot?.value?.lastVisualSummary.orEmpty()
        // Suppress memory context for trivial greetings/pings (short-prompt guard)
        val memoryContext = if (AthensPersona.shouldSuppressMemoryContext(prompt)) {
            ""
        } else {
            runCatching {
                totalRecallMemoryManager?.buildCrossContextBlock(
                    userPrompt = prompt,
                    activeVisualSummary = lastVisualSummary,
                    pendingVisualSource = pendingVisual?.sourceType
                ).orEmpty()
            }.getOrDefault("")
        }
        val systemPrompt = AthensPersona.buildSystemInstruction(settings.witLevel, memoryContext, prompt = prompt)
        // Track cloud failures separately so Gemini 404 doesn't mask the real primary provider error
        var cloudFailed = false
        var lastCloudException: Exception? = null
        var primaryCloudException: Exception? = null
        val primaryProviderName = settings.activeProvider.name
        return runCatching {
            executeFailoverSequence(cloudFailoverOrder(settings)) { candidate ->
            when (candidate) {
                "GEMINI" -> {
                    try {
                        val text = StringBuilder()
                        var completed = ""
                        geminiRestClient.streamConversation(
                            apiKey = settings.resolveEffectiveApiKey(),
                            modelId = settings.geminiModelId,
                            witLevel = settings.witLevel,
                            history = history,
                            userPrompt = prompt,
                            automaticToolCalling = settings.automaticToolCalling,
                            memoryContext = memoryContext
                        ).collect { event ->
                            when (event) {
                                is CloudStreamEvent.TextDelta -> text.append(event.chunk)
                                is CloudStreamEvent.Completed -> completed = event.fullText
                                else -> Unit
                            }
                        }
                        completed.ifBlank { text.toString() }.ifBlank {
                            throw IllegalStateException("Gemini returned an empty response")
                        } to ResolvedEngine.CLOUD_GEMINI
                    } catch (e: Exception) {
                        cloudFailed = true
                        lastCloudException = e
                        throw e
                    }
                }
                "LITERT" -> {
                    // Bug #1 surgical fix: if cloud already failed and local LiteRT-LM is not loaded,
                    // skip LITERT so the real cloud error propagates instead of "LiteRT-LM is not loaded"
                    if (cloudFailed && !localInferenceEngine.state.value.isLoaded) {
                        throw lastCloudException ?: primaryCloudException ?: IllegalStateException("LiteRT-LM is not loaded")
                    }
                    check(localInferenceEngine.state.value.isLoaded) { "LiteRT-LM is not loaded" }
                    val output = StringBuilder()
                    localInferenceEngine.streamPrompt(prompt, settings.witLevel, settings.automaticToolCalling).collect { event ->
                        when (event) {
                            is LocalStreamEvent.TextDelta -> output.append(event.chunk)
                            is LocalStreamEvent.Completed -> if (output.isEmpty()) output.append(event.fullText)
                            else -> Unit
                        }
                    }
                    output.toString().ifBlank { throw IllegalStateException("LiteRT-LM returned no output") } to ResolvedEngine.LOCAL_LITERT
                }
                else -> {
                    try {
                        val provider = CloudProviderPreset.entries.firstOrNull { it.name == candidate }
                            ?: throw IllegalArgumentException("Unknown cloud provider")
                        val client = resolvedUniversalCloudClient
                        val key = preferences.getCloudProviderApiKey(provider)
                        val base = if (provider == CloudProviderPreset.CUSTOM_OPENAI) settings.customCloudBaseUrl else provider.defaultBaseUrl
                        check(!provider.requiresApiKey || key.isNotBlank()) { "Provider API key is unavailable" }
                        val messages = history.takeLast(12).map {
                            CloudChatMessage(if (it.role.equals("model", true)) "assistant" else it.role, it.content)
                        } + CloudChatMessage("user", prompt)
                        val effectiveModel = settings.primaryModel.takeIf { it.isNotBlank() }
                            ?: settings.providerModelCache[provider.name]?.firstOrNull()
                            ?: provider.defaultModel
                        client.chat(CloudChatRequest(
                            provider = provider,
                            model = effectiveModel,
                            messages = messages,
                            baseUrl = base,
                            apiKey = key,
                            systemPrompt = systemPrompt,
                            fallbackModel = settings.fastFallbackModel
                        )).text to ResolvedEngine.CLOUD_UNIVERSAL
                    } catch (e: Exception) {
                        cloudFailed = true
                        lastCloudException = e
                        // Record primary provider error separately so it isn't masked by Gemini/LITERT errors
                        if (candidate == primaryProviderName) {
                            primaryCloudException = e
                        }
                        throw e
                    }
                }
            }
    }
        }.getOrElse { e ->
            throw (primaryCloudException ?: lastCloudException ?: e)
        }
    }

}

internal fun cloudFailoverOrder(settings: SovereignSettings): List<String> {
    fun ready(provider: CloudProviderPreset): Boolean =
        if (provider == CloudProviderPreset.CUSTOM_OPENAI) {
            val base = settings.customCloudBaseUrl.trim()
            (base.startsWith("https://") || base.startsWith("http://")) &&
                base.removePrefix("https://").removePrefix("http://").isNotBlank()
        } else settings.providerApiKeyAvailability[provider.name] == true
    val hub = buildList {
        if (ready(settings.activeProvider)) add(settings.activeProvider.name)
        settings.secondaryFailoverProvider?.takeIf { it != settings.activeProvider && ready(it) }?.let { add(it.name) }
    }
    return if (settings.cloudRoutingPriority == CloudRoutingPriority.UNIVERSAL_HUB_FIRST) {
        hub + (if (settings.hasValidGeminiKey) listOf("GEMINI") else emptyList()) + "LITERT"
    } else {
        (if (settings.hasValidGeminiKey) listOf("GEMINI") else emptyList()) + hub + "LITERT"
    }
}

internal suspend fun <T, R> executeFailoverSequence(candidates: List<T>, attempt: suspend (T) -> R): R {
    var lastFailure: Exception? = null
    for (candidate in candidates) {
        try { return attempt(candidate) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { lastFailure = failure }
    }
    throw lastFailure ?: IllegalStateException("Failover chain has no candidates")
}

private val DEVICE_STATUS_KEYWORDS = listOf(
    "เช็คแบต", "แบตเหลือ", "แบตเตอรี่", "ตรวจสอบเครื่อง", "เช็คเครื่อง", "สถานะเครื่อง", "เครื่องร้อน",
    "อุณหภูมิ", "เช็คระบบ", "เช็คแรม", "แรม", "ram", "storage", "พื้นที่เก็บข้อมูล",
    "battery", "battery status", "device status", "check device", "check battery", "temperature", "charging"
)

internal fun isDeviceStatusQuery(prompt: String): Boolean {
    val lower = prompt.lowercase()
    return DEVICE_STATUS_KEYWORDS.any { keyword ->
        if (keyword.contains(" ")) {
            lower.contains(keyword) // multi-word phrase: substring match is safe
        } else {
            // single word: word boundary so "ram" does not match program/camera/telegram/etc.
            Regex("\\b${Regex.escape(keyword)}\\b").containsMatchIn(lower)
        }
    }
}

internal fun buildDeterministicDeviceAnswer(t: DeviceTelemetrySnapshot): String {
    val temp = String.format(Locale.US, "%.1f", t.batteryTempCelsius)
    val storage = String.format(Locale.US, "%.1f", t.freeStorageGb) + " / " +
        String.format(Locale.US, "%.1f", t.totalStorageGb) + " GB"
    val heatNote = if (t.batteryTempCelsius > 42.0) " — ร้อนเกินปกติ ควรลดการใช้งานหนัก" else ""
    return buildString {
        append("สถานะเครื่องจริงขณะนี้ครับนายท่าน:\n")
        append("- รุ่น: ${t.deviceModel} (Android ${t.androidVersion}, ${t.cpuCores} คอร์)\n")
        append("- แบตเตอรี่: ${t.batteryPercent}% ${if (t.isCharging) "กำลังชาร์จ" else "ไม่ได้ชาร์จ"} อุณหภูมิ $temp°C$heatNote\n")
        append("- RAM: ใช้ไป ${t.ramUsagePercent}% (เหลือ ${t.availableRamMb} MB จาก ${t.totalRamMb} MB)\n")
        append("- พื้นที่เก็บข้อมูล: เหลือ $storage\n")
        append("- เครือข่าย: ${t.networkStatus} (${if (t.isOnline) "ออนไลน์" else "ออฟไลน์"})\n")
        append("ครับนายท่าน")
    }
}

internal fun isCapabilityQuestion(prompt: String): Boolean {
    val lower = prompt.lowercase()
    return listOf(
        "ทำอะไรได้บ้าง", "ทำอะไรได้", "ฟีเจอร์", "ความสามารถ", "มีทูลอะไร", "มี tool อะไร",
        "tool อะไรได้บ้าง", "เรียกทูล", "ทูลอะไร", "what can you do", "your capabilities",
        "list your tools", "what tools"
    ).any { lower.contains(it) }
}

internal fun buildCapabilityReport(registeredTools: Set<String>): String {
    val categories = listOf(
        "สมองกลาง & ฝูงซับเอเจนต์" to listOf(
            "delegate_to_sub_agents", "create_sub_agent", "list_sub_agents", "delete_sub_agent",
            "cancel_sub_agents", "run_closed_loop_swarm", "run_autonomous_task", "list_autonomous_tasks"
        ),
        "ความจำ & ค้นคว้าเว็บสด" to listOf(
            "search_total_recall_memory", "save_memory_note", "summarize_recent_context",
            "search_web_live", "fetch_webpage_text", "get_global_weather", "inspect_self_code"
        ),
        "ควบคุมหน้าจอ/แอปแบบสด" to listOf(
            "read_screen_ui", "click_ui_element", "input_ui_text", "scroll_screen", "global_nav_action",
            "open_app", "tap_screen_coordinates", "swipe_screen_gesture", "type_text_on_screen", "tap_element_by_text"
        ),
        "เชลล์/ไฟล์/เทอร์มักซ์/โอเพนโค้ด" to listOf(
            "execute_system_shell", "execute_ssh_command", "execute_with_escalation", "termux_api_action",
            "delegate_to_opencode", "http_webhook_request", "install_universal_plugin",
            "execute_dynamic_plugin_tool", "run_protocol", "list_protocols"
        ),
        "รับรู้ร่างกายเครื่อง & คิดแทนเชิงรุก" to listOf(
            "get_device_telemetry", "get_current_datetime", "test_proactive_alert"
        ),
        "ตรวจสอบ/พัฒนา/รักษาตนเอง" to listOf(
            "verify_code_with_gemini", "delegate_to_qwen_coder", "check_ci_build_status", "propose_self_patch",
            "trigger_self_ota_update", "get_model_status", "evaluate_math_or_unit"
        )
    )
    val lines = categories.map { (name, tools) ->
        val actual = tools.filter { it in registeredTools }
        "• $name: " + if (actual.isEmpty()) "(ยังไม่ได้ลงทะเบียน)" else actual.joinToString(", ")
    }
    return buildString {
        append("ATHENS รายงานความสามารถจริงจาก Tool Registry ปัจจุบันครับนายท่าน (6 หมวด):\n")
        append(lines.joinToString("\n"))
        append("\nรวม ${registeredTools.size} tools ที่ลงทะเบียนจริงครับนายท่าน")
    }
}
