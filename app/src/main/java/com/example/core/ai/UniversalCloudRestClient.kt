package com.example.core.ai

import com.example.core.network.AthensBoundedDns
import com.example.core.tools.SovereignToolRegistry
import com.example.core.tools.ToolExecutionEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

data class CloudImageAttachment(
    val base64: String,
    val mimeType: String = "image/jpeg"
)

data class CloudChatMessage(
    val role: String,
    val content: String,
    val images: List<CloudImageAttachment> = emptyList()
)

data class CloudChatRequest(
    val provider: CloudProviderPreset,
    val model: String = "",
    val messages: List<CloudChatMessage>,
    val baseUrl: String = "",
    val apiKey: String = "",
    val systemPrompt: String = "",
    val fallbackModel: String = "",
    val maxTokens: Int = 4096,
    val maxToolRounds: Int = 5
)

data class CloudChatResponse(
    val text: String,
    val reasoning: String = "",
    val model: String = "",
    val toolRounds: Int = 0
)

class CloudHttpException(
    val statusCode: Int,
    message: String
) : IOException("Universal Cloud HTTP $statusCode: $message")

/**
 * Direct multi-protocol cloud client. All public network operations execute on Dispatchers.IO.
 * API keys are only placed in request headers and are never logged or included in exceptions.
 */
class UniversalCloudRestClient(
    private val toolRegistry: SovereignToolRegistry? = null,
    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .dns(AthensBoundedDns)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build(),
    private val toolExecutor: ((String, JsonObject) -> ToolExecutionEvent)? = null,
    private val toolDeclarations: JsonArray = toolRegistry?.let { it.geminiToolDeclarations() } ?: JsonArray(emptyList())
) {
    suspend fun chat(request: CloudChatRequest): CloudChatResponse = withContext(Dispatchers.IO) {
        val baseUrl = normalizeCloudBaseUrl(request.baseUrl).ifBlank { request.provider.defaultBaseUrl }
        require(baseUrl.startsWith("https://") || baseUrl.startsWith("http://")) {
            "Cloud provider base URL must use HTTP or HTTPS"
        }
        val model = normalizeCloudModelId(request.model).ifBlank { request.provider.defaultModel }
        require(model.isNotBlank()) { "A cloud model ID is required" }
        when (request.provider.wireProtocol) {
            WireProtocol.OPENAI_COMPATIBLE -> chatOpenAi(request, baseUrl, model)
            WireProtocol.ANTHROPIC_MESSAGES -> chatAnthropic(request, baseUrl, model)
        }
    }

    suspend fun fetchAvailableChatModels(
        provider: CloudProviderPreset,
        baseUrl: String = "",
        apiKey: String = ""
    ): List<String> = withContext(Dispatchers.IO) {
        val normalizedBase = normalizeCloudBaseUrl(baseUrl).ifBlank { provider.defaultBaseUrl }
        val url = "$normalizedBase/models"
        val builder = Request.Builder().url(url).get()
        applyAuth(builder, provider, apiKey)
        val payload = execute(builder.build())
        val root = runCatching { Json.parseToJsonElement(payload).jsonObject }.getOrNull()
            ?: return@withContext emptyList()
        val entries = root["data"]?.let { runCatching { it.jsonArray }.getOrNull() }
            ?: root["models"]?.let { runCatching { it.jsonArray }.getOrNull() }
            ?: JsonArray(emptyList())
        entries.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            (obj["id"] ?: obj["name"])?.jsonPrimitive?.contentOrNull?.trim()
        }.filter { id ->
            id.isNotBlank() && CHAT_MODEL_EXCLUSIONS.none { token ->
                id.lowercase().contains(token)
            }
        }.distinct()
    }

    private suspend fun chatOpenAi(
        request: CloudChatRequest,
        baseUrl: String,
        primaryModel: String
    ): CloudChatResponse {
        val history = mutableListOf<JsonObject>()
        if (request.systemPrompt.isNotBlank()) {
            history += buildJsonObject {
                put("role", "system")
                put("content", request.systemPrompt)
            }
        }
        request.messages.forEach { history += openAiMessage(it) }
        var model = primaryModel
        var round = 0
        var lastText = ""
        val reasoningParts = mutableListOf<String>()
        var reasoning = ""
        while (round <= request.maxToolRounds.coerceIn(0, MAX_TOOL_ROUNDS)) {
            val tools = UniversalToolSchemaAdapter.toOpenAiTools(toolDeclarations)
            val includeTools = toolRegistry != null || toolExecutor != null
            val body = openAiBody(model, history, if (includeTools) tools else null)
            val responseText = postWithFallback(
                request.provider, baseUrl, request.apiKey, model, request.fallbackModel,
                "/chat/completions", body
            )
            val response = Json.parseToJsonElement(responseText).jsonObject
            val choice = response["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                ?: throw IOException("Cloud response did not contain choices")
            val message = choice["message"]?.jsonObject
                ?: throw IOException("Cloud response did not contain a message")
            lastText = message["content"]?.let(::extractText).orEmpty()
            reasoningParts += listOf(
                message["reasoning_content"]?.let(::extractText).orEmpty(),
                extractThinkBlocks(lastText)
            ).filter(String::isNotBlank)
            reasoning = reasoningParts.joinToString("\n")
            val cleanText = removeThinkBlocks(lastText)
            val calls = message["tool_calls"]?.let { runCatching { it.jsonArray }.getOrNull() }
                ?: JsonArray(emptyList())
            if (calls.isEmpty() || round == request.maxToolRounds.coerceIn(0, MAX_TOOL_ROUNDS)) {
                return CloudChatResponse(cleanText, reasoning, model, round)
            }
            history += buildJsonObject {
                put("role", "assistant")
                put("content", message["content"] ?: JsonPrimitive(""))
                put("tool_calls", calls)
            }
            calls.forEach { callElement ->
                val call = callElement as? JsonObject ?: return@forEach
                val function = call["function"] as? JsonObject ?: return@forEach
                val name = function["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val rawArgs = function["arguments"]?.let(::extractText).orEmpty()
                val args = parseToolArguments(rawArgs)
                val result = executeTool(name, args)
                history += buildJsonObject {
                    put("role", "tool")
                    put("tool_call_id", call["id"]?.jsonPrimitive?.contentOrNull.orEmpty())
                    put("content", result.resultJson)
                }
            }
            round++
        }
        return CloudChatResponse(removeThinkBlocks(lastText), reasoning, model, round)
    }

    private suspend fun chatAnthropic(
        request: CloudChatRequest,
        baseUrl: String,
        primaryModel: String
    ): CloudChatResponse {
        val messages = request.messages.map { anthropicMessage(it) }.toMutableList()
        var model = primaryModel
        var round = 0
        var lastText = ""
        val reasoningParts = mutableListOf<String>()
        var reasoning = ""
        while (round <= request.maxToolRounds.coerceIn(0, MAX_TOOL_ROUNDS)) {
            val tools = UniversalToolSchemaAdapter.toAnthropicTools(toolDeclarations)
            val includeTools = toolRegistry != null || toolExecutor != null
            val body = anthropicBody(
                model = model,
                messages = messages,
                system = request.systemPrompt,
                maxTokens = request.maxTokens,
                tools = if (includeTools) tools else null
            )
            val responseText = postWithFallback(
                request.provider, baseUrl, request.apiKey, model, request.fallbackModel,
                "/messages", body
            )
            val response = Json.parseToJsonElement(responseText).jsonObject
            val blocks = response["content"]?.let { runCatching { it.jsonArray }.getOrNull() }
                ?: JsonArray(emptyList())
            val textParts = mutableListOf<String>()
            val thinkingParts = mutableListOf<String>()
            val toolUses = mutableListOf<JsonObject>()
            blocks.forEach { element ->
                val block = element as? JsonObject ?: return@forEach
                when (block["type"]?.jsonPrimitive?.contentOrNull) {
                    "text" -> block["text"]?.jsonPrimitive?.contentOrNull?.let(textParts::add)
                    "thinking" -> block["thinking"]?.jsonPrimitive?.contentOrNull?.let(thinkingParts::add)
                    "tool_use" -> toolUses += block
                }
            }
            lastText = textParts.joinToString("\n")
            reasoningParts += thinkingParts
            reasoning = reasoningParts.joinToString("\n")
            if (toolUses.isEmpty() || round == request.maxToolRounds.coerceIn(0, MAX_TOOL_ROUNDS)) {
                return CloudChatResponse(lastText, reasoning, model, round)
            }
            // Anthropic requires tool_use in an assistant turn and matching tool_result in the next user turn.
            messages += buildJsonObject {
                put("role", "assistant")
                put("content", JsonArray(blocks))
            }
            val results = buildJsonArray {
                toolUses.forEach { tool ->
                    val name = tool["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val id = tool["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val input = tool["input"] as? JsonObject ?: buildJsonObject {}
                    val result = executeTool(name, input)
                    add(buildJsonObject {
                        put("type", "tool_result")
                        put("tool_use_id", id)
                        put("content", result.resultJson)
                    })
                }
            }
            messages += buildJsonObject {
                put("role", "user")
                put("content", JsonArray(results))
            }
            round++
        }
        return CloudChatResponse(lastText, reasoning, model, round)
    }

    private fun postWithFallback(
        provider: CloudProviderPreset,
        baseUrl: String,
        apiKey: String,
        primaryModel: String,
        fallbackModel: String,
        endpoint: String,
        body: JsonObject
    ): String {
        val first = executePost(provider, baseUrl, apiKey, endpoint, body)
        if (first.first !in RETRYABLE_STATUS) {
            if (first.first !in 200..299) throw CloudHttpException(first.first, first.second.take(500))
            return first.second
        }
        val fallback = normalizeCloudModelId(fallbackModel)
        if (fallback.isBlank() || fallback == primaryModel) {
            throw CloudHttpException(first.first, first.second.take(500))
        }
        val fallbackBody = buildJsonObject {
            body.forEach { (key, value) -> if (key == "model") put(key, fallback) else put(key, value) }
        }
        val second = executePost(provider, baseUrl, apiKey, endpoint, fallbackBody)
        if (second.first !in 200..299) throw CloudHttpException(second.first, second.second.take(500))
        return second.second
    }

    private fun executePost(
        provider: CloudProviderPreset,
        baseUrl: String,
        apiKey: String,
        endpoint: String,
        body: JsonObject
    ): Pair<Int, String> {
        val includeTools = body["tools"] != null
        val first = executeRawPost(provider, baseUrl, apiKey, endpoint, body)
        if (first.first == 400 && includeTools) {
            val retryBody = buildJsonObject {
                body.forEach { (key, value) -> if (key != "tools" && key != "tool_choice") put(key, value) }
            }
            return executeRawPost(provider, baseUrl, apiKey, endpoint, retryBody)
        }
        return first
    }

    private fun executeRawPost(
        provider: CloudProviderPreset,
        baseUrl: String,
        apiKey: String,
        endpoint: String,
        body: JsonObject
    ): Pair<Int, String> {
        val builder = Request.Builder()
            .url(baseUrl + endpoint)
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
        applyAuth(builder, provider, apiKey)
        return executeStatus(builder.build())
    }

    private fun executeStatus(request: Request): Pair<Int, String> {
        okHttpClient.newCall(request).execute().use { response ->
            val content = response.body?.string().orEmpty()
            return response.code to content
        }
    }

    private fun execute(request: Request): String {
        val (status, body) = executeStatus(request)
        if (status !in 200..299) throw CloudHttpException(status, body.take(500))
        return body
    }

    private fun applyAuth(builder: Request.Builder, provider: CloudProviderPreset, rawKey: String) {
        val key = rawKey.trim()
        if (key.isBlank()) return
        when (provider.wireProtocol) {
            WireProtocol.OPENAI_COMPATIBLE -> builder.header("Authorization", "Bearer $key")
            WireProtocol.ANTHROPIC_MESSAGES -> {
                builder.header("x-api-key", key)
                builder.header("anthropic-version", ANTHROPIC_VERSION)
            }
        }
    }

    private fun openAiBody(model: String, messages: List<JsonObject>, tools: JsonArray?): JsonObject =
        buildJsonObject {
            put("model", model)
            put("messages", JsonArray(messages))
            put("stream", false)
            if (tools != null) put("tools", tools)
        }

    private fun anthropicBody(
        model: String,
        messages: List<JsonObject>,
        system: String,
        maxTokens: Int,
        tools: JsonArray?
    ): JsonObject = buildJsonObject {
        put("model", model)
        put("max_tokens", maxTokens.coerceIn(1, 8192))
        put("messages", JsonArray(messages))
        if (system.isNotBlank()) put("system", system)
        if (tools != null) put("tools", tools)
    }

    private fun openAiMessage(message: CloudChatMessage): JsonObject = buildJsonObject {
        put("role", if (message.role == "model") "assistant" else message.role)
        if (message.images.isEmpty()) {
            put("content", message.content)
        } else {
            put("content", buildJsonArray {
                add(buildJsonObject { put("type", "text"); put("text", message.content) })
                message.images.forEach { image ->
                    add(buildJsonObject {
                        put("type", "image_url")
                        putJsonObject("image_url") {
                            put("url", "data:${image.mimeType};base64,${image.base64}")
                        }
                    })
                }
            })
        }
    }

    private fun anthropicMessage(message: CloudChatMessage): JsonObject = buildJsonObject {
        put("role", if (message.role == "model") "assistant" else message.role)
        if (message.images.isEmpty()) {
            put("content", message.content)
        } else {
            put("content", buildJsonArray {
                if (message.content.isNotBlank()) add(buildJsonObject {
                    put("type", "text"); put("text", message.content)
                })
                message.images.forEach { image ->
                    add(buildJsonObject {
                        put("type", "image")
                        putJsonObject("source") {
                            put("type", "base64")
                            put("media_type", image.mimeType)
                            put("data", image.base64)
                        }
                    })
                }
            })
        }
    }

    private suspend fun executeTool(name: String, args: JsonObject): ToolExecutionEvent {
        val executor = toolExecutor
        if (executor != null) return executor(name, args)
        val registry = toolRegistry ?: throw IllegalStateException("Cloud tool registry is unavailable")
        return registry.executeCloudTool(name, args)
    }

    private fun parseToolArguments(raw: String): JsonObject =
        runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrElse { buildJsonObject {} }

    private fun extractText(element: JsonElement): String = when {
        element is JsonPrimitive && element.isString -> element.content
        element is JsonArray -> element.mapNotNull { item ->
            (item as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
        }.joinToString("\n")
        else -> element.toString()
    }

    private fun extractThinkBlocks(text: String): String =
        THINK_BLOCK.findAll(text).map { it.groupValues[1].trim() }.filter(String::isNotBlank).joinToString("\n")

    private fun removeThinkBlocks(text: String): String = THINK_BLOCK.replace(text, "").trim()

    companion object {
        private const val ANTHROPIC_VERSION = "2023-06-01"
        private const val MAX_TOOL_ROUNDS = 8
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val RETRYABLE_STATUS = setOf(429, 503, 504)
        private val THINK_BLOCK = Regex("<think>(.*?)</think>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val CHAT_MODEL_EXCLUSIONS = listOf(
            "embed", "rerank", "whisper", "parakeet", "canary", "tts", "translate", "riva",
            "moderation", "safety-guard", "guardrail", "shield", "dall-e", "flux",
            "stable-diffusion", "cosmos", "ocr", "deplot"
        )
    }
}
