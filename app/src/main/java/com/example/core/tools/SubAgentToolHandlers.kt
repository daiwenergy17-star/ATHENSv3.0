package com.example.core.tools

import com.example.core.autonomous.subagent.SubAgentOrchestrator
import com.example.core.autonomous.subagent.SubAgentProfile
import com.example.core.autonomous.subagent.SubAgentToolValidator
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

internal object SubAgentToolHandlers {

    suspend fun handleDelegateToSubAgents(
        orchestrator: SubAgentOrchestrator?,
        args: JsonObject
    ): String {
        if (orchestrator == null) {
            return """{"success":false,"error":"SubAgentOrchestrator is not initialized"}"""
        }
        val goal = args["goal"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        if (goal.isBlank()) {
            return """{"success":false,"error":"goal is required"}"""
        }
        val preferred = extractStringList(args["preferredAgents"] ?: args["preferred_agents"])
        val maxSubTasks = (args["maxSubTasks"] ?: args["max_sub_tasks"])
            ?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            ?: SubAgentOrchestrator.DEFAULT_MAX_SUB_TASKS

        val report = orchestrator.executeMission(
            goal = goal,
            preferredAgents = preferred,
            maxSubTasks = maxSubTasks
        )

        val resultsArr = buildJsonArray {
            report.results.forEach { res ->
                add(buildJsonObject {
                    put("taskId", res.taskId)
                    put("agentName", res.agentName)
                    put("success", res.success)
                    put("output", res.output.take(1500))
                    put("durationMs", res.durationMs)
                    if (!res.errorMessage.isNullOrBlank()) {
                        put("errorMessage", res.errorMessage)
                    }
                })
            }
        }

        return buildJsonObject {
            put("success", report.success)
            put("runId", report.runId)
            put("goal", report.goal)
            put("cancelled", report.cancelled)
            put("synthesizedAnswer", report.synthesizedAnswer)
            put("subAgentResults", resultsArr)
            put("durationMs", report.durationMs)
            if (!report.errorMessage.isNullOrBlank()) {
                put("error", report.errorMessage)
            }
        }.toString()
    }

    suspend fun handleRunClosedLoopSwarm(
        orchestrator: SubAgentOrchestrator?,
        args: JsonObject
    ): String {
        if (orchestrator == null) {
            return """{"success":false,"error":"SubAgentOrchestrator is not initialized"}"""
        }
        val goal = args["goal"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        if (goal.isBlank()) {
            return """{"success":false,"error":"goal is required"}"""
        }
        val maxRevisionRounds = (args["maxRevisionRounds"] ?: args["max_revision_rounds"])
            ?.jsonPrimitive?.contentOrNull?.toIntOrNull()

        val report = if (maxRevisionRounds != null) {
            orchestrator.executeClosedLoopSwarm(goal, maxRevisionRounds)
        } else {
            orchestrator.executeClosedLoopSwarm(goal)
        }

        val stageArr = buildJsonArray {
            report.stageResults.forEach { res ->
                add(buildJsonObject {
                    put("taskId", res.taskId)
                    put("agentName", res.agentName)
                    put("success", res.success)
                    put("output", res.output.take(1500))
                    put("durationMs", res.durationMs)
                    if (!res.errorMessage.isNullOrBlank()) {
                        put("errorMessage", res.errorMessage)
                    }
                })
            }
        }

        return buildJsonObject {
            put("success", report.success)
            put("runId", report.runId)
            put("goal", report.goal)
            put("verdict", report.verdict)
            put("revisionRounds", report.revisionRounds)
            put("maxRevisionRounds", report.maxRevisionRounds)
            put("synthesizedAnswer", report.synthesizedAnswer)
            put("stageResults", stageArr)
            put("durationMs", report.durationMs)
            if (!report.errorMessage.isNullOrBlank()) {
                put("error", report.errorMessage)
            }
        }.toString()
    }

    suspend fun handleCreateSubAgent(
        orchestrator: SubAgentOrchestrator?,
        registeredTools: Set<String>,
        args: JsonObject
    ): String {
        if (orchestrator == null) {
            return """{"success":false,"error":"SubAgentOrchestrator is not initialized"}"""
        }
        val name = args["name"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val description = args["description"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val systemPrompt = (args["systemPrompt"] ?: args["system_prompt"])
            ?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val requestedTools = extractStringList(args["allowedTools"] ?: args["allowed_tools"])

        val validation = SubAgentToolValidator.validateAllowedTools(
            requestedTools = requestedTools,
            registeredTools = registeredTools
        )

        val result = orchestrator.profileStore.upsertCustomProfile(
            SubAgentProfile(
                id = "",
                name = name,
                description = description,
                systemPrompt = systemPrompt,
                allowedTools = validation.allowedTools,
                isBuiltIn = false
            )
        )

        return result.fold(
            onSuccess = { saved ->
                buildJsonObject {
                    put("success", true)
                    put("profile", buildJsonObject {
                        put("id", saved.id)
                        put("name", saved.name)
                        put("description", saved.description)
                        put("isBuiltIn", saved.isBuiltIn)
                        putJsonArray("allowedTools") {
                            saved.allowedTools.forEach { add(JsonPrimitive(it)) }
                        }
                    })
                    if (validation.rejectedRecursiveTools.isNotEmpty()) {
                        putJsonArray("rejectedRecursiveTools") {
                            validation.rejectedRecursiveTools.forEach { add(JsonPrimitive(it)) }
                        }
                    }
                    if (validation.rejectedUnknownTools.isNotEmpty()) {
                        putJsonArray("rejectedUnknownTools") {
                            validation.rejectedUnknownTools.forEach { add(JsonPrimitive(it)) }
                        }
                    }
                    put("message", "สร้างซับเอเจนต์ '${saved.name}' เรียบร้อยแล้วครับนายท่าน")
                }.toString()
            },
            onFailure = { err ->
                buildJsonObject {
                    put("success", false)
                    put("error", err.localizedMessage ?: "Failed to create sub-agent profile")
                }.toString()
            }
        )
    }

    suspend fun handleListSubAgents(
        orchestrator: SubAgentOrchestrator?
    ): String {
        if (orchestrator == null) {
            return """{"success":false,"error":"SubAgentOrchestrator is not initialized"}"""
        }
        val profiles = orchestrator.profileStore.listProfiles()
        val arr = buildJsonArray {
            profiles.forEach { p ->
                add(buildJsonObject {
                    put("id", p.id)
                    put("name", p.name)
                    put("description", p.description)
                    put("isBuiltIn", p.isBuiltIn)
                    putJsonArray("allowedTools") {
                        p.allowedTools.forEach { add(JsonPrimitive(it)) }
                    }
                })
            }
        }
        return buildJsonObject {
            put("success", true)
            put("count", profiles.size)
            put("builtInCount", profiles.count { it.isBuiltIn })
            put("customCount", profiles.count { !it.isBuiltIn })
            put("profiles", arr)
        }.toString()
    }

    suspend fun handleDeleteSubAgent(
        orchestrator: SubAgentOrchestrator?,
        args: JsonObject
    ): String {
        if (orchestrator == null) {
            return """{"success":false,"error":"SubAgentOrchestrator is not initialized"}"""
        }
        val idOrName = (args["idOrName"] ?: args["id_or_name"])
            ?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        if (idOrName.isBlank()) {
            return """{"success":false,"error":"idOrName is required"}"""
        }
        val existing = orchestrator.profileStore.findProfile(idOrName)
        if (existing?.isBuiltIn == true) {
            return buildJsonObject {
                put("success", false)
                put("idOrName", idOrName)
                put("error", "ไม่สามารถลบซับเอเจนต์สายหลัก (Built-in) '${existing.name}' ได้ครับนายท่าน")
            }.toString()
        }
        val deleteResult = orchestrator.profileStore.deleteCustomProfile(idOrName)
        return deleteResult.fold(
            onSuccess = { deleted ->
                buildJsonObject {
                    put("success", deleted)
                    put("idOrName", idOrName)
                    put(
                        "message",
                        if (deleted) "ลบ Custom Sub-Agent '$idOrName' เรียบร้อยแล้วครับนายท่าน"
                        else "ไม่พบ Custom Sub-Agent '$idOrName' ครับนายท่าน"
                    )
                    if (!deleted) put("error", "Custom sub-agent '$idOrName' not found")
                }.toString()
            },
            onFailure = { failure ->
                buildJsonObject {
                    put("success", false)
                    put("idOrName", idOrName)
                    put("error", failure.localizedMessage ?: "ไม่สามารถลบ Custom Sub-Agent ได้")
                }.toString()
            }
        )
    }

    fun handleCancelSubAgents(
        orchestrator: SubAgentOrchestrator?
    ): String {
        if (orchestrator == null) {
            return """{"success":false,"error":"SubAgentOrchestrator is not initialized"}"""
        }
        val hadActive = orchestrator.cancelCurrentMission()
        return buildJsonObject {
            put("success", true)
            put("cancelled", hadActive)
            put(
                "message",
                if (hadActive) "ยกเลิกภารกิจซับเอเจนต์ที่กำลังทำงานทันทีแล้วครับนายท่าน"
                else "ไม่มีภารกิจซับเอเจนต์ที่กำลังทำงานอยู่ในขณะนี้ครับนายท่าน"
            )
        }.toString()
    }

    private fun extractStringList(element: JsonElement?): List<String> = when (element) {
        null -> emptyList()
        is JsonArray -> element.mapNotNull { runCatching { it.jsonPrimitive.contentOrNull?.trim() }.getOrNull() }
            .filter { it.isNotBlank() }
        else -> {
            val raw = runCatching { element.jsonPrimitive.contentOrNull.orEmpty() }.getOrDefault("")
            if (raw.isBlank()) emptyList()
            else raw.split(",", "\n", ";").map { it.trim() }.filter { it.isNotBlank() }
        }
    }
}
