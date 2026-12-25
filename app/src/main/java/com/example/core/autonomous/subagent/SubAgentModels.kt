package com.example.core.autonomous.subagent

import kotlinx.serialization.Serializable

@Serializable
data class SubAgentProfile(
    val id: String,
    val name: String,
    val description: String,
    val systemPrompt: String,
    val allowedTools: List<String> = emptyList(),
    val isBuiltIn: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val providerId: String? = null,
    val modelOverride: String? = null
)

@Serializable
data class SubAgentTask(
    val id: String,
    val profileIdOrName: String = "",
    val customName: String? = null,
    val customSystemPrompt: String? = null,
    val customAllowedTools: List<String>? = null,
    val instruction: String,
    val dependsOnTaskId: String? = null,
    val providerId: String? = null,
    val modelOverride: String? = null
)

@Serializable
data class SubAgentResult(
    val taskId: String,
    val agentName: String,
    val success: Boolean,
    val output: String,
    val durationMs: Long,
    val errorMessage: String? = null
)

data class SubAgentRunState(
    val runId: String = "",
    val isRunning: Boolean = false,
    val goal: String = "",
    val activeAgentNames: List<String> = emptyList(),
    val completedCount: Int = 0,
    val totalCount: Int = 0,
    val statusLine: String = ""
)

data class SubAgentMissionReport(
    val runId: String,
    val goal: String,
    val success: Boolean,
    val synthesizedAnswer: String,
    val results: List<SubAgentResult>,
    val durationMs: Long,
    val cancelled: Boolean = false,
    val errorMessage: String? = null
)

data class ClosedLoopSwarmReport(
    val runId: String,
    val goal: String,
    val success: Boolean,
    val verdict: String,
    val revisionRounds: Int,
    val maxRevisionRounds: Int,
    val stageResults: List<SubAgentResult>,
    val synthesizedAnswer: String,
    val durationMs: Long,
    val errorMessage: String? = null
)
