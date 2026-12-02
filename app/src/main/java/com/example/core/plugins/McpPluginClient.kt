package com.example.core.plugins

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

class McpPluginClient(
    private val httpClient: OkHttpClient = defaultHttpClient()
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun discoverTools(
        pluginId: String,
        endpointUrl: String,
        authHeaderJson: String = "",
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): Result<List<DynamicToolSpec>> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanUrl = endpointUrl.trim()
            require(cleanUrl.startsWith("http://") || cleanUrl.startsWith("https://")) {
                "MCP endpoint URL must start with http:// or https://"
            }
            val headers = PluginJsonCodec.parseAuthHeaders(authHeaderJson)

            // Best-effort MCP initialize handshake (some stateless servers skip or accept directly).
            runCatching {
                val initPayload = buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", 1)
                    put("method", "initialize")
                    putJsonObject("params") {
                        put("protocolVersion", "2024-11-05")
                        putJsonObject("clientInfo") {
                            put("name", "ATHENS")
                            put("version", "3.0")
                        }
                        putJsonObject("capabilities") {}
                    }
                }.toString()
                postJsonRpc(cleanUrl, initPayload, headers, timeoutMs.coerceAtMost(6_000L))
            }

            val listPayload = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", 2)
                put("method", "tools/list")
                putJsonObject("params") {}
            }.toString()

            val responseJson = postJsonRpc(cleanUrl, listPayload, headers, timeoutMs).getOrThrow()
            responseJson["error"]?.let { errObj ->
                val msg = errObj.jsonObject["message"]?.jsonPrimitive?.contentOrNull ?: errObj.toString()
                throw IllegalStateException("MCP tools/list error: $msg")
            }

            val resultObj = responseJson["result"]?.jsonObject ?: responseJson
            val toolsArr = resultObj["tools"]?.jsonArray
                ?: throw IllegalStateException("MCP server did not return a 'tools' array")

            val shortPluginId = PluginJsonCodec.sanitizeIdentifier(pluginId, maxLen = 14)
            toolsArr.mapNotNull { el ->
                val obj = runCatching { el.jsonObject }.getOrNull() ?: return@mapNotNull null
                val remoteName = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (remoteName.isBlank()) return@mapNotNull null
                val description = obj["description"]?.jsonPrimitive?.contentOrNull
                    ?.trim()
                    ?.ifBlank { "MCP tool $remoteName" }
                    ?: "MCP tool $remoteName"

                val inputSchema = runCatching { obj["inputSchema"]?.jsonObject }.getOrNull()
                val requiredSet = runCatching {
                    inputSchema?.get("required")?.jsonArray
                        ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                        ?.toSet()
                }.getOrNull() ?: emptySet()

                val props = runCatching { inputSchema?.get("properties")?.jsonObject }.getOrNull()
                val params = props?.entries?.map { (paramName, schemaEl) ->
                    val schemaObj = runCatching { schemaEl.jsonObject }.getOrNull()
                        ?: buildJsonObject { put("type", "string") }
                    val sanitized = sanitizeGeminiToolSchema(schemaObj)
                    PluginParamSpec(
                        name = paramName,
                        type = sanitized["type"]?.jsonPrimitive?.contentOrNull ?: "STRING",
                        description = sanitized["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        required = paramName in requiredSet,
                        location = "body",
                        schemaJson = sanitized.toString()
                    )
                } ?: emptyList()

                DynamicToolSpec(
                    toolName = "mcp_${shortPluginId}_${PluginJsonCodec.sanitizeIdentifier(remoteName, 28)}",
                    pluginId = pluginId,
                    description = "[MCP] $description",
                    methodOrAction = "MCP_RPC",
                    pathOrTarget = remoteName,
                    baseUrlOrWorkspace = cleanUrl,
                    parameters = params
                )
            }
        }
    }

    fun sanitizeGeminiToolSchema(schema: JsonObject): JsonObject =
        PluginSchemaSanitizer.sanitizeGeminiToolSchema(schema)

    suspend fun callTool(
        pluginId: String,
        endpointUrl: String,
        spec: DynamicToolSpec,
        arguments: JsonObject,
        authHeaderJson: String = "",
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): PluginExecutionResult = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        runCatching {
            val cleanUrl = endpointUrl.trim().ifBlank { spec.baseUrlOrWorkspace }
            val remoteToolName = spec.pathOrTarget.ifBlank { spec.toolName }
            val headers = PluginJsonCodec.parseAuthHeaders(authHeaderJson)

            val rpcBody = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", 3)
                put("method", "tools/call")
                putJsonObject("params") {
                    put("name", remoteToolName)
                    put("arguments", arguments)
                }
            }.toString()

            val responseJson = postJsonRpc(cleanUrl, rpcBody, headers, timeoutMs).getOrThrow()
            val duration = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            responseJson["error"]?.let { errObj ->
                val msg = errObj.jsonObject["message"]?.jsonPrimitive?.contentOrNull ?: errObj.toString()
                return@runCatching PluginExecutionResult(
                    success = false,
                    pluginId = pluginId,
                    toolName = spec.toolName,
                    errorMessage = "MCP RPC error: $msg",
                    durationMs = duration
                )
            }

            val resultEl = responseJson["result"]
            val textSummary = extractMcpContentText(resultEl?.toString().orEmpty(), resultEl)
            PluginExecutionResult(
                success = true,
                pluginId = pluginId,
                toolName = spec.toolName,
                output = textSummary.take(MAX_OUTPUT_CHARS),
                httpStatus = 200,
                durationMs = duration
            )
        }.getOrElse { err ->
            PluginExecutionResult(
                success = false,
                pluginId = pluginId,
                toolName = spec.toolName,
                errorMessage = err.localizedMessage ?: "MCP tool call failed",
                durationMs = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            )
        }
    }

    private suspend fun postJsonRpc(
        url: String,
        payload: String,
        headers: Map<String, String>,
        timeoutMs: Long
    ): Result<JsonObject> = withTimeout(timeoutMs) {
        runCatching {
            val reqBuilder = Request.Builder()
                .url(url)
                .header("Accept", "application/json, text/event-stream")
                .header("Content-Type", "application/json")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            headers.forEach { (k, v) ->
                if (k.isNotBlank()) reqBuilder.header(k, v)
            }
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty().trim()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("MCP HTTP ${resp.code}: ${raw.take(240)}")
                }
                val contentType = resp.header("Content-Type").orEmpty()
                val jsonBody = if (contentType.contains("event-stream", ignoreCase = true) || raw.startsWith("data:")) {
                    raw.lineSequence()
                        .map { it.trim() }
                        .filter { it.startsWith("data:") }
                        .map { it.removePrefix("data:").trim() }
                        .lastOrNull { it.startsWith("{") }
                        ?: throw IllegalStateException("Empty MCP SSE stream payload")
                } else {
                    raw
                }
                json.parseToJsonElement(jsonBody).jsonObject
            }
        }
    }

    private fun extractMcpContentText(fallback: String, resultEl: kotlinx.serialization.json.JsonElement?): String {
        val obj = runCatching { resultEl?.jsonObject }.getOrNull() ?: return fallback
        val contentArr = runCatching { obj["content"]?.jsonArray }.getOrNull()
        if (contentArr != null && contentArr.isNotEmpty()) {
            val combined = contentArr.mapNotNull { item ->
                val itemObj = runCatching { item.jsonObject }.getOrNull()
                itemObj?.get("text")?.jsonPrimitive?.contentOrNull ?: item.toString()
            }.joinToString("\n")
            if (combined.isNotBlank()) return combined
        }
        return obj.toString()
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 15_000L
        private const val MAX_OUTPUT_CHARS = 4_000

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .build()
    }
}
