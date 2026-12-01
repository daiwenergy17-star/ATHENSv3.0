package com.example.core.omni

import com.example.core.memory.TotalRecallMemoryManager
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

class AdaptiveExecutionLoop(
    private val escalationEngine: RootEscalationEngine,
    private val auditLogDao: AuditLogDao,
    private val memoryManager: TotalRecallMemoryManager? = null
) {
    private val learnedTierCache = ConcurrentHashMap<String, AccessTier>()

    suspend fun execute(request: AdaptiveExecutionRequest): AdaptiveExecutionReport {
        val start = monotonicMs()
        val maxAttempts = request.maxAttempts.coerceIn(1, 12)
        val totalBudgetMs = request.timeoutMs.coerceIn(500L, 60_000L)
        val actionLabel = request.targetAction.trim()
            .ifBlank { request.commandOrPayload.trim().take(60) }
            .ifBlank { "adaptive_action" }

        val signatureKey = buildSignatureKey(request)
        val learnedShortcut = resolveLearnedShortcutTier(signatureKey, request)
        val planQueue = buildAdaptivePlanQueue(request, learnedShortcut)

        val attempts = mutableListOf<EscalationAttemptRecord>()
        var stoppedReason = "ALL_TIERS_EXHAUSTED"
        var winningTier: AccessTier? = null
        var winningMechanism = ""
        var finalOutput = ""

        for (candidateTier in planQueue) {
            if (attempts.size >= maxAttempts) {
                stoppedReason = "MAX_ATTEMPTS_REACHED"
                break
            }
            val elapsedSoFar = monotonicMs() - start
            val remainingBudget = totalBudgetMs - elapsedSoFar
            if (remainingBudget < MIN_REMAINING_BUDGET_MS) {
                stoppedReason = "TIMEOUT_BUDGET_EXHAUSTED"
                break
            }

            val perAttemptTimeout = remainingBudget.coerceAtMost(MAX_SINGLE_ATTEMPT_MS)
            val attemptNum = attempts.size + 1
            val isShortcut = (candidateTier == learnedShortcut && attemptNum == 1)

            val outcome = escalationEngine.executeOnTier(
                tier = candidateTier,
                request = request,
                perAttemptTimeoutMs = perAttemptTimeout
            )

            val failureReason = if (outcome.success) {
                null
            } else {
                classifyFailure(
                    errorMessage = outcome.errorMessage,
                    stdout = outcome.output,
                    exitCode = outcome.exitCode,
                    timedOut = outcome.timedOut,
                    httpStatusCode = outcome.httpStatusCode
                )
            }

            attempts += EscalationAttemptRecord(
                attemptNumber = attemptNum,
                tier = candidateTier,
                mechanism = outcome.mechanism,
                success = outcome.success,
                exitCode = outcome.exitCode,
                failureReason = failureReason,
                outputPreview = outcome.output.take(400),
                errorMessage = outcome.errorMessage.take(300),
                durationMs = outcome.durationMs,
                usedLearnedShortcut = isShortcut
            )

            if (outcome.success) {
                winningTier = candidateTier
                winningMechanism = outcome.mechanism
                finalOutput = outcome.output
                stoppedReason = "SUCCEEDED"
                learnedTierCache[signatureKey] = candidateTier
                break
            }

            // If we hit overall budget right after this attempt, stop cleanly without overrun
            val postElapsed = monotonicMs() - start
            if (postElapsed >= totalBudgetMs) {
                stoppedReason = "TIMEOUT_BUDGET_EXHAUSTED"
                break
            }
            if (attempts.size >= maxAttempts) {
                stoppedReason = "MAX_ATTEMPTS_REACHED"
                break
            }
        }

        val totalDuration = (monotonicMs() - start).coerceAtLeast(1L)
        val winTierRef = winningTier
        val succeeded = winTierRef != null
        val traceStr = attempts.joinToString(" -> ") { rec ->
            val state = if (rec.success) "OK" else (rec.failureReason?.name ?: "ERR")
            "T${rec.tier.level}(${rec.mechanism}):$state"
        }

        val summary = if (winTierRef != null) {
            "สำเร็จที่ ${winTierRef.displayLabel} ($winningMechanism) หลังลอง ${attempts.size} รอบ ($totalDuration ms): $traceStr"
        } else {
            "หยุดการทำงาน ($stoppedReason) หลังลอง ${attempts.size} รอบ ($totalDuration ms): $traceStr"
        }

        val report = AdaptiveExecutionReport(
            success = succeeded,
            action = actionLabel,
            winningTier = winningTier,
            winningMechanism = winningMechanism,
            learnedShortcutTier = learnedShortcut,
            attempts = attempts.toList(),
            finalOutput = finalOutput,
            totalDurationMs = totalDuration,
            stoppedReason = stoppedReason,
            summary = summary
        )

        persistOutcomeTelemetry(
            signatureKey = signatureKey,
            report = report,
            actionLabel = actionLabel
        )

        return report
    }

    fun getCachedWinningTier(actionOrCommand: String): AccessTier? {
        val key = normalizeSignature(actionOrCommand)
        return learnedTierCache[key]
    }

    private suspend fun resolveLearnedShortcutTier(
        signatureKey: String,
        request: AdaptiveExecutionRequest
    ): AccessTier? {
        if (request.preferredStartTier != null) return null
        learnedTierCache[signatureKey]?.let { return it }

        val mgr = memoryManager ?: return null
        val hits = runCatching { mgr.searchMemories("escalation $signatureKey", 4) }.getOrDefault(emptyList())
        val matching = hits.firstOrNull { entry ->
            entry.sourceType == "ESCALATION" &&
                (entry.title.contains(signatureKey, ignoreCase = true) ||
                    entry.content.contains(signatureKey, ignoreCase = true))
        } ?: return null

        val match = WINNING_TIER_REGEX.find(matching.content) ?: return null
        return AccessTier.fromString(match.groupValues[1])
    }

    private fun buildAdaptivePlanQueue(
        request: AdaptiveExecutionRequest,
        learnedShortcut: AccessTier?
    ): List<AccessTier> {
        val baseLadder = listOf(
            AccessTier.APP_INTENT,
            AccessTier.PRIVILEGED_SHELL,
            AccessTier.ROOT_SU,
            AccessTier.REMOTE_PROTOCOL
        )
        val ordered = linkedSetOf<AccessTier>()
        if (learnedShortcut != null) {
            ordered.add(learnedShortcut)
        }
        val startTier = request.preferredStartTier
        if (startTier != null) {
            val startIdx = baseLadder.indexOf(startTier).coerceAtLeast(0)
            for (i in startIdx until baseLadder.size) {
                ordered.add(baseLadder[i])
            }
        }
        baseLadder.forEach(ordered::add)

        return ordered.filter { tier ->
            !(request.offlineOnly && tier == AccessTier.REMOTE_PROTOCOL &&
                !request.remoteUrl.contains("127.0.0.1") &&
                !request.remoteUrl.contains("localhost", ignoreCase = true) &&
                request.remoteHost != "127.0.0.1" &&
                !request.remoteHost.equals("localhost", ignoreCase = true))
        }
    }

    private suspend fun persistOutcomeTelemetry(
        signatureKey: String,
        report: AdaptiveExecutionReport,
        actionLabel: String
    ) {
        runCatching {
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "OMNI",
                    actionName = "adaptive_escalation",
                    inputPayload = "sig=$signatureKey action=$actionLabel",
                    outputPayload = report.summary.take(900),
                    success = report.success,
                    durationMs = report.totalDurationMs
                )
            )
        }

        val winTier = report.winningTier
        val mgr = memoryManager
        if (report.success && winTier != null && mgr != null) {
            runCatching {
                // Keep memory content clean of credential keywords so NotificationFilter accepts it reliably
                val memTitle = "Escalation Winner [$signatureKey] -> ${winTier.name}"
                val memBody = "Action=$actionLabel | winning_tier=${winTier.name} | mechanism=${report.winningMechanism} | attempts=${report.attempts.size} | trace=${report.summary.take(260)}"
                mgr.saveManualOrSystemMemory(
                    title = memTitle,
                    content = memBody,
                    sourceType = "ESCALATION",
                    sourceAppLabel = "ATHENS Omni",
                    tags = "escalation,winning_tier,${winTier.name.lowercase(Locale.US)}",
                    importance = 3
                )
            }
        }
    }

    companion object {
        private const val MIN_REMAINING_BUDGET_MS = 120L
        private const val MAX_SINGLE_ATTEMPT_MS = 10_000L
        private val WINNING_TIER_REGEX = Regex("""winning_tier=([A-Z0-9_]+)""")

        private fun monotonicMs(): Long = System.nanoTime() / 1_000_000L

        fun classifyFailure(
            errorMessage: String,
            stdout: String = "",
            exitCode: Int = -1,
            timedOut: Boolean = false,
            httpStatusCode: Int = 0
        ): EscalationFailureReason {
            if (timedOut) return EscalationFailureReason.TIMEOUT
            val combined = "$errorMessage $stdout".lowercase(Locale.US)
            return when {
                combined.contains("permission denied") ||
                    combined.contains("eacces") ||
                    combined.contains("eperm") ||
                    combined.contains("operation not permitted") ||
                    combined.contains("selinux") ||
                    combined.contains("avc: denied") ||
                    combined.contains("access denied") ||
                    combined.contains("uid=0 required") ||
                    combined.contains("not permitted") -> EscalationFailureReason.PERMISSION_DENIED

                combined.contains("timed out") ||
                    combined.contains("timeout") -> EscalationFailureReason.TIMEOUT

                combined.contains("connection refused") ||
                    combined.contains("econnrefused") ||
                    combined.contains("unreachable") ||
                    combined.contains("failed to connect") ||
                    combined.contains("connect failed") ||
                    combined.contains("no route to host") -> EscalationFailureReason.CONNECTION_REFUSED

                httpStatusCode >= 400 ||
                    combined.contains("http 4") ||
                    combined.contains("http 5") -> EscalationFailureReason.HTTP_ERROR

                combined.contains("unavailable") ||
                    combined.contains("not connected") ||
                    combined.contains("not configured") ||
                    combined.contains("disabled") ||
                    combined.contains("requires shell") ||
                    combined.contains("no su") ||
                    combined.contains("no magisk") -> EscalationFailureReason.UNAVAILABLE

                exitCode != 0 && exitCode != -1 -> EscalationFailureReason.NON_ZERO_EXIT
                else -> EscalationFailureReason.UNKNOWN
            }
        }

        private fun buildSignatureKey(request: AdaptiveExecutionRequest): String {
            val raw = when {
                request.targetAction.isNotBlank() && request.commandOrPayload.isNotBlank() ->
                    "${request.targetAction}:${request.commandOrPayload.split(' ').firstOrNull().orEmpty()}"
                request.targetAction.isNotBlank() -> request.targetAction
                request.commandOrPayload.isNotBlank() -> request.commandOrPayload
                request.remoteUrl.isNotBlank() -> request.remoteUrl
                request.remoteHost.isNotBlank() -> "${request.remoteHost}:${request.remotePort}"
                else -> "generic"
            }
            return normalizeSignature(raw)
        }

        private fun normalizeSignature(raw: String): String =
            raw.trim()
                .lowercase(Locale.US)
                .replace(Regex("""[^a-z0-9_.:/-]+"""), "_")
                .trim('_')
                .ifBlank { "generic" }
                .take(48)
    }
}
