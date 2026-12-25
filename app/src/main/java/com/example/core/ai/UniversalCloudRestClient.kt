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
    val maxToolRounds: Int = 5,
    val allowedToolNames: Set<String>? = null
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
        val toolEvents = mutableListOf<ToolExecutionEvent>()
        var reasoning = ""
        while (round <= request.maxToolRounds.coerceIn(0, MAX_TOOL_ROUNDS)) {
            val rawTools = scopedToolDeclarations(request)
            val includeTools = rawTools.isNotEmpty() && (toolRegistry != null || toolExecutor != null)
            val tools = UniversalToolSchemaAdapter.toOpenAiTools(rawTools)
            val body = openAiBody(model, history, if (includeTools) tools else null)
            val responseText = try {
                postWithFallback(
                    request.provider, baseUrl, request.apiKey, model, request.fallbackModel,
                    "/chat/completions", body
                )
            } catch (e: CloudHttpException) {
                if (!isPayloadTooLarge(e.statusCode, e.message.orEmpty())) throw e
                // 413: drop to 5 core tools, then to no tools as a last resort.
                val fiveCore = selectCoreOnlyTools(declarationsFromGemini(rawTools), 5)
                val retryTools = if (fiveCore.isNotEmpty() && (toolRegistry != null || toolExecutor != null)) {
                    UniversalToolSchemaAdapter.toOpenAiTools(geminiFromDeclarations(fiveCore))
                } else null
                val retryBody = openAiBody(model, history, retryTools)
                try {
                    postWithFallback(
                        request.provider, baseUrl, request.apiKey, model, request.fallbackModel,
                        "/chat/completions", retryBody
                    )
                } catch (e2: CloudHttpException) {
                    if (!isPayloadTooLarge(e2.statusCode, e2.message.orEmpty())) throw e2
                    postWithFallback(
                        request.provider, baseUrl, request.apiKey, model, request.fallbackModel,
                        "/chat/completions", openAiBody(model, history, null)
                    )
                }
            }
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
                return CloudChatResponse(finalizeCloudAnswer(cleanText, toolEvents), reasoning, model, round)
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
                val result = executeScopedTool(request, name, args)
                toolEvents += result
                history += buildJsonObject {
                    put("role", "tool")
                    put("tool_call_id", call["id"]?.jsonPrimitive?.contentOrNull.orEmpty())
                    put("content", result.resultJson)
                }
            }
            round++
        }
        return CloudChatResponse(finalizeCloudAnswer(removeThinkBlocks(lastText), toolEvents), reasoning, model, round)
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
        val toolEvents = mutableListOf<ToolExecutionEvent>()
        var reasoning = ""
        while (round <= request.maxToolRounds.coerceIn(0, MAX_TOOL_ROUNDS)) {
            val effectiveTools = scopedToolDeclarations(request)
            val includeTools = effectiveTools.isNotEmpty() && (toolRegistry != null || toolExecutor != null)
            val tools = UniversalToolSchemaAdapter.toAnthropicTools(effectiveTools)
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
                return CloudChatResponse(finalizeCloudAnswer(lastText, toolEvents), reasoning, model, round)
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
                    val result = executeScopedTool(request, name, input)
                    toolEvents += result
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
        return CloudChatResponse(finalizeCloudAnswer(lastText, toolEvents), reasoning, model, round)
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

    private fun scopedToolDeclarations(request: CloudChatRequest): JsonArray {
        val allowed = request.allowedToolNames ?: return compactForQuery(request, toolDeclarations)
        return toolRegistry?.geminiToolDeclarations(allowed) ?: JsonArray(emptyList())
    }

    private fun compactForQuery(request: CloudChatRequest, base: JsonArray): JsonArray {
        val declarations = declarationsFromGemini(base)
        if (declarations.size <= 14) return base
        val userQuery = request.messages.lastOrNull { it.role == "user" }?.content.orEmpty()
        return geminiFromDeclarations(selectCompactCloudTools(declarations, userQuery))
    }

    private suspend fun executeScopedTool(request: CloudChatRequest, name: String, args: JsonObject): ToolExecutionEvent {
        val allowed = request.allowedToolNames
        if (allowed != null && name !in allowed) {
            return ToolExecutionEvent(
                toolName = name,
                argumentsJson = args.toString(),
                resultJson = buildJsonObject {
                    put("success", false)
                    put("error", "Tool '$name' is not allowed for this sub-agent scope")
                }.toString(),
                success = false,
                durationMs = 0L
            )
        }
        return executeTool(name, args)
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

internal val CLOUD_CORE_TOOL_ORDER: List<String> = listOf(
    "get_device_telemetry", "get_current_datetime", "search_total_recall_memory", "save_memory_note",
    "search_web_live", "fetch_webpage_text", "execute_system_shell", "run_closed_loop_swarm",
    "read_screen_ui", "click_ui_element", "input_ui_text", "open_app",
    "type_text_on_screen", "tap_element_by_text", "termux_api_action", "delegate_to_opencode"
)

internal fun declarationsFromGemini(gemini: JsonArray): List<JsonObject> =
    gemini.flatMap { group ->
        runCatching { group.jsonObject["functionDeclarations"]?.jsonArray }.getOrNull().orEmpty()
            .mapNotNull { it as? JsonObject }
    }

internal fun geminiFromDeclarations(declarations: List<JsonObject>): JsonArray {
    if (declarations.isEmpty()) return JsonArray(emptyList())
    return buildJsonArray {
        add(buildJsonObject {
            putJsonArray("functionDeclarations") { declarations.forEach { add(it) } }
        })
    }
}

private val THAI_TOOL_KEYWORDS: List<Pair<List<String>, List<String>>> = listOf(
    listOf("ค้นหา", "เว็บ", "ข่าว") to listOf("search_web_live", "fetch_webpage_text"),
    listOf("แบต", "เครื่อง", "ระบบ", "ร้อน", "แรม", "พื้นที่") to listOf("get_device_telemetry", "termux_api_action"),
    listOf("พิมพ์", "แตะ", "กด", "หน้าจอ", "แอป") to listOf("type_text_on_screen", "tap_element_by_text", "read_screen_ui", "open_app"),
    listOf("รัน", "เชล", "คำสั่ง", "ssh", "termux") to listOf("execute_system_shell", "termux_api_action"),
    listOf("โค้ด", "สร้าง", "แก้", "สคริปต์", "ฝูง", "swarm") to listOf("run_closed_loop_swarm", "inspect_self_code")
)

private fun declarationName(declaration: JsonObject): String =
    declaration["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

private fun compactDeclaration(declaration: JsonObject, maxDescriptionChars: Int): JsonObject {
    val description = declaration["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val clipped = if (description.length > maxDescriptionChars) {
        description.take((maxDescriptionChars - 1).coerceAtLeast(1)) + "…"
    } else description
    return buildJsonObject {
        declaration.forEach { (key, value) -> if (key != "description") put(key, value) }
        put("description", clipped)
    }
}

internal fun selectCompactCloudTools(
    declarations: List<JsonObject>,
    userQuery: String,
    maxTools: Int = 12,
    maxDescriptionChars: Int = 100
): List<JsonObject> {
    if (declarations.size <= 14) return declarations
    val query = userQuery.lowercase()
    val tokens = query.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 2 }.toSet()
    val boosted = LinkedHashSet<String>()
    for ((keywords, tools) in THAI_TOOL_KEYWORDS) {
        if (keywords.any { query.contains(it) }) boosted.addAll(tools)
    }
    val byOverlap = declarations.mapNotNull { declaration ->
        val name = declarationName(declaration)
        if (name.isBlank()) return@mapNotNull null
        val haystack = (name + " " + declaration["description"]?.jsonPrimitive?.contentOrNull.orEmpty()).lowercase()
        val hits = tokens.count { haystack.contains(it) }
        if (hits > 0) name to hits else null
    }.sortedByDescending { it.second }.map { it.first }

    val ordered = LinkedHashSet<String>()
    ordered.addAll(boosted)
    ordered.addAll(CLOUD_CORE_TOOL_ORDER)
    ordered.addAll(byOverlap)
    ordered.addAll(declarations.map(::declarationName).filter { it.isNotBlank() })
    val byName = declarations.associateBy { declarationName(it) }
    return ordered.mapNotNull { byName[it] }.take(maxTools).map { compactDeclaration(it, maxDescriptionChars) }
}

internal fun selectCoreOnlyTools(declarations: List<JsonObject>, limit: Int = 5): List<JsonObject> {
    val byName = declarations.associateBy { declarationName(it) }
    val ordered = LinkedHashSet<String>()
    ordered.addAll(CLOUD_CORE_TOOL_ORDER)
    ordered.addAll(declarations.map(::declarationName).filter { it.isNotBlank() })
    return ordered.mapNotNull { byName[it] }.take(limit).map { compactDeclaration(it, 60) }
}

internal fun buildToolSummaryFallback(toolEvents: List<ToolExecutionEvent>): String {
    val lines = toolEvents.take(5).map { event ->
        "- ${event.toolName}: ${if (event.success) "สำเร็จ" else "ไม่สำเร็จ"} — ${event.resultJson.take(300)}"
    }.filter { it.isNotBlank() }
    if (lines.isEmpty()) {
        return "ดำเนินการเรียกเครื่องมือเรียบร้อยแล้วครับนายท่าน แต่โมเดลไม่ได้ส่งข้อความสรุปกลับมา"
    }
    return "สรุปผลจากเครื่องมือที่เรียกใช้ครับนายท่าน:\n" + lines.joinToString("\n")
}

internal fun finalizeCloudAnswer(text: String, toolEvents: List<ToolExecutionEvent>): String {
    val clean = text.trim()
    return if (clean.isBlank() && toolEvents.isNotEmpty()) buildToolSummaryFallback(toolEvents) else clean
}

internal fun isPayloadTooLarge(statusCode: Int, body: String): Boolean =
    statusCode == 413 || body.contains("Request too large", true) ||
        body.contains("tokens per minute", true) || body.contains("tokens per day", true)
