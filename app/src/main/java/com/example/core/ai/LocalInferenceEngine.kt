package com.example.core.ai

import android.util.Log
import com.example.core.persona.AthensPersona
import com.example.core.telemetry.ResourceGuard
import com.example.core.tools.SovereignToolRegistry
import com.example.core.tools.ToolExecutionEvent
import com.example.data.local.BritishWitLevel
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.tool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

data class LocalEngineState(
    val isLoaded: Boolean = false,
    val activeModelId: String? = null,
    val activeModelName: String? = null,
    val backend: String = "CPU",
    val isInitializing: Boolean = false
)

sealed interface LocalStreamEvent {
    data class TextDelta(val chunk: String) : LocalStreamEvent
    data class ToolInvoked(val event: ToolExecutionEvent) : LocalStreamEvent
    data class Completed(val fullText: String, val toolsUsed: List<ToolExecutionEvent>) : LocalStreamEvent
}

class LocalInferenceEngine(
    private val resourceGuard: ResourceGuard,
    private val toolRegistry: SovereignToolRegistry
) {
    private val mutex = Mutex()
    private var engine: Engine? = null

    private val _state = MutableStateFlow(LocalEngineState())
    val state: StateFlow<LocalEngineState> = _state.asStateFlow()

    suspend fun initializeModel(
        modelId: String,
        modelName: String,
        modelPath: String,
        backendName: String
    ): Result<String> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val file = File(modelPath)
            if (!file.exists() || !file.isFile || file.length() == 0L) {
                return@withContext Result.failure(
                    IllegalStateException("ไม่พบไฟล์โมเดลที่ $modelPath ครับนายท่าน")
                )
            }

            val guard = resourceGuard.evaluateModelLoad(file.length())
            if (!guard.canLoadModel) {
                return@withContext Result.failure(IllegalStateException(guard.message))
            }

            _state.value = _state.value.copy(isInitializing = true)
            try {
                engine?.close()
                engine = null

                val backend = if (backendName.equals("GPU", ignoreCase = true)) {
                    Backend.GPU()
                } else {
                    Backend.CPU()
                }
                val config = EngineConfig(
                    modelPath = file.absolutePath,
                    backend = backend
                )
                val newEngine = Engine(config)
                newEngine.initialize()
                engine = newEngine
                _state.value = LocalEngineState(
                    isLoaded = true,
                    activeModelId = modelId,
                    activeModelName = modelName,
                    backend = backendName.uppercase(),
                    isInitializing = false
                )
                Result.success(guard.message)
            } catch (e: CancellationException) {
                _state.value = LocalEngineState()
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to initialize LiteRT-LM engine", e)
                _state.value = LocalEngineState()
                Result.failure(e)
            }
        }
    }

    suspend fun unload(): Unit = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching { engine?.close() }
            engine = null
            _state.value = LocalEngineState()
        }
    }

    fun streamPrompt(
        prompt: String,
        witLevel: BritishWitLevel,
        automaticToolCalling: Boolean
    ): Flow<LocalStreamEvent> = callbackFlow {
        val activeEngine = engine
        if (activeEngine == null) {
            close(IllegalStateException("ยังไม่มีโมเดล Local LiteRT-LM ที่โหลดอยู่ครับนายท่าน"))
            return@callbackFlow
        }

        val toolsExecuted = mutableListOf<ToolExecutionEvent>()
        val job = launch(Dispatchers.IO) {
            try {
                val toolSet = toolRegistry.createLiteRtToolSet { event ->
                    toolsExecuted.add(event)
                    trySend(LocalStreamEvent.ToolInvoked(event))
                }

                val conversationConfig = ConversationConfig(
                    systemInstruction = Contents.of(AthensPersona.buildSystemInstruction(witLevel)),
                    tools = if (automaticToolCalling) listOf(tool(toolSet)) else emptyList(),
                    automaticToolCalling = automaticToolCalling
                )

                val fullBuilder = StringBuilder()
                activeEngine.createConversation(conversationConfig).use { conversation ->
                    conversation.sendMessageAsync(Message.of(prompt)).collect { messageChunk ->
                        val chunkText = messageChunk.toString()
                        if (chunkText.isNotEmpty()) {
                            fullBuilder.append(chunkText)
                            trySend(LocalStreamEvent.TextDelta(chunkText))
                        }
                    }
                }

                val finalText = fullBuilder.toString().ifBlank {
                    "ดำเนินการด้วย Local LiteRT-LM เรียบร้อยแล้วครับนายท่าน"
                }
                trySend(LocalStreamEvent.Completed(finalText, toolsExecuted))
                close()
            } catch (e: CancellationException) {
                close(e)
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "LiteRT-LM inference error", e)
                close(e)
            }
        }

        awaitClose {
            job.cancel()
        }
    }.flowOn(Dispatchers.IO)

    companion object {
        private const val TAG = "LocalInferenceEngine"
    }
}
