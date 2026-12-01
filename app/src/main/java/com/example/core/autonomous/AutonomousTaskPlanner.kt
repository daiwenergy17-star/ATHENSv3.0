package com.example.core.autonomous

import android.os.SystemClock
import com.example.core.bridge.HttpWebhookBridge
import com.example.core.bridge.TermuxSshBridge
import com.example.core.memory.MemoryIngestResult
import com.example.core.memory.TotalRecallMemoryManager
import com.example.core.protocol.ProtocolEngine
import com.example.core.tools.ToolExecutionEvent
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.ui.components.MarkdownSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.coroutineContext

class AutonomousTaskPlanner(
    private val auditLogDao: AuditLogDao,
    private val dynamicScriptSandbox: DynamicScriptSandbox,
    private val memoryManager: TotalRecallMemoryManager? = null,
    private val protocolEngine: ProtocolEngine? = null,
    private val httpWebhookBridge: HttpWebhookBridge? = null,
    private val termuxSshBridge: TermuxSshBridge? = null,
    private val onSpeakSummary: (String) -> Unit = {},
    private val toolExecutor: (suspend (toolName: String, args: JsonObject, offlineOnly: Boolean) -> ToolExecutionEvent)? = null
) {
    private val _state = MutableStateFlow(AutonomousEngineState())
    val state: StateFlow<AutonomousEngineState> = _state.asStateFlow()

    fun recordSandboxResult(result: SandboxExecutionResult) {
        _state.update { it.copy(lastSandboxResult = result) }
    }

    fun decomposeGoal(
        goal: String,
        stepsJson: String = "",
        offlineOnly: Boolean = false,
        runInBackground: Boolean = false,
        saveReportToMemory: Boolean = true,
        speakSummary: Boolean = false,
        overallTimeoutMs: Long = 60_000L
    ): AutonomousTaskPlan {
        val cleanGoal = goal.trim().ifBlank { "Autonomous System R&D Check" }
        val explicitSteps = AutonomousJsonCodec.decodeSteps(stepsJson)
        val steps = if (explicitSteps.isNotEmpty()) {
            explicitSteps
        } else {
            deriveStepsFromGoal(cleanGoal, offlineOnly)
        }
        return AutonomousTaskPlan(
            taskId = "rnd_${UUID.randomUUID().toString().take(8)}",
            goal = cleanGoal,
            steps = steps,
            runInBackground = runInBackground,
            saveReportToMemory = saveReportToMemory,
            speakSummary = speakSummary,
            overallTimeoutMs = overallTimeoutMs.coerceIn(1_000L, 180_000L)
        )
    }

    suspend fun planAndExecute(
        goal: String,
        stepsJson: String = "",
        offlineOnly: Boolean = false,
        saveReportToMemory: Boolean = true,
        speakSummary: Boolean = false,
        overallTimeoutMs: Long = 60_000L
    ): AutonomousExecutionReport {
        val plan = decomposeGoal(
            goal = goal,
            stepsJson = stepsJson,
            offlineOnly = offlineOnly,
            runInBackground = false,
            saveReportToMemory = saveReportToMemory,
            speakSummary = speakSummary,
            overallTimeoutMs = overallTimeoutMs
        )
        return executePlan(plan = plan, offlineOnly = offlineOnly)
    }

    suspend fun executePlan(
        plan: AutonomousTaskPlan,
        offlineOnly: Boolean = false
    ): AutonomousExecutionReport {
        val start = SystemClock.elapsedRealtime()
        val steps = plan.steps
        if (steps.isEmpty()) {
            val emptyReport = AutonomousExecutionReport(
                taskId = plan.taskId,
                goal = plan.goal,
                status = AutonomousTaskStatus.FAILED,
                stepOutcomes = emptyList(),
                butlerSummary = "ไม่พบขั้นตอนสำหรับภารกิจ '${plan.goal}' ครับนายท่าน",
                totalDurationMs = 1L
            )
            logAutonomousAudit(plan, emptyReport)
            updateCompletedState(emptyReport)
            return emptyReport
        }

        _state.update {
            it.copy(
                status = AutonomousTaskStatus.RUNNING,
                activeTaskId = plan.taskId,
                activeGoal = plan.goal,
                activeStepTitle = steps.first().title,
                completedSteps = 0,
                totalSteps = steps.size
            )
        }

        val outcomes = mutableListOf<AutonomousStepOutcome>()
        val outputsByStepId = linkedMapOf<String, String>()
        var lastOutput = ""
        var overallTimedOut = false
        var haltedEarly = false

        try {
            withTimeout(plan.overallTimeoutMs.coerceIn(500L, 180_000L)) {
                for ((index, step) in steps.withIndex()) {
                    coroutineContext.ensureActive()
                    _state.update {
                        it.copy(
                            activeStepTitle = step.title,
                            completedSteps = index
                        )
                    }

                    if (haltedEarly) {
                        outcomes += AutonomousStepOutcome(
                            stepId = step.id,
                            title = step.title,
                            kind = step.kind,
                            attempts = 0,
                            success = false,
                            skipped = true,
                            errorMessage = "Skipped after critical prior step failure"
                        )
                        continue
                    }

                    val depId = step.dependsOnStepId.trim()
                    if (depId.isNotEmpty()) {
                        val depOutcome = outcomes.firstOrNull { it.stepId == depId }
                        if (depOutcome != null && !depOutcome.success) {
                            outcomes += AutonomousStepOutcome(
                                stepId = step.id,
                                title = step.title,
                                kind = step.kind,
                                attempts = 0,
                                success = false,
                                skipped = true,
                                errorMessage = "Skipped because dependency '$depId' failed"
                            )
                            continue
                        }
                    }

                    val outcome = executeStepWithRetry(
                        step = step,
                        lastOutput = lastOutput,
                        outputsByStepId = outputsByStepId,
                        offlineOnly = offlineOnly
                    )
                    outcomes += outcome
                    if (outcome.success) {
                        lastOutput = outcome.output
                        outputsByStepId[step.id] = outcome.output
                    } else if (!step.continueOnError) {
                        haltedEarly = true
                    }

                    _state.update { it.copy(completedSteps = index + 1) }
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            overallTimedOut = true
            val remaining = steps.drop(outcomes.size)
            remaining.forEach { skippedStep ->
                outcomes += AutonomousStepOutcome(
                    stepId = skippedStep.id,
                    title = skippedStep.title,
                    kind = skippedStep.kind,
                    attempts = 0,
                    success = false,
                    skipped = true,
                    timedOut = true,
                    errorMessage = "Skipped due to overall task timeout (${plan.overallTimeoutMs}ms)"
                )
            }
        } catch (cancel: CancellationException) {
            _state.update {
                it.copy(
                    status = AutonomousTaskStatus.CANCELLED,
                    activeTaskId = null,
                    activeStepTitle = ""
                )
            }
            throw cancel
        }

        val totalDuration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
        val succeededCount = outcomes.count { it.success }
        val finalStatus = when {
            overallTimedOut -> AutonomousTaskStatus.TIMED_OUT
            succeededCount == outcomes.size -> AutonomousTaskStatus.COMPLETED
            succeededCount > 0 && !haltedEarly -> AutonomousTaskStatus.PARTIAL_SUCCESS
            else -> AutonomousTaskStatus.FAILED
        }

        val butlerSummary = buildButlerSummary(
            goal = plan.goal,
            status = finalStatus,
            outcomes = outcomes,
            totalDurationMs = totalDuration
        )

        var savedMemoryId: Long? = null
        val mgr = memoryManager
        if (plan.saveReportToMemory && mgr != null && outcomes.isNotEmpty()) {
            val memRes = runCatching {
                mgr.saveManualOrSystemMemory(
                    title = "R&D: ${plan.goal.take(60)}",
                    content = butlerSummary.take(800),
                    sourceType = "AUTONOMOUS_RND",
                    sourceAppLabel = "ATHENS R&D Planner",
                    tags = "autonomous,rnd,${finalStatus.name.lowercase(Locale.US)}",
                    importance = if (finalStatus == AutonomousTaskStatus.COMPLETED) 2 else 3
                )
            }.getOrNull()
            if (memRes is MemoryIngestResult.Stored) {
                savedMemoryId = memRes.memoryId
            }
        }

        if (plan.speakSummary) {
            runCatching { onSpeakSummary(MarkdownSanitizer.stripForSpeech(butlerSummary)) }
        }

        val report = AutonomousExecutionReport(
            taskId = plan.taskId,
            goal = plan.goal,
            status = finalStatus,
            stepOutcomes = outcomes.toList(),
            butlerSummary = butlerSummary,
            totalDurationMs = totalDuration,
            memoryEntryId = savedMemoryId
        )
        logAutonomousAudit(plan, report)
        updateCompletedState(report)
        return report
    }

    private suspend fun executeStepWithRetry(
        step: AutonomousPlanStep,
        lastOutput: String,
        outputsByStepId: Map<String, String>,
        offlineOnly: Boolean
    ): AutonomousStepOutcome {
        val stepStart = SystemClock.elapsedRealtime()
        val maxAttempts = 1 + step.maxRetries.coerceIn(0, 3)
        val stepTimeout = step.timeoutMs.coerceIn(100L, 45_000L)
        val retryDelay = step.retryDelayMs.coerceIn(0L, 3_000L)

        var lastError = ""
        var lastTimedOut = false
        var lastStepOutput = ""

        for (attempt in 1..maxAttempts) {
            coroutineContext.ensureActive()
            try {
                val (ok, output, err) = withTimeout(stepTimeout) {
                    runSingleStepAttempt(step, lastOutput, outputsByStepId, offlineOnly)
                }
                if (ok) {
                    val dur = (SystemClock.elapsedRealtime() - stepStart).coerceAtLeast(1L)
                    return AutonomousStepOutcome(
                        stepId = step.id,
                        title = step.title,
                        kind = step.kind,
                        attempts = attempt,
                        success = true,
                        output = output,
                        durationMs = dur
                    )
                }
                lastTimedOut = false
                lastStepOutput = output
                lastError = err.ifBlank { "Step '${step.title}' reported failure" }
            } catch (timeout: TimeoutCancellationException) {
                lastTimedOut = true
                lastError = "Step timeout after ${stepTimeout}ms (${timeout.message ?: "timeout"})"
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (t: Throwable) {
                lastTimedOut = false
                lastError = t.localizedMessage ?: "Step execution error"
            }

            if (attempt < maxAttempts && retryDelay > 0L) {
                delay(retryDelay)
            }
        }

        val dur = (SystemClock.elapsedRealtime() - stepStart).coerceAtLeast(1L)
        return AutonomousStepOutcome(
            stepId = step.id,
            title = step.title,
            kind = step.kind,
            attempts = maxAttempts,
            success = false,
            timedOut = lastTimedOut,
            output = lastStepOutput,
            errorMessage = lastError,
            durationMs = dur
        )
    }

    private suspend fun runSingleStepAttempt(
        step: AutonomousPlanStep,
        lastOutput: String,
        outputsByStepId: Map<String, String>,
        offlineOnly: Boolean
    ): Triple<Boolean, String, String> {
        return when (step.kind) {
            AutonomousStepKind.TOOL -> {
                val executor = toolExecutor ?: return Triple(false, "", "Tool executor unavailable")
                val substitutedArgs = substitutePlaceholders(step.argumentsJson, lastOutput, outputsByStepId, jsonEscape = true)
                val argsObj = runCatching { Json.parseToJsonElement(substitutedArgs) as? JsonObject }.getOrNull()
                    ?: buildJsonObject {}
                val ev = executor(step.toolName, argsObj, offlineOnly)
                Triple(ev.success, ev.resultJson, if (ev.success) "" else ev.resultJson)
            }
            AutonomousStepKind.PROTOCOL -> {
                val engine = protocolEngine ?: return Triple(false, "", "ProtocolEngine unavailable")
                val target = substitutePlaceholders(step.protocolName, lastOutput, outputsByStepId, jsonEscape = false)
                val res = if (offlineOnly) {
                    engine.executeOfflineProtocolByNameOrId(target)
                } else {
                    engine.executeProtocolByNameOrId(target)
                }
                res.fold(
                    onSuccess = { report ->
                        Triple(report.success, report.spokenSummary, if (report.success) "" else report.spokenSummary)
                    },
                    onFailure = { err ->
                        Triple(false, "", err.localizedMessage ?: "Protocol step failed")
                    }
                )
            }
            AutonomousStepKind.SCRIPT -> {
                val code = substitutePlaceholders(step.scriptSource, lastOutput, outputsByStepId, jsonEscape = false)
                val inputs = linkedMapOf<String, String>().apply {
                    if (lastOutput.isNotBlank()) put("prev_output", lastOutput.take(600))
                    outputsByStepId.forEach { (id, v) -> put("step_$id", v.take(400)) }
                }
                val res = dynamicScriptSandbox.execute(
                    SandboxExecutionRequest(
                        script = code,
                        language = step.scriptLanguage,
                        timeoutMs = step.timeoutMs,
                        inputs = inputs,
                        offlineOnly = offlineOnly
                    )
                )
                recordSandboxResult(res)
                Triple(res.success, res.output, res.errorMessage)
            }
            AutonomousStepKind.BRIDGE_HTTP -> {
                if (offlineOnly) return Triple(false, "", "HTTP Bridge step blocked in Offline mode")
                val bridge = httpWebhookBridge ?: return Triple(false, "", "HttpWebhookBridge unavailable")
                val body = substitutePlaceholders(step.bodyJson, lastOutput, outputsByStepId, jsonEscape = true)
                val res = bridge.executeRequest(
                    url = step.url,
                    method = step.httpMethod,
                    bodyJson = body,
                    timeoutMs = step.timeoutMs
                )
                Triple(res.success, res.responseBody, res.errorMessage)
            }
            AutonomousStepKind.BRIDGE_SSH -> {
                if (offlineOnly) return Triple(false, "", "SSH Bridge step blocked in Offline mode")
                val bridge = termuxSshBridge ?: return Triple(false, "", "TermuxSshBridge unavailable")
                val cmd = substitutePlaceholders(step.sshCommand, lastOutput, outputsByStepId, jsonEscape = false)
                val res = bridge.executeCommand(command = cmd, timeoutMs = step.timeoutMs)
                Triple(res.success, res.stdout.ifBlank { "exit=${res.exitStatus}" }, res.errorMessage)
            }
        }
    }

    private fun deriveStepsFromGoal(goal: String, offlineOnly: Boolean): List<AutonomousPlanStep> {
        val lower = goal.lowercase(Locale.ROOT)
        val steps = mutableListOf<AutonomousPlanStep>()
        var seq = 1
        fun nextId(prefix: String) = "${prefix}_${seq++}"

        if (lower.contains("เวลา") || lower.contains("กี่โมง") || lower.contains("วันที่") ||
            Regex("""\b(time|date|datetime)\b""", RegexOption.IGNORE_CASE).containsMatchIn(goal)
        ) {
            steps += AutonomousPlanStep(
                id = nextId("time"),
                title = "ตรวจสอบเวลาและวันที่ปัจจุบัน",
                kind = AutonomousStepKind.TOOL,
                toolName = "get_current_datetime"
            )
        }

        if (lower.contains("ระบบ") || lower.contains("สถานะ") || lower.contains("เครื่อง") ||
            lower.contains("แบต") || lower.contains("แรม") || lower.contains("สุขภาพ") ||
            Regex("""\b(telemetry|system|health|status|ram|battery|hardware)\b""", RegexOption.IGNORE_CASE).containsMatchIn(goal)
        ) {
            steps += AutonomousPlanStep(
                id = nextId("telemetry"),
                title = "ตรวจวัด Device Telemetry",
                kind = AutonomousStepKind.TOOL,
                toolName = "get_device_telemetry"
            )
            steps += AutonomousPlanStep(
                id = nextId("model"),
                title = "ตรวจสอบสถานะ AI Router & AMMS",
                kind = AutonomousStepKind.TOOL,
                toolName = "get_model_status"
            )
        }

        if (lower.contains("ความจำ") || lower.contains("แจ้งเตือน") || lower.contains("บริบท") ||
            lower.contains("recall") || lower.contains("memory") || lower.contains("context") ||
            lower.contains("วิจัย") || lower.contains("r&d") || lower.contains("วิเคราะห์")
        ) {
            steps += AutonomousPlanStep(
                id = nextId("recall"),
                title = "สกัดบริบทจาก Total Recall Memory",
                kind = AutonomousStepKind.TOOL,
                toolName = "summarize_recent_context",
                argumentsJson = """{"topic":"","limit":6}"""
            )
            steps += AutonomousPlanStep(
                id = nextId("audit"),
                title = "ตรวจสอบ Audit Telemetry ล่าสุด",
                kind = AutonomousStepKind.TOOL,
                toolName = "search_audit_logs",
                argumentsJson = """{"query":"","limit":6}"""
            )
        }

        if (lower.contains("กราฟ") || lower.contains("knowledge") || lower.contains("graph")) {
            steps += AutonomousPlanStep(
                id = nextId("graph"),
                title = "สืบค้น Knowledge Graph",
                kind = AutonomousStepKind.TOOL,
                toolName = "query_knowledge_graph",
                argumentsJson = """{"query":""}"""
            )
        }

        if (lower.contains("ปฏิทิน") || lower.contains("นัดหมาย") || lower.contains("calendar")) {
            steps += AutonomousPlanStep(
                id = nextId("calendar"),
                title = "ตรวจสอบปฏิทินนัดหมาย",
                kind = AutonomousStepKind.TOOL,
                toolName = "get_upcoming_calendar_events"
            )
        }

        val protoMatch = Regex("""(?:โปรโตคอล|protocol)\s+([^\n,/]+)""", RegexOption.IGNORE_CASE).find(goal)
        if (protoMatch != null) {
            val protoName = protoMatch.groupValues[1].trim()
            if (protoName.isNotEmpty()) {
                steps += AutonomousPlanStep(
                    id = nextId("protocol"),
                    title = "รันโปรโตคอล $protoName",
                    kind = AutonomousStepKind.PROTOCOL,
                    protocolName = protoName
                )
            }
        }

        val sshMatch = Regex("""(?:ssh|termux)\s*[:\-]?\s*([^\n]+)""", RegexOption.IGNORE_CASE).find(goal)
        if (!offlineOnly && sshMatch != null) {
            val cmd = sshMatch.groupValues[1].trim()
            if (cmd.isNotEmpty()) {
                steps += AutonomousPlanStep(
                    id = nextId("ssh"),
                    title = "รันคำสั่งบน Termux/SSH Bridge",
                    kind = AutonomousStepKind.BRIDGE_SSH,
                    sshCommand = cmd
                )
            }
        }

        val urlMatch = Regex("""https?://\S+""", RegexOption.IGNORE_CASE).find(goal)
        if (!offlineOnly && urlMatch != null) {
            steps += AutonomousPlanStep(
                id = nextId("webhook"),
                title = "เรียก Webhook Endpoint",
                kind = AutonomousStepKind.BRIDGE_HTTP,
                url = urlMatch.value,
                httpMethod = "GET"
            )
        }

        if (steps.isEmpty()) {
            steps += AutonomousPlanStep(
                id = "telemetry_1",
                title = "ตรวจวัด Device Telemetry",
                kind = AutonomousStepKind.TOOL,
                toolName = "get_device_telemetry"
            )
            steps += AutonomousPlanStep(
                id = "recall_2",
                title = "สรุปบริบท Total Recall ล่าสุด",
                kind = AutonomousStepKind.TOOL,
                toolName = "summarize_recent_context",
                argumentsJson = """{"topic":"","limit":5}"""
            )
        }

        steps += AutonomousPlanStep(
            id = nextId("synth"),
            title = "สังเคราะห์ผลลัพธ์ผ่าน Sandbox",
            kind = AutonomousStepKind.SCRIPT,
            scriptLanguage = SandboxLanguage.ATHENS_SCRIPT,
            scriptSource = """
                let health = "Battery " + str(battery) + "%, RAM free " + str(ram_free_mb) + " MB, Net=" + network
                return health
            """.trimIndent()
        )

        return steps.distinctBy { "${it.kind}:${it.toolName}:${it.protocolName}:${it.sshCommand}:${it.url}:${it.scriptSource}" }
    }

    private fun substitutePlaceholders(
        template: String,
        lastOutput: String,
        outputsByStepId: Map<String, String>,
        jsonEscape: Boolean
    ): String {
        if (!template.contains("{{")) return template
        fun encode(raw: String): String {
            val clean = raw.take(600)
            return if (jsonEscape) {
                clean.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
            } else {
                clean
            }
        }
        var out = template.replace("{{prev}}", encode(lastOutput))
            .replace("{{prev.result}}", encode(lastOutput))
        outputsByStepId.forEach { (id, value) ->
            val encoded = encode(value)
            out = out.replace("{{step.$id}}", encoded)
                .replace("{{step.$id.result}}", encoded)
        }
        return out
    }

    private suspend fun logAutonomousAudit(
        plan: AutonomousTaskPlan,
        report: AutonomousExecutionReport
    ) {
        runCatching {
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "AUTONOMOUS",
                    actionName = "plan:${plan.taskId}",
                    inputPayload = "${plan.goal.take(220)} (steps=${plan.steps.size})",
                    outputPayload = "[${report.status.name}] ${report.butlerSummary.take(700)}",
                    success = report.status == AutonomousTaskStatus.COMPLETED || report.status == AutonomousTaskStatus.PARTIAL_SUCCESS,
                    durationMs = report.totalDurationMs
                )
            )
        }
    }

    private fun updateCompletedState(report: AutonomousExecutionReport) {
        _state.update { current ->
            val updatedRecent = (listOf(report) + current.recentReports).take(MAX_RECENT_REPORTS)
            current.copy(
                status = report.status,
                activeTaskId = null,
                activeGoal = "",
                activeStepTitle = "",
                completedSteps = report.stepOutcomes.size,
                totalSteps = report.stepOutcomes.size,
                lastReport = report,
                recentReports = updatedRecent
            )
        }
    }

    internal fun buildButlerSummary(
        goal: String,
        status: AutonomousTaskStatus,
        outcomes: List<AutonomousStepOutcome>,
        totalDurationMs: Long
    ): String {
        val okCount = outcomes.count { it.success }
        val totalCount = outcomes.size
        val statusPhrase = when (status) {
            AutonomousTaskStatus.COMPLETED -> "เสร็จสมบูรณ์ครบทุกขั้นตอน"
            AutonomousTaskStatus.PARTIAL_SUCCESS -> "เสร็จสิ้นบางส่วน ($okCount/$totalCount ขั้นตอนสำเร็จ)"
            AutonomousTaskStatus.TIMED_OUT -> "หมดเวลากำหนดกลางคัน ($okCount/$totalCount ขั้นตอน)"
            AutonomousTaskStatus.FAILED -> "ไม่สำเร็จ ($okCount/$totalCount ขั้นตอน)"
            AutonomousTaskStatus.CANCELLED -> "ถูกยกเลิกกลางคัน"
            else -> status.name
        }
        val stepHighlights = outcomes.take(4).joinToString(" • ") { step ->
            val tag = when {
                step.success -> "OK"
                step.timedOut -> "TIMEOUT"
                step.skipped -> "SKIP"
                else -> "ERR"
            }
            val detail = if (step.success) step.output.take(90) else step.errorMessage.take(90)
            "${step.title} [$tag]${if (detail.isNotBlank()) ": $detail" else ""}"
        }
        return "ผมดำเนินการภารกิจ \"$goal\" $statusPhrase ใน ${totalDurationMs}ms แล้วครับนายท่าน ($stepHighlights) ครับ"
    }

    companion object {
        private const val MAX_RECENT_REPORTS = 10
    }
}
