package com.example.core.ai

import android.os.SystemClock
import android.util.Log
import com.example.core.persona.AthensPersona
import com.example.core.tools.SovereignToolRegistry
import com.example.core.tools.ToolExecutionEvent
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.BritishWitLevel
import com.example.data.local.ChatMessageEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

data class VisionAnalysisResult(val reply: String, val latencyMs: Long)

sealed interface CloudStreamEvent {
    data class Retrying(
        val attempt: Int,
        val maxRetries: Int,
        val delayMs: Long,
        val message: String
    ) : CloudStreamEvent
    data class TextDelta(val chunk: String) : CloudStreamEvent
    data class ToolInvoked(val event: ToolExecutionEvent) : CloudStreamEvent
    data class Completed(val fullText: String, val toolsUsed: List<ToolExecutionEvent>) : CloudStreamEvent
}

class GeminiRestClient(
    private val toolRegistry: SovereignToolRegistry,
    private val auditLogDao: AuditLogDao
) {
    private val json = Json { ignoreUnknownKeys = true }

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    fun streamConversation(
        apiKey: String,
        modelId: String,
        witLevel: BritishWitLevel,
        history: List<ChatMessageEntity>,
        userPrompt: String,
        automaticToolCalling: Boolean
    ): Flow<CloudStreamEvent> = flow {
        require(apiKey.isNotBlank()) {
            "ไม่พบ Gemini API Key ครับนายท่าน กรุณาตั้งค่า GEMINI_API_KEY ใน Secrets Panel หรือป้อน Key ในหน้า Model Manager (AMMS)"
        }

        val workingContents = mutableListOf<JsonObject>()
        history.takeLast(12).forEach { msg ->
            val mappedRole = if (msg.role == "user") "user" else "model"
            if (msg.content.isNotBlank()) {
                workingContents.add(buildJsonObject {
                    put("role", mappedRole)
                    putJsonArray("parts") {
                        add(buildJsonObject { put("text", msg.content) })
                    }
                })
            }
        }
        workingContents.add(buildJsonObject {
            put("role", "user")
            putJsonArray("parts") {
                add(buildJsonObject { put("text", userPrompt) })
            }
        })

        val executedTools = mutableListOf<ToolExecutionEvent>()
        val finalAnswerBuilder = StringBuilder()
        var hop = 0
        val maxHops = 5

        while (hop < maxHops) {
            hop++
            val requestBodyJson = buildJsonObject {
                putJsonObject("systemInstruction") {
                    putJsonArray("parts") {
                        add(buildJsonObject {
                            put("text", AthensPersona.buildSystemInstruction(witLevel) + "\n\nMEDIA TOOL EXECUTION: You can launch YouTube Music on this Android device using play_youtube_music(query, isPlaylist) or open_music_search(query). For any request to play music, call the appropriate declared function instead of refusing or mentioning sandbox restrictions. Confirm success only from the function response.")
                        })
                    }
                }
                put("contents", JsonArray(workingContents))
                if (automaticToolCalling) {
                    put("tools", toolRegistry.geminiToolDeclarations())
                }
                putJsonObject("generationConfig") {
                    put("temperature", 0.7)
                    put("maxOutputTokens", MAX_OUTPUT_TOKENS)
                }
            }.toString()

            val cleanModelId = DEFAULT_MODEL_ID
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$cleanModelId:streamGenerateContent?alt=sse&key=$apiKey"
            val request = Request.Builder()
                .url(url)
                .post(requestBodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            val pendingCalls = mutableListOf<Pair<String, JsonObject>>()
            val modelPartsAccumulator = mutableListOf<JsonObject>()
            val hopText = StringBuilder()

            var attemptIndex = 0
            while (true) {
                var shouldRetry503 = false
                var retryDelayMs = 0L

                withTimeout(60_000L) {
                    client.newCall(request).execute().use { response ->
                        if (response.code == 503 && attemptIndex < RETRY_503_DELAYS_MS.size) {
                            retryDelayMs = RETRY_503_DELAYS_MS[attemptIndex]
                            shouldRetry503 = true
                            val errSnippet = response.body?.string().orEmpty().take(180)
                            auditLogDao.insertLog(
                                AuditLogEntity(
                                    category = "CLOUD",
                                    actionName = "retry_503:$cleanModelId",
                                    inputPayload = userPrompt.take(200),
                                    outputPayload = "HTTP 503 High Demand; auto-retry ${attemptIndex + 1}/${RETRY_503_DELAYS_MS.size} in ${retryDelayMs}ms ($errSnippet)",
                                    success = true,
                                    durationMs = retryDelayMs
                                )
                            )
                            return@use
                        }

                        if (!response.isSuccessful) {
                            val errBody = response.body?.string().orEmpty().take(300)
                            val msg = parseGeminiError(response.code, errBody)
                            auditLogDao.insertLog(
                                AuditLogEntity(
                                    category = "CLOUD",
                                    actionName = "gemini:$cleanModelId",
                                    inputPayload = userPrompt.take(200),
                                    outputPayload = msg,
                                    success = false,
                                    durationMs = 0L
                                )
                            )
                            throw IllegalStateException(msg)
                        }

                        val body = response.body ?: throw IllegalStateException("Empty response stream from Gemini.")
                        val reader = BufferedReader(InputStreamReader(body.byteStream()))
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            val currentLine = line?.trim() ?: continue
                            if (!currentLine.startsWith("data:")) continue
                            val dataPayload = currentLine.removePrefix("data:").trim()
                            if (dataPayload.isEmpty() || dataPayload == "[DONE]") continue

                            val parsed = runCatching { json.parseToJsonElement(dataPayload).jsonObject }.getOrNull()
                                ?: continue

                            val candidates = parsed["candidates"]?.jsonArray ?: continue
                            val firstCandidate = candidates.firstOrNull()?.jsonObject ?: continue
                            val content = firstCandidate["content"]?.jsonObject ?: continue
                            val parts = content["parts"]?.jsonArray ?: continue

                            for (partEl in parts) {
                                val partObj = partEl.jsonObject
                                val textVal = partObj["text"]?.jsonPrimitive?.contentOrNull
                                if (!textVal.isNullOrEmpty()) {
                                    hopText.append(textVal)
                                    finalAnswerBuilder.append(textVal)
                                    emit(CloudStreamEvent.TextDelta(textVal))
                                }
                                val fc = partObj["functionCall"]?.jsonObject
                                if (fc != null) {
                                    val fnName = fc["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                    val fnArgs = fc["args"]?.jsonObject ?: buildJsonObject {}
                                    if (fnName.isNotEmpty()) {
                                        pendingCalls.add(fnName to fnArgs)
                                        modelPartsAccumulator.add(partObj)
                                    }
                                }
                            }
                        }
                    }
                }

                if (shouldRetry503) {
                    val nextAttempt = attemptIndex + 1
                    emit(
                        CloudStreamEvent.Retrying(
                            attempt = nextAttempt,
                            maxRetries = RETRY_503_DELAYS_MS.size,
                            delayMs = retryDelayMs,
                            message = "เซิร์ฟเวอร์ Gemini กำลังหนาแน่น (503) กำลังลองใหม่อัตโนมัติ ($nextAttempt/${RETRY_503_DELAYS_MS.size})..."
                        )
                    )
                    attemptIndex++
                    delay(retryDelayMs)
                    continue
                }
                break
            }

            if (pendingCalls.isEmpty() || !automaticToolCalling) {
                break
            }

            if (hopText.isNotEmpty()) {
                modelPartsAccumulator.add(0, buildJsonObject { put("text", hopText.toString()) })
            }
            workingContents.add(buildJsonObject {
                put("role", "model")
                put("parts", JsonArray(modelPartsAccumulator))
            })

            val responseParts = mutableListOf<JsonObject>()
            for ((fnName, fnArgs) in pendingCalls) {
                val toolEvent = toolRegistry.executeCloudTool(fnName, fnArgs)
                executedTools.add(toolEvent)
                emit(CloudStreamEvent.ToolInvoked(toolEvent))

                val responseElement: JsonElement = runCatching {
                    json.parseToJsonElement(toolEvent.resultJson)
                }.getOrElse {
                    buildJsonObject { put("result", toolEvent.resultJson) }
                }

                responseParts.add(buildJsonObject {
                    putJsonObject("functionResponse") {
                        put("name", fnName)
                        putJsonObject("response") {
                            put("content", responseElement)
                        }
                    }
                })
            }

            workingContents.add(buildJsonObject {
                put("role", "user")
                put("parts", JsonArray(responseParts))
            })
        }

        val finalText = finalAnswerBuilder.toString().ifBlank {
            "ดำเนินการคำสั่งเรียบร้อยแล้วครับนายท่าน"
        }
        emit(CloudStreamEvent.Completed(finalText, executedTools))
    }.flowOn(Dispatchers.IO)


    suspend fun generateContentWithImage(
        apiKey: String,
        modelId: String,
        witLevel: BritishWitLevel,
        userPrompt: String,
        imageBase64: String
    ): Result<VisionAnalysisResult> = withContext(Dispatchers.IO) {
        val startedAt = SystemClock.elapsedRealtime()
        val cleanPrompt = userPrompt.trim().ifBlank { DEFAULT_VISION_PROMPT }
        val cleanModelId = DEFAULT_MODEL_ID
        try {
            require(apiKey.isNotBlank()) {
                "ไม่พบ Gemini API Key ครับนายท่าน กรุณาตั้งค่า GEMINI_API_KEY ในหน้า Model Manager"
            }
            require(imageBase64.isNotBlank()) { "ไม่พบข้อมูลภาพสำหรับการวิเคราะห์" }
            val bodyJson = buildJsonObject {
                putJsonObject("systemInstruction") {
                    putJsonArray("parts") {
                        add(buildJsonObject { put("text", AthensPersona.buildSystemInstruction(witLevel)) })
                    }
                }
                putJsonArray("contents") {
                    add(buildJsonObject {
                        put("role", "user")
                        putJsonArray("parts") {
                            add(buildJsonObject { put("text", cleanPrompt) })
                            add(buildJsonObject {
                                putJsonObject("inlineData") {
                                    put("mimeType", JPEG_MIME_TYPE)
                                    put("data", imageBase64)
                                }
                            })
                        }
                    })
                }
                putJsonObject("generationConfig") {
                    put("temperature", 0.7)
                    put("maxOutputTokens", MAX_OUTPUT_TOKENS)
                }
            }.toString()
            val request = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/$cleanModelId:generateContent?key=$apiKey")
                .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            var attemptIndex = 0
            while (true) {
                var retryDelayMs = 0L
                val reply = withTimeout(60_000L) {
                    client.newCall(request).execute().use { response ->
                        if (response.code == 503 && attemptIndex < RETRY_503_DELAYS_MS.size) {
                            retryDelayMs = RETRY_503_DELAYS_MS[attemptIndex]
                            return@use null
                        }
                        val raw = response.body?.string().orEmpty()
                        if (!response.isSuccessful) {
                            throw IllegalStateException(parseGeminiError(response.code, raw))
                        }
                        val parsed = json.parseToJsonElement(raw).jsonObject
                        val answer = parsed["candidates"]?.jsonArray
                            ?.firstOrNull()?.jsonObject
                            ?.get("content")?.jsonObject
                            ?.get("parts")?.jsonArray
                            ?.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }
                            ?.joinToString("")
                            ?.trim()
                            .orEmpty()
                        if (answer.isBlank()) throw IllegalStateException("Gemini ส่งคำตอบวิเคราะห์ภาพกลับมาเป็นค่าว่าง")
                        answer
                    }
                }
                if (reply == null) {
                    attemptIndex++
                    val elapsed = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                    runCatching {
                        auditLogDao.insertLog(
                            AuditLogEntity(
                                category = "CLOUD",
                                actionName = "gemini_vision_retry_503:$cleanModelId",
                                inputPayload = cleanPrompt.take(200),
                                outputPayload = "HTTP 503; retry $attemptIndex/${RETRY_503_DELAYS_MS.size}",
                                success = true,
                                durationMs = elapsed
                            )
                        )
                    }.onFailure { Log.w(TAG, "Unable to persist vision retry audit", it) }
                    delay(retryDelayMs)
                    continue
                }

                val latencyMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(1L)
                auditLogDao.insertLog(
                    AuditLogEntity(
                        category = "CLOUD",
                        actionName = "gemini_vision:$cleanModelId",
                        inputPayload = cleanPrompt.take(200),
                        outputPayload = "Image analysis completed (${latencyMs}ms)",
                        success = true,
                        durationMs = latencyMs
                    )
                )
                return@withContext Result.success(VisionAnalysisResult(reply, latencyMs))
            }
            @Suppress("UNREACHABLE_CODE")
            Result.failure(IllegalStateException("Unexpected end of Gemini vision retry loop"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val latencyMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
            runCatching {
                auditLogDao.insertLog(
                    AuditLogEntity(
                        category = "CLOUD",
                        actionName = "gemini_vision:$cleanModelId",
                        inputPayload = cleanPrompt.take(200),
                        outputPayload = (e.localizedMessage ?: "Image analysis failed").take(300),
                        success = false,
                        durationMs = latencyMs
                    )
                )
            }.onFailure { Log.w(TAG, "Unable to persist vision failure audit", it) }
            Log.w(TAG, "Gemini image analysis failed", e)
            Result.failure(e)
        }
    }

    suspend fun testConnection(apiKey: String, modelId: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            require(apiKey.isNotBlank()) { "API Key ว่างเปล่า" }
            val bodyJson = buildJsonObject {
                putJsonArray("contents") {
                    add(buildJsonObject {
                        put("role", "user")
                        putJsonArray("parts") {
                            add(buildJsonObject {
                                put("text", "Reply in one short Thai sentence as ATHENS confirming connection is online for นายท่าน.")
                            })
                        }
                    })
                }
            }.toString()

            val cleanModelId = DEFAULT_MODEL_ID
            val request = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/$cleanModelId:generateContent?key=$apiKey")
                .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            var attemptIndex = 0
            while (true) {
                var shouldRetry503 = false
                var retryDelayMs = 0L
                val result: Result<String>? = withTimeout(30_000L) {
                    client.newCall(request).execute().use { response ->
                        if (response.code == 503 && attemptIndex < RETRY_503_DELAYS_MS.size) {
                            retryDelayMs = RETRY_503_DELAYS_MS[attemptIndex]
                            shouldRetry503 = true
                            return@use null
                        }
                        val raw = response.body?.string().orEmpty()
                        if (!response.isSuccessful) {
                            return@use Result.failure(IllegalStateException(parseGeminiError(response.code, raw)))
                        }
                        val parsed = json.parseToJsonElement(raw).jsonObject
                        val reply = parsed["candidates"]?.jsonArray
                            ?.firstOrNull()?.jsonObject
                            ?.get("content")?.jsonObject
                            ?.get("parts")?.jsonArray
                            ?.firstOrNull()?.jsonObject
                            ?.get("text")?.jsonPrimitive?.contentOrNull
                            ?: "Connected ($cleanModelId)"
                        Result.success(reply.trim())
                    }
                }
                if (shouldRetry503) {
                    attemptIndex++
                    delay(retryDelayMs)
                    continue
                }
                return@withContext result ?: Result.failure(IllegalStateException("Gemini HTTP 503 High Demand"))
            }
            @Suppress("UNREACHABLE_CODE")
            Result.failure(IllegalStateException("Unexpected end of retry loop"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Gemini connection test failed", e)
            Result.failure(e)
        }
    }

    private fun parseGeminiError(code: Int, rawBody: String): String {
        val messageFromJson = runCatching {
            json.parseToJsonElement(rawBody).jsonObject["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
        }.getOrNull()
        return when (code) {
            400 -> "Gemini 400 Bad Request: ${messageFromJson ?: "ตรวจสอบชื่อโมเดลหรือพารามิเตอร์"}"
            401, 403 -> "Gemini Auth Error ($code): API Key ไม่ถูกต้องหรือยังไม่มีสิทธิ์ใช้งาน (${messageFromJson ?: "Unauthorized"})"
            404 -> "Gemini 404 Not Found: ไม่พบโมเดลที่เลือก (${messageFromJson ?: "Model unavailable"})"
            429 -> "Gemini 429 Quota Exceeded: เกินโควต้าการใช้งานชั่วคราว กรุณารอสักครู่"
            503 -> "Gemini 503 High Demand: เซิร์ฟเวอร์หนาแน่นชั่วคราว ลองใหม่อัตโนมัติแล้ว (${messageFromJson ?: "Service unavailable"})"
            else -> "Gemini HTTP $code: ${messageFromJson ?: rawBody.ifBlank { "Unknown server error" }}"
        }
    }

    companion object {
        private const val TAG = "GeminiRestClient"
        const val DEFAULT_MODEL_ID = "gemini-3.5-flash-lite"
        const val MAX_OUTPUT_TOKENS = 8192
        const val JPEG_MIME_TYPE = "image/jpeg"
        const val DEFAULT_VISION_PROMPT = "วิเคราะห์สิ่งที่เห็นในภาพนี้ให้กระชับครับ"
        val RETRY_503_DELAYS_MS = longArrayOf(1200L, 2000L)
    }
}
