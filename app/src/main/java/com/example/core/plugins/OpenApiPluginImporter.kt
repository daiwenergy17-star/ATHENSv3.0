package com.example.core.plugins

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit

data class ParsedOpenApiSpec(
    val title: String,
    val description: String,
    val baseUrl: String,
    val tools: List<DynamicToolSpec>
)

class OpenApiPluginImporter(
    private val httpClient: OkHttpClient = defaultHttpClient()
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun importFromUrlOrJson(
        pluginId: String,
        sourceUrlOrJson: String,
        authHeaderJson: String = "",
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): Result<ParsedOpenApiSpec> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = sourceUrlOrJson.trim()
            val headers = PluginJsonCodec.parseAuthHeaders(authHeaderJson)
            val rawSpec = if (trimmed.startsWith("{")) {
                trimmed
            } else {
                require(trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                    "OpenAPI source must be an http(s) URL or raw JSON document"
                }
                withTimeout(timeoutMs) {
                    val reqBuilder = Request.Builder().url(trimmed).get()
                    headers.forEach { (k, v) -> if (k.isNotBlank()) reqBuilder.header(k, v) }
                    httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                        val body = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) {
                            throw IllegalStateException("OpenAPI fetch HTTP ${resp.code}: ${body.take(200)}")
                        }
                        body
                    }
                }
            }
            parseSpecJson(pluginId, rawSpec, sourceUrl = if (trimmed.startsWith("http")) trimmed else "")
        }
    }

    internal fun parseSpecJson(
        pluginId: String,
        rawJson: String,
        sourceUrl: String = ""
    ): ParsedOpenApiSpec {
        val root = json.parseToJsonElement(rawJson).jsonObject
        val infoObj = runCatching { root["info"]?.jsonObject }.getOrNull()
        val title = infoObj?.get("title")?.jsonPrimitive?.contentOrNull?.trim()
            ?.ifBlank { "OpenAPI Plugin" } ?: "OpenAPI Plugin"
        val description = infoObj?.get("description")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

        val baseUrl = resolveBaseUrl(root, sourceUrl)
        val pathsObj = root["paths"]?.jsonObject
            ?: throw IllegalStateException("OpenAPI schema missing 'paths' object")

        val shortId = PluginJsonCodec.sanitizeIdentifier(pluginId, 14)
        val specs = mutableListOf<DynamicToolSpec>()
        val supportedMethods = setOf("get", "post", "put", "patch", "delete")

        for ((path, pathItemEl) in pathsObj.entries) {
            val pathObj = runCatching { pathItemEl.jsonObject }.getOrNull() ?: continue
            val pathLevelParams = runCatching { pathObj["parameters"]?.jsonArray }.getOrNull()
                ?.mapNotNull { runCatching { it.jsonObject }.getOrNull() } ?: emptyList()

            for ((method, opEl) in pathObj.entries) {
                val normMethod = method.lowercase(Locale.ROOT)
                if (normMethod !in supportedMethods) continue
                val opObj = runCatching { opEl.jsonObject }.getOrNull() ?: continue

                val opId = opObj["operationId"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val summary = opObj["summary"]?.jsonPrimitive?.contentOrNull
                    ?: opObj["description"]?.jsonPrimitive?.contentOrNull
                    ?: "${normMethod.uppercase(Locale.ROOT)} $path"

                val params = mutableListOf<PluginParamSpec>()
                val opParams = runCatching { opObj["parameters"]?.jsonArray }.getOrNull()
                    ?.mapNotNull { runCatching { it.jsonObject }.getOrNull() } ?: emptyList()

                (pathLevelParams + opParams).forEach { paramObj ->
                    val pName = paramObj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (pName.isBlank()) return@forEach
                    val loc = paramObj["in"]?.jsonPrimitive?.contentOrNull ?: "query"
                    if (loc == "header" || loc == "cookie") return@forEach
                    val req = paramObj["required"]?.jsonPrimitive?.booleanOrNull ?: (loc == "path")
                    val rawParamSchema = runCatching { paramObj["schema"]?.jsonObject }.getOrNull()
                        ?: paramObj
                    val paramDesc = paramObj["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val resolvedSchema = resolveLocalSchemaRefs(root, rawParamSchema)
                    val mergedSchema = if (paramDesc.isNotBlank() && resolvedSchema["description"] == null) {
                        JsonObject(resolvedSchema + ("description" to kotlinx.serialization.json.JsonPrimitive(paramDesc)))
                    } else {
                        resolvedSchema
                    }
                    val sanitizedSchema = sanitizeGeminiToolSchema(mergedSchema)
                    val pType = sanitizedSchema["type"]?.jsonPrimitive?.contentOrNull ?: "STRING"
                    params += PluginParamSpec(
                        name = pName,
                        type = pType,
                        description = paramDesc.ifBlank {
                            sanitizedSchema["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        },
                        required = req,
                        location = loc,
                        schemaJson = sanitizedSchema.toString()
                    )
                }

                // Extract OpenAPI 3 requestBody JSON properties if present
                val rawReqBodySchema = runCatching {
                    opObj["requestBody"]?.jsonObject
                        ?.get("content")?.jsonObject
                        ?.get("application/json")?.jsonObject
                        ?.get("schema")?.jsonObject
                }.getOrNull()
                val reqBodySchema = rawReqBodySchema?.let { resolveLocalSchemaRefs(root, it) }
                val reqRequired = runCatching {
                    reqBodySchema?.get("required")?.jsonArray
                        ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                        ?.toSet()
                }.getOrNull() ?: emptySet()
                val reqProps = runCatching { reqBodySchema?.get("properties")?.jsonObject }.getOrNull()
                reqProps?.entries?.forEach { (propName, propEl) ->
                    val propObj = runCatching { propEl.jsonObject }.getOrNull()
                        ?: buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("string")) }
                    val resolvedProp = resolveLocalSchemaRefs(root, propObj)
                    val sanitizedProp = sanitizeGeminiToolSchema(resolvedProp)
                    params += PluginParamSpec(
                        name = propName,
                        type = sanitizedProp["type"]?.jsonPrimitive?.contentOrNull ?: "STRING",
                        description = sanitizedProp["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        required = propName in reqRequired,
                        location = "body",
                        schemaJson = sanitizedProp.toString()
                    )
                }

                val rawToolSuffix = opId.ifBlank { "${normMethod}_$path" }
                val toolName = "api_${shortId}_${PluginJsonCodec.sanitizeIdentifier(rawToolSuffix, 28)}"
                specs += DynamicToolSpec(
                    toolName = toolName,
                    pluginId = pluginId,
                    description = "[API ${normMethod.uppercase(Locale.ROOT)} $path] $summary",
                    methodOrAction = normMethod.uppercase(Locale.ROOT),
                    pathOrTarget = path,
                    baseUrlOrWorkspace = baseUrl,
                    parameters = params.distinctBy { it.name }
                )
            }
        }

        return ParsedOpenApiSpec(
            title = title,
            description = description,
            baseUrl = baseUrl,
            tools = specs
        )
    }

    fun sanitizeGeminiToolSchema(schema: JsonObject): JsonObject =
        PluginSchemaSanitizer.sanitizeGeminiToolSchema(schema)

    private fun resolveLocalSchemaRefs(
        root: JsonObject,
        schema: JsonObject,
        visitedRefs: Set<String> = emptySet(),
        depth: Int = 0
    ): JsonObject {
        if (depth >= 4) return schema
        val ref = runCatching { schema["\$ref"]?.jsonPrimitive?.contentOrNull?.trim() }.getOrNull()
        val baseObj = if (!ref.isNullOrBlank() && ref.startsWith("#/") && ref !in visitedRefs) {
            val target = resolveJsonPointer(root, ref)
            if (target != null) {
                val merged = linkedMapOf<String, kotlinx.serialization.json.JsonElement>()
                merged.putAll(target)
                schema.entries.forEach { (k, v) ->
                    if (k != "\$ref") merged[k] = v
                }
                resolveLocalSchemaRefs(root, JsonObject(merged), visitedRefs + ref, depth + 1)
            } else {
                schema
            }
        } else {
            schema
        }

        val updated = linkedMapOf<String, kotlinx.serialization.json.JsonElement>()
        baseObj.entries.forEach { (k, v) ->
            when {
                k == "items" && v is JsonObject -> {
                    updated[k] = resolveLocalSchemaRefs(root, v, visitedRefs, depth + 1)
                }
                k == "properties" && v is JsonObject -> {
                    val resolvedProps = linkedMapOf<String, kotlinx.serialization.json.JsonElement>()
                    v.entries.forEach { (pKey, pEl) ->
                        resolvedProps[pKey] = if (pEl is JsonObject) {
                            resolveLocalSchemaRefs(root, pEl, visitedRefs, depth + 1)
                        } else {
                            pEl
                        }
                    }
                    updated[k] = JsonObject(resolvedProps)
                }
                else -> updated[k] = v
            }
        }
        return JsonObject(updated)
    }

    private fun resolveJsonPointer(root: JsonObject, pointer: String): JsonObject? {
        val segments = pointer.removePrefix("#/").split('/').filter { it.isNotBlank() }
        var current: kotlinx.serialization.json.JsonElement = root
        for (segment in segments) {
            val unescaped = segment.replace("~1", "/").replace("~0", "~")
            current = (current as? JsonObject)?.get(unescaped) ?: return null
        }
        return current as? JsonObject
    }

    suspend fun executeEndpoint(
        pluginId: String,
        spec: DynamicToolSpec,
        arguments: JsonObject,
        authHeaderJson: String = "",
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): PluginExecutionResult = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        runCatching {
            val base = spec.baseUrlOrWorkspace.trimEnd('/')
            require(base.startsWith("http://") || base.startsWith("https://")) {
                "Invalid OpenAPI base URL: $base"
            }

            var resolvedPath = spec.pathOrTarget
            val queryParams = mutableListOf<Pair<String, String>>()
            val bodyPairs = mutableMapOf<String, kotlinx.serialization.json.JsonElement>()
            val paramByName = spec.parameters.associateBy { it.name }

            for ((argKey, argVal) in arguments.entries) {
                val pSpec = paramByName[argKey]
                val stringVal = runCatching { argVal.jsonPrimitive.contentOrNull }.getOrNull() ?: argVal.toString()
                when (pSpec?.location) {
                    "path" -> resolvedPath = resolvedPath.replace("{$argKey}", stringVal)
                    "query" -> queryParams += argKey to stringVal
                    "body" -> bodyPairs[argKey] = argVal
                    else -> {
                        if (resolvedPath.contains("{$argKey}")) {
                            resolvedPath = resolvedPath.replace("{$argKey}", stringVal)
                        } else if (spec.methodOrAction == "GET" || spec.methodOrAction == "DELETE") {
                            queryParams += argKey to stringVal
                        } else {
                            bodyPairs[argKey] = argVal
                        }
                    }
                }
            }

            val fullRaw = if (resolvedPath.startsWith("/")) "$base$resolvedPath" else "$base/$resolvedPath"
            val httpUrlBuilder = fullRaw.toHttpUrlOrNull()?.newBuilder()
                ?: throw IllegalStateException("Malformed OpenAPI endpoint URL: $fullRaw")
            queryParams.forEach { (k, v) -> httpUrlBuilder.addQueryParameter(k, v) }

            val headers = PluginJsonCodec.parseAuthHeaders(authHeaderJson)
            val reqBuilder = Request.Builder().url(httpUrlBuilder.build())
            headers.forEach { (k, v) -> if (k.isNotBlank()) reqBuilder.header(k, v) }

            val method = spec.methodOrAction.uppercase(Locale.ROOT).ifBlank { "GET" }
            if (method == "GET" || method == "DELETE") {
                if (method == "GET") reqBuilder.get() else reqBuilder.delete()
            } else {
                val bodyJson = JsonObject(bodyPairs).toString()
                reqBuilder.method(method, bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            }

            withTimeout(timeoutMs) {
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    val rawBody = resp.body?.string().orEmpty()
                    val duration = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                    PluginExecutionResult(
                        success = resp.isSuccessful,
                        pluginId = pluginId,
                        toolName = spec.toolName,
                        output = rawBody.take(MAX_OUTPUT_CHARS),
                        httpStatus = resp.code,
                        errorMessage = if (resp.isSuccessful) "" else "HTTP ${resp.code}: ${rawBody.take(240)}",
                        durationMs = duration
                    )
                }
            }
        }.getOrElse { err ->
            PluginExecutionResult(
                success = false,
                pluginId = pluginId,
                toolName = spec.toolName,
                errorMessage = err.localizedMessage ?: "OpenAPI request failed",
                durationMs = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            )
        }
    }

    private fun resolveBaseUrl(root: JsonObject, sourceUrl: String): String {
        val serversArr = runCatching { root["servers"]?.jsonArray }.getOrNull()
        val serverUrl = serversArr?.firstOrNull()?.let { el ->
            runCatching { el.jsonObject["url"]?.jsonPrimitive?.contentOrNull }.getOrNull()
        }?.trim().orEmpty()
        if (serverUrl.startsWith("http://") || serverUrl.startsWith("https://")) {
            return serverUrl.trimEnd('/')
        }
        val swaggerHost = root["host"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (swaggerHost.isNotBlank()) {
            val scheme = root["schemes"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.contentOrNull ?: "https"
            val basePath = root["basePath"]?.jsonPrimitive?.contentOrNull.orEmpty()
            return "$scheme://$swaggerHost${basePath}".trimEnd('/')
        }
        if (sourceUrl.startsWith("http")) {
            val uri = runCatching { URI(sourceUrl) }.getOrNull()
            if (uri != null && !uri.host.isNullOrBlank()) {
                val portPart = if (uri.port > 0) ":${uri.port}" else ""
                val origin = "${uri.scheme}://${uri.host}$portPart"
                return if (serverUrl.startsWith("/")) "$origin${serverUrl.trimEnd('/')}" else origin
            }
        }
        return serverUrl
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
