package com.example.core.studio

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Base64
import com.example.core.ai.CloudChatMessage
import com.example.core.ai.CloudChatRequest
import com.example.core.ai.CloudProviderPreset
import com.example.core.ai.CloudRoutingPriority
import com.example.core.ai.UniversalCloudRestClient
import com.example.core.ai.CloudStreamEvent
import com.example.core.ai.GeminiRestClient
import com.example.core.bridge.SshExecutionResult
import com.example.core.bridge.TermuxSshBridge
import com.example.core.vision.VisualContextAttachment
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.BritishWitLevel
import com.example.data.local.SovereignPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.UUID
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.Locale
import kotlin.math.max

data class StudioIncomingCapture(
    val sourceType: String, // "CAMERA", "SCREEN", "GALLERY"
    val imageBase64: String,
    val mimeType: String = "image/jpeg",
    val prompt: String = "",
    val capturedAtMs: Long = System.currentTimeMillis()
)

object StudioCaptureBus {
    private val _pendingCapture = MutableStateFlow<StudioIncomingCapture?>(null)
    val pendingCapture: StateFlow<StudioIncomingCapture?> = _pendingCapture.asStateFlow()

    fun emitCapture(capture: StudioIncomingCapture): Boolean {
        _pendingCapture.value = capture
        return true
    }

    fun consumeCapture(expectedCapturedAtMs: Long? = null): StudioIncomingCapture? {
        val current = _pendingCapture.value ?: return null
        if (expectedCapturedAtMs != null && current.capturedAtMs != expectedCapturedAtMs) {
            return null
        }
        return if (_pendingCapture.compareAndSet(current, null)) current else null
    }

    fun clear() {
        _pendingCapture.value = null
    }
}

data class StudioProjectSnapshot(
    val projectId: String,
    val htmlCode: String,
    val versionHistory: List<String>,
    val versionNumber: Int,
    val savedFile: File
) {
    val canUndo: Boolean get() = versionHistory.isNotEmpty()
}

sealed interface StudioProjectLoadResult {
    data class Loaded(val snapshot: StudioProjectSnapshot) : StudioProjectLoadResult
    data object NotFound : StudioProjectLoadResult
    data class LoadFailed(val errorMessage: String, val cause: Throwable? = null) : StudioProjectLoadResult
}

class StudioProjectLoadGate(
    private val loader: suspend () -> StudioProjectLoadResult
) {
    private val mutex = Mutex()
    private var completedResult: StudioProjectLoadResult? = null

    suspend fun ensureLoaded(): StudioProjectLoadResult = mutex.withLock {
        completedResult?.let { return@withLock it }
        val result = loader()
        if (result !is StudioProjectLoadResult.LoadFailed) completedResult = result
        result
    }
}

data class StudioGenerationResult(
    val success: Boolean,
    val project: StudioProjectSnapshot? = null,
    val durationMs: Long = 0L,
    val errorMessage: String = ""
)

data class StudioGenerationRequest(
    val apiKey: String,
    val modelId: String,
    val userPrompt: String,
    val systemPrompt: String,
    val visualAttachment: VisualContextAttachment?
)

private fun replaceFileWithNio(tempFile: File, targetFile: File) {
    val tempPath = tempFile.toPath()
    val targetPath = targetFile.toPath()
    try {
        Files.move(tempPath, targetPath, ATOMIC_MOVE, REPLACE_EXISTING)
    } catch (unsupported: AtomicMoveNotSupportedException) {
        val parent = targetFile.parentFile
            ?: throw IOException("ไม่พบ parent directory สำหรับแทนที่ไฟล์")
        val backupFile = if (targetFile.exists()) {
            Files.createTempFile(parent.toPath(), "index-backup-", ".tmp").toFile()
        } else {
            null
        }
        var keepBackupForRecovery = false
        try {
            if (backupFile != null) {
                Files.copy(targetPath, backupFile.toPath(), REPLACE_EXISTING)
            }
            try {
                Files.move(tempPath, targetPath, REPLACE_EXISTING)
            } catch (moveFailure: Exception) {
                if (backupFile != null) {
                    try {
                        Files.move(backupFile.toPath(), targetPath, REPLACE_EXISTING)
                    } catch (restoreFailure: Exception) {
                        keepBackupForRecovery = true
                        moveFailure.addSuppressed(restoreFailure)
                    }
                }
                throw moveFailure
            }
        } finally {
            if (backupFile != null && !keepBackupForRecovery && backupFile.exists()) {
                Files.deleteIfExists(backupFile.toPath())
            }
        }
    }
}

class StudioWebGenerator(
    private val storageRootDir: File,
    private val preferences: SovereignPreferences? = null,
    private val geminiRestClient: GeminiRestClient? = null,
    private val termuxSshBridge: TermuxSshBridge? = null,
    private val auditLogDao: AuditLogDao? = null,
    private val multimodalExecutor: (suspend (StudioGenerationRequest) -> String)? = null,
    private val universalCloudRestClient: UniversalCloudRestClient? = UniversalCloudRestClient()
) {
    constructor(
        context: Context,
        preferences: SovereignPreferences,
        geminiRestClient: GeminiRestClient,
        termuxSshBridge: TermuxSshBridge,
        auditLogDao: AuditLogDao
    ) : this(
        storageRootDir = File(context.filesDir, STUDIO_DIR_NAME),
        preferences = preferences,
        geminiRestClient = geminiRestClient,
        termuxSshBridge = termuxSshBridge,
        auditLogDao = auditLogDao
    )

    suspend fun generateFromVisionOrPrompt(
        projectId: String = DEFAULT_PROJECT_ID,
        userPrompt: String = "",
        visualAttachment: VisualContextAttachment? = null,
        existingHistory: List<String> = emptyList(),
        previousHtml: String = "",
        onStatusStep: (String) -> Unit = {}
    ): StudioGenerationResult = withContext(Dispatchers.IO) {
        val start = SystemClock.elapsedRealtime()
        val safeId = sanitizeProjectId(projectId)
        try {
            val resolvedKey = resolveApiKey()
            val resolvedModel = resolveModelId()
            if (multimodalExecutor == null && resolvedKey.isBlank() && !hasConfiguredUniversalProvider()) {
                return@withContext StudioGenerationResult(
                    success = false,
                    errorMessage = "ไม่พบ Gemini API Key ครับนายท่าน กรุณาตั้งค่า API Key ก่อนใช้งาน ATHENS Studio"
                )
            }

            if (visualAttachment != null) {
                onStatusStep("กำลังวิเคราะห์ภาพ...")
            } else {
                onStatusStep("กำลังออกแบบโครงสร้างเว็บ...")
            }

            val cleanInstruction = userPrompt.trim().ifBlank {
                if (visualAttachment != null) {
                    "แปลงภาพนี้ให้เป็นหน้าเว็บ HTML5 ที่ใช้งานและโต้ตอบได้จริง สวยงาม คมชัด และรองรับจอมือถือเต็มรูปแบบ"
                } else {
                    "สร้างหน้าเว็บ Dashboard ส่วนตัวสุดหรูสไตล์ Obsidian Gold ที่โต้ตอบได้จริง"
                }
            }

            val composedPrompt = buildString {
                appendLine("TASK: Create a complete, production-quality, single-file HTML5 web application.")
                if (visualAttachment != null) {
                    appendLine("SOURCE: Reconstruct and elevate the attached screenshot/sketch into a fully functional, interactive mobile-responsive live web app.")
                }
                appendLine("USER REQUEST: $cleanInstruction")
                appendLine()
                appendLine("MANDATORY OUTPUT RULES:")
                appendLine("1. Return ONLY a single complete HTML5 document starting with <!DOCTYPE html> inside ```html ... ```.")
                appendLine("2. All CSS must be inline inside <style> and all JavaScript must be inline Vanilla JS inside <script>.")
                appendLine("3. ZERO external CDN links, external fonts, or broken remote image URLs. Use inline SVG/Canvas/CSS.")
                appendLine("4. Every button, tab, form, toggle, and interactive element MUST actually work with real JavaScript state.")
                appendLine("5. Responsive mobile viewport (<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">).")
            }

            onStatusStep("กำลังสร้างเว็บ...")
            val rawResponse = executeMultimodal(
                StudioGenerationRequest(
                    apiKey = resolvedKey,
                    modelId = resolvedModel,
                    userPrompt = composedPrompt,
                    systemPrompt = STUDIO_SYSTEM_PROMPT,
                    visualAttachment = visualAttachment
                )
            )
            val cleanHtml = extractCleanHtml(rawResponse)
            if (cleanHtml.isBlank()) {
                return@withContext StudioGenerationResult(
                    success = false,
                    durationMs = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L),
                    errorMessage = "ไม่สามารถสกัดโค้ด HTML จากผลลัพธ์ได้ครับนายท่าน"
                )
            }

            val nextHistory = if (previousHtml.isNotBlank()) {
                (existingHistory + previousHtml).takeLast(MAX_HISTORY_DEPTH)
            } else {
                existingHistory
            }
            val saved = saveProjectVersion(
                projectId = safeId,
                htmlCode = cleanHtml,
                previousHistory = nextHistory
            )
            val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            recordAudit(
                actionName = "studio_generate",
                input = cleanInstruction.take(160),
                output = "Generated v${saved.versionNumber} (${cleanHtml.length} chars) -> ${saved.savedFile.name}",
                success = true,
                durationMs = duration
            )
            StudioGenerationResult(
                success = true,
                project = saved,
                durationMs = duration
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            val errMsg = t.localizedMessage ?: "สร้างหน้าเว็บไม่สำเร็จ"
            recordAudit(
                actionName = "studio_generate",
                input = userPrompt.take(160),
                output = errMsg,
                success = false,
                durationMs = duration
            )
            StudioGenerationResult(
                success = false,
                durationMs = duration,
                errorMessage = errMsg
            )
        }
    }

    suspend fun refineWebProject(
        projectId: String = DEFAULT_PROJECT_ID,
        currentHtml: String,
        refineInstruction: String,
        existingHistory: List<String> = emptyList(),
        visualAttachment: VisualContextAttachment? = null,
        onStatusStep: (String) -> Unit = {}
    ): StudioGenerationResult = withContext(Dispatchers.IO) {
        if (currentHtml.isBlank()) {
            return@withContext generateFromVisionOrPrompt(
                projectId = projectId,
                userPrompt = refineInstruction,
                visualAttachment = visualAttachment,
                existingHistory = existingHistory,
                onStatusStep = onStatusStep
            )
        }

        val start = SystemClock.elapsedRealtime()
        val safeId = sanitizeProjectId(projectId)
        try {
            val resolvedKey = resolveApiKey()
            val resolvedModel = resolveModelId()
            if (multimodalExecutor == null && resolvedKey.isBlank()) {
                return@withContext StudioGenerationResult(
                    success = false,
                    errorMessage = "ไม่พบ Gemini API Key ครับนายท่าน กรุณาตั้งค่า API Key ก่อนแก้ไขหน้าเว็บ"
                )
            }

            onStatusStep("กำลังปรับแก้หน้าเว็บ...")
            val prompt = buildString {
                appendLine("TASK: Iteratively refine the existing single-file HTML5 web app according to the owner's instruction.")
                appendLine("REFINE INSTRUCTION: ${refineInstruction.trim()}")
                appendLine()
                appendLine("RULES:")
                appendLine("- Preserve all existing working features unless explicitly asked to change or remove them.")
                appendLine("- Return the COMPLETE updated single-file HTML5 document inside ```html ... ``` (never partial diffs).")
                appendLine("- Keep 100% inline CSS + Vanilla JS with zero external CDN dependencies and full mobile responsiveness.")
                appendLine()
                appendLine("CURRENT HTML:")
                appendLine("```html")
                appendLine(currentHtml)
                appendLine("```")
            }

            val rawResponse = executeMultimodal(
                StudioGenerationRequest(
                    apiKey = resolvedKey,
                    modelId = resolvedModel,
                    userPrompt = prompt,
                    systemPrompt = STUDIO_SYSTEM_PROMPT,
                    visualAttachment = visualAttachment
                )
            )
            val updatedHtml = extractCleanHtml(rawResponse)
            if (updatedHtml.isBlank()) {
                return@withContext StudioGenerationResult(
                    success = false,
                    durationMs = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L),
                    errorMessage = "ไม่พบโค้ด HTML ที่สมบูรณ์จากการปรับแก้ครับนายท่าน"
                )
            }

            val nextHistory = (existingHistory + currentHtml).takeLast(MAX_HISTORY_DEPTH)
            val saved = saveProjectVersion(
                projectId = safeId,
                htmlCode = updatedHtml,
                previousHistory = nextHistory
            )
            val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            recordAudit(
                actionName = "studio_refine",
                input = refineInstruction.take(160),
                output = "Refined to v${saved.versionNumber} (${updatedHtml.length} chars)",
                success = true,
                durationMs = duration
            )
            StudioGenerationResult(
                success = true,
                project = saved,
                durationMs = duration
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            val errMsg = t.localizedMessage ?: "ปรับแก้หน้าเว็บไม่สำเร็จ"
            recordAudit(
                actionName = "studio_refine",
                input = refineInstruction.take(160),
                output = errMsg,
                success = false,
                durationMs = duration
            )
            StudioGenerationResult(
                success = false,
                durationMs = duration,
                errorMessage = errMsg
            )
        }
    }

    suspend fun saveProjectVersion(
        projectId: String = DEFAULT_PROJECT_ID,
        htmlCode: String,
        previousHistory: List<String> = emptyList()
    ): StudioProjectSnapshot = withContext(Dispatchers.IO) {
        val safeId = sanitizeProjectId(projectId)
        val cleanHtml = extractCleanHtml(htmlCode).ifBlank { htmlCode.trim() }
        require(cleanHtml.isNotBlank()) { "ไม่สามารถบันทึกโปรเจกต์ที่ไม่มี HTML ได้" }
        if (!storageRootDir.exists() && !storageRootDir.mkdirs()) {
            throw IOException("ไม่สามารถสร้าง Studio storage directory ได้")
        }
        if (!storageRootDir.isDirectory) throw IOException("Studio storage path ไม่ใช่ directory")

        val projectDir = File(storageRootDir, safeId)
        val stagingDir = File(storageRootDir, ".$safeId.tmp-${UUID.randomUUID()}")
        val backupDir = File(storageRootDir, ".$safeId.backup-${UUID.randomUUID()}")
        val trimmedHistory = previousHistory
            .map { old -> extractCleanHtml(old).ifBlank { old.trim() } }
            .filter { it.isNotBlank() }
            .takeLast(MAX_HISTORY_DEPTH)

        try {
            if (!stagingDir.mkdirs()) throw IOException("ไม่สามารถสร้าง staging directory สำหรับ Studio project ได้")
            File(stagingDir, INDEX_FILE_NAME).writeText(cleanHtml, StandardCharsets.UTF_8)
            val stagedHistory = File(stagingDir, HISTORY_DIR_NAME)
            if (!stagedHistory.mkdirs()) throw IOException("ไม่สามารถสร้าง Studio history staging directory ได้")
            trimmedHistory.forEachIndexed { idx, oldHtml ->
                val name = String.format(Locale.US, "v%03d.html", idx + 1)
                File(stagedHistory, name).writeText(oldHtml, StandardCharsets.UTF_8)
            }

            val hadPreviousProject = projectDir.exists()
            if (hadPreviousProject && !projectDir.renameTo(backupDir)) {
                throw IOException("ไม่สามารถสำรอง Studio project เดิมก่อนบันทึกได้")
            }
            if (!stagingDir.renameTo(projectDir)) {
                if (hadPreviousProject && !backupDir.renameTo(projectDir)) {
                    throw IOException("บันทึก Studio project ไม่สำเร็จและกู้คืนไฟล์เดิมไม่สำเร็จ")
                }
                throw IOException("ไม่สามารถยืนยันไฟล์ Studio project ชุดใหม่ได้")
            }
            if (hadPreviousProject) backupDir.deleteRecursively()
        } catch (t: Throwable) {
            stagingDir.deleteRecursively()
            if (!projectDir.exists() && backupDir.exists()) backupDir.renameTo(projectDir)
            throw t
        }

        StudioProjectSnapshot(
            projectId = safeId,
            htmlCode = cleanHtml,
            versionHistory = trimmedHistory,
            versionNumber = trimmedHistory.size + 1,
            savedFile = File(projectDir, INDEX_FILE_NAME)
        )
    }

    suspend fun loadProjectResult(
        projectId: String = DEFAULT_PROJECT_ID
    ): StudioProjectLoadResult = withContext(Dispatchers.IO) {
        try {
            val safeId = sanitizeProjectId(projectId)
            val projectDir = File(storageRootDir, safeId)
            val indexFile = File(projectDir, INDEX_FILE_NAME)
            if (!indexFile.exists()) return@withContext StudioProjectLoadResult.NotFound

            val rawHtml = indexFile.readText(StandardCharsets.UTF_8)
            val sanitizedHtml = extractCleanHtml(rawHtml)
            if (sanitizedHtml.isBlank()) {
                throw IOException("ไฟล์ Studio project มีอยู่แต่ไม่มี HTML ที่อ่านได้")
            }

            // Preserve legacy self-healing, writing only when sanitization changes the file.
            if (sanitizedHtml != rawHtml) {
                val temporaryFile = File.createTempFile("index-", ".tmp", projectDir)
                try {
                    temporaryFile.outputStream().use { output ->
                        output.write(sanitizedHtml.toByteArray(StandardCharsets.UTF_8))
                        output.fd.sync()
                    }
                    // Same-filesystem POSIX rename atomically replaces index.html.
                    // A failed rename leaves the original index.html intact.
                    replaceFileWithNio(temporaryFile, indexFile)
                } finally {
                    if (temporaryFile.exists()) temporaryFile.delete()
                }
            }

            // Preserve the established load-failure signal for an invalid history path,
            // while retaining legacy best-effort recovery for individual unreadable entries.
            val historyDir = File(projectDir, HISTORY_DIR_NAME)
            val history = if (!historyDir.exists()) {
                emptyList()
            } else {
                if (!historyDir.isDirectory) {
                    throw IOException("Studio history path ไม่ใช่ directory")
                }
                val historyFiles = historyDir.listFiles()
                    ?: throw IOException("ไม่สามารถอ่านรายการ Studio history files ได้")
                historyFiles
                    .filter { it.isFile && it.name.endsWith(".html") }
                    .sortedBy { it.name }
                    .mapNotNull { file ->
                        runCatching { file.readText(StandardCharsets.UTF_8) }.getOrNull()
                            ?.let { extractCleanHtml(it) }
                            ?.takeIf { it.isNotBlank() }
                    }
            }
            StudioProjectLoadResult.Loaded(
                StudioProjectSnapshot(safeId, sanitizedHtml, history, history.size + 1, indexFile)
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Exception) {
            StudioProjectLoadResult.LoadFailed(
                t.localizedMessage ?: "เกิดข้อผิดพลาดในการโหลด Studio project",
                t
            )
        }
    }

    suspend fun loadProject(projectId: String = DEFAULT_PROJECT_ID): StudioProjectSnapshot? =
        when (val result = loadProjectResult(projectId)) {
            is StudioProjectLoadResult.Loaded -> result.snapshot
            StudioProjectLoadResult.NotFound -> null
            is StudioProjectLoadResult.LoadFailed -> throw IOException(result.errorMessage, result.cause)
        }

    suspend fun undoVersion(projectId: String = DEFAULT_PROJECT_ID): StudioProjectSnapshot? =
        withContext(Dispatchers.IO) {
            val current = loadProject(projectId) ?: return@withContext null
            if (current.versionHistory.isEmpty()) return@withContext null
            val restoredHtml = current.versionHistory.last()
            val remainingHistory = current.versionHistory.dropLast(1)
            saveProjectVersion(
                projectId = current.projectId,
                htmlCode = restoredHtml,
                previousHistory = remainingHistory
            )
        }

    suspend fun syncProjectToTermux(
        projectId: String = DEFAULT_PROJECT_ID,
        htmlCode: String
    ): SshExecutionResult = withContext(Dispatchers.IO) {
        val bridge = termuxSshBridge
            ?: return@withContext SshExecutionResult(
                success = false,
                host = "",
                port = 0,
                username = "",
                command = "sync_studio",
                exitStatus = -1,
                stdout = "",
                stderr = "",
                durationMs = 1L,
                errorMessage = "ไม่พบ TermuxSshBridge ครับนายท่าน"
            )
        val safeId = sanitizeProjectId(projectId)
        val encoded = Base64.encodeToString(
            htmlCode.toByteArray(StandardCharsets.UTF_8),
            Base64.NO_WRAP
        )
        val remoteDir = "~/athens-studio/$safeId"
        val command = "mkdir -p $remoteDir && printf '%s' '$encoded' | base64 -d > $remoteDir/index.html && echo 'SYNCED:$remoteDir/index.html'"
        val result = bridge.executeCommand(command = command)
        recordAudit(
            actionName = "studio_sync_termux",
            input = remoteDir,
            output = if (result.success) result.stdout.ifBlank { "Synced $remoteDir/index.html" } else result.errorMessage,
            success = result.success,
            durationMs = result.durationMs
        )
        result
    }

    fun projectIndexFile(projectId: String = DEFAULT_PROJECT_ID): File {
        val safeId = sanitizeProjectId(projectId)
        return File(File(storageRootDir, safeId), INDEX_FILE_NAME)
    }

    private suspend fun hasConfiguredUniversalProvider(): Boolean {
        val settings = preferences?.currentSettings() ?: return false
        val candidates = listOf(settings.activeProvider, settings.secondaryFailoverProvider).filterNotNull()
        for (provider in candidates) {
            if (provider == CloudProviderPreset.CUSTOM_OPENAI) {
                val base = settings.customCloudBaseUrl
                if (base.startsWith("https://") || base.startsWith("http://")) return true
            } else if (preferences?.getCloudProviderApiKey(provider).orEmpty().isNotBlank()) return true
        }
        return false
    }

    private suspend fun executeMultimodal(request: StudioGenerationRequest): String {
        val custom = multimodalExecutor
        if (custom != null) {
            return custom(request)
        }
        val settings = preferences?.currentSettings()
        val cloudClient = universalCloudRestClient
        suspend fun tryUniversalHub(): String? {
            if (settings == null || cloudClient == null) return null
            val providers = buildList {
                add(settings.activeProvider)
                settings.secondaryFailoverProvider?.takeIf { it != settings.activeProvider }?.let(::add)
            }
            for (provider in providers) {
                val key = preferences?.getCloudProviderApiKey(provider).orEmpty()
                val base = if (provider == CloudProviderPreset.CUSTOM_OPENAI) settings.customCloudBaseUrl else provider.defaultBaseUrl
                if (provider.requiresApiKey && key.isBlank()) continue
                if (provider == CloudProviderPreset.CUSTOM_OPENAI && !base.startsWith("https://") && !base.startsWith("http://")) continue
                try {
                    return cloudClient.chat(CloudChatRequest(
                        provider = provider,
                        model = request.modelId.ifBlank { settings.primaryModel },
                        messages = listOf(CloudChatMessage("user", request.userPrompt)),
                        baseUrl = base,
                        apiKey = key,
                        systemPrompt = request.systemPrompt,
                        fallbackModel = settings.fastFallbackModel
                    )).text
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    continue
                }
            }
            return null
        }
        if (settings?.cloudRoutingPriority == CloudRoutingPriority.UNIVERSAL_HUB_FIRST && request.visualAttachment == null) {
            tryUniversalHub()?.let { return it }
        }
        val client = geminiRestClient
        if (client == null) {
            tryUniversalHub()?.let { return it }
            throw IllegalStateException("No configured Gemini or Universal Cloud client is available")
        }

        var completedText = ""
        val deltaBuilder = StringBuilder()
        try {
            client.streamConversation(
                apiKey = request.apiKey,
                modelId = request.modelId,
                witLevel = BritishWitLevel.CONCISE,
                history = emptyList(),
                userPrompt = request.userPrompt,
                automaticToolCalling = false,
                memoryContext = request.systemPrompt,
                visualAttachment = request.visualAttachment
            ).collect { event ->
                when (event) {
                    is CloudStreamEvent.TextDelta -> deltaBuilder.append(event.chunk)
                    is CloudStreamEvent.Completed -> completedText = event.fullText
                    is CloudStreamEvent.Retrying -> Unit
                    is CloudStreamEvent.ToolInvoked -> Unit
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (request.visualAttachment == null) tryUniversalHub()?.let { return it }
            throw failure
        }
        val geminiText = completedText.ifBlank { deltaBuilder.toString() }
        if (geminiText.isNotBlank()) return geminiText
        if (request.visualAttachment == null) tryUniversalHub()?.let { return it }
        return geminiText
    }

    private suspend fun resolveApiKey(): String {
        return preferences?.currentSettings()?.resolveEffectiveApiKey().orEmpty()
    }

    private suspend fun resolveModelId(): String {
        return preferences?.currentSettings()?.geminiModelId
            ?.takeIf { it.isNotBlank() }
            ?: GeminiRestClient.DEFAULT_MODEL_ID
    }

    private suspend fun recordAudit(
        actionName: String,
        input: String,
        output: String,
        success: Boolean,
        durationMs: Long
    ) {
        runCatching {
            auditLogDao?.insertLog(
                AuditLogEntity(
                    category = "STUDIO",
                    actionName = actionName,
                    inputPayload = input,
                    outputPayload = output.take(400),
                    success = success,
                    durationMs = durationMs
                )
            )
        }
    }

    companion object {
        const val STUDIO_DIR_NAME = "athens_studio"
        const val DEFAULT_PROJECT_ID = "workspace_main"
        private const val INDEX_FILE_NAME = "index.html"
        private const val HISTORY_DIR_NAME = "history"
        private const val MAX_HISTORY_DEPTH = 15
        const val STUDIO_MAX_IMAGE_PX = 1024
        const val STUDIO_JPEG_QUALITY = 78

        private val FENCE_OPEN_LINE_REGEX = Regex(
            pattern = "^\\s*`{3,}\\s*([a-zA-Z0-9_-]*)\\s*$"
        )
        private val FENCE_CLOSE_LINE_REGEX = Regex(
            pattern = "^\\s*`{3,}\\s*$"
        )
        private val INLINE_FENCE_REGEX = Regex(
            pattern = "```(?:html|htm)?\\s*([\\s\\S]*?)```",
            option = RegexOption.IGNORE_CASE
        )
        private val STANDALONE_FENCE_LINE_REGEX = Regex(
            pattern = "(?m)^\\s*`{3,}(?:\\s*(?:html|htm))?\\s*$",
            option = RegexOption.IGNORE_CASE
        )
        private val DOCTYPE_OR_HTML_START_REGEX = Regex(
            pattern = "<!DOCTYPE\\s+html\\b|<html\\b",
            option = RegexOption.IGNORE_CASE
        )
        private val HTML_CLOSE_TAG_REGEX = Regex(
            pattern = "</html\\s*>",
            option = RegexOption.IGNORE_CASE
        )
        private val FRAGMENT_START_TAG_REGEX = Regex(
            pattern = "<(?:head|body|style|div|main|section|header|footer|nav|article|aside|form|table|svg|canvas|button|input|h[1-6]|p|ul|ol|span|script|meta|title|link)\\b[^>]*>",
            option = RegexOption.IGNORE_CASE
        )
        private val ANY_CLOSING_OR_VOID_TAG_REGEX = Regex(
            pattern = "</[a-zA-Z][a-zA-Z0-9-]*\\s*>|<[a-zA-Z][a-zA-Z0-9-]*(?:\\s[^>]*)?/\\s*>|<(?:img|input|br|hr|meta|link|source|area|base|col|embed|param|track|wbr)\\b[^>]*>",
            option = RegexOption.IGNORE_CASE
        )

        const val STUDIO_SYSTEM_PROMPT = """
You are ATHENS Studio, an elite Vision-to-Live-Web frontend architect.
Generate a 100% self-contained single-file HTML5 application.
Strict constraints:
- Output ONLY clean HTML5 inside a single ```html ... ``` fenced code block with NO intro or outro prose.
- Inline ALL CSS inside <style> and ALL JavaScript inside <script> (Vanilla JS only).
- NEVER rely on external CDN links, external JS/CSS frameworks, Google Fonts links, or remote image URLs that may fail offline. Use inline SVG, CSS art/gradients, or HTML5 Canvas for graphics.
- Include <meta name="viewport" content="width=device-width, initial-scale=1.0"> and craft responsive mobile-first layouts.
- Make every UI control, button, tab, counter, calculator, filter, modal, or form genuinely interactive via JavaScript.
"""

        fun sanitizeProjectId(raw: String): String {
            val cleaned = raw.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_")
            return cleaned.ifBlank { DEFAULT_PROJECT_ID }.take(48)
        }

        /**
         * Resizes bitmap so longest edge <= 1024px and encodes as JPEG 78% Base64 (inlineData ready).
         */
        fun encodeBitmapForStudio(bitmap: Bitmap): String {
            val w = bitmap.width.coerceAtLeast(1)
            val h = bitmap.height.coerceAtLeast(1)
            val maxDim = max(w, h)
            val scaled = if (maxDim > STUDIO_MAX_IMAGE_PX) {
                val ratio = STUDIO_MAX_IMAGE_PX.toFloat() / maxDim.toFloat()
                Bitmap.createScaledBitmap(
                    bitmap,
                    (w * ratio).toInt().coerceAtLeast(1),
                    (h * ratio).toInt().coerceAtLeast(1),
                    true
                )
            } else {
                bitmap
            }
            val output = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, STUDIO_JPEG_QUALITY, output)
            if (scaled !== bitmap) {
                scaled.recycle()
            }
            return Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
        }

        private data class FencedBlock(val language: String, val content: String)

        private fun parseLineAnchoredFences(text: String): List<FencedBlock> {
            val blocks = mutableListOf<FencedBlock>()
            val lines = text.split('\n')
            var inFence = false
            var currentLang = ""
            val currentContent = StringBuilder()

            for (line in lines) {
                if (!inFence) {
                    val openMatch = FENCE_OPEN_LINE_REGEX.matchEntire(line)
                    if (openMatch != null) {
                        inFence = true
                        currentLang = openMatch.groupValues[1].trim().lowercase(Locale.US)
                        currentContent.setLength(0)
                    }
                } else {
                    if (FENCE_CLOSE_LINE_REGEX.matches(line)) {
                        blocks += FencedBlock(currentLang, currentContent.toString().trim())
                        inFence = false
                        currentLang = ""
                        currentContent.setLength(0)
                    } else {
                        if (currentContent.isNotEmpty()) currentContent.append('\n')
                        currentContent.append(line)
                    }
                }
            }
            // Handle unclosed trailing fence (e.g. truncated at token limit)
            if (inFence && currentContent.isNotBlank()) {
                blocks += FencedBlock(currentLang, currentContent.toString().trim())
            }
            return blocks
        }

        private fun looksLikeHtml(text: String): Boolean {
            return DOCTYPE_OR_HTML_START_REGEX.containsMatchIn(text) ||
                FRAGMENT_START_TAG_REGEX.containsMatchIn(text)
        }

        /**
         * Extracts strictly clean standalone HTML5 from LLM responses, stripping ALL intro/outro prose
         * and ALL Markdown code fences (```html, ```htm, ```), including unclosed or inline fences.
         */
        fun extractCleanHtml(rawResponse: String): String {
            val normalized = rawResponse
                .removePrefix("\uFEFF")
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .trim()
            if (normalized.isEmpty()) return ""

            // 1) Prefer line-anchored fenced code blocks (immune to backticks inside JS strings and unclosed fences)
            val fencedBlocks = parseLineAnchoredFences(normalized)
                .filter { it.content.isNotBlank() }

            val bestLineFenced = fencedBlocks
                .filter { (it.language == "html" || it.language == "htm") && looksLikeHtml(it.content) }
                .maxByOrNull { it.content.length }
                ?: fencedBlocks
                    .filter { looksLikeHtml(it.content) }
                    .maxByOrNull { it.content.length }

            // Fallback to inline fences if model placed ```html...``` on the same line as prose
            val inlineFenced = if (bestLineFenced == null) {
                INLINE_FENCE_REGEX.findAll(normalized)
                    .map { it.groupValues[1].trim() }
                    .filter { it.isNotBlank() && looksLikeHtml(it) }
                    .maxByOrNull { it.length }
            } else {
                null
            }

            val working = (bestLineFenced?.content ?: inlineFenced ?: normalized)
                .replace(STANDALONE_FENCE_LINE_REGEX, "")
                .trim()

            // 2) Full HTML document: strictly slice from <!DOCTYPE html or <html to the last </html>
            val docStart = DOCTYPE_OR_HTML_START_REGEX.find(working)
            if (docStart != null) {
                val fromStart = working.substring(docStart.range.first)
                val lastHtmlClose = HTML_CLOSE_TAG_REGEX.findAll(fromStart).lastOrNull()
                if (lastHtmlClose != null) {
                    return fromStart.substring(0, lastHtmlClose.range.last + 1).trim()
                }
                // Truncated HTML document missing </html>: trim trailing prose after last valid tag & close tags
                val lastTag = ANY_CLOSING_OR_VOID_TAG_REGEX.findAll(fromStart).lastOrNull()
                val bodyPart = if (lastTag != null) {
                    fromStart.substring(0, lastTag.range.last + 1).trim()
                } else {
                    fromStart.substringBeforeLast("```").trim()
                }
                if (bodyPart.isBlank()) return ""
                val needsBodyClose = bodyPart.contains("<body", ignoreCase = true) &&
                    !bodyPart.contains("</body>", ignoreCase = true)
                return buildString {
                    append(bodyPart)
                    if (needsBodyClose) append("\n</body>")
                    append("\n</html>")
                }
            }

            // 3) Partial HTML fragment (<head>, <body>, <style>, <div>, <main>, etc.):
            //    strictly discard all prose before first HTML tag AND all prose after last closing/void tag.
            val fragmentStart = FRAGMENT_START_TAG_REGEX.find(working) ?: return ""
            val fromFragmentStart = working.substring(fragmentStart.range.first)
            val lastTag = ANY_CLOSING_OR_VOID_TAG_REGEX.findAll(fromFragmentStart).lastOrNull()
                ?: return ""
            val cleanFragment = fromFragmentStart
                .substring(0, lastTag.range.last + 1)
                .replace(STANDALONE_FENCE_LINE_REGEX, "")
                .trim()
            if (cleanFragment.isBlank()) return ""

            val hasHead = cleanFragment.contains("<head", ignoreCase = true)
            val hasBody = cleanFragment.contains("<body", ignoreCase = true)

            return when {
                hasHead && hasBody -> {
                    "<!DOCTYPE html>\n<html lang=\"th\">\n$cleanFragment\n</html>"
                }
                hasBody -> {
                    buildString {
                        appendLine("<!DOCTYPE html>")
                        appendLine("<html lang=\"th\">")
                        appendLine("<head>")
                        appendLine("<meta charset=\"UTF-8\">")
                        appendLine("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">")
                        appendLine("</head>")
                        appendLine(cleanFragment)
                        append("</html>")
                    }
                }
                hasHead -> {
                    "<!DOCTYPE html>\n<html lang=\"th\">\n$cleanFragment\n<body></body>\n</html>"
                }
                else -> {
                    buildString {
                        appendLine("<!DOCTYPE html>")
                        appendLine("<html lang=\"th\">")
                        appendLine("<head>")
                        appendLine("<meta charset=\"UTF-8\">")
                        appendLine("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">")
                        appendLine("<style>body{margin:0;background:#000;color:#EDE0CE;font-family:system-ui,sans-serif;}</style>")
                        appendLine("</head>")
                        appendLine("<body>")
                        appendLine(cleanFragment)
                        appendLine("</body>")
                        append("</html>")
                    }
                }
            }
        }
    }
}
