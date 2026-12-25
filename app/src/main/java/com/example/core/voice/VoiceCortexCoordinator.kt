package com.example.core.voice

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import com.example.core.ai.RouterStreamEvent
import com.example.core.permissions.PermissionHelper
import com.example.core.tools.ToolExecutionEvent
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.SovereignPreferences
import com.example.data.repository.AthensRepository
import com.example.ui.components.MarkdownSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.sqrt

enum class VoicePhase {
    IDLE,
    LISTENING,
    THINKING,
    RETRYING_CLOUD,
    SPEAKING,
    ERROR
}

data class VoiceCortexState(
    val phase: VoicePhase = VoicePhase.IDLE,
    val partialTranscript: String = "",
    val lastTranscript: String = "",
    val activeReplyPreview: String = "",
    val activeToolName: String? = null,
    val statusDetail: String = "Standby",
    val rmsNormalized: Float = 0f,
    val isServiceRunning: Boolean = false,
    val isHudVisible: Boolean = false,
    val isHudExpanded: Boolean = false,
    val ttsReady: Boolean = false,
    val errorMessage: String? = null
)

class VoiceCortexCoordinator(
    private val context: Context,
    private val preferences: SovereignPreferences,
    private val repository: AthensRepository,
    private val auditLogDao: AuditLogDao
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scopeExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.w(TAG, "VoiceCortex background coroutine error", throwable)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + scopeExceptionHandler)

    private val _state = MutableStateFlow(VoiceCortexState())
    val state: StateFlow<VoiceCortexState> = _state.asStateFlow()

    private var speechRecognizer: SpeechRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    private var activeTurnJob: Job? = null
    private var vadMonitorJob: Job? = null

    private val pendingUtterances = ConcurrentHashMap.newKeySet<String>()
    private var streamCompletedForActiveTurn = false
    private var manualStopRequested = false

    @Volatile
    private var lastAppliedSpeechRate = 1.05f

    @Volatile
    private var lastAppliedPitch = 0.95f

    @Volatile
    private var lockedTtsLocale: Locale = Locale.forLanguageTag("th-TH")

    @Volatile
    private var lockedTtsVoice: Voice? = null

    @Volatile
    private var lastLockedLanguageTag: String = ""

    init {
        initTextToSpeech()
    }

    private fun initTextToSpeech(forceDefaultEngine: Boolean = false) {
        runCatching {
            mainHandler.post {
                val useGoogleEngine = !forceDefaultEngine && isPackageInstalled(GOOGLE_TTS_ENGINE)
                val listener = TextToSpeech.OnInitListener { status ->
                    val tts = textToSpeech
                    if (status != TextToSpeech.SUCCESS || tts == null) {
                        if (!forceDefaultEngine && useGoogleEngine) {
                            runCatching { tts?.shutdown() }
                            textToSpeech = null
                            initTextToSpeech(forceDefaultEngine = true)
                            return@OnInitListener
                        }
                        _state.update { it.copy(ttsReady = false) }
                        return@OnInitListener
                    }

                    tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            // Keep SPEAKING state active
                        }

                        override fun onDone(utteranceId: String?) {
                            if (utteranceId != null) {
                                pendingUtterances.remove(utteranceId)
                            }
                            evaluateSpeechDrain()
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            if (utteranceId != null) {
                                pendingUtterances.remove(utteranceId)
                            }
                            evaluateSpeechDrain()
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            if (utteranceId != null) {
                                pendingUtterances.remove(utteranceId)
                            }
                            evaluateSpeechDrain()
                        }
                    })

                    scope.launch {
                        val langTag = runCatching { preferences.currentSettings().voiceLanguageTag }
                            .getOrDefault("th-TH")
                        mainHandler.post {
                            applyLockedTtsVoice(tts, langTag)
                            _state.update { it.copy(ttsReady = true) }
                        }
                    }
                }

                textToSpeech = if (useGoogleEngine) {
                    TextToSpeech(context.applicationContext, listener, GOOGLE_TTS_ENGINE)
                } else {
                    TextToSpeech(context.applicationContext, listener)
                }
            }
        }.onFailure {
            Log.w(TAG, "TTS initialization skipped or failed", it)
        }
    }

    private fun isPackageInstalled(packageName: String): Boolean {
        return runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(packageName, 0)
            true
        }.getOrDefault(false)
    }

    private fun applyLockedTtsVoice(tts: TextToSpeech, languageTag: String) {
        val targetLocale = resolvePreferredLocale(languageTag)
        runCatching {
            tts.language = targetLocale
            val availableVoices = runCatching { tts.voices }.getOrNull()
            val defaultVoice = runCatching { tts.defaultVoice }.getOrNull()
            val chosen = selectConsistentVoice(
                voices = availableVoices,
                defaultVoice = defaultVoice,
                targetLocale = targetLocale
            )
            lockedTtsLocale = chosen?.locale ?: targetLocale
            lockedTtsVoice = chosen
            if (chosen != null) {
                tts.voice = chosen
            } else {
                tts.language = lockedTtsLocale
            }
            lastLockedLanguageTag = languageTag
        }.onFailure { err ->
            Log.w(TAG, "Unable to lock specific TTS voice; keeping default locale", err)
            lockedTtsLocale = targetLocale
            lockedTtsVoice = null
            lastLockedLanguageTag = languageTag
        }
    }

    fun setServiceRunning(running: Boolean) {
        _state.update { it.copy(isServiceRunning = running) }
    }

    fun setHudVisible(visible: Boolean) {
        _state.update { it.copy(isHudVisible = visible) }
    }

    fun setHudExpanded(expanded: Boolean) {
        _state.update { it.copy(isHudExpanded = expanded) }
    }

    fun toggleVoiceInput() {
        val currentPhase = _state.value.phase
        when (currentPhase) {
            VoicePhase.LISTENING -> stopListeningOnly()
            VoicePhase.SPEAKING,
            VoicePhase.THINKING,
            VoicePhase.RETRYING_CLOUD -> bargeInAndListen()
            VoicePhase.IDLE,
            VoicePhase.ERROR -> startListening()
        }
    }

    fun bargeInAndListen() {
        manualStopRequested = false
        stopVadMonitor()
        stopSpeakingInternal()
        activeTurnJob?.cancel()
        activeTurnJob = null
        scope.launch {
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "VOICE",
                    actionName = "barge_in",
                    inputPayload = "User interrupted ATHENS mid-turn",
                    outputPayload = "Stopped active speech/stream and reopened microphone",
                    success = true,
                    durationMs = 1L
                )
            )
        }
        startListening()
    }

    internal fun shutdownForTests() {
        stopAllVoiceActivity()
        scope.cancel()
        mainHandler.post {
            runCatching { textToSpeech?.stop() }
            runCatching { textToSpeech?.shutdown() }
            textToSpeech = null
        }
    }

    fun stopAllVoiceActivity() {
        manualStopRequested = true
        stopVadMonitor()
        stopSpeakingInternal()
        activeTurnJob?.cancel()
        activeTurnJob = null
        mainHandler.post {
            destroyRecognizer()
            _state.update {
                it.copy(
                    phase = VoicePhase.IDLE,
                    partialTranscript = "",
                    activeToolName = null,
                    statusDetail = "Standby",
                    rmsNormalized = 0f,
                    errorMessage = null
                )
            }
        }
    }

    fun stopSpeakingOnly() {
        stopVadMonitor()
        stopSpeakingInternal()
        if (_state.value.phase == VoicePhase.SPEAKING) {
            _state.update {
                it.copy(phase = VoicePhase.IDLE, statusDetail = "Standby", rmsNormalized = 0f)
            }
        }
    }

    fun speakAnnouncement(rawText: String) {
        val clean = MarkdownSanitizer.stripForSpeech(rawText)
        if (clean.isBlank()) return
        scope.launch {
            val settings = runCatching { preferences.currentSettings() }.getOrNull()
            if (settings != null) {
                lastAppliedSpeechRate = settings.ttsSpeechRate
                lastAppliedPitch = settings.ttsPitch
                if (!settings.voiceAutoSpeak) return@launch
                if (settings.voiceLanguageTag != lastLockedLanguageTag) {
                    textToSpeech?.let { tts ->
                        mainHandler.post { applyLockedTtsVoice(tts, settings.voiceLanguageTag) }
                    }
                }
            }
            streamCompletedForActiveTurn = true
            _state.update {
                it.copy(
                    phase = VoicePhase.SPEAKING,
                    activeReplyPreview = MarkdownSanitizer.stripForDisplay(rawText),
                    statusDetail = "กำลังรายงานผล Protocol..."
                )
            }
            val segments = extractSpeakableSegments(StringBuilder(clean), flushAll = true)
            if (segments.isEmpty()) {
                enqueueSpeechSegment(clean)
            } else {
                segments.forEach { enqueueSpeechSegment(it) }
            }
        }
    }

    private fun stopListeningOnly() {
        manualStopRequested = true
        mainHandler.post {
            runCatching { speechRecognizer?.stopListening() }
            destroyRecognizer()
            _state.update {
                it.copy(
                    phase = VoicePhase.IDLE,
                    rmsNormalized = 0f,
                    statusDetail = "Standby"
                )
            }
        }
    }

    fun startListening() {
        if (!PermissionHelper.hasRecordAudioPermission(context)) {
            _state.update {
                it.copy(
                    phase = VoicePhase.ERROR,
                    errorMessage = "ยังไม่ได้รับสิทธิ์ไมโครโฟนครับนายท่าน กรุณาอนุญาต RECORD_AUDIO ก่อนใช้งาน Voice Cortex",
                    statusDetail = "Mic permission required"
                )
            }
            return
        }

        manualStopRequested = false
        stopVadMonitor()
        stopSpeakingInternal()

        scope.launch {
            val settings = preferences.currentSettings()
            mainHandler.post {
                if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                    _state.update {
                        it.copy(
                            phase = VoicePhase.ERROR,
                            errorMessage = "อุปกรณ์นี้ไม่พบระบบ Speech Recognition ครับนายท่าน",
                            statusDetail = "STT unavailable"
                        )
                    }
                    return@post
                }

                destroyRecognizer()
                val recognizer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }
                        .getOrNull() ?: SpeechRecognizer.createSpeechRecognizer(context)
                } else {
                    SpeechRecognizer.createSpeechRecognizer(context)
                }
                speechRecognizer = recognizer

                recognizer.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        _state.update {
                            it.copy(
                                phase = VoicePhase.LISTENING,
                                partialTranscript = "",
                                statusDetail = "กำลังฟังคำสั่งครับนายท่าน...",
                                errorMessage = null
                            )
                        }
                    }

                    override fun onBeginningOfSpeech() {
                        _state.update { it.copy(statusDetail = "กำลังรับเสียง...") }
                    }

                    override fun onRmsChanged(rmsdB: Float) {
                        val norm = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                        _state.update { it.copy(rmsNormalized = norm) }
                    }

                    override fun onBufferReceived(buffer: ByteArray?) = Unit

                    override fun onEndOfSpeech() {
                        _state.update { it.copy(rmsNormalized = 0f, statusDetail = "กำลังถอดความ...") }
                    }

                    override fun onError(error: Int) {
                        destroyRecognizer()
                        val msg = mapSpeechError(error)
                        val isBenignSilence = error == SpeechRecognizer.ERROR_NO_MATCH ||
                            error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                        _state.update {
                            it.copy(
                                phase = if (isBenignSilence) VoicePhase.IDLE else VoicePhase.ERROR,
                                rmsNormalized = 0f,
                                statusDetail = if (isBenignSilence) "Standby" else "Voice Error",
                                errorMessage = if (isBenignSilence) null else msg
                            )
                        }
                    }

                    override fun onResults(results: Bundle?) {
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val transcript = matches?.firstOrNull()?.trim().orEmpty()
                        destroyRecognizer()
                        if (transcript.isBlank()) {
                            _state.update {
                                it.copy(
                                    phase = VoicePhase.IDLE,
                                    rmsNormalized = 0f,
                                    statusDetail = "Standby"
                                )
                            }
                        } else {
                            _state.update {
                                it.copy(
                                    lastTranscript = transcript,
                                    partialTranscript = transcript,
                                    rmsNormalized = 0f
                                )
                            }
                            dispatchVoicePrompt(transcript)
                        }
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        val partial = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            .orEmpty()
                        if (partial.isNotBlank()) {
                            _state.update { it.copy(partialTranscript = partial) }
                        }
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) = Unit
                })

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, settings.voiceLanguageTag)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, settings.voiceLanguageTag)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                }

                runCatching {
                    recognizer.startListening(intent)
                }.onFailure { err ->
                    destroyRecognizer()
                    _state.update {
                        it.copy(
                            phase = VoicePhase.ERROR,
                            errorMessage = err.localizedMessage ?: "ไม่สามารถเริ่มฟังเสียงได้",
                            statusDetail = "Mic start failed"
                        )
                    }
                }
            }
        }
    }

    fun dispatchVoicePrompt(transcript: String) {
        val cleanPrompt = transcript.trim()
        if (cleanPrompt.isEmpty()) return

        activeTurnJob?.cancel()
        streamCompletedForActiveTurn = false
        pendingUtterances.clear()

        activeTurnJob = scope.launch {
            val settings = preferences.currentSettings()
            lastAppliedSpeechRate = settings.ttsSpeechRate
            lastAppliedPitch = settings.ttsPitch
            if (settings.voiceLanguageTag != lastLockedLanguageTag) {
                textToSpeech?.let { tts ->
                    mainHandler.post { applyLockedTtsVoice(tts, settings.voiceLanguageTag) }
                }
            }

            _state.update {
                it.copy(
                    phase = VoicePhase.THINKING,
                    lastTranscript = cleanPrompt,
                    activeReplyPreview = "",
                    activeToolName = null,
                    statusDetail = "กำลังวิเคราะห์ผ่าน Gemini...",
                    errorMessage = null
                )
            }

            val toolsUsed = mutableListOf<ToolExecutionEvent>()
            val accumulatedText = StringBuilder()
            val speechBuffer = StringBuilder()
            var spokenAnything = false

            try {
                repository.sendUserMessageAndStream(cleanPrompt).collect { event ->
                    when (event) {
                        is RouterStreamEvent.RouteSelected -> {
                            _state.update {
                                it.copy(
                                    phase = VoicePhase.THINKING,
                                    statusDetail = event.reason
                                )
                            }
                        }
                        is RouterStreamEvent.StatusPhase -> {
                            _state.update {
                                it.copy(
                                    phase = VoicePhase.THINKING,
                                    statusDetail = event.message
                                )
                            }
                        }
                        is RouterStreamEvent.Retrying -> {
                            _state.update {
                                it.copy(
                                    phase = VoicePhase.RETRYING_CLOUD,
                                    statusDetail = event.message
                                )
                            }
                        }
                        is RouterStreamEvent.ToolExecuted -> {
                            toolsUsed.add(event.event)
                            _state.update {
                                it.copy(
                                    phase = VoicePhase.THINKING,
                                    activeToolName = event.event.toolName,
                                    statusDetail = "รัน Tool: ${event.event.toolName}"
                                )
                            }
                        }
                        is RouterStreamEvent.TextDelta -> {
                            accumulatedText.append(event.chunk)
                            val cleanPreview = MarkdownSanitizer.stripForDisplay(accumulatedText.toString())
                            _state.update {
                                it.copy(
                                    phase = if (settings.voiceAutoSpeak) VoicePhase.SPEAKING else VoicePhase.THINKING,
                                    activeReplyPreview = cleanPreview,
                                    activeToolName = null,
                                    statusDetail = if (settings.voiceAutoSpeak) "กำลังพูดตอบกลับ..." else "กำลังสร้างคำตอบ..."
                                )
                            }

                            if (settings.voiceAutoSpeak) {
                                speechBuffer.append(event.chunk)
                                val flushReady = extractSpeakableSegments(speechBuffer, flushAll = false)
                                if (flushReady.isNotEmpty()) {
                                    if (!spokenAnything && settings.handsFreeBargeIn) {
                                        startVadBargeInMonitor()
                                    }
                                    spokenAnything = true
                                    flushReady.forEach { enqueueSpeechSegment(it) }
                                }
                            }
                        }
                        is RouterStreamEvent.Completed -> {
                            val summaryJson = if (event.toolsUsed.isEmpty()) {
                                ""
                            } else {
                                Json.encodeToString(event.toolsUsed.map { "${it.toolName} (${it.durationMs}ms)" })
                            }
                            repository.persistModelResponse(
                                content = event.fullText,
                                engineSource = event.engine.name,
                                toolCallsJson = summaryJson,
                                latencyMs = event.latencyMs
                            )
                            auditLogDao.insertLog(
                                AuditLogEntity(
                                    category = "VOICE",
                                    actionName = "voice_turn",
                                    inputPayload = cleanPrompt.take(200),
                                    outputPayload = event.fullText.take(300),
                                    success = true,
                                    durationMs = event.latencyMs
                                )
                            )

                            _state.update {
                                it.copy(
                                    activeReplyPreview = MarkdownSanitizer.stripForDisplay(event.fullText),
                                    activeToolName = null
                                )
                            }

                            streamCompletedForActiveTurn = true
                            if (settings.voiceAutoSpeak) {
                                if (speechBuffer.isBlank() && !spokenAnything) {
                                    speechBuffer.append(event.fullText)
                                }
                                val remaining = extractSpeakableSegments(speechBuffer, flushAll = true)
                                if (remaining.isNotEmpty()) {
                                    if (!spokenAnything && settings.handsFreeBargeIn) {
                                        startVadBargeInMonitor()
                                    }
                                    spokenAnything = true
                                    remaining.forEach { enqueueSpeechSegment(it) }
                                }
                            }

                            if (!settings.voiceAutoSpeak || pendingUtterances.isEmpty()) {
                                evaluateSpeechDrain()
                            }
                        }
                        is RouterStreamEvent.Failed -> {
                            stopVadMonitor()
                            _state.update {
                                it.copy(
                                    phase = VoicePhase.ERROR,
                                    errorMessage = event.errorMessage,
                                    statusDetail = "Voice request failed"
                                )
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                stopVadMonitor()
                _state.update {
                    it.copy(
                        phase = VoicePhase.ERROR,
                        errorMessage = e.localizedMessage ?: "เกิดข้อผิดพลาดในการสั่งงานด้วยเสียง",
                        statusDetail = "Error"
                    )
                }
            }
        }
    }

    private fun extractSpeakableSegments(buffer: StringBuilder, flushAll: Boolean): List<String> {
        val segments = mutableListOf<String>()
        while (true) {
            val text = buffer.toString()
            if (text.isBlank()) {
                buffer.clear()
                break
            }

            val splitIndex = findClauseSplitIndex(text)
            if (splitIndex != -1) {
                val rawChunk = text.substring(0, splitIndex + 1)
                buffer.delete(0, splitIndex + 1)
                val clean = MarkdownSanitizer.stripForSpeech(rawChunk)
                if (clean.isNotBlank()) segments.add(clean)
            } else if (flushAll) {
                val clean = MarkdownSanitizer.stripForSpeech(text)
                buffer.clear()
                if (clean.isNotBlank()) segments.add(clean)
                break
            } else if (text.length >= 130) {
                val lastSpace = text.lastIndexOf(' ')
                if (lastSpace > 40) {
                    val rawChunk = text.substring(0, lastSpace)
                    buffer.delete(0, lastSpace + 1)
                    val clean = MarkdownSanitizer.stripForSpeech(rawChunk)
                    if (clean.isNotBlank()) segments.add(clean)
                } else {
                    break
                }
            } else {
                break
            }
        }
        return segments
    }

    private fun findClauseSplitIndex(text: String): Int {
        for (i in text.indices) {
            val c = text[i]
            if (c == '\n' || c == '!' || c == '?' || c == '。') {
                return i
            }
            if (c == '.' && (i == text.lastIndex || text[i + 1].isWhitespace())) {
                // Avoid splitting decimal numbers like 3.8 or 38.5
                val prevIsDigit = i > 0 && text[i - 1].isDigit()
                val nextIsDigit = i < text.lastIndex && text[i + 1].isDigit()
                if (!(prevIsDigit && nextIsDigit)) {
                    return i
                }
            }
        }
        return -1
    }

    private fun enqueueSpeechSegment(cleanText: String) {
        // Chokepoint กลางทาง: ทุกข้อความที่จะเข้า TTS ต้องผ่าน sanitizer ก่อนเสมอ
        val sanitized = MarkdownSanitizer.stripForSpeech(cleanText)
        if (sanitized.isBlank()) return

        val tts = textToSpeech
        if (tts == null || !_state.value.ttsReady) return

        val utteranceId = UUID.randomUUID().toString()
        pendingUtterances.add(utteranceId)

        mainHandler.post {
            runCatching {
                val pinnedVoice = lockedTtsVoice
                if (pinnedVoice != null) {
                    if (tts.voice?.name != pinnedVoice.name) {
                        tts.voice = pinnedVoice
                    }
                } else {
                    tts.language = lockedTtsLocale
                }
                tts.setSpeechRate(lastAppliedSpeechRate)
                tts.setPitch(lastAppliedPitch)
                tts.speak(sanitized, TextToSpeech.QUEUE_ADD, null, utteranceId)
            }.onFailure {
                pendingUtterances.remove(utteranceId)
                evaluateSpeechDrain()
            }
        }
    }

    private fun evaluateSpeechDrain() {
        if (!streamCompletedForActiveTurn || pendingUtterances.isNotEmpty()) return
        stopVadMonitor()
        scope.launch {
            val settings = preferences.currentSettings()
            if (settings.handsFreeBargeIn && !manualStopRequested && _state.value.isServiceRunning) {
                delay(350L)
                if (!manualStopRequested && _state.value.phase != VoicePhase.LISTENING) {
                    startListening()
                }
            } else {
                _state.update {
                    if (it.phase == VoicePhase.SPEAKING || it.phase == VoicePhase.THINKING) {
                        it.copy(phase = VoicePhase.IDLE, statusDetail = "Standby", rmsNormalized = 0f)
                    } else {
                        it
                    }
                }
            }
        }
    }

    private fun startVadBargeInMonitor() {
        if (!PermissionHelper.hasRecordAudioPermission(context)) return
        if (vadMonitorJob?.isActive == true) return

        vadMonitorJob = scope.launch(Dispatchers.IO) {
            delay(450L)
            val sampleRate = 16_000
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(2048)

            var audioRecord: AudioRecord? = null
            try {
                val recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf
                )
                audioRecord = recorder
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    return@launch
                }
                recorder.startRecording()
                val buffer = ShortArray(minBuf / 2)
                var consecutiveLoudFrames = 0

                while (isActive && _state.value.phase == VoicePhase.SPEAKING) {
                    val read = recorder.read(buffer, 0, buffer.size)
                    if (read > 0) {
                        var sumSq = 0.0
                        for (i in 0 until read) {
                            val s = buffer[i].toDouble()
                            sumSq += s * s
                        }
                        val rms = sqrt(sumSq / read)
                        if (rms > VAD_BARGE_IN_THRESHOLD) {
                            consecutiveLoudFrames++
                            if (consecutiveLoudFrames >= 3) {
                                recorder.stop()
                                recorder.release()
                                audioRecord = null
                                mainHandler.post { bargeInAndListen() }
                                break
                            }
                        } else {
                            consecutiveLoudFrames = 0
                        }
                    }
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "VAD Barge-in denied audio permission", e)
            } catch (e: Exception) {
                Log.w(TAG, "VAD Barge-in monitor exited: ${e.message}")
            } finally {
                runCatching {
                    audioRecord?.stop()
                    audioRecord?.release()
                }
            }
        }
    }

    private fun stopVadMonitor() {
        vadMonitorJob?.cancel()
        vadMonitorJob = null
    }

    private fun stopSpeakingInternal() {
        pendingUtterances.clear()
        streamCompletedForActiveTurn = false
        mainHandler.post {
            runCatching { textToSpeech?.stop() }
        }
    }

    private fun destroyRecognizer() {
        runCatching {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        }
        speechRecognizer = null
    }

    private fun mapSpeechError(errorCode: Int): String {
        return when (errorCode) {
            SpeechRecognizer.ERROR_AUDIO -> "เกิดข้อผิดพลาดในการบันทึกเสียง"
            SpeechRecognizer.ERROR_CLIENT -> "ยกเลิกการรับฟังเสียง"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "ไม่มีสิทธิ์ใช้งานไมโครโฟน"
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "เครือข่ายขัดข้องระหว่างรู้จำเสียง"
            SpeechRecognizer.ERROR_NO_MATCH -> "ไม่ได้ยินคำสั่งที่ชัดเจนครับนายท่าน"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "ระบบรู้จำเสียงกำลังทำงานอยู่ กรุณาลองใหม่"
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "หมดเวลารอรับคำสั่งเสียง"
            else -> "SpeechRecognizer Error ($errorCode)"
        }
    }

    companion object {
        private const val TAG = "VoiceCortexCoordinator"
        private const val VAD_BARGE_IN_THRESHOLD = 2600.0
        const val GOOGLE_TTS_ENGINE = "com.google.android.tts"

        internal fun resolvePreferredLocale(languageTag: String): Locale {
            return if (languageTag.startsWith("en", ignoreCase = true)) {
                Locale.UK
            } else {
                Locale.forLanguageTag("th-TH")
            }
        }

        internal fun selectConsistentVoice(
            voices: Set<Voice>?,
            defaultVoice: Voice?,
            targetLocale: Locale
        ): Voice? {
            if (voices.isNullOrEmpty()) {
                return defaultVoice?.takeIf {
                    it.locale?.language.equals(targetLocale.language, ignoreCase = true)
                }
            }

            val langMatches = voices.filter {
                it.locale?.language.equals(targetLocale.language, ignoreCase = true)
            }
            if (langMatches.isEmpty()) return defaultVoice

            if (defaultVoice != null &&
                defaultVoice.locale?.language.equals(targetLocale.language, ignoreCase = true) &&
                !defaultVoice.isNetworkConnectionRequired
            ) {
                return defaultVoice
            }

            val preferredVoiceHints = if (targetLocale.language.equals("en", ignoreCase = true)) {
                listOf("en-gb-x-gbd", "en-gb-x-rjs", "en-gb-x-gbb", "en-gb-x-gba")
            } else {
                listOf("th-th-x-mol", "th-th-x-")
            }

            return langMatches.sortedWith(
                compareByDescending<Voice> { it.locale?.country.equals(targetLocale.country, ignoreCase = true) }
                    .thenByDescending { !it.isNetworkConnectionRequired }
                    .thenBy { voice ->
                        val lowerName = voice.name.lowercase(Locale.US)
                        val hintIndex = preferredVoiceHints.indexOfFirst { lowerName.contains(it) }
                        if (hintIndex >= 0) hintIndex else Int.MAX_VALUE
                    }
                    .thenBy { it.name }
            ).firstOrNull()
        }
    }
}
