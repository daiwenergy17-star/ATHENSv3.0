package com.example.core.ai

import android.util.Log
import com.example.core.persona.AthensPersona
import com.example.core.tools.SovereignToolRegistry
import com.example.core.tools.ToolExecutionEvent
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.BritishWitLevel
import com.example.data.local.ChatMessageEntity
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.FunctionResponsePart
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap

sealed interface CloudStreamEvent {
    data class TextDelta(val chunk: String) : CloudStreamEvent
    data class ToolInvoked(val event: ToolExecutionEvent) : CloudStreamEvent
    data class Completed(val fullText: String, val toolsUsed: List<ToolExecutionEvent>) : CloudStreamEvent
}

class FirebaseAiClient(
    private val toolRegistry: SovereignToolRegistry,
    private val auditLogDao: AuditLogDao
) {
    private val json = Json { ignoreUnknownKeys = true }

    private val defaultFlashModel: GenerativeModel by lazy {
        createModel(
            modelId = DEFAULT_MODEL_ID,
            witLevel = BritishWitLevel.DRY_SARCASM,
            automaticToolCalling = true
        )
    }

    private val modelCache = ConcurrentHashMap<String, GenerativeModel>()

    private fun resolveModel(
        modelId: String,
        witLevel: BritishWitLevel,
        automaticToolCalling: Boolean
    ): GenerativeModel {
        val safeModelId = modelId.ifBlank { DEFAULT_MODEL_ID }
        if (safeModelId == DEFAULT_MODEL_ID &&
            witLevel == BritishWitLevel.DRY_SARCASM &&
            automaticToolCalling
        ) {
            return defaultFlashModel
        }
        val cacheKey = "$safeModelId:${witLevel.name}:$automaticToolCalling"
        return modelCache.getOrPut(cacheKey) {
            createModel(safeModelId, witLevel, automaticToolCalling)
        }
    }

    private fun createModel(
        modelId: String,
        witLevel: BritishWitLevel,
        automaticToolCalling: Boolean
    ): GenerativeModel {
        return Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
            modelName = modelId,
            generationConfig = generationConfig {
                temperature = 0.7f
                maxOutputTokens = 2048
            },
            systemInstruction = content {
                text(AthensPersona.buildSystemInstruction(witLevel))
            },
            tools = if (automaticToolCalling) toolRegistry.firebaseAiTools() else emptyList()
        )
    }

    fun streamConversation(
        modelId: String,
        witLevel: BritishWitLevel,
        history: List<ChatMessageEntity>,
        userPrompt: String,
        automaticToolCalling: Boolean
    ): Flow<CloudStreamEvent> = flow {
        val model = resolveModel(modelId, witLevel, automaticToolCalling)
        val chatHistory: List<Content> = history.takeLast(12).mapNotNull { msg ->
            if (msg.content.isBlank()) null
            else content(role = if (msg.role == "user") "user" else "model") {
                text(msg.content)
            }
        }
        val chat = model.startChat(history = chatHistory)

        val executedTools = mutableListOf<ToolExecutionEvent>()
        val finalAnswerBuilder = StringBuilder()

        try {
            var nextInput: Content = content(role = "user") { text(userPrompt) }
            var hop = 0
            val maxHops = 5

            while (hop < maxHops) {
                hop++
                val pendingCalls = mutableListOf<com.google.firebase.ai.type.FunctionCallPart>()

                withTimeout(60_000L) {
                    chat.sendMessageStream(nextInput).collect { chunk ->
                        val textDelta = chunk.text.orEmpty()
                        if (textDelta.isNotEmpty()) {
                            finalAnswerBuilder.append(textDelta)
                            emit(CloudStreamEvent.TextDelta(textDelta))
                        }
                        if (chunk.functionCalls.isNotEmpty()) {
                            pendingCalls.addAll(chunk.functionCalls)
                        }
                    }
                }

                if (pendingCalls.isEmpty() || !automaticToolCalling) {
                    break
                }

                val responseParts = mutableListOf<FunctionResponsePart>()
                for (call in pendingCalls) {
                    val argsObject = JsonObject(call.args)
                    val toolEvent = toolRegistry.executeCloudTool(call.name, argsObject)
                    executedTools.add(toolEvent)
                    emit(CloudStreamEvent.ToolInvoked(toolEvent))

                    val parsedOutput: JsonObject = runCatching {
                        val el: JsonElement = json.parseToJsonElement(toolEvent.resultJson)
                        el.jsonObject
                    }.getOrElse {
                        buildJsonObject { put("result", toolEvent.resultJson) }
                    }

                    responseParts.add(
                        FunctionResponsePart(
                            name = call.name,
                            response = parsedOutput,
                            id = call.id
                        )
                    )
                }

                nextInput = content(role = "function") {
                    responseParts.forEach { part(it) }
                }
            }

            val finalText = finalAnswerBuilder.toString().ifBlank {
                "ดำเนินการคำสั่งเรียบร้อยแล้วครับนายท่าน"
            }
            emit(CloudStreamEvent.Completed(finalText, executedTools))
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Firebase AI Logic generation timed out", e)
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "CLOUD",
                    actionName = "firebase_ai:$modelId",
                    inputPayload = userPrompt.take(200),
                    outputPayload = "Timeout after 60 seconds",
                    success = false,
                    durationMs = 60_000L
                )
            )
            throw IllegalStateException("การเชื่อมต่อ Firebase AI Logic หมดเวลาหลัง 60 วินาที กรุณาลองใหม่อีกครั้งครับนายท่าน", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Firebase AI Logic generation failed", e)
            val errMsg = e.localizedMessage ?: "Firebase AI generation failed."
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "CLOUD",
                    actionName = "firebase_ai:$modelId",
                    inputPayload = userPrompt.take(200),
                    outputPayload = errMsg,
                    success = false,
                    durationMs = 0L
                )
            )
            throw e
        }
    }.flowOn(Dispatchers.IO)

    suspend fun testConnection(modelId: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val model = resolveModel(
                modelId = modelId,
                witLevel = BritishWitLevel.DRY_SARCASM,
                automaticToolCalling = false
            )
            val response = withTimeout(60_000L) {
                model.generateContent(
                    "Reply in one short Thai sentence as ATHENS confirming Firebase AI Logic connection is online for นายท่าน."
                )
            }
            val reply = response.text?.trim()
            if (!reply.isNullOrBlank()) {
                Result.success(reply)
            } else {
                Result.failure(IllegalStateException("Firebase AI Logic returned an empty response."))
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Firebase AI Logic connection test timed out", e)
            Result.failure(IllegalStateException("Firebase AI connection test timed out after 60 seconds."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Firebase AI Logic connection test failed", e)
            Result.failure(e)
        }
    }

    companion object {
        private const val TAG = "FirebaseAiClient"
        const val DEFAULT_MODEL_ID = "gemini-3.8-flash"
    }
}
