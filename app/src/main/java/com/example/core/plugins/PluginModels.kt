package com.example.core.plugins

import com.example.data.local.PluginEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale

@Serializable
enum class PluginSourceType {
    MCP,
    OPENAPI,
    TERMUX_CLI;

    companion object {
        fun fromString(raw: String): PluginSourceType = when (raw.trim().uppercase(Locale.ROOT)) {
            "MCP", "MCP_SERVER" -> MCP
            "OPENAPI", "SWAGGER", "REST" -> OPENAPI
            "TERMUX", "TERMUX_CLI", "CLI", "GITHUB" -> TERMUX_CLI
            else -> OPENAPI
        }
    }
}

@Serializable
data class PluginParamSpec(
    val name: String,
    val type: String = "string",
    val description: String = "",
    val required: Boolean = false,
    val location: String = "body", // "path", "query", "body", "arg"
    val schemaJson: String = ""
)

@Serializable
data class DynamicToolSpec(
    val toolName: String,
    val pluginId: String = "",
    val description: String = "",
    val methodOrAction: String = "",
    val pathOrTarget: String = "",
    val baseUrlOrWorkspace: String = "",
    val parameters: List<PluginParamSpec> = emptyList()
)

data class PluginInstallResult(
    val success: Boolean,
    val plugin: PluginEntity? = null,
    val discoveredTools: List<DynamicToolSpec> = emptyList(),
    val message: String = "",
    val errorMessage: String = "",
    val durationMs: Long = 0L
)

data class PluginExecutionResult(
    val success: Boolean,
    val pluginId: String,
    val toolName: String,
    val output: String = "",
    val httpStatus: Int = 0,
    val errorMessage: String = "",
    val durationMs: Long = 0L
)

data class UniversalPluginState(
    val isBusy: Boolean = false,
    val activeOperation: String = "",
    val installedPlugins: List<PluginEntity> = emptyList(),
    val lastInstallResult: PluginInstallResult? = null,
    val lastExecutionResult: PluginExecutionResult? = null
)

object PluginJsonCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encodeSpecs(specs: List<DynamicToolSpec>): String =
        runCatching { json.encodeToString(specs) }.getOrDefault("[]")

    fun decodeSpecs(rawJson: String): List<DynamicToolSpec> {
        if (rawJson.isBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<DynamicToolSpec>>(rawJson) }.getOrDefault(emptyList())
    }

    fun sanitizeIdentifier(raw: String, maxLen: Int = 40): String {
        val cleaned = raw.trim()
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9_]+"), "_")
            .trim('_')
            .ifBlank { "tool" }
        val normalized = if (cleaned.first().isDigit()) "p_$cleaned" else cleaned
        return normalized.take(maxLen).trimEnd('_').ifBlank { "plugin_tool" }
    }

    fun parseAuthHeaders(rawAuthJson: String): Map<String, String> {
        if (rawAuthJson.isBlank()) return emptyMap()
        val trimmed = rawAuthJson.trim()
        if (!trimmed.startsWith("{")) {
            return if (trimmed.contains(":")) {
                val idx = trimmed.indexOf(':')
                mapOf(trimmed.substring(0, idx).trim() to trimmed.substring(idx + 1).trim())
            } else {
                mapOf("Authorization" to if (trimmed.startsWith("Bearer ", true)) trimmed else "Bearer $trimmed")
            }
        }
        return runCatching {
            val map = json.decodeFromString<Map<String, String>>(trimmed)
            map
        }.getOrDefault(emptyMap())
    }
}
