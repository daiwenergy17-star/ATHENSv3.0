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
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.util.Locale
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

internal data class FastPathInvocation(
    val toolName: String,
    val arguments: JsonObject
)

internal interface LocalSessionRunner : AutoCloseable {
    suspend fun streamResponse(
        chatMlPrompt: String,
        stopSequences: List<String>,
        onDelta: (String) -> Unit
    )

    fun cancelGeneration() = Unit
}

class LocalInferenceEngine(
    private val resourceGuard: ResourceGuard,
    private val toolRegistry: SovereignToolRegistry
) {
    internal fun toolRegistryRef(): SovereignToolRegistry = toolRegistry
    private val mutex = Mutex()
    private var engine: Engine? = null
    private val sessionTracker = ActiveEngineSessionTracker()
    private var engineMutationInProgress = false

    private val _state = MutableStateFlow(LocalEngineState())
    val state: StateFlow<LocalEngineState> = _state.asStateFlow()

    suspend fun initializeModel(
        modelId: String,
        modelName: String,
        modelPath: String,
        backendName: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val drainSignal = mutex.withLock {
            engineMutationInProgress = true
            sessionTracker.drainSignalIfActive()
        }
        try {
            drainSignal?.await()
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
                val requestedBackend = backendName.uppercase(Locale.US)
                val candidates = backendCandidates(requestedBackend)
                try {
                    runCatching { engine?.close() }
                    engine = null
                    sessionTracker.clearPendingUnload()
                    for (candidateBackend in candidates) {
                        var candidateEngine: Engine? = null
                        try {
                            val backend = if (candidateBackend == "GPU") Backend.GPU() else Backend.CPU()
                            candidateEngine = Engine(
                                EngineConfig(modelPath = file.absolutePath, backend = backend)
                            )
                            candidateEngine.initialize()
                            engine = candidateEngine
                            val didFallback = didFallbackForBackend(
                                requestedBackend = requestedBackend,
                                loadedBackend = candidateBackend,
                                candidates = candidates
                            )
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
        } finally {
            mutex.withLock {
                engineMutationInProgress = false
                if (sessionTracker.unloadPending && !sessionTracker.hasActiveSessions) {
                    closeEngineLocked()
                }
            }
        }
    }

    suspend fun unload(): Unit = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (sessionTracker.hasActiveSessions) {
                sessionTracker.requestUnload()
                Log.i(TAG, "Deferring LiteRT-LM unload until ${sessionTracker.activeSessionCount} active session(s) finish")
                return@withContext
            }
            closeEngineLocked()
        }
    }

    suspend fun unloadIfLowMemory(reason: String = "ResourceGuard RAM low"): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (engine == null && !_state.value.isLoaded) {
                return@withContext false
            }
            if (sessionTracker.hasActiveSessions) {
                sessionTracker.requestUnload()
                Log.w(TAG, "Deferring LiteRT-LM unload until active sessions finish: $reason")
                return@withContext true
            }
            Log.w(TAG, "Releasing LiteRT-LM RAM: $reason")
            closeEngineLocked()
            true
        }
    }

    private fun closeEngineLocked() {
        runCatching { engine?.close() }
        engine = null
        sessionTracker.clearPendingUnload()
        _state.value = LocalEngineState()
        runCatching { System.gc() }
    }

    private suspend fun acquireEngineSession(): Engine? = mutex.withLock {
        if (engineMutationInProgress) return@withLock null
        val active = engine ?: return@withLock null
        if (!sessionTracker.acquire()) return@withLock null
        active
    }

    private suspend fun releaseEngineSession() {
        mutex.withLock {
            val shouldClose = sessionTracker.release()
            if (shouldClose && !engineMutationInProgress) {
                closeEngineLocked()
            }
        }
    }

    fun streamPrompt(
        prompt: String,
        witLevel: BritishWitLevel,
        automaticToolCalling: Boolean,
        memoryContext: String = "",
        history: List<LocalChatTurn> = emptyList()
    ): Flow<LocalStreamEvent> = callbackFlow {
        val fastPathMatches = if (automaticToolCalling) OfflineIntentFastPath.detect(prompt) else emptyList()
        if (fastPathMatches.isEmpty() && resourceGuard.shouldEvictLoadedModel()) {
            unloadIfLowMemory("RAM below safe threshold before local inference")
            close(IllegalStateException("RAM ใกล้เต็ม ระบบคืนหน่วยความจำจากโมเดล Local อัตโนมัติแล้วครับนายท่าน"))
            return@callbackFlow
        }

        val job = launch(Dispatchers.IO) {
            var sessionLeaseAcquired = false
            try {
                val activeEngine = if (fastPathMatches.isEmpty()) acquireEngineSession() else null
                if (fastPathMatches.isEmpty() && activeEngine == null) {
                    close(IllegalStateException("ยังไม่มีโมเดล Local LiteRT-LM ที่โหลดอยู่ หรือกำลังรอคืนหน่วยความจำครับนายท่าน"))
                    return@launch
                }
                sessionLeaseAcquired = activeEngine != null
                streamPromptWithRunnerInternal(
                    prompt = prompt,
                    witLevel = witLevel,
                    automaticToolCalling = automaticToolCalling,
                    memoryContext = memoryContext,
                    history = history,
                    createRunner = {
                        val loaded = requireNotNull(activeEngine) {
                            "ยังไม่มีโมเดล Local LiteRT-LM ที่โหลดอยู่ครับนายท่าน"
                        }
                        LiteRtSessionRunner(loaded)
                    },
                    emitEvent = { event -> trySend(event) }
                )
                close()
            } catch (e: CancellationException) {
                close(e)
                throw e
            } catch (t: Throwable) {
                Log.e(TAG, "LiteRT-LM Session inference error", t)
                close(t)
            } finally {
                if (sessionLeaseAcquired) releaseEngineSession()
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
        if (automaticToolCalling) {
            val fastPathInvocations = OfflineIntentFastPath.detect(prompt)
            if (fastPathInvocations.isNotEmpty()) {
                val executed = mutableListOf<ToolExecutionEvent>()
                for (invocation in fastPathInvocations) {
                    val event = toolRegistry.executeOfflineTool(invocation.toolName, invocation.arguments)
                    executed += event
                    emitEvent(LocalStreamEvent.ToolInvoked(event))
                }
                val butlerReply = OfflineIntentFastPath.formatButlerResponse(executed)
                emitEvent(LocalStreamEvent.TextDelta(butlerReply))
                emitEvent(LocalStreamEvent.Completed(butlerReply, executed))
                return
            }
        }

        val compactInstruction = runCatching {
            AthensPersona.buildLocalSystemInstruction(memoryContext)
        }.getOrElse {
            "คุณคือ ATHENS ผู้ช่วยส่วนตัวของนายท่าน ตอบสั้น กระชับ แทนตัวเองว่า \"ผม\" เรียก \"นายท่าน\" ลงท้าย \"ครับ\""
        }
        val minimalRetryInstruction = runCatching {
            AthensPersona.buildLocalSystemInstruction("")
        }.getOrElse {
            "คุณคือ ATHENS ผู้ช่วยส่วนตัวของนายท่าน ตอบสั้น กระชับ แทนตัวเองว่า \"ผม\" เรียก \"นายท่าน\" ลงท้าย \"ครับ\""
        }

        val workingHistory = history.toMutableList()
        var currentUserTurn = prompt
        var currentSystemInstruction = compactInstruction
        val toolsExecuted = mutableListOf<ToolExecutionEvent>()
        var finalVisibleAnswer = ""
        var didMinimalRetry = false

        var round = 0
        while (round <= MAX_TOOL_ROUNDS) {
            val canCheckToolCall = automaticToolCalling && round < MAX_TOOL_ROUNDS && !didMinimalRetry
            val effectiveHistory = if (didMinimalRetry) emptyList() else workingHistory
            val chatMlPrompt = buildChatMlPrompt(currentSystemInstruction, effectiveHistory, currentUserTurn)

            val roundRaw = StringBuilder()
            val roundVisible = StringBuilder()
            val preEmitBuffer = StringBuilder()
            val streamGuardFilter = LocalStopSequenceFilter(emptyList())
            var directPassThrough = false
            var suppressedToolStream = false
            var loopBroken = false

            fun commitVisible(text: String) {
                if (text.isEmpty()) return
                if (directPassThrough) {
                    roundVisible.append(text)
                    emitEvent(LocalStreamEvent.TextDelta(text))
                    return
                }
                preEmitBuffer.append(text)
                val trimmed = preEmitBuffer.toString().trimStart()
                if (canCheckToolCall && (trimmed.contains("<tool_call") || trimmed.startsWith("{"))) {
                    if (trimmed.contains("</tool_call>")) {
                        suppressedToolStream = true
                    }
                    return
                }
                val mightStartTag = canCheckToolCall && (
                    trimmed.isEmpty() ||
                        "<tool_call>".startsWith(trimmed) ||
                        "```".startsWith(trimmed) ||
                        trimmed.startsWith("```")
                    )
                if (!mightStartTag && (preEmitBuffer.length >= INITIAL_LOOP_GUARD_HOLD_CHARS || text.contains('\n'))) {
                    val flushed = preEmitBuffer.toString()
                    preEmitBuffer.clear()
                    directPassThrough = true
                    roundVisible.append(flushed)
                    emitEvent(LocalStreamEvent.TextDelta(flushed))
                }
            }

            fun applyRollback(count: Int) {
                if (count <= 0) return
                var remaining = count
                if (preEmitBuffer.isNotEmpty()) {
                    val fromPre = minOf(remaining, preEmitBuffer.length)
                    preEmitBuffer.delete(preEmitBuffer.length - fromPre, preEmitBuffer.length)
                    remaining -= fromPre
                }
                if (remaining > 0 && roundVisible.isNotEmpty()) {
                    val fromVisible = minOf(remaining, roundVisible.length)
                    roundVisible.delete(roundVisible.length - fromVisible, roundVisible.length)
                }
            }

            createRunner().use { runner ->
                runner.streamResponse(chatMlPrompt, LOCAL_STOP_SEQUENCES) { incomingChunk ->
                    if (incomingChunk.isEmpty() || loopBroken) return@streamResponse
                    roundRaw.append(incomingChunk)
                    if (suppressedToolStream) return@streamResponse

                    val guarded = streamGuardFilter.append(incomingChunk)
                    if (guarded.loopBroken) {
                        loopBroken = true
                        applyRollback(guarded.rollbackEmittedChars)
                        commitVisible(guarded.visibleText)
                        runner.cancelGeneration()
                        return@streamResponse
                    }
                    commitVisible(guarded.visibleText)
                }
            }

            if (!loopBroken && !suppressedToolStream) {
                val trailing = streamGuardFilter.finish()
                if (trailing.isNotEmpty()) {
                    val loopIdx = LocalStopSequenceFilter.findLoopStartIndex(roundVisible.toString() + preEmitBuffer.toString() + trailing)
                    if (loopIdx != null) {
                        loopBroken = true
                        val totalLen = roundVisible.length + preEmitBuffer.length
                        if (loopIdx < totalLen) {
                            applyRollback(totalLen - loopIdx)
                        } else {
                            val keepFromTrailing = (loopIdx - totalLen).coerceIn(0, trailing.length)
                            commitVisible(trailing.substring(0, keepFromTrailing))
                        }
                    } else {
                        commitVisible(trailing)
                    }
                }
            }

            val rawResponse = roundRaw.toString()
            val parsedCall = if (canCheckToolCall && !loopBroken) LocalToolCallParser.parse(rawResponse) else null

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
                round++
                continue
            }

            if (preEmitBuffer.isNotEmpty()) {
                val buffered = preEmitBuffer.toString()
                preEmitBuffer.clear()
                roundVisible.append(buffered)
                val cleanSoFar = roundVisible.toString().trim()
                if (!loopBroken || cleanSoFar.isNotEmpty()) {
                    emitEvent(LocalStreamEvent.TextDelta(buffered))
                } else {
                    roundVisible.clear()
                }
            }

            val usableText = roundVisible.toString().trim()
            if (loopBroken && usableText.isEmpty() && !didMinimalRetry) {
                didMinimalRetry = true
                workingHistory.clear()
                currentSystemInstruction = minimalRetryInstruction
                currentUserTurn = prompt
                continue
            }

            finalVisibleAnswer = if (loopBroken) {
                usableText.ifBlank {
                    "ขออภัยครับนายท่าน ระบบโมเดล Local เกิดความผิดพลาดในการสร้างข้อความซ้ำ จึงหยุดการประมวลผลอัตโนมัติครับ"
                }
            } else {
                usableText.ifBlank { rawResponse.trim() }
            }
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
        private val closed = AtomicBoolean(false)
        private val cancelRequested = AtomicBoolean(false)

        override fun cancelGeneration() {
            if (cancelRequested.compareAndSet(false, true)) {
                runCatching { session.cancelProcess() }
                    .onFailure { Log.w(TAG, "Unable to cancel Session generation", it) }
            }
        }

        override suspend fun streamResponse(
            chatMlPrompt: String,
            stopSequences: List<String>,
            onDelta: (String) -> Unit
        ) = suspendCancellableCoroutine<Unit> { continuation ->
            val stopFilter = LocalStopSequenceFilter(stopSequences, enableLoopBreaker = false)
            val terminal = AtomicBoolean(false)

            fun complete(result: Result<Unit>) {
                if (terminal.compareAndSet(false, true) && continuation.isActive) {
                    continuation.resumeWith(result)
                }
            }

            continuation.invokeOnCancellation {
                if (!terminal.get()) cancelGeneration()
            }

            try {
                session.generateContentStream(
                    inputData = listOf(InputData.Text(chatMlPrompt)),
                    responseCallback = object : ResponseCallback {
                        override fun onNext(response: String) {
                            if (terminal.get() || cancelRequested.get() || response.isEmpty()) return
                            val filtered = stopFilter.append(response)
                            if (filtered.visibleText.isNotEmpty()) onDelta(filtered.visibleText)
                            if (filtered.shouldStop) {
                                cancelGeneration()
                            }
                        }

                        override fun onDone() {
                            if (!cancelRequested.get()) {
                                val trailing = stopFilter.finish()
                                if (trailing.isNotEmpty()) onDelta(trailing)
                            }
                            complete(Result.success(Unit))
                        }

                        override fun onError(throwable: Throwable) {
                            if (cancelRequested.get() && throwable is CancellationException) {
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
            if (closed.compareAndSet(false, true)) {
                runCatching { session.cancelProcess() }
                runCatching { session.close() }
            }
        }
    }

    companion object {
        internal fun didFallbackForBackend(
            requestedBackend: String,
            loadedBackend: String,
            candidates: List<String>
        ): Boolean = loadedBackend == "CPU" &&
            requestedBackend.uppercase(Locale.US) != "CPU" &&
            candidates.firstOrNull() == "GPU"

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
            history
                .mapNotNull { turn ->
                    val role = when (turn.role.lowercase()) {
                        "user" -> "user"
                        "model", "assistant" -> "assistant"
                        else -> null
                    }
                    val trimmedContent = turn.content.trim().take(MAX_LOCAL_HISTORY_CHARS)
                    if (role != null && trimmedContent.isNotEmpty()) role to trimmedContent else null
                }
                .takeLast(MAX_LOCAL_HISTORY_TURNS)
                .forEach { (role, trimmedContent) ->
                    append("<|im_start|>")
                    append(role)
                    append("\n")
                    append(trimmedContent)
                    append("<|im_end|>\n")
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
        const val MAX_LOCAL_HISTORY_TURNS = 2
        const val MAX_LOCAL_HISTORY_CHARS = 250
        private const val INITIAL_LOOP_GUARD_HOLD_CHARS = 14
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

/**
 * State machine for engine leases. Callers serialize mutations with LocalInferenceEngine.mutex.
 * A requested unload is deferred until the final active stream releases its lease.
 */
internal class ActiveEngineSessionTracker {
    private var activeSessions = 0
    private var deferredUnload = false
    private var drained = CompletableDeferred<Unit>().apply { complete(Unit) }

    val activeSessionCount: Int get() = activeSessions
    val hasActiveSessions: Boolean get() = activeSessions > 0
    val unloadPending: Boolean get() = deferredUnload

    fun acquire(): Boolean {
        if (deferredUnload) return false
        if (activeSessions == 0) drained = CompletableDeferred()
        activeSessions += 1
        return true
    }

    fun requestUnload() {
        deferredUnload = true
    }

    fun drainSignalIfActive(): kotlinx.coroutines.Deferred<Unit>? =
        drained.takeIf { activeSessions > 0 }

    /** Returns true when the caller must close the engine after this release. */
    fun release(): Boolean {
        if (activeSessions > 0) activeSessions -= 1
        if (activeSessions != 0) return false
        drained.complete(Unit)
        if (!deferredUnload) return false
        deferredUnload = false
        return true
    }

    fun clearPendingUnload() {
        deferredUnload = false
    }
}

internal object OfflineIntentFastPath {
    private val json = Json { ignoreUnknownKeys = true }

    private val enTimeDateRegex = Regex("""\b(time|date|datetime|clock)\b""", RegexOption.IGNORE_CASE)
    private val enTelemetryRegex = Regex("""\b(ram|telemetry|battery|storage|cpu|device status|system status)\b""", RegexOption.IGNORE_CASE)
    private val enScreenRegex = Regex("""\b(read screen|screen ui|what'?s on screen)\b""", RegexOption.IGNORE_CASE)
    private val thProtocolRegex = Regex("""(?:athens[\s,]+)?(?:ช่วย)?(?:เริ่ม|รัน|เปิด|ใช้)?\s*โปรโตคอล\s+([^\n,/]+)""", RegexOption.IGNORE_CASE)
    private val enProtocolRegex = Regex("""\b(?:run|start|execute)\s+protocol\s+([^\n,/]+)""", RegexOption.IGNORE_CASE)
    private val thOpenAppRegex = Regex("""(?:ช่วย)?(?:เปิดแอป|เปิดแอพ|เปิดโปรแกรม)\s+([^\n,/]+)""", RegexOption.IGNORE_CASE)
    private val enOpenAppRegex = Regex("""\bopen\s+app\s+([^\n,/]+)""", RegexOption.IGNORE_CASE)
    private val alarmRegex = Regex(
        """(?:ช่วย)?(?:ตั้งปลุก|ตั้งนาฬิกาปลุก|ปลุกตอน|set\s+alarm(?:\s+for)?)\s*(?:เวลา\s*)?(\d{1,2})(?::|\.| น\.|\s*โมง\s*)(\d{1,2})?(?:\s*นาที)?(?:\s+(?:เรื่อง|ชื่อ|label)?\s*([^\n,/]+))?""",
        RegexOption.IGNORE_CASE
    )
    private val politeSuffixRegex = Regex("""(?:\s+(?:ครับ|ค่ะ|หน่อย|ให้หน่อย|ที|ด้วย|นะ|เลย|please))+$""", RegexOption.IGNORE_CASE)
    private val clauseSplitRegex = Regex("""\s+(?:แล้ว|และ|พร้อม|กับ|then|and)\s+""", RegexOption.IGNORE_CASE)
    private val sandboxPrefixRegex = Regex("""^(?:athens[\s,]+)?(?:ช่วย)?(?:รันสคริปต์|รัน\s*sandbox|run\s+script|execute\s+script|sandbox)\s*[:\-]?\s*([\s\S]+)$""", RegexOption.IGNORE_CASE)
    private val autonomousPrefixRegex = Regex("""^(?:athens[\s,]+)?(?:ช่วย)?(?:วางแผนวิจัย|วิจัยอัตโนมัติ|ทำงานอัตโนมัติ|รันภารกิจอัตโนมัติ|run\s+autonomous|autonomous\s+task|r&d\s+plan)\s*[:\-]?\s*([\s\S]+)$""", RegexOption.IGNORE_CASE)

    fun detect(rawPrompt: String): List<FastPathInvocation> {
        val prompt = rawPrompt.trim()
        if (prompt.isEmpty()) return emptyList()

        sandboxPrefixRegex.find(prompt)?.let { match ->
            val rawScript = politeSuffixRegex.replace(match.groupValues[1].trim(), "").trim()
            if (rawScript.isNotEmpty()) {
                val lang = if (rawScript.contains("telemetry", ignoreCase = true) && !rawScript.contains("let ", ignoreCase = true) && !rawScript.contains("return ", ignoreCase = true) && rawScript.lines().size > 1) {
                    "COMMAND_PIPELINE"
                } else {
                    "ATHENS_SCRIPT"
                }
                return listOf(
                    FastPathInvocation(
                        toolName = "execute_sandbox_script",
                        arguments = buildJsonObject {
                            put("script", rawScript)
                            put("language", lang)
                            put("timeout_ms", 5000)
                        }
                    )
                )
            }
        }

        autonomousPrefixRegex.find(prompt)?.let { match ->
            val goal = politeSuffixRegex.replace(match.groupValues[1].trim(), "").trim()
            if (goal.isNotEmpty()) {
                val runBg = goal.contains("เบื้องหลัง") || goal.contains("background", ignoreCase = true)
                return listOf(
                    FastPathInvocation(
                        toolName = "run_autonomous_task",
                        arguments = buildJsonObject {
                            put("goal", goal)
                            put("run_in_background", runBg)
                            put("timeout_ms", 45000)
                        }
                    )
                )
            }
        }

        val calls = mutableListOf<FastPathInvocation>()

        val alarmMatch = alarmRegex.find(prompt)
        val promptForTimeCheck = if (alarmMatch != null) {
            prompt.removeRange(alarmMatch.range).trim()
        } else {
            prompt
        }
        val lower = prompt.lowercase(Locale.ROOT)
        val lowerForTimeCheck = promptForTimeCheck.lowercase(Locale.ROOT)

        val wantsTimeDate = lowerForTimeCheck.contains("เวลา") ||
            lowerForTimeCheck.contains("กี่โมง") ||
            lowerForTimeCheck.contains("วันที่") ||
            lowerForTimeCheck.contains("วันอะไร") ||
            enTimeDateRegex.containsMatchIn(promptForTimeCheck)
        if (wantsTimeDate) {
            calls += FastPathInvocation("get_current_datetime", buildJsonObject {})
        }

        val wantsTelemetry = lower.contains("สถานะเครื่อง") ||
            lower.contains("สถานะระบบ") ||
            lower.contains("แบต") ||
            lower.contains("แรม") ||
            lower.contains("อุณหภูมิ") ||
            lower.contains("ความจำเครื่อง") ||
            lower.contains("พื้นที่เก็บ") ||
            lower.contains("ซีพียู") ||
            enTelemetryRegex.containsMatchIn(prompt)
        if (wantsTelemetry) {
            calls += FastPathInvocation("get_device_telemetry", buildJsonObject {})
        }

        val wantsScreen = lower.contains("อ่านหน้าจอ") ||
            lower.contains("ดูหน้าจอ") ||
            lower.contains("เห็นหน้าจอ") ||
            lower.contains("หน้าจอตอนนี้") ||
            lower.contains("บนหน้าจอ") ||
            enScreenRegex.containsMatchIn(prompt)
        if (wantsScreen) {
            calls += FastPathInvocation("read_screen_ui", buildJsonObject {})
        }

        val protocolMatch = thProtocolRegex.find(prompt) ?: enProtocolRegex.find(prompt)
        if (protocolMatch != null) {
            val targetName = cleanTargetSegment(protocolMatch.groupValues[1])
            if (targetName.isNotEmpty()) {
                calls += FastPathInvocation(
                    toolName = "run_protocol",
                    arguments = buildJsonObject { put("protocol_name", targetName) }
                )
            }
        }

        val openAppMatch = thOpenAppRegex.find(prompt) ?: enOpenAppRegex.find(prompt)
        if (openAppMatch != null) {
            val appName = cleanTargetSegment(openAppMatch.groupValues[1])
            if (appName.isNotEmpty()) {
                calls += FastPathInvocation(
                    toolName = "open_app",
                    arguments = buildJsonObject { put("package_or_name", appName) }
                )
            }
        }

        if (alarmMatch != null) {
            val hour = alarmMatch.groupValues[1].toIntOrNull()
            val minute = alarmMatch.groupValues[2].toIntOrNull() ?: 0
            if (hour != null && hour in 0..23 && minute in 0..59) {
                val rawLabel = cleanTargetSegment(alarmMatch.groupValues.getOrElse(3) { "" })
                calls += FastPathInvocation(
                    toolName = "set_alarm",
                    arguments = buildJsonObject {
                        put("hour", hour)
                        put("minute", minute)
                        put("label", rawLabel.ifBlank { "ATHENS Alarm" })
                    }
                )
            }
        }

        return calls.distinctBy { it.toolName }
    }

    fun formatButlerResponse(events: List<ToolExecutionEvent>): String {
        if (events.isEmpty()) return "ไม่มีข้อมูลที่ตรวจสอบได้ครับนายท่าน"
        val bullets = events.mapNotNull { formatSingleEventBullet(it) }
        if (bullets.size == 1) {
            return "ผมตรวจสอบเรียบร้อยแล้วครับนายท่าน ${bullets.first()}"
        }
        return buildString {
            append("ผมตรวจสอบข้อมูลให้เรียบร้อยแล้วครับนายท่าน:\n")
            bullets.forEachIndexed { idx, line ->
                if (idx > 0) append('\n')
                append("• ")
                append(line)
            }
        }
    }

    private fun formatSingleEventBullet(event: ToolExecutionEvent): String? {
        val obj = runCatching { json.parseToJsonElement(event.resultJson).jsonObject }.getOrNull()
        return when (event.toolName) {
            "get_current_datetime" -> {
                val readable = obj?.get("readable")?.jsonPrimitive?.contentOrNull.orEmpty()
                val tz = obj?.get("timezone")?.jsonPrimitive?.contentOrNull.orEmpty()
                if (readable.isNotBlank()) "เวลาปัจจุบันคือ $readable ($tz) ครับ"
                else "อ่านเวลาปัจจุบันไม่สำเร็จครับ"
            }
            "get_device_telemetry" -> {
                val model = obj?.get("deviceModel")?.jsonPrimitive?.contentOrNull ?: "Android"
                val battery = obj?.get("batteryPercent")?.jsonPrimitive?.contentOrNull ?: "-"
                val charging = obj?.get("isCharging")?.jsonPrimitive?.booleanOrNull == true
                val temp = obj?.get("batteryTempCelsius")?.jsonPrimitive?.contentOrNull ?: "-"
                val availRam = obj?.get("availableRamMb")?.jsonPrimitive?.contentOrNull ?: "-"
                val totalRam = obj?.get("totalRamMb")?.jsonPrimitive?.contentOrNull ?: "-"
                val ramPct = obj?.get("ramUsagePercent")?.jsonPrimitive?.contentOrNull ?: "-"
                val freeStorage = obj?.get("freeStorageGb")?.jsonPrimitive?.contentOrNull ?: "-"
                val net = obj?.get("networkStatus")?.jsonPrimitive?.contentOrNull ?: "UNKNOWN"
                val chargeLabel = if (charging) "กำลังชาร์จ" else "ไม่ได้ชาร์จ"
                "สถานะเครื่อง ($model): แบตเตอรี่ $battery% ($chargeLabel, อุณหภูมิ $temp°C), RAM ว่าง $availRam/$totalRam MB (ใช้ไป $ramPct%), พื้นที่ว่าง $freeStorage GB, เครือข่าย $net ครับ"
            }
            "read_screen_ui" -> {
                val available = obj?.get("available")?.jsonPrimitive?.booleanOrNull
                if (available == false || !event.success) {
                    val msg = obj?.get("message")?.jsonPrimitive?.contentOrNull
                        ?: obj?.get("error")?.jsonPrimitive?.contentOrNull
                        ?: "ยังไม่ได้เปิด ATHENS Accessibility Service"
                    "อ่านหน้าจอไม่ได้: $msg ครับ"
                } else {
                    val pkg = obj?.get("activePackage")?.jsonPrimitive?.contentOrNull.orEmpty()
                    val preview = event.resultJson.take(260)
                    if (pkg.isNotBlank()) "อ่านหน้าจอแอป $pkg เรียบร้อย: $preview ครับ"
                    else "อ่านหน้าจอเรียบร้อย: $preview ครับ"
                }
            }
            "run_protocol" -> {
                val ok = obj?.get("success")?.jsonPrimitive?.booleanOrNull == true && event.success
                if (ok) {
                    val proto = obj["protocol"]?.jsonPrimitive?.contentOrNull ?: "Protocol"
                    val steps = obj["steps"]?.jsonPrimitive?.contentOrNull ?: "-"
                    val summary = obj["spokenSummary"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    "รันโปรโตคอล $proto ($steps ขั้นตอน) เรียบร้อย${if (summary.isNotBlank()) ": $summary" else ""} ครับ"
                } else {
                    val err = obj?.get("error")?.jsonPrimitive?.contentOrNull ?: "ไม่สามารถรันโปรโตคอลในโหมดออฟไลน์ได้"
                    "รันโปรโตคอลไม่สำเร็จ: $err ครับ"
                }
            }
            "open_app" -> {
                if (event.success) {
                    val pkg = obj?.get("packageName")?.jsonPrimitive?.contentOrNull
                        ?: obj?.get("launched")?.jsonPrimitive?.contentOrNull
                        ?: "แอปที่ร้องขอ"
                    "เปิด $pkg เรียบร้อยครับ"
                } else {
                    val msg = obj?.get("message")?.jsonPrimitive?.contentOrNull
                        ?: obj?.get("error")?.jsonPrimitive?.contentOrNull
                        ?: "ต้องเปิด ATHENS Accessibility Service ก่อน"
                    "เปิดแอปไม่สำเร็จ: $msg ครับ"
                }
            }
            "set_alarm" -> {
                if (event.success) {
                    val hour = obj?.get("hour")?.jsonPrimitive?.contentOrNull ?: "--"
                    val min = obj?.get("minute")?.jsonPrimitive?.contentOrNull?.padStart(2, '0') ?: "00"
                    "เปิดหน้าตั้งปลุกเวลา $hour:$min น. เรียบร้อยครับ"
                } else {
                    val err = obj?.get("error")?.jsonPrimitive?.contentOrNull ?: "ไม่สามารถตั้งปลุกได้"
                    "ตั้งปลุกไม่สำเร็จ: $err ครับ"
                }
            }
            "run_autonomous_task" -> {
                val summary = obj?.get("butlerSummary")?.jsonPrimitive?.contentOrNull
                    ?: obj?.get("message")?.jsonPrimitive?.contentOrNull
                    ?: obj?.get("error")?.jsonPrimitive?.contentOrNull
                summary ?: if (event.success) "ภารกิจอัตโนมัติทำงานเสร็จสิ้นครับ" else "ภารกิจอัตโนมัติไม่สำเร็จครับ"
            }
            "execute_sandbox_script" -> {
                val ok = obj?.get("success")?.jsonPrimitive?.booleanOrNull == true && event.success
                if (ok) {
                    val out = obj["output"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "OK" }
                    "รัน Sandbox สำเร็จ ผลลัพธ์คือ $out ครับ"
                } else {
                    val err = obj?.get("error")?.jsonPrimitive?.contentOrNull ?: "รันสคริปต์ใน Sandbox ไม่สำเร็จ"
                    "รัน Sandbox ไม่สำเร็จ: $err ครับ"
                }
            }
            else -> if (event.success) "${event.toolName} ทำงานเรียบร้อยครับ" else "${event.toolName} ล้มเหลวครับ"
        }
    }

    private fun cleanTargetSegment(raw: String): String {
        val beforeConjunction = clauseSplitRegex.split(raw.trim(), limit = 2).firstOrNull().orEmpty()
        return politeSuffixRegex.replace(beforeConjunction.trim(), "").trim()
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
    val shouldStop: Boolean,
    val loopBroken: Boolean = false,
    val rollbackEmittedChars: Int = 0
)

internal class LocalStopSequenceFilter(
    private val stopSequences: List<String>,
    private val enableLoopBreaker: Boolean = true
) {
    private val pending = StringBuilder()
    private val historyTail = StringBuilder()
    private var stopped = false

    fun append(chunk: String): LocalStopFilterResult {
        if (stopped || chunk.isEmpty()) return LocalStopFilterResult("", stopped)
        pending.append(chunk)

        val matchedStop = stopSequences
            .mapNotNull { sequence ->
                pending.indexOf(sequence).takeIf { it >= 0 }?.let { index -> index to sequence }
            }
            .minByOrNull { it.first }

        val combinedWindow = historyTail.toString() + pending.toString()
        val loopIndexInWindow = if (enableLoopBreaker) findLoopStartIndex(combinedWindow) else null
        val tailLen = historyTail.length
        val loopIndexInPending = loopIndexInWindow?.let { it - tailLen }

        if (loopIndexInWindow != null && (matchedStop == null || (loopIndexInPending != null && loopIndexInPending < matchedStop.first))) {
            pending.clear()
            stopped = true
            return if (loopIndexInPending != null && loopIndexInPending >= 0) {
                val safePrefix = combinedWindow.substring(tailLen, tailLen + loopIndexInPending)
                    .trimEnd { it.isHighSurrogate() || isThaiCombiningMark(it) }
                LocalStopFilterResult(
                    visibleText = safePrefix,
                    shouldStop = true,
                    loopBroken = true,
                    rollbackEmittedChars = 0
                )
            } else {
                val rollback = (tailLen - loopIndexInWindow).coerceAtLeast(0)
                LocalStopFilterResult(
                    visibleText = "",
                    shouldStop = true,
                    loopBroken = true,
                    rollbackEmittedChars = rollback
                )
            }
        }

        if (matchedStop != null) {
            val (matchIndex, stopSequence) = matchedStop
            val visible = pending.substring(0, matchIndex).let {
                if (stopSequence == "<|im_start|>") it.trimEnd() else it
            }
            pending.clear()
            stopped = true
            recordEmitted(visible)
            return LocalStopFilterResult(visible, shouldStop = true)
        }

        val maxRetained = if (stopSequences.isEmpty()) {
            0
        } else {
            minOf(pending.length, (stopSequences.maxOfOrNull { it.length } ?: 1) - 1)
        }
        val retainedSuffixLength = (maxRetained downTo 1).firstOrNull { length ->
            val suffix = pending.substring(pending.length - length)
            stopSequences.any { it.startsWith(suffix) }
        } ?: 0
        var emitLength = pending.length - retainedSuffixLength

        // When no stop-sequence prefix is holding the tail, keep split UTF-16 surrogates
        // and trailing Thai consonant+combining-mark clusters intact across chunks.
        if (retainedSuffixLength == 0 && emitLength > 0) {
            emitLength = adjustBoundaryForUtf8AndThaiCluster(pending, emitLength)
        }

        val visible = pending.substring(0, emitLength)
        if (emitLength > 0) {
            pending.delete(0, emitLength)
            recordEmitted(visible)
        }
        return LocalStopFilterResult(visible, shouldStop = false)
    }

    fun finish(): String {
        if (stopped) return ""
        return pending.toString().also {
            recordEmitted(it)
            pending.clear()
        }
    }

    private fun recordEmitted(text: String) {
        if (text.isEmpty()) return
        historyTail.append(text)
        if (historyTail.length > MAX_HISTORY_TAIL_CHARS) {
            historyTail.delete(0, historyTail.length - MAX_HISTORY_TAIL_CHARS)
        }
    }

    companion object {
        private const val MAX_HISTORY_TAIL_CHARS = 80
        private val THAI_DIACRITIC_STACK_REGEX = Regex("""[\u0E31\u0E34-\u0E3A\u0E47-\u0E4E]{3,}""")
        private val THAI_CONSONANT_MARK_LOOP_REGEX = Regex("""([\u0E01-\u0E2E])[\u0E31\u0E34-\u0E3A\u0E47-\u0E4E]+(?:\1[\u0E31\u0E34-\u0E3A\u0E47-\u0E4E]+){3,}""")
        private val SHORT_REPETITION_REGEX = Regex("""([^\d\-_=*.\r\n]{1,4})\1{5,}""")

        internal fun findLoopStartIndex(text: CharSequence): Int? {
            if (text.isEmpty()) return null
            val candidates = mutableListOf<Int>()
            THAI_DIACRITIC_STACK_REGEX.find(text)?.let { candidates += it.range.first }
            THAI_CONSONANT_MARK_LOOP_REGEX.find(text)?.let { candidates += it.range.first }
            SHORT_REPETITION_REGEX.findAll(text).firstOrNull { !it.value.isBlank() }?.let {
                candidates += it.range.first
            }
            return candidates.minOrNull()
        }

        private fun isThaiCombiningMark(c: Char): Boolean {
            val code = c.code
            return code == 0x0E31 || code in 0x0E34..0x0E3A || code in 0x0E47..0x0E4E
        }

        private fun isThaiBaseConsonant(c: Char): Boolean = c.code in 0x0E01..0x0E2E

        private fun adjustBoundaryForUtf8AndThaiCluster(buffer: CharSequence, initialEmitLength: Int): Int {
            var pos = initialEmitLength
            if (pos <= 0) return 0
            if (buffer[pos - 1].isHighSurrogate()) {
                return pos - 1
            }
            if (isThaiCombiningMark(buffer[pos - 1]) || isThaiBaseConsonant(buffer[pos - 1])) {
                var walk = pos - 1
                while (walk > 0 && isThaiCombiningMark(buffer[walk])) {
                    walk--
                }
                if (isThaiBaseConsonant(buffer[walk])) {
                    pos = walk
                }
            }
            return pos
        }
    }
}
