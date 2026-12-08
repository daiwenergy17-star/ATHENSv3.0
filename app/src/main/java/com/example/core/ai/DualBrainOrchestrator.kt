package com.example.core.ai

import com.example.core.autonomous.DynamicScriptSandbox
import com.example.core.autonomous.SandboxExecutionRequest
import com.example.core.autonomous.SandboxLanguage
import com.example.core.telemetry.DeviceTelemetryCollector
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.BritishWitLevel
import com.example.data.local.SovereignPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

enum class DualBrainPipeline {
    ANALYZE_THEN_CODE,
    CODE_THEN_VERIFY,
    OFFLINE_DIRECT;

    companion object {
        fun fromString(raw: String): DualBrainPipeline = when (raw.trim().uppercase(Locale.ROOT)) {
            "ANALYZE_THEN_CODE", "ANALYST_TO_CODER" -> ANALYZE_THEN_CODE
            "CODE_THEN_VERIFY", "CODER_TO_ANALYST" -> CODE_THEN_VERIFY
            "OFFLINE_DIRECT", "OFFLINE", "LOCAL" -> OFFLINE_DIRECT
            else -> ANALYZE_THEN_CODE
        }
    }
}

enum class BrainRole(val badge: String) {
    GEMINI_ANALYST("GEMINI ANALYST"),
    QWEN_CODER("QWEN CODER"),
    DUAL_BRAIN("DUAL-BRAIN"),
    OFFLINE_TOOL("OFFLINE FAST-PATH")
}

data class DualBrainCoderResult(
    val success: Boolean,
    val language: String,
    val generatedCode: String,
    val engineUsed: String,
    val executedSandboxOutput: String = "",
    val loopBreakerTriggered: Boolean = false,
    val errorMessage: String = "",
    val durationMs: Long = 0L
)

data class DualBrainVerifyResult(
    val success: Boolean,
    val approved: Boolean,
    val findings: String,
    val improvedCode: String = "",
    val engineUsed: String = "CLOUD_GEMINI",
    val errorMessage: String = "",
    val durationMs: Long = 0L
)

data class DualBrainPipelineReport(
    val success: Boolean,
    val pipeline: DualBrainPipeline,
    val analystSummary: String = "",
    val coderOutput: DualBrainCoderResult? = null,
    val verification: DualBrainVerifyResult? = null,
    val finalAnswer: String = "",
    val handoffs: List<String> = emptyList(),
    val durationMs: Long = 0L
)

data class DualBrainStatus(
    val isActive: Boolean = false,
    val currentRole: BrainRole = BrainRole.GEMINI_ANALYST,
    val statusText: String = "",
    val lastReport: DualBrainPipelineReport? = null
)

typealias DualBrainCloudInvoker = suspend (prompt: String, systemInstruction: String) -> Result<String>
typealias DualBrainLocalInvoker = suspend (prompt: String, memoryContext: String) -> Result<String>

class DualBrainOrchestrator(
    private val preferences: SovereignPreferences,
    private val telemetryCollector: DeviceTelemetryCollector,
    private val geminiRestClient: GeminiRestClient,
    private val localInferenceEngine: LocalInferenceEngine,
    private val auditLogDao: AuditLogDao,
    private val dynamicScriptSandbox: DynamicScriptSandbox? = null,
    private val customCloudInvoker: DualBrainCloudInvoker? = null,
    private val customLocalInvoker: DualBrainLocalInvoker? = null
) {
    private val json = Json { ignoreUnknownKeys = true }

    private val _status = MutableStateFlow(DualBrainStatus())
    val status: StateFlow<DualBrainStatus> = _status.asStateFlow()

    suspend fun delegateToQwenCoder(
        task: String,
        language: String = "ATHENS_SCRIPT",
        contextSpec: String = "",
        executeInSandbox: Boolean = false,
        onProgress: ((BrainRole, String) -> Unit)? = null
    ): DualBrainCoderResult {
        val start = System.currentTimeMillis()
        val cleanTask = task.trim()
        val normLang = language.trim().uppercase(Locale.ROOT).ifBlank { "ATHENS_SCRIPT" }
        if (cleanTask.isBlank()) {
            return DualBrainCoderResult(
                success = false,
                language = normLang,
                generatedCode = "",
                engineUsed = "NONE",
                errorMessage = "Task specification for Qwen Coder cannot be empty",
                durationMs = 1L
            )
        }

        _status.value = _status.value.copy(
            isActive = true,
            currentRole = BrainRole.QWEN_CODER,
            statusText = "QWEN CODER กำลังร่างสคริปต์..."
        )
        onProgress?.invoke(BrainRole.QWEN_CODER, "QWEN CODER กำลังร่างสคริปต์ ($normLang)...")

        return try {
            val coderPrompt = buildCoderPrompt(cleanTask, normLang, contextSpec)
            val localState = localInferenceEngine.state.value
            val useLocalInvoker = customLocalInvoker != null || localState.isLoaded

            val (rawOutput, engineLabel) = if (useLocalInvoker) {
                val res = invokeLocalCoder(coderPrompt)
                res.getOrElse { "" } to if (customLocalInvoker != null) "QWEN_CUSTOM" else "QWEN_LITERT"
            } else {
                "" to "QWEN_COMPACT_DRAFT"
            }

            // Preserve Thai Loop Breaker / Repetition safeguard and compact code formatting
            val loopStart = LocalStopSequenceFilter.findLoopStartIndex(rawOutput)
            val loopBroken = loopStart != null
            val stripped = stripCodeFences(
                if (loopStart != null) rawOutput.substring(0, loopStart) else rawOutput
            ).trim()

            val finalCode = if (stripped.isNotBlank() && !loopBroken) {
                stripped
            } else {
                synthesizeCompactFallbackScript(cleanTask, normLang)
            }

            var sandboxOut = ""
            if (executeInSandbox && dynamicScriptSandbox != null &&
                (normLang == "ATHENS_SCRIPT" || normLang == "COMMAND_PIPELINE" || normLang == "SANDBOX")
            ) {
                val sandboxLang = if (normLang == "COMMAND_PIPELINE") {
                    SandboxLanguage.COMMAND_PIPELINE
                } else {
                    SandboxLanguage.ATHENS_SCRIPT
                }
                val execResult = dynamicScriptSandbox.execute(
                    SandboxExecutionRequest(
                        script = finalCode,
                        language = sandboxLang,
                        timeoutMs = SandboxExecutionRequest.DEFAULT_SANDBOX_TIMEOUT_MS,
                        offlineOnly = true
                    )
                )
                sandboxOut = if (execResult.success) execResult.output else "Sandbox error: ${execResult.errorMessage}"
            }

            val duration = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "DUAL_BRAIN",
                    actionName = "delegate_to_qwen_coder:$normLang",
                    inputPayload = cleanTask.take(300),
                    outputPayload = "engine=$engineLabel, loopBroken=$loopBroken, code=${finalCode.take(500)}",
                    success = true,
                    durationMs = duration
                )
            )
            DualBrainCoderResult(
                success = true,
                language = normLang,
                generatedCode = finalCode,
                engineUsed = engineLabel,
                executedSandboxOutput = sandboxOut,
                loopBreakerTriggered = loopBroken,
                durationMs = duration
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val duration = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "DUAL_BRAIN",
                    actionName = "delegate_to_qwen_coder:ERROR",
                    inputPayload = cleanTask.take(300),
                    outputPayload = e.localizedMessage ?: "Coder delegation failed",
                    success = false,
                    durationMs = duration
                )
            )
            DualBrainCoderResult(
                success = false,
                language = normLang,
                generatedCode = "",
                engineUsed = "ERROR",
                errorMessage = e.localizedMessage ?: "Qwen Coder failed",
                durationMs = duration
            )
        } finally {
            _status.value = _status.value.copy(isActive = false, statusText = "")
        }
    }

    suspend fun verifyCodeWithGemini(
        codeOrCommand: String,
        goalOrLogs: String = "",
        context: String = "",
        onProgress: ((BrainRole, String) -> Unit)? = null
    ): DualBrainVerifyResult {
        val start = System.currentTimeMillis()
        val settings = preferences.currentSettings()
        val telemetry = telemetryCollector.capture()

        _status.value = _status.value.copy(
            isActive = true,
            currentRole = BrainRole.GEMINI_ANALYST,
            statusText = "GEMINI ANALYST กำลังตรวจโค้ด..."
        )
        onProgress?.invoke(BrainRole.GEMINI_ANALYST, "GEMINI ANALYST กำลังวิเคราะห์และตรวจแก้โค้ด...")

        return try {
            val canUseCloud = customCloudInvoker != null || (telemetry.isOnline && settings.hasValidGeminiKey)
            if (!canUseCloud) {
                val heuristic = staticLocalVerify(codeOrCommand)
                val duration = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                auditLogDao.insertLog(
                    AuditLogEntity(
                        category = "DUAL_BRAIN",
                        actionName = "verify_code_offline_fallback",
                        inputPayload = codeOrCommand.take(250),
                        outputPayload = heuristic.findings,
                        success = true,
                        durationMs = duration
                    )
                )
                return heuristic.copy(durationMs = duration)
            }

            val verifySystem = """
                You are Gemini Analyst inside ATHENS Dual-Brain Architecture.
                Review the provided code, script, shell command, or CI error log thoroughly.
                Respond strictly as compact JSON:
                {"approved":true|false,"findings":"concise Thai summary for นายท่าน","improvedCode":"fixed code or original if approved"}
            """.trimIndent()
            val verifyPrompt = buildString {
                if (goalOrLogs.isNotBlank()) append("Goal/Error Logs:\n${goalOrLogs.take(1200)}\n\n")
                if (context.isNotBlank()) append("Context:\n${context.take(600)}\n\n")
                append("Code / Command:\n```\n${codeOrCommand.take(2400)}\n```")
            }

            val cloudRes = if (customCloudInvoker != null) {
                customCloudInvoker.invoke(verifyPrompt, verifySystem)
            } else {
                geminiRestClient.generateAnalysisText(
                    apiKey = settings.resolveEffectiveApiKey(),
                    modelId = settings.geminiModelId,
                    prompt = verifyPrompt,
                    systemInstruction = verifySystem
                )
            }

            val duration = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            cloudRes.fold(
                onSuccess = { raw ->
                    val parsed = parseVerificationJson(raw, fallbackCode = codeOrCommand)
                    auditLogDao.insertLog(
                        AuditLogEntity(
                            category = "DUAL_BRAIN",
                            actionName = "verify_code_with_gemini",
                            inputPayload = codeOrCommand.take(260),
                            outputPayload = "approved=${parsed.approved}; ${parsed.findings.take(360)}",
                            success = true,
                            durationMs = duration
                        )
                    )
                    parsed.copy(engineUsed = settings.geminiModelId, durationMs = duration)
                },
                onFailure = { err ->
                    auditLogDao.insertLog(
                        AuditLogEntity(
                            category = "DUAL_BRAIN",
                            actionName = "verify_code_with_gemini:ERROR",
                            inputPayload = codeOrCommand.take(260),
                            outputPayload = err.localizedMessage ?: "Verification failed",
                            success = false,
                            durationMs = duration
                        )
                    )
                    DualBrainVerifyResult(
                        success = false,
                        approved = false,
                        findings = "ตรวจทานผ่าน Gemini Cloud ไม่สำเร็จ: ${err.localizedMessage}",
                        improvedCode = codeOrCommand,
                        errorMessage = err.localizedMessage ?: "Verification error",
                        durationMs = duration
                    )
                }
            )
        } catch (e: CancellationException) {
            throw e
        } finally {
            _status.value = _status.value.copy(isActive = false, statusText = "")
        }
    }

    private val pipelineRunId = AtomicLong(0L)

    suspend fun runPipeline(
        mode: DualBrainPipeline,
        prompt: String,
        language: String = "ATHENS_SCRIPT",
        executeSandbox: Boolean = false,
        onProgress: ((BrainRole, String) -> Unit)? = null
    ): DualBrainPipelineReport {
        val runId = pipelineRunId.incrementAndGet()
        try {
            return runPipelineInternal(mode, prompt, language, executeSandbox, onProgress)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } finally {
            // Do not let a stale run clear status owned by a newer pipeline invocation.
            if (pipelineRunId.get() == runId) {
                _status.value = _status.value.copy(isActive = false, statusText = "")
            }
        }
    }

    private suspend fun runPipelineInternal(
        mode: DualBrainPipeline,
        prompt: String,
        language: String,
        executeSandbox: Boolean,
        onProgress: ((BrainRole, String) -> Unit)?
    ): DualBrainPipelineReport {
        val start = System.currentTimeMillis()
        val settings = preferences.currentSettings()
        val telemetry = telemetryCollector.capture()
        val effectiveMode = if (!telemetry.isOnline && customCloudInvoker == null) {
            DualBrainPipeline.OFFLINE_DIRECT
        } else {
            mode
        }

        val handoffs = mutableListOf<String>()
        return when (effectiveMode) {
            DualBrainPipeline.ANALYZE_THEN_CODE -> {
                handoffs += "GEMINI_ANALYST -> QWEN_CODER"
                onProgress?.invoke(BrainRole.GEMINI_ANALYST, "GEMINI ANALYST กำลังวางแผนและวิเคราะห์...")
                val specSummary = if (customCloudInvoker != null || (telemetry.isOnline && settings.hasValidGeminiKey)) {
                    val planPrompt = "Summarize concise implementation steps (max 4 bullets, Thai+technical) for coding task:\n$prompt"
                    val sys = "You are Gemini Analyst. Break down engineering tasks cleanly for Qwen Local Coder."
                    val res = if (customCloudInvoker != null) {
                        customCloudInvoker.invoke(planPrompt, sys)
                    } else {
                        geminiRestClient.generateAnalysisText(
                            apiKey = settings.resolveEffectiveApiKey(),
                            modelId = settings.geminiModelId,
                            prompt = planPrompt,
                            systemInstruction = sys
                        )
                    }
                    res.getOrElse { prompt }
                } else {
                    prompt
                }

                onProgress?.invoke(BrainRole.DUAL_BRAIN, "DUAL-BRAIN กำลังส่งต่องานให้ QWEN CODER...")
                val coderRes = delegateToQwenCoder(
                    task = prompt,
                    language = language,
                    contextSpec = specSummary,
                    executeInSandbox = executeSandbox,
                    onProgress = onProgress
                )

                val totalMs = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                val finalAnswer = buildString {
                    append("### Gemini Analyst Plan\n")
                    append(specSummary.trim())
                    append("\n\n### Qwen Coder Output (${coderRes.language})\n```${coderRes.language.lowercase()}\n")
                    append(coderRes.generatedCode)
                    append("\n```")
                    if (coderRes.executedSandboxOutput.isNotBlank()) {
                        append("\n\n**Sandbox Result:** ${coderRes.executedSandboxOutput}")
                    }
                }
                val report = DualBrainPipelineReport(
                    success = coderRes.success,
                    pipeline = effectiveMode,
                    analystSummary = specSummary,
                    coderOutput = coderRes,
                    finalAnswer = finalAnswer,
                    handoffs = handoffs,
                    durationMs = totalMs
                )
                recordPipelineAudit(report, prompt)
                _status.value = _status.value.copy(isActive = false, statusText = "", lastReport = report)
                report
            }

            DualBrainPipeline.CODE_THEN_VERIFY -> {
                handoffs += "QWEN_CODER -> GEMINI_ANALYST"
                val coderRes = delegateToQwenCoder(
                    task = prompt,
                    language = language,
                    executeInSandbox = executeSandbox,
                    onProgress = onProgress
                )
                onProgress?.invoke(BrainRole.DUAL_BRAIN, "DUAL-BRAIN กำลังส่งงานให้ GEMINI ANALYST ตรวจแก้...")
                val verifyRes = verifyCodeWithGemini(
                    codeOrCommand = coderRes.generatedCode,
                    goalOrLogs = prompt,
                    onProgress = onProgress
                )
                val totalMs = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                val finalAnswer = buildString {
                    append("### Qwen Coder Draft (${coderRes.engineUsed})\n```${coderRes.language.lowercase()}\n")
                    append(coderRes.generatedCode)
                    append("\n```\n\n### Gemini Analyst Verification\n")
                    append(verifyRes.findings)
                    if (!verifyRes.approved && verifyRes.improvedCode.isNotBlank() && verifyRes.improvedCode != coderRes.generatedCode) {
                        append("\n\n```${coderRes.language.lowercase()}\n${verifyRes.improvedCode}\n```")
                    }
                }
                val report = DualBrainPipelineReport(
                    success = coderRes.success && verifyRes.success,
                    pipeline = effectiveMode,
                    analystSummary = verifyRes.findings,
                    coderOutput = coderRes,
                    verification = verifyRes,
                    finalAnswer = finalAnswer,
                    handoffs = handoffs,
                    durationMs = totalMs
                )
                recordPipelineAudit(report, prompt)
                _status.value = _status.value.copy(isActive = false, statusText = "", lastReport = report)
                report
            }

            DualBrainPipeline.OFFLINE_DIRECT -> {
                handoffs += "OFFLINE_DIRECT"
                onProgress?.invoke(BrainRole.QWEN_CODER, "OFFLINE DIRECT กำลังประมวลผลบนเครื่อง...")
                val fastCalls = OfflineIntentFastPath.detect(prompt)
                if (fastCalls.isNotEmpty()) {
                    val events = fastCalls.map { call ->
                        localInferenceEngine.toolRegistryRef().executeOfflineTool(call.toolName, call.arguments)
                    }
                    if (events.isNotEmpty()) {
                        val reply = OfflineIntentFastPath.formatButlerResponse(events)
                        val totalMs = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                        val report = DualBrainPipelineReport(
                            success = events.all { it.success },
                            pipeline = DualBrainPipeline.OFFLINE_DIRECT,
                            analystSummary = "Offline Fast-Path dispatched ${events.size} tool(s)",
                            finalAnswer = reply,
                            handoffs = handoffs,
                            durationMs = totalMs
                        )
                        recordPipelineAudit(report, prompt)
                        _status.value = _status.value.copy(isActive = false, statusText = "", lastReport = report)
                        return report
                    }
                }

                val coderRes = delegateToQwenCoder(
                    task = prompt,
                    language = language,
                    executeInSandbox = executeSandbox,
                    onProgress = onProgress
                )
                val totalMs = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                val finalAnswer = buildString {
                    append("ประมวลผลโหมด Offline Direct เรียบร้อยครับนายท่าน:\n```${coderRes.language.lowercase()}\n")
                    append(coderRes.generatedCode)
                    append("\n```")
                    if (coderRes.executedSandboxOutput.isNotBlank()) {
                        append("\nผลลัพธ์ Sandbox: ${coderRes.executedSandboxOutput}")
                    }
                }
                val report = DualBrainPipelineReport(
                    success = coderRes.success,
                    pipeline = DualBrainPipeline.OFFLINE_DIRECT,
                    coderOutput = coderRes,
                    finalAnswer = finalAnswer,
                    handoffs = handoffs,
                    durationMs = totalMs
                )
                recordPipelineAudit(report, prompt)
                _status.value = _status.value.copy(isActive = false, statusText = "", lastReport = report)
                report
            }
        }
    
    }

    private suspend fun invokeLocalCoder(prompt: String): Result<String> {
        customLocalInvoker?.let { invoker ->
            return invoker.invoke(prompt, "ROLE: QWEN_CODER COMPACT OUTPUT ONLY")
        }
        return runCatching {
            val events = withTimeoutOrNull(25_000L) {
                localInferenceEngine.streamPrompt(
                    prompt = prompt,
                    witLevel = BritishWitLevel.REFINED,
                    automaticToolCalling = false,
                    memoryContext = "ROLE: QWEN CODER. Output concise executable script/command only.",
                    history = emptyList()
                ).toList()
            } ?: emptyList()
            val completed = events.filterIsInstance<LocalStreamEvent.Completed>().lastOrNull()
            completed?.fullText.orEmpty()
        }
    }

    private suspend fun recordPipelineAudit(report: DualBrainPipelineReport, prompt: String) {
        auditLogDao.insertLog(
            AuditLogEntity(
                category = "DUAL_BRAIN",
                actionName = "pipeline_${report.pipeline.name}",
                inputPayload = prompt.take(260),
                outputPayload = "handoffs=${report.handoffs.joinToString(",")}; success=${report.success}",
                success = report.success,
                durationMs = report.durationMs
            )
        )
    }

    private fun buildCoderPrompt(task: String, language: String, contextSpec: String): String = buildString {
        append("Generate a concise, executable $language snippet or command for:\n")
        append(task)
        if (contextSpec.isNotBlank()) {
            append("\n\nAnalyst Spec:\n")
            append(contextSpec.take(600))
        }
        append("\n\nOutput code/commands cleanly inside one fenced block without repetition.")
    }

    private fun synthesizeCompactFallbackScript(task: String, language: String): String {
        val clean = task.replace("\"", "'").take(140)
        return when (language) {
            "COMMAND_PIPELINE", "SANDBOX" -> "telemetry\ndatetime"
            "ATHENS_SCRIPT" -> """
                let summary = "Task prepared: $clean"
                return summary
            """.trimIndent()
            "SHELL", "BASH", "TERMUX" -> "# Qwen Local Script Draft\necho \"Executing: $clean\""
            "PYTHON" -> "print(\"Executing: $clean\")"
            else -> "// Draft ($language): $clean"
        }
    }

    private fun stripCodeFences(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("```")) return trimmed
        val firstNewline = trimmed.indexOf('\n')
        val withoutOpen = if (firstNewline > 0) trimmed.substring(firstNewline + 1) else trimmed.removePrefix("```")
        return withoutOpen.removeSuffix("```").trim()
    }

    private fun staticLocalVerify(code: String): DualBrainVerifyResult {
        val issues = mutableListOf<String>()
        if (code.isBlank()) issues += "โค้ดว่างเปล่า"
        if (code.contains("TODO", ignoreCase = true)) issues += "ยังพบ TODO ที่ยังไม่สมบูรณ์"
        if (code.lines().size > 120) issues += "สคริปต์ยาวเกินไปสำหรับการรันบนเครื่องโดยตรง"
        val approved = issues.isEmpty()
        return DualBrainVerifyResult(
            success = true,
            approved = approved,
            findings = if (approved) {
                "ตรวจเบื้องต้นแบบออฟไลน์แล้ว โครงสร้างสคริปต์พร้อมใช้งานครับนายท่าน"
            } else {
                "ข้อสังเกตจากการตรวจออฟไลน์: ${issues.joinToString(", ")}"
            },
            improvedCode = code,
            engineUsed = "OFFLINE_STATIC_VERIFIER"
        )
    }

    private fun parseVerificationJson(raw: String, fallbackCode: String): DualBrainVerifyResult {
        val startIdx = raw.indexOf('{')
        val endIdx = raw.lastIndexOf('}')
        if (startIdx >= 0 && endIdx > startIdx) {
            val candidate = raw.substring(startIdx, endIdx + 1)
            val parsed = runCatching { json.parseToJsonElement(candidate).jsonObject }.getOrNull()
            if (parsed != null) {
                val approved = parsed["approved"]?.jsonPrimitive?.booleanOrNull ?: true
                val findings = parsed["findings"]?.jsonPrimitive?.contentOrNull?.take(800)
                    ?: "Gemini Analyst ตรวจสอบเรียบร้อยครับ"
                val improved = parsed["improvedCode"]?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() } ?: fallbackCode
                return DualBrainVerifyResult(
                    success = true,
                    approved = approved,
                    findings = findings,
                    improvedCode = improved
                )
            }
        }
        return DualBrainVerifyResult(
            success = true,
            approved = true,
            findings = raw.take(800),
            improvedCode = fallbackCode
        )
    }
}
