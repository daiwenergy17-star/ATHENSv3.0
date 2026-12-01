package com.example.core.ai

import android.util.Log
import com.example.core.persona.AthensPersona
import com.example.core.telemetry.ResourceGuard
import com.example.core.tools.SovereignToolRegistry
import com.example.core.tools.ToolExecutionEvent
import com.example.data.local.BritishWitLevel
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.InputData
import com.google.ai.edge.litertlm.ResponseCallback
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.Session
import com.google.ai.edge.litertlm.SessionConfig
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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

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

data class LocalChatTurn(val role: String, val content: String)

internal data class ParsedLocalToolCall(
    val name: String,
    val arguments: JsonObject
)

internal interface LocalSessionRunner : AutoCloseable {
    suspend fun streamResponse(
        chatMlPrompt: String,
        stopSequences: List<String>,
        onDelta: (String) -> Unit
    )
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
        memoryContext: String = "",
        history: List<LocalChatTurn> = emptyList()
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

        val job = launch(Dispatchers.IO) {
            try {
                streamPromptWithRunnerInternal(
                    prompt = prompt,
                    witLevel = witLevel,
                    automaticToolCalling = automaticToolCalling,
                    memoryContext = memoryContext,
                    history = history,
                    createRunner = { LiteRtSessionRunner(activeEngine) },
                    emitEvent = { event -> trySend(event) }
                )
                close()
            } catch (e: CancellationException) {
                close(e)
                throw e
            } catch (t: Throwable) {
                Log.e(TAG, "LiteRT-LM Session inference error", t)
                close(t)
            }
        }

        awaitClose { job.cancel() }
    }.flowOn(Dispatchers.IO)

    internal fun streamPromptWithRunner(
        prompt: String,
        witLevel: BritishWitLevel,
        automaticToolCalling: Boolean,
        memoryContext: String = "",
        history: List<LocalChatTurn> = emptyList(),
        createRunner: () -> LocalSessionRunner
    ): Flow<LocalStreamEvent> = callbackFlow {
        val job = launch(Dispatchers.IO) {
            try {
                streamPromptWithRunnerInternal(
                    prompt = prompt,
                    witLevel = witLevel,
                    automaticToolCalling = automaticToolCalling,
                    memoryContext = memoryContext,
                    history = history,
                    createRunner = createRunner,
                    emitEvent = { event -> trySend(event) }
                )
                close()
            } catch (e: CancellationException) {
                close(e)
                throw e
            } catch (t: Throwable) {
                close(t)
            }
        }
        awaitClose { job.cancel() }
    }.flowOn(Dispatchers.IO)

    private suspend fun streamPromptWithRunnerInternal(
        prompt: String,
        @Suppress("UNUSED_PARAMETER") witLevel: BritishWitLevel,
        automaticToolCalling: Boolean,
        memoryContext: String,
        history: List<LocalChatTurn>,
        createRunner: () -> LocalSessionRunner,
        emitEvent: (LocalStreamEvent) -> Unit
    ) {
        val baseInstruction = runCatching {
            AthensPersona.buildLocalSystemInstruction(memoryContext)
        }.getOrElse {
            "You are ATHENS, a helpful local Android assistant. Respond clearly and concisely."
        }
        val systemInstruction = if (automaticToolCalling) {
            "$baseInstruction\n\n${toolRegistry.offlineToolPromptCatalog()}"
        } else {
            baseInstruction
        }

        val workingHistory = history.toMutableList()
        var currentUserTurn = prompt
        val toolsExecuted = mutableListOf<ToolExecutionEvent>()
        var finalVisibleAnswer = ""

        for (round in 0..MAX_TOOL_ROUNDS) {
            val canCheckToolCall = automaticToolCalling && round < MAX_TOOL_ROUNDS
            val chatMlPrompt = buildChatMlPrompt(systemInstruction, workingHistory, currentUserTurn)
            val roundRaw = StringBuilder()
            val roundVisible = StringBuilder()
            val preEmitBuffer = StringBuilder()
            var directPassThrough = !canCheckToolCall
            var suppressedToolStream = false

            createRunner().use { runner ->
                runner.streamResponse(chatMlPrompt, LOCAL_STOP_SEQUENCES) { visibleText ->
                    if (visibleText.isEmpty()) return@streamResponse
                    roundRaw.append(visibleText)
                    if (suppressedToolStream) return@streamResponse

                    if (directPassThrough) {
                        roundVisible.append(visibleText)
                        emitEvent(LocalStreamEvent.TextDelta(visibleText))
                        return@streamResponse
                    }

                    preEmitBuffer.append(visibleText)
                    val trimmed = preEmitBuffer.toString().trimStart()
                    if (trimmed.contains("<tool_call") || trimmed.startsWith("{")) {
                        if (trimmed.contains("</tool_call>")) {
                            suppressedToolStream = true
                        }
                        return@streamResponse
                    }

                    val mightStartTag = trimmed.isEmpty() ||
                        "<tool_call>".startsWith(trimmed) ||
                        "```".startsWith(trimmed) ||
                        trimmed.startsWith("```")
                    if (!mightStartTag && (preEmitBuffer.length >= 12 || visibleText.contains('\n'))) {
                        val flushed = preEmitBuffer.toString()
                        preEmitBuffer.clear()
                        directPassThrough = true
                        roundVisible.append(flushed)
                        emitEvent(LocalStreamEvent.TextDelta(flushed))
                    }
                }
            }

            val rawResponse = roundRaw.toString()
            val parsedCall = if (canCheckToolCall) LocalToolCallParser.parse(rawResponse) else null

            if (parsedCall != null) {
                val toolEvent = toolRegistry.executeOfflineTool(parsedCall.name, parsedCall.arguments)
                toolsExecuted.add(toolEvent)
                emitEvent(LocalStreamEvent.ToolInvoked(toolEvent))

                workingHistory.add(LocalChatTurn(role = "user", content = currentUserTurn))
                workingHistory.add(LocalChatTurn(role = "assistant", content = rawResponse.trim()))
                currentUserTurn = buildString {
                    append("<tool_response>\n")
                    append("""{"name":"${parsedCall.name}","success":${toolEvent.success},"result":${toolEvent.resultJson}}""")
                    append("\n</tool_response>\n")
                    append("จากผลลัพธ์ด้านบน กรุณาสรุปคำตอบเป็นภาษาไทยให้ถูกต้องครบถ้วนครับ")
                }
                continue
            }

            if (preEmitBuffer.isNotEmpty()) {
                val trailing = preEmitBuffer.toString()
                preEmitBuffer.clear()
                roundVisible.append(trailing)
                emitEvent(LocalStreamEvent.TextDelta(trailing))
            }

            finalVisibleAnswer = roundVisible.toString().ifBlank { rawResponse }.trim()
            break
        }

        val finalText = finalVisibleAnswer.ifBlank {
            "ดำเนินการด้วย Local LiteRT-LM เรียบร้อยแล้วครับนายท่าน"
        }
        emitEvent(LocalStreamEvent.Completed(finalText, toolsExecuted.toList()))
    }

    private class LiteRtSessionRunner(engine: Engine) : LocalSessionRunner {
        private val session: Session = engine.createSession(
            SessionConfig(
                samplerConfig = SamplerConfig(
                    topK = LOCAL_TOP_K,
                    topP = LOCAL_TOP_P,
                    temperature = LOCAL_TEMPERATURE
                )
            )
        )

        override suspend fun streamResponse(
            chatMlPrompt: String,
            stopSequences: List<String>,
            onDelta: (String) -> Unit
        ) = suspendCancellableCoroutine<Unit> { continuation ->
            val stopFilter = LocalStopSequenceFilter(stopSequences)
            val stopTriggered = AtomicBoolean(false)
            val terminal = AtomicBoolean(false)

            fun complete(result: Result<Unit>) {
                if (terminal.compareAndSet(false, true) && continuation.isActive) {
                    continuation.resumeWith(result)
                }
            }

            continuation.invokeOnCancellation {
                if (!terminal.get()) runCatching { session.cancelProcess() }
            }

            try {
                session.generateContentStream(
                    inputData = listOf(InputData.Text(chatMlPrompt)),
                    responseCallback = object : ResponseCallback {
                        override fun onNext(response: String) {
                            if (terminal.get() || stopTriggered.get() || response.isEmpty()) return
                            val filtered = stopFilter.append(response)
                            if (filtered.visibleText.isNotEmpty()) onDelta(filtered.visibleText)
                            if (filtered.shouldStop && stopTriggered.compareAndSet(false, true)) {
                                runCatching { session.cancelProcess() }
                                    .onFailure { Log.w(TAG, "Unable to cancel Session after stop marker", it) }
                            }
                        }

                        override fun onDone() {
                            if (!stopTriggered.get()) {
                                val trailing = stopFilter.finish()
                                if (trailing.isNotEmpty()) onDelta(trailing)
                            }
                            complete(Result.success(Unit))
                        }

                        override fun onError(throwable: Throwable) {
                            if (stopTriggered.get() && throwable is CancellationException) {
                                complete(Result.success(Unit))
                            } else {
                                complete(Result.failure(throwable))
                            }
                        }
                    }
                )
            } catch (t: Throwable) {
                complete(Result.failure(t))
            }
        }

        override fun close() {
            runCatching { session.close() }
        }
    }

    companion object {
        internal fun backendCandidates(preferred: String): List<String> = when (preferred.uppercase()) {
            "CPU" -> listOf("CPU")
            "AUTO", "GPU" -> listOf("GPU", "CPU")
            else -> listOf("GPU", "CPU")
        }

        internal fun buildChatMlPrompt(
            systemInstruction: String,
            history: List<LocalChatTurn>,
            userPrompt: String
        ): String = buildString {
            append("<|im_start|>system\n")
            append(systemInstruction.trim())
            append("<|im_end|>\n")
            history.takeLast(12).forEach { turn ->
                val role = when (turn.role.lowercase()) {
                    "user" -> "user"
                    "model", "assistant" -> "assistant"
                    else -> null
                }
                if (role != null && turn.content.isNotBlank()) {
                    append("<|im_start|>")
                    append(role)
                    append("\n")
                    append(turn.content.trim())
                    append("<|im_end|>\n")
                }
            }
            append("<|im_start|>user\n")
            append(userPrompt.trim())
            append("<|im_end|>\n")
            append("<|im_start|>assistant\n")
        }

        const val LOCAL_TOP_K = 40
        const val LOCAL_TOP_P = 0.8
        const val LOCAL_TEMPERATURE = 0.35
        const val MAX_TOOL_ROUNDS = 2
        internal val LOCAL_STOP_SEQUENCES = listOf(
            "<|im_end|>",
            "<|endoftext|>",
            "<|im_start|>",
            "นายท่าน:",
            "User:"
        )
        private const val TAG = "LocalInferenceEngine"
    }
}

internal object LocalToolCallParser {
    private val json = Json { ignoreUnknownKeys = true }
    private val tagRegex = Regex("""<tool_call>\s*([\s\S]*?)\s*</tool_call>""", RegexOption.IGNORE_CASE)

    fun parse(rawOutput: String): ParsedLocalToolCall? {
        val trimmed = rawOutput.trim()
        if (trimmed.isBlank()) return null
        val taggedCandidate = tagRegex.find(trimmed)?.groupValues?.getOrNull(1)?.trim()
        val candidate = stripCodeFences(taggedCandidate ?: trimmed)
        val jsonCandidate = extractJsonObject(candidate) ?: return null

        val obj = runCatching { json.parseToJsonElement(jsonCandidate).jsonObject }.getOrNull() ?: return null
        val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (name.isBlank()) return null

        val argsElement = obj["arguments"] ?: obj["args"]
        val argsObj = runCatching { argsElement?.jsonObject }.getOrNull() ?: JsonObject(emptyMap())
        return ParsedLocalToolCall(name = name, arguments = argsObj)
    }

    private fun stripCodeFences(raw: String): String {
        val clean = raw.trim()
        if (!clean.startsWith("```")) return clean
        return clean
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
    }

    private fun extractJsonObject(raw: String): String? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return raw.substring(start, end + 1)
    }
}

internal data class LocalStopFilterResult(
    val visibleText: String,
    val shouldStop: Boolean
)

internal class LocalStopSequenceFilter(
    private val stopSequences: List<String>
) {
    private val pending = StringBuilder()
    private var stopped = false

    fun append(chunk: String): LocalStopFilterResult {
        if (stopped || chunk.isEmpty()) return LocalStopFilterResult("", stopped)
        pending.append(chunk)
        val matchedStop = stopSequences
            .mapNotNull { sequence ->
                pending.indexOf(sequence).takeIf { it >= 0 }?.let { index -> index to sequence }
            }
            .minByOrNull { it.first }
        if (matchedStop != null) {
            val (matchIndex, stopSequence) = matchedStop
            val visible = pending.substring(0, matchIndex).let {
                if (stopSequence == "<|im_start|>") it.trimEnd() else it
            }
            pending.clear()
            stopped = true
            return LocalStopFilterResult(visible, true)
        }
        val maxRetained = minOf(pending.length, (stopSequences.maxOfOrNull { it.length } ?: 1) - 1)
        val retainedSuffixLength = (maxRetained downTo 1).firstOrNull { length ->
            val suffix = pending.substring(pending.length - length)
            stopSequences.any { it.startsWith(suffix) }
        } ?: 0
        val emitLength = pending.length - retainedSuffixLength
        val visible = pending.substring(0, emitLength)
        if (emitLength > 0) pending.delete(0, emitLength)
        return LocalStopFilterResult(visible, false)
    }

    fun finish(): String {
        if (stopped) return ""
        return pending.toString().also { pending.clear() }
    }
}
