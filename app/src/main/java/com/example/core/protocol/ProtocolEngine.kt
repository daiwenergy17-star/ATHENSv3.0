package com.example.core.protocol

import android.content.Context
import android.os.SystemClock
import com.example.core.bridge.HttpWebhookBridge
import com.example.core.bridge.MqttIoTBridge
import com.example.core.bridge.MqttPublishRequest
import com.example.core.automation.SystemIntentController
import com.example.core.bridge.TermuxSshBridge
import com.example.core.automation.CrossAppAutomationController
import com.example.core.media.MediaPipelineManager
import com.example.core.media.YouTubeMusicLauncher
import com.example.core.memory.TotalRecallMemoryManager
import com.example.core.telemetry.DeviceTelemetryCollector
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.LocalModelDao
import com.example.data.local.ProtocolDao
import com.example.data.local.ProtocolEntity
import com.example.data.local.SovereignPreferences
import com.example.ui.components.MarkdownSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal fun serializeProtocolAutomationError(error: Throwable): String = buildJsonObject {
    put("success", false)
    put("error", error.localizedMessage ?: "Automation failed")
}.toString()

class ProtocolEngine(
    private val context: Context,
    private val protocolDao: ProtocolDao,
    private val auditLogDao: AuditLogDao,
    private val telemetryCollector: DeviceTelemetryCollector,
    private val localModelDao: LocalModelDao,
    private val preferences: SovereignPreferences,
    private val memoryManager: TotalRecallMemoryManager,
    private val mediaPipelineManager: MediaPipelineManager,
    private val httpWebhookBridge: HttpWebhookBridge,
    private val termuxSshBridge: TermuxSshBridge,
    private val onSpeakSummary: (String) -> Unit = {},
    private val automationController: CrossAppAutomationController? = null,
    private val systemIntentController: SystemIntentController? = null,
    private val mqttIoTBridge: MqttIoTBridge? = null
) {
    val protocolsFlow: Flow<List<ProtocolEntity>> = protocolDao.observeProtocols()

    private val _activeProtocolId = MutableStateFlow<String?>(null)
    val activeProtocolId: StateFlow<String?> = _activeProtocolId.asStateFlow()

    private val _lastReport = MutableStateFlow<ProtocolExecutionReport?>(null)
    val lastReport: StateFlow<ProtocolExecutionReport?> = _lastReport.asStateFlow()

    suspend fun resolveProtocol(nameOrId: String): ProtocolEntity? {
        val all = protocolDao.getAllProtocols()
        return matchProtocol(all, nameOrId)
    }

    suspend fun executeProtocolByNameOrId(nameOrId: String): Result<ProtocolExecutionReport> {
        val protocol = resolveProtocol(nameOrId)
            ?: return Result.failure(
                IllegalArgumentException("ไม่พบโปรโตคอล '$nameOrId' ในฐานข้อมูลครับนายท่าน")
            )
        return executeProtocol(protocol)
    }

    suspend fun executeOfflineProtocolByNameOrId(nameOrId: String): Result<ProtocolExecutionReport> {
        val protocol = resolveProtocol(nameOrId)
            ?: return Result.failure(IllegalArgumentException("ไม่พบโปรโตคอล '$nameOrId' ครับนายท่าน"))
        val steps = ProtocolJsonCodec.decodeSteps(protocol.stepsJson)
        val unsupported = steps.filterNot { it.type in OFFLINE_SAFE_ACTIONS }
        if (unsupported.isNotEmpty()) {
            return Result.failure(
                IllegalStateException(
                    "Local mode blocks network-dependent protocol actions: " +
                        unsupported.joinToString { it.type.name }
                )
            )
        }
        return executeProtocol(protocol)
    }

    suspend fun executeProtocol(protocol: ProtocolEntity): Result<ProtocolExecutionReport> {
        val start = SystemClock.elapsedRealtime()
        _activeProtocolId.value = protocol.id
        return try {
            val steps = ProtocolJsonCodec.decodeSteps(protocol.stepsJson)
            if (steps.isEmpty()) {
                return Result.failure(IllegalStateException("โปรโตคอล ${protocol.name} ไม่มีขั้นตอนการทำงานครับนายท่าน"))
            }

            val actionSteps = steps.filter { it.type != ProtocolActionType.SPEAK_SUMMARY }
            val speakStep = steps.firstOrNull { it.type == ProtocolActionType.SPEAK_SUMMARY }

            val stepResults = mutableListOf<ProtocolStepResult>()
            if (protocol.runConcurrently && actionSteps.size > 1) {
                val parallelResults = coroutineScope {
                    actionSteps.map { step ->
                        async(Dispatchers.IO) { executeSingleStep(step) }
                    }.awaitAll()
                }
                stepResults.addAll(parallelResults)
            } else {
                for (step in actionSteps) {
                    stepResults.add(executeSingleStep(step))
                }
            }

            val spokenSummary = buildSpokenSummary(
                protocolName = protocol.name,
                results = stepResults,
                prefix = speakStep?.speakPrefix.orEmpty()
            )
            var spokenViaTts = false
            if (speakStep != null || protocol.speakSummary) {
                val ttsStart = SystemClock.elapsedRealtime()
                val cleanSpeech = MarkdownSanitizer.stripForSpeech(spokenSummary)
                runCatching { onSpeakSummary(cleanSpeech) }
                    .onSuccess { spokenViaTts = true }
                if (speakStep != null) {
                    stepResults.add(
                        ProtocolStepResult(
                            stepType = ProtocolActionType.SPEAK_SUMMARY,
                            label = speakStep.label.ifBlank { "Voice Summary" },
                            success = spokenViaTts,
                            summary = if (spokenViaTts) "อ่านสรุปด้วยเสียงแล้ว" else "ข้ามเสียงพูด",
                            rawJson = buildJsonObject {
                                put("spoken", spokenViaTts)
                                put("text", cleanSpeech.take(260))
                            }.toString(),
                            durationMs = (SystemClock.elapsedRealtime() - ttsStart).coerceAtLeast(1L)
                        )
                    )
                }
            }

            val totalDuration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            val allSucceeded = stepResults.all { it.success }
            val report = ProtocolExecutionReport(
                protocolId = protocol.id,
                protocolName = protocol.name,
                success = allSucceeded,
                concurrentMode = protocol.runConcurrently,
                spokenSummary = spokenSummary,
                spokenViaTts = spokenViaTts,
                stepResults = stepResults,
                totalDurationMs = totalDuration
            )

            protocolDao.upsertProtocol(
                protocol.copy(
                    lastExecutedAt = System.currentTimeMillis(),
                    lastResultSummary = spokenSummary.take(240)
                )
            )
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "PROTOCOL",
                    actionName = protocol.name,
                    inputPayload = "steps=${steps.size}, parallel=${protocol.runConcurrently}",
                    outputPayload = spokenSummary.take(600),
                    success = allSucceeded,
                    durationMs = totalDuration
                )
            )
            _lastReport.value = report
            Result.success(report)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            val totalDuration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "PROTOCOL",
                    actionName = protocol.name,
                    inputPayload = protocol.id,
                    outputPayload = t.localizedMessage ?: "Protocol orchestration error",
                    success = false,
                    durationMs = totalDuration
                )
            )
            Result.failure(t)
        } finally {
            _activeProtocolId.value = null
        }
    }

    private suspend fun executeSingleStep(step: ProtocolStep): ProtocolStepResult {
        val start = SystemClock.elapsedRealtime()
        val label = step.label.ifBlank { step.type.displayLabel }
        return try {
            when (step.type) {
                ProtocolActionType.TELEMETRY -> {
                    val t = telemetryCollector.capture()
                    val summary = "แบตเตอรี่ ${t.batteryPercent}% (${if (t.isCharging) "กำลังชาร์จ" else "ปกติ"}), RAM ว่าง ${t.availableRamMb} MB, เครือข่าย ${t.networkStatus}"
                    val json = buildJsonObject {
                        put("batteryPercent", t.batteryPercent)
                        put("isCharging", t.isCharging)
                        put("availableRamMb", t.availableRamMb)
                        put("ramUsagePercent", t.ramUsagePercent)
                        put("networkStatus", t.networkStatus)
                    }.toString()
                    ProtocolStepResult(step.type, label, true, summary, json, (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L))
                }

                ProtocolActionType.DATETIME -> {
                    val now = Date()
                    val tz = TimeZone.getDefault()
                    val fmt = SimpleDateFormat("HH:mm น. (dd MMM yyyy)", Locale.ENGLISH).apply { timeZone = tz }
                    val readable = fmt.format(now)
                    ProtocolStepResult(
                        step.type,
                        label,
                        true,
                        "เวลาปัจจุบัน $readable",
                        buildJsonObject {
                            put("readable", readable)
                            put("timezone", tz.id)
                        }.toString(),
                        (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                    )
                }

                ProtocolActionType.RECALL_DIGEST -> {
                    val items = memoryManager.summarizeRecentContext(step.queryOrTopic, limit = 5)
                    val summary = if (items.isEmpty()) {
                        "ยังไม่มีบันทึกหรือแจ้งเตือนล่าสุดใน Total Recall"
                    } else {
                        val preview = items.take(2).joinToString("; ") { "${it.memory.sourceAppLabel}: ${it.memory.title}" }
                        "พบ ${items.size} บริบทล่าสุด ($preview)"
                    }
                    ProtocolStepResult(
                        step.type,
                        label,
                        true,
                        summary,
                        buildJsonObject { put("count", items.size); put("summary", summary) }.toString(),
                        (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                    )
                }

                ProtocolActionType.MODEL_STATUS -> {
                    val settings = preferences.currentSettings()
                    val activeLocal = localModelDao.getActiveModel()
                    val summary = "Router: ${settings.routingPolicy.name}, Cloud Key: ${if (settings.hasValidGeminiKey) "พร้อม" else "ไม่พบ"}, Local: ${activeLocal?.name ?: "ไม่ได้โหลด"}"
                    ProtocolStepResult(
                        step.type,
                        label,
                        true,
                        summary,
                        buildJsonObject {
                            put("routingPolicy", settings.routingPolicy.name)
                            put("cloudReady", settings.hasValidGeminiKey)
                            put("activeLocal", activeLocal?.name ?: "NONE")
                        }.toString(),
                        (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                    )
                }

                ProtocolActionType.YOUTUBE_MUSIC -> {
                    val launchRes = withContext(Dispatchers.Main.immediate) {
                        runCatching {
                            mediaPipelineManager.playYouTubeMusic(step.queryOrTopic, step.isPlaylist)
                        }.getOrElse {
                            YouTubeMusicLauncher.launch(context, step.queryOrTopic, step.isPlaylist)
                        }
                    }
                    val summary = if (launchRes.launched) {
                        "เปิด YouTube Music (${step.queryOrTopic.ifBlank { "หน้าหลัก" }}) เรียบร้อย"
                    } else {
                        launchRes.confirmationMessage
                    }
                    ProtocolStepResult(
                        step.type,
                        label,
                        launchRes.launched,
                        summary,
                        buildJsonObject {
                            put("launched", launchRes.launched)
                            put("uri", launchRes.uri)
                        }.toString(),
                        (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                    )
                }

                ProtocolActionType.HTTP_WEBHOOK -> {
                    val res = httpWebhookBridge.executeRequest(
                        url = step.url,
                        method = step.httpMethod,
                        bodyJson = step.bodyJson,
                        headersJson = step.headersJson,
                        timeoutMs = step.timeoutMs
                    )
                    val summary = if (res.success) {
                        "Webhook HTTP ${res.statusCode} สำเร็จ"
                    } else {
                        res.errorMessage
                    }
                    ProtocolStepResult(
                        step.type,
                        label,
                        res.success,
                        summary,
                        buildJsonObject {
                            put("success", res.success)
                            put("statusCode", res.statusCode)
                            put("url", res.url)
                            put("body", res.responseBody.take(300))
                            if (res.errorMessage.isNotBlank()) put("error", res.errorMessage)
                        }.toString(),
                        res.durationMs
                    )
                }

                ProtocolActionType.SSH_COMMAND -> {
                    val res = termuxSshBridge.executeCommand(
                        command = step.sshCommand,
                        host = step.sshHost,
                        port = step.sshPort,
                        username = step.sshUsername,
                        password = step.sshPassword,
                        timeoutMs = step.timeoutMs
                    )
                    val summary = if (res.success) {
                        "SSH สำเร็จ: ${res.stdout.take(120).ifBlank { "exit=0" }}"
                    } else {
                        res.errorMessage
                    }
                    ProtocolStepResult(
                        step.type,
                        label,
                        res.success,
                        summary,
                        buildJsonObject {
                            put("success", res.success)
                            put("exitStatus", res.exitStatus)
                            put("stdout", res.stdout.take(300))
                            if (res.errorMessage.isNotBlank()) put("error", res.errorMessage)
                        }.toString(),
                        res.durationMs
                    )
                }

                ProtocolActionType.DIAL_PHONE -> {
                    val output = systemIntentController?.dialPhone(step.phoneNumber)
                        ?: """{"success":false,"error":"OS Intent controller unavailable"}"""
                    ProtocolStepResult(step.type, label, output.contains("\"success\":true"), output, output, (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L))
                }

                ProtocolActionType.SEND_SMS -> {
                    val output = systemIntentController?.sendSms(step.phoneNumber, step.smsMessage)
                        ?: """{"success":false,"error":"OS Intent controller unavailable"}"""
                    ProtocolStepResult(step.type, label, output.contains("\"success\":true"), output, output, (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L))
                }

                ProtocolActionType.OPEN_NAVIGATION -> {
                    val output = systemIntentController?.openNavigation(step.destination)
                        ?: """{"success":false,"error":"OS Intent controller unavailable"}"""
                    ProtocolStepResult(step.type, label, output.contains("\"success\":true"), output, output, (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L))
                }

                ProtocolActionType.SET_ALARM -> {
                    val output = systemIntentController?.setAlarm(step.alarmHour, step.alarmMinute, step.label)
                        ?: """{"success":false,"error":"OS Intent controller unavailable"}"""
                    ProtocolStepResult(step.type, label, output.contains("\"success\":true"), output, output, (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L))
                }

                ProtocolActionType.CREATE_CALENDAR_EVENT -> {
                    val output = systemIntentController?.createCalendarEvent(step.eventTitle, step.eventBeginMillis, step.eventEndMillis)
                        ?: """{"success":false,"error":"OS Intent controller unavailable"}"""
                    ProtocolStepResult(step.type, label, output.contains("\"success\":true"), output, output, (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L))
                }

                ProtocolActionType.MQTT_PUBLISH -> {
                    val bridge = mqttIoTBridge
                    if (bridge == null) {
                        ProtocolStepResult(step.type, label, false, "MQTT bridge unavailable", """{"success":false}""", 1L)
                    } else {
                        val result = bridge.publish(
                            MqttPublishRequest(
                                host = step.mqttHost,
                                port = step.mqttPort,
                                topic = step.mqttTopic,
                                payload = step.mqttPayload,
                                username = step.mqttUsername,
                                password = step.mqttPassword,
                                qos = step.mqttQos,
                                useTls = step.mqttUseTls,
                                timeoutMs = step.timeoutMs.coerceIn(500L, 30_000L).toInt()
                            )
                        )
                        ProtocolStepResult(step.type, label, result.success, if (result.success) "MQTT publish succeeded" else result.errorMessage, result.toJson(), result.durationMs)
                    }
                }

                ProtocolActionType.CROSS_APP_AUTOMATION -> {
                    val controller = automationController
                    if (controller == null) {
                        ProtocolStepResult(step.type, label, false, "Cross-App Automation is unavailable", """{"available":false}""", 1L)
                    } else {
                        val result = controller.performAction(
                            action = step.automationAction,
                            query = step.automationQuery,
                            text = step.automationText,
                            packageName = step.automationPackageName
                        )
                        val output = result.getOrElse { serializeProtocolAutomationError(it) }
                        val ok = result.isSuccess && !output.contains("\"success\":false") && !output.contains("\"available\":false")
                        ProtocolStepResult(step.type, label, ok, if (ok) "ดำเนินการข้ามแอปแล้ว" else "คำสั่งข้ามแอปไม่สำเร็จ", output.take(900), (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L))
                    }
                }

                ProtocolActionType.SPEAK_SUMMARY -> {
                    ProtocolStepResult(step.type, label, true, "Speak pending", "{}", 1L)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            val err = t.localizedMessage ?: "Step execution error"
            ProtocolStepResult(
                step.type,
                label,
                false,
                err,
                buildJsonObject { put("error", err) }.toString(),
                dur
            )
        }
    }

    companion object {
        internal val OFFLINE_SAFE_ACTIONS = setOf(
            ProtocolActionType.TELEMETRY,
            ProtocolActionType.DATETIME,
            ProtocolActionType.RECALL_DIGEST,
            ProtocolActionType.MODEL_STATUS,
            ProtocolActionType.CROSS_APP_AUTOMATION,
            ProtocolActionType.DIAL_PHONE,
            ProtocolActionType.SEND_SMS,
            ProtocolActionType.OPEN_NAVIGATION,
            ProtocolActionType.SET_ALARM,
            ProtocolActionType.CREATE_CALENDAR_EVENT,
            ProtocolActionType.SPEAK_SUMMARY
        )
        internal fun matchProtocol(all: List<ProtocolEntity>, rawQuery: String): ProtocolEntity? {
            if (all.isEmpty()) return null
            val cleaned = rawQuery.trim()
                .replace(Regex("(?i)athens[,\\s]*"), "")
                .replace(Regex("(เริ่มโปรโตคอล|รันโปรโตคอล|เปิดโปรโตคอล|โปรโตคอล|protocol)\\s*", RegexOption.IGNORE_CASE), "")
                .trim()
                .lowercase(Locale.ROOT)
            if (cleaned.isBlank()) return null

            all.firstOrNull { it.id.equals(cleaned, ignoreCase = true) }?.let { return it }
            all.firstOrNull { it.name.equals(cleaned, ignoreCase = true) }?.let { return it }

            all.firstOrNull { p ->
                p.aliases.split(',')
                    .map { it.trim().lowercase(Locale.ROOT) }
                    .filter { it.isNotEmpty() }
                    .any { it == cleaned }
            }?.let { return it }

            return all.firstOrNull { p ->
                val nameLower = p.name.lowercase(Locale.ROOT)
                nameLower.contains(cleaned) ||
                    cleaned.contains(nameLower) ||
                    p.aliases.split(',')
                        .map { it.trim().lowercase(Locale.ROOT) }
                        .filter { it.isNotEmpty() }
                        .any { alias -> cleaned.contains(alias) || alias.contains(cleaned) }
            }
        }

        internal fun buildSpokenSummary(
            protocolName: String,
            results: List<ProtocolStepResult>,
            prefix: String = ""
        ): String {
            val lead = prefix.trim().ifBlank { "โปรโตคอล $protocolName ดำเนินการเสร็จสิ้นครับนายท่าน" }
            val details = results
                .filter { it.stepType != ProtocolActionType.SPEAK_SUMMARY }
                .joinToString(" • ") { it.summary }
            return MarkdownSanitizer.stripForDisplay(
                if (details.isBlank()) lead else "$lead: $details"
            )
        }
    }
}
