package com.example.core.tools

import com.example.core.ai.DualBrainOrchestrator
import com.example.core.plugins.UniversalPluginManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

internal object DualBrainAndPluginToolHandlers {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun handleDelegateToQwenCoder(
        orchestrator: DualBrainOrchestrator?,
        args: JsonObject
    ): String {
        if (orchestrator == null) {
            return """{"success":false,"error":"DualBrainOrchestrator is not initialized"}"""
        }
        val task = args["task"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val language = args["language"]?.jsonPrimitive?.contentOrNull ?: "ATHENS_SCRIPT"
        val contextSpec = args["context_spec"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val runSandbox = args["execute_in_sandbox"]?.jsonPrimitive?.booleanOrNull ?: false

        val r = orchestrator.delegateToQwenCoder(
            task = task,
            language = language,
            contextSpec = contextSpec,
            executeInSandbox = runSandbox
        )
        return buildJsonObject {
            put("success", r.success)
            put("language", r.language)
            put("engineUsed", r.engineUsed)
            put("generatedCode", r.generatedCode)
            put("loopBreakerTriggered", r.loopBreakerTriggered)
            if (r.executedSandboxOutput.isNotBlank()) put("sandboxOutput", r.executedSandboxOutput)
            if (r.errorMessage.isNotBlank()) put("error", r.errorMessage)
            put("durationMs", r.durationMs)
        }.toString()
    }

    suspend fun handleVerifyCodeWithGemini(
        orchestrator: DualBrainOrchestrator?,
        args: JsonObject
    ): String {
        if (orchestrator == null) {
            return """{"success":false,"error":"DualBrainOrchestrator is not initialized"}"""
        }
        val codeOrCmd = args["code_or_command"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val goalOrLogs = args["goal_or_logs"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val context = args["context"]?.jsonPrimitive?.contentOrNull.orEmpty()

        val r = orchestrator.verifyCodeWithGemini(
            codeOrCommand = codeOrCmd,
            goalOrLogs = goalOrLogs,
            context = context
        )
        return buildJsonObject {
            put("success", r.success)
            put("approved", r.approved)
            put("findings", r.findings)
            put("improvedCode", r.improvedCode)
            put("engineUsed", r.engineUsed)
            if (r.errorMessage.isNotBlank()) put("error", r.errorMessage)
            put("durationMs", r.durationMs)
        }.toString()
    }

    suspend fun handleInstallUniversalPlugin(
        pluginManager: UniversalPluginManager?,
        args: JsonObject,
        offlineOnly: Boolean
    ): String {
        if (pluginManager == null) {
            return """{"success":false,"error":"UniversalPluginManager unavailable"}"""
        }
        val sourceType = args["source_type"]?.jsonPrimitive?.contentOrNull ?: "OPENAPI"
        val endpointOrSpec = args["endpoint_or_spec"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val name = args["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val authHeaderJson = args["auth_header_json"]?.jsonPrimitive?.contentOrNull.orEmpty()

        val r = pluginManager.installPlugin(
            sourceTypeRaw = sourceType,
            endpointOrSpec = endpointOrSpec,
            customName = name,
            authHeaderJson = authHeaderJson,
            offlineOnly = offlineOnly
        )
        val toolsArr = buildJsonArray {
            r.discoveredTools.forEach { t ->
                add(buildJsonObject {
                    put("toolName", t.toolName)
                    put("methodOrAction", t.methodOrAction)
                    put("pathOrTarget", t.pathOrTarget)
                    put("description", t.description.take(140))
                })
            }
        }
        return buildJsonObject {
            put("success", r.success)
            put("pluginId", r.plugin?.id.orEmpty())
            put("pluginName", r.plugin?.name.orEmpty())
            put("sourceType", r.plugin?.sourceType.orEmpty())
            put("toolCount", r.discoveredTools.size)
            put("discoveredTools", toolsArr)
            put("message", r.message)
            if (r.errorMessage.isNotBlank()) put("error", r.errorMessage)
            put("durationMs", r.durationMs)
        }.toString()
    }

    suspend fun handleListInstalledPlugins(pluginManager: UniversalPluginManager?): String {
        if (pluginManager == null) {
            return """{"success":false,"error":"UniversalPluginManager unavailable"}"""
        }
        val list = pluginManager.refreshFromDb()
        val arr = buildJsonArray {
            list.forEach { p ->
                val specs = com.example.core.plugins.PluginJsonCodec.decodeSpecs(p.toolManifestJson)
                add(buildJsonObject {
                    put("id", p.id)
                    put("name", p.name)
                    put("sourceType", p.sourceType)
                    put("endpointOrPath", p.endpointOrPath)
                    put("isEnabled", p.isEnabled)
                    put("toolCount", specs.size)
                    putJsonArray("toolNames") {
                        specs.forEach { add(kotlinx.serialization.json.JsonPrimitive(it.toolName)) }
                    }
                })
            }
        }
        return buildJsonObject {
            put("success", true)
            put("count", list.size)
            put("plugins", arr)
        }.toString()
    }

    suspend fun handleRemoveOrTogglePlugin(
        pluginManager: UniversalPluginManager?,
        args: JsonObject
    ): String {
        if (pluginManager == null) {
            return """{"success":false,"error":"UniversalPluginManager unavailable"}"""
        }
        val pluginId = args["plugin_id"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase() ?: "toggle"
        val enabled = args["enabled"]?.jsonPrimitive?.booleanOrNull ?: true
        if (pluginId.isBlank()) {
            return """{"success":false,"error":"plugin_id is required"}"""
        }
        val ok = if (action == "remove" || action == "delete") {
            pluginManager.removePlugin(pluginId)
        } else {
            pluginManager.togglePlugin(pluginId, enabled)
        }
        return buildJsonObject {
            put("success", ok)
            put("pluginId", pluginId)
            put("action", action)
            if (action != "remove" && action != "delete") put("enabled", enabled)
            put("message", if (ok) "Plugin '$pluginId' updated ($action)" else "Plugin '$pluginId' not found")
        }.toString()
    }

    suspend fun handleExecuteDynamicPluginTool(
        pluginManager: UniversalPluginManager?,
        toolOrPluginId: String,
        actionNameOverride: String,
        rawArgsJson: String,
        directArgs: JsonObject,
        offlineOnly: Boolean
    ): String {
        if (pluginManager == null) {
            return """{"success":false,"error":"UniversalPluginManager unavailable"}"""
        }
        val parsedArgs = if (rawArgsJson.isNotBlank()) {
            runCatching { json.parseToJsonElement(rawArgsJson).jsonObject }.getOrNull() ?: directArgs
        } else {
            directArgs
        }
        val r = pluginManager.executeTool(
            toolOrPluginId = toolOrPluginId,
            arguments = parsedArgs,
            actionNameOverride = actionNameOverride,
            offlineOnly = offlineOnly
        )
        return buildJsonObject {
            put("success", r.success)
            put("pluginId", r.pluginId)
            put("toolName", r.toolName)
            put("httpStatus", r.httpStatus)
            put("output", r.output)
            if (r.errorMessage.isNotBlank()) put("error", r.errorMessage)
            put("durationMs", r.durationMs)
        }.toString()
    }
}
