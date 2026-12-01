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
import com.google.ai.edge.litertlm.SamplerConfig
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
            var lastFailure: Throwable? = null
            val requestedBackend = backendName.uppercase()
            val candidates = backendCandidates(requestedBackend)
            try {
                runCatching { engine?.close() }
                engine = null
                for (candidateBackend in candidates) {
                    var candidateEngine: Engine? = null
                    try {
                        val backend = if (candidateBackend == "GPU") Backend.GPU() else Backend.CPU()
                        candidateEngine = Engine(
                            EngineConfig(modelPath = file.absolutePath, backend = backend)
                        )
                        candidateEngine.initialize()
                        engine = candidateEngine
                        val didFallback = candidateBackend != requestedBackend && requestedBackend != "CPU"
                        _state.value = LocalEngineState(
                            isLoaded = true,
                            activeModelId = modelId,
                            activeModelName = modelName,
                            backend = if (didFallback) "CPU (GPU fallback)" else candidateBackend,
                            isInitializing = false
                        )
                        return@withContext Result.success(
                            if (didFallback) "GPU/OpenCL unavailable; model loaded on CPU automatically. " + guard.message
                            else guard.message
                        )
                    } catch (e: CancellationException) {
                        runCatching { candidateEngine?.close() }
                        throw e
                    } catch (t: Throwable) {
                        runCatching { candidateEngine?.close() }
                        lastFailure = t
                        if (candidateBackend == "CPU") throw t
                        Log.w(TAG, "LiteRT-LM $candidateBackend backend unavailable; trying CPU fallback", t)
                    }
                }
                throw lastFailure ?: IllegalStateException("No LiteRT-LM backend available")
            } catch (e: CancellationException) {
                engine = null
                _state.value = LocalEngineState()
                throw e
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to initialize LiteRT-LM engine", t)
                engine = null
                _state.value = LocalEngineState()
                Result.failure(
                    IllegalStateException(
                        t.localizedMessage ?: "ไม่สามารถโหลดโมเดล LiteRT-LM เข้า RAM ได้ (${t::class.java.simpleName})",
                        t
                    )
                )
            }
        }
    }

    suspend fun unload(): Unit = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching { engine?.close() }
            engine = null
            _state.value = LocalEngineState()
            runCatching { System.gc() }
        }
    }

    suspend fun unloadIfLowMemory(reason: String = "ResourceGuard RAM low"): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val active = engine
            if (active == null && !_state.value.isLoaded) {
                return@withContext false
            }
            Log.w(TAG, "Releasing LiteRT-LM RAM immediately: $reason")
            runCatching { active?.close() }
            engine = null
            _state.value = LocalEngineState()
            runCatching { System.gc() }
            true
        }
    }

    fun streamPrompt(
        prompt: String,
        witLevel: BritishWitLevel,
        automaticToolCalling: Boolean,
        memoryContext: String = ""
    ): Flow<LocalStreamEvent> = callbackFlow {
        if (resourceGuard.shouldEvictLoadedModel()) {
            unloadIfLowMemory("RAM below safe threshold before local inference")
            close(IllegalStateException("RAM ใกล้เต็ม ระบบคืนหน่วยความจำจากโมเดล Local อัตโนมัติแล้วครับนายท่าน"))
            return@callbackFlow
        }

        val activeEngine = engine
        if (activeEngine == null) {
            close(IllegalStateException("ยังไม่มีโมเดล Local LiteRT-LM ที่โหลดอยู่ครับนายท่าน"))
            return@callbackFlow
        }

        val toolsExecuted = mutableListOf<ToolExecutionEvent>()
        val job = launch(Dispatchers.IO) {
            try {
                val toolSet = runCatching {
                    toolRegistry.createLiteRtToolSet(offlineOnly = true) { event ->
                        toolsExecuted.add(event)
                        trySend(LocalStreamEvent.ToolInvoked(event))
                    }
                }.getOrNull()

                // The LiteRT-LM boundary accepts plain text and supported tool parameter
                // primitives only. Keep all prompt/context values as Strings and fall back
                // to plain text if persona/context composition fails.
                val safeMemoryContext = runCatching { memoryContext.toString() }.getOrDefault("")
                val systemInstruction = runCatching {
                    AthensPersona.buildLocalSystemInstruction(safeMemoryContext)
                }.getOrElse {
                    "You are ATHENS, a helpful local Android assistant. Respond clearly and concisely."
                }
                val systemContents = runCatching { Contents.of(systemInstruction) }
                    .getOrElse {
                        Contents.of("You are ATHENS, a helpful local Android assistant.")
                    }
                val safePrompt = runCatching { prompt.toString() }.getOrDefault("")

                val conversationConfig = ConversationConfig(
                    systemInstruction = systemContents,
                    samplerConfig = SamplerConfig(topK = LOCAL_TOP_K, topP = LOCAL_TOP_P, temperature = LOCAL_TEMPERATURE),
                    tools = if (automaticToolCalling && toolSet != null) listOf(tool(toolSet)) else emptyList(),
                    automaticToolCalling = automaticToolCalling && toolSet != null
                )

                val fullBuilder = StringBuilder()
                activeEngine.createConversation(conversationConfig).use { conversation ->
                    val userMessage = runCatching { Message.user(safePrompt) }
                        .getOrElse { Message.user(safePrompt.toString()) }
                    conversation.sendMessageAsync(userMessage).collect { messageChunk ->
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
            } catch (t: Throwable) {
                Log.e(TAG, "LiteRT-LM inference error", t)
                close(t)
            }
        }

        awaitClose {
            job.cancel()
        }
    }.flowOn(Dispatchers.IO)

    companion object {
        internal fun backendCandidates(preferred: String): List<String> = when (preferred.uppercase()) {
            "CPU" -> listOf("CPU")
            "AUTO", "GPU" -> listOf("GPU", "CPU")
            else -> listOf("GPU", "CPU")
        }
        const val LOCAL_TOP_K = 20
        const val LOCAL_TOP_P = 0.90
        const val LOCAL_TEMPERATURE = 0.45
        private const val TAG = "LocalInferenceEngine"
    }
}
