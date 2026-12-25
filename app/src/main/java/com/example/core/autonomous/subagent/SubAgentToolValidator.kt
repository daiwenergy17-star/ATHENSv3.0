package com.example.core.autonomous.subagent

import com.example.core.tools.SovereignToolRegistry

data class SubAgentToolValidationResult(
    val allowedTools: List<String>,
    val rejectedRecursiveTools: List<String>,
    val rejectedUnknownTools: List<String>
)

object SubAgentToolValidator {

    val FORBIDDEN_RECURSIVE_TOOLS: Set<String> = setOf(
        "delegate_to_sub_agents",
        "create_sub_agent",
        "delete_sub_agent",
        "cancel_sub_agents",
        "run_closed_loop_swarm"
    )

    fun validateAllowedTools(
        requestedTools: List<String>,
        registeredTools: Set<String>
    ): SubAgentToolValidationResult {
        val allowed = mutableListOf<String>()
        val rejectedRecursive = mutableListOf<String>()
        val rejectedUnknown = mutableListOf<String>()
        val seen = LinkedHashSet<String>()

        for (raw in requestedTools) {
            val clean = raw.trim()
            if (clean.isBlank() || !seen.add(clean)) continue
            when {
                clean in FORBIDDEN_RECURSIVE_TOOLS -> rejectedRecursive.add(clean)
                clean in registeredTools -> allowed.add(clean)
                else -> rejectedUnknown.add(clean)
            }
        }

        return SubAgentToolValidationResult(
            allowedTools = allowed,
            rejectedRecursiveTools = rejectedRecursive,
            rejectedUnknownTools = rejectedUnknown
        )
    }

    fun filterAllowedTools(
        requestedTools: List<String>,
        registeredTools: Set<String>
    ): List<String> = validateAllowedTools(requestedTools, registeredTools).allowedTools

    fun validateAllowedTools(
        requestedTools: List<String>,
        toolRegistry: SovereignToolRegistry
    ): SubAgentToolValidationResult = validateAllowedTools(
        requestedTools = requestedTools,
        registeredTools = toolRegistry.registeredToolNames()
    )
}
