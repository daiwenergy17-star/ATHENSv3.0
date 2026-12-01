package com.example.core.autonomous

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
enum class SandboxLanguage(val displayLabel: String) {
    ATHENS_SCRIPT("ATHENS Script"),
    COMMAND_PIPELINE("Command DSL"),
    TERMUX_SSH("Termux / SSH");

    companion object {
        fun fromString(raw: String): SandboxLanguage {
            return when (raw.trim().lowercase()) {
                "command_pipeline", "pipeline", "commands", "dsl" -> COMMAND_PIPELINE
                "termux_ssh", "ssh", "bash", "sh", "termux", "shell" -> TERMUX_SSH
                else -> ATHENS_SCRIPT
            }
        }
    }
}

data class SandboxExecutionRequest(
    val script: String,
    val language: SandboxLanguage = SandboxLanguage.ATHENS_SCRIPT,
    val timeoutMs: Long = DEFAULT_SANDBOX_TIMEOUT_MS,
    val inputs: Map<String, String> = emptyMap(),
    val offlineOnly: Boolean = false
) {
    companion object {
        const val DEFAULT_SANDBOX_TIMEOUT_MS = 5_000L
        const val MIN_SANDBOX_TIMEOUT_MS = 100L
        const val MAX_SANDBOX_TIMEOUT_MS = 30_000L
    }
}

data class SandboxExecutionResult(
    val success: Boolean,
    val language: SandboxLanguage,
    val output: String,
    val logs: List<String> = emptyList(),
    val timedOut: Boolean = false,
    val errorMessage: String = "",
    val durationMs: Long = 1L
)

@Serializable
enum class AutonomousStepKind {
    TOOL,
    PROTOCOL,
    SCRIPT,
    BRIDGE_HTTP,
    BRIDGE_SSH
}

@Serializable
data class AutonomousPlanStep(
    val id: String,
    val title: String,
    val kind: AutonomousStepKind,
    val toolName: String = "",
    val argumentsJson: String = "{}",
    val protocolName: String = "",
    val scriptSource: String = "",
    val scriptLanguage: SandboxLanguage = SandboxLanguage.ATHENS_SCRIPT,
    val url: String = "",
    val httpMethod: String = "POST",
    val bodyJson: String = "",
    val sshCommand: String = "",
    val maxRetries: Int = 1,
    val retryDelayMs: Long = 200L,
    val continueOnError: Boolean = true,
    val timeoutMs: Long = 10_000L,
    val dependsOnStepId: String = ""
)

@Serializable
data class AutonomousTaskPlan(
    val taskId: String,
    val goal: String,
    val steps: List<AutonomousPlanStep>,
    val runInBackground: Boolean = false,
    val saveReportToMemory: Boolean = true,
    val speakSummary: Boolean = false,
    val overallTimeoutMs: Long = 60_000L
)

@Serializable
enum class AutonomousTaskStatus {
    IDLE,
    QUEUED,
    RUNNING,
    COMPLETED,
    PARTIAL_SUCCESS,
    FAILED,
    TIMED_OUT,
    CANCELLED
}

data class AutonomousStepOutcome(
    val stepId: String,
    val title: String,
    val kind: AutonomousStepKind,
    val attempts: Int,
    val success: Boolean,
    val skipped: Boolean = false,
    val timedOut: Boolean = false,
    val output: String = "",
    val errorMessage: String = "",
    val durationMs: Long = 1L
)

data class AutonomousExecutionReport(
    val taskId: String,
    val goal: String,
    val status: AutonomousTaskStatus,
    val stepOutcomes: List<AutonomousStepOutcome>,
    val butlerSummary: String,
    val totalDurationMs: Long,
    val memoryEntryId: Long? = null,
    val executedAt: Long = System.currentTimeMillis()
)

data class AutonomousEngineState(
    val status: AutonomousTaskStatus = AutonomousTaskStatus.IDLE,
    val activeTaskId: String? = null,
    val activeGoal: String = "",
    val activeStepTitle: String = "",
    val completedSteps: Int = 0,
    val totalSteps: Int = 0,
    val lastReport: AutonomousExecutionReport? = null,
    val recentReports: List<AutonomousExecutionReport> = emptyList(),
    val lastSandboxResult: SandboxExecutionResult? = null
) {
    val progressFraction: Float
        get() = if (totalSteps <= 0) 0f else (completedSteps.toFloat() / totalSteps.toFloat()).coerceIn(0f, 1f)
}

object AutonomousJsonCodec {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encodeSteps(steps: List<AutonomousPlanStep>): String = json.encodeToString(steps)

    fun decodeSteps(stepsJson: String): List<AutonomousPlanStep> {
        if (stepsJson.isBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<AutonomousPlanStep>>(stepsJson)
        }.getOrDefault(emptyList())
    }
}
