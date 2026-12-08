package com.example.core.ai

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import com.example.core.telemetry.ResourceGuard
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.LocalModelDao
import com.example.data.local.LocalModelEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

data class ModelDownloadProgress(
    val modelId: String,
    val bytesRead: Long,
    val totalBytes: Long
) {
    val fraction: Float
        get() = if (totalBytes > 0L) (bytesRead.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

data class ModelImportProgress(
    val fileName: String,
    val bytesCopied: Long,
    val totalBytes: Long
) {
    val fraction: Float
        get() = if (totalBytes > 0L) (bytesCopied.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

class AmmsModelManager(
    private val context: Context,
    private val localModelDao: LocalModelDao,
    private val auditLogDao: AuditLogDao,
    private val resourceGuard: ResourceGuard,
    private val localInferenceEngine: LocalInferenceEngine
) {
    internal val modelsDir: File by lazy {
        (context.getExternalFilesDir("models") ?: File(context.filesDir, "models")).apply {
            if (!exists()) mkdirs()
        }
    }

    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    internal var httpClientOverrideForTests: OkHttpClient? = null

    private val _downloadProgress = MutableStateFlow<ModelDownloadProgress?>(null)
    val downloadProgress: StateFlow<ModelDownloadProgress?> = _downloadProgress.asStateFlow()

    private val _importProgress = MutableStateFlow<ModelImportProgress?>(null)
    val importProgress: StateFlow<ModelImportProgress?> = _importProgress.asStateFlow()

    val modelsFlow: Flow<List<LocalModelEntity>> = localModelDao.observeModels()

    suspend fun ensureSeedCatalog(catalog: List<LocalModelEntity>) {
        localModelDao.insertIfAbsent(catalog)
    }

    suspend fun importModelFromUri(
        uri: Uri,
        expectedSha256: String = "",
        backend: String = "CPU"
    ): Result<LocalModelEntity> = withContext(Dispatchers.IO) {
        val start = SystemClock.elapsedRealtime()
        val (resolvedName, declaredSize) = resolveFileMeta(uri)
        val fileName = resolvedName?.takeIf { it.isNotBlank() }
            ?: "imported_${System.currentTimeMillis()}.litertlm"
        val modelId = "local_${UUID.randomUUID().toString().take(8)}"
        val safeFileName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val destFile = File(modelsDir, "${modelId}_$safeFileName")

        try {
            val storageGuard = resourceGuard.evaluateStorageForImport(declaredSize)
            if (!storageGuard.canLoadModel) {
                return@withContext Result.failure(IllegalStateException(storageGuard.message))
            }

            _importProgress.value = ModelImportProgress(fileName, 0L, declaredSize)

            val digest = MessageDigest.getInstance("SHA-256")
            var totalBytes = 0L
            var lastEmittedBytes = 0L

            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(destFile).use { output ->
                    val buffer = ByteArray(256 * 1024)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        totalBytes += read
                        if (totalBytes - lastEmittedBytes >= 1_048_576L) {
                            lastEmittedBytes = totalBytes
                            _importProgress.value = ModelImportProgress(fileName, totalBytes, declaredSize)
                        }
                    }
                    output.flush()
                }
            } ?: return@withContext Result.failure(
                IllegalStateException("ไม่สามารถเปิดอ่านไฟล์ที่เลือกได้ครับนายท่าน")
            )

            _importProgress.value = ModelImportProgress(fileName, totalBytes, totalBytes.coerceAtLeast(declaredSize))
            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
            val verified = Sha256Verifier.matches(actualSha, expectedSha256)
            val displayName = fileName.replace(Regex("\\.(litertlm|bin)$", RegexOption.IGNORE_CASE), "")
                .ifBlank { fileName }

            val entity = LocalModelEntity(
                id = modelId,
                name = displayName,
                description = "Imported LiteRT-LM / BIN ($fileName • ${formatBytes(totalBytes)})",
                filePath = destFile.absolutePath,
                fileSizeBytes = totalBytes,
                expectedSha256 = expectedSha256.trim().lowercase(),
                actualSha256 = actualSha,
                backend = backend,
                status = if (verified) "VERIFIED" else "ERROR",
                isActive = false,
                errorMessage = if (verified) "" else "SHA-256 mismatch (expected ${expectedSha256.take(12)}..., got ${actualSha.take(12)}...)"
            )
            localModelDao.upsertModel(entity)

            val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "AMMS",
                    actionName = "import_model",
                    inputPayload = "$fileName (${formatBytes(totalBytes)})",
                    outputPayload = if (verified) {
                        "Copied to ${destFile.absolutePath} • SHA-256=${actualSha.take(16)}..."
                    } else {
                        entity.errorMessage
                    },
                    success = verified,
                    durationMs = duration
                )
            )
            if (verified) Result.success(entity) else Result.failure(IllegalStateException(entity.errorMessage))
        } catch (e: CancellationException) {
            runCatching { destFile.delete() }
            throw e
        } catch (t: Throwable) {
            runCatching { destFile.delete() }
            val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "AMMS",
                    actionName = "import_model",
                    inputPayload = uri.toString(),
                    outputPayload = t.localizedMessage ?: "Import failed",
                    success = false,
                    durationMs = duration
                )
            )
            Result.failure(
                if (t is Exception) t else IllegalStateException(t.localizedMessage ?: "Import failed", t)
            )
        } finally {
            _importProgress.value = null
        }
    }

    suspend fun downloadAndVerifyModel(
        modelId: String,
        customName: String? = null,
        downloadUrl: String,
        expectedSha256: String = "",
        backend: String = "CPU"
    ): Result<LocalModelEntity> = withContext(Dispatchers.IO) {
        val start = SystemClock.elapsedRealtime()
        val guard = resourceGuard.evaluateStorageForDownload()
        if (!guard.canLoadModel) {
            return@withContext Result.failure(IllegalStateException(guard.message))
        }

        val existing = localModelDao.getModelById(modelId)
        val modelName = customName?.takeIf { it.isNotBlank() } ?: existing?.name ?: "Custom LiteRT-LM"
        val downloadingEntity = (existing ?: LocalModelEntity(
            id = modelId,
            name = modelName,
            description = "User-configured .litertlm download",
            downloadUrl = downloadUrl,
            backend = backend
        )).copy(
            downloadUrl = downloadUrl,
            expectedSha256 = expectedSha256.trim().lowercase(),
            backend = backend,
            status = "DOWNLOADING",
            errorMessage = "",
            updatedAt = System.currentTimeMillis()
        )
        localModelDao.upsertModel(downloadingEntity)

        val safeFileName = "${modelId.replace(Regex("[^a-zA-Z0-9_-]"), "_")}.litertlm"
        val destFile = File(modelsDir, safeFileName)
        val tempFile = File(modelsDir, ".$safeFileName.${UUID.randomUUID()}.part")

        try {
            val request = Request.Builder().url(downloadUrl.trim()).build()
            val updated = (httpClientOverrideForTests ?: httpClient).newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IllegalStateException("HTTP ${response.code} while downloading model")
                }
                val body = response.body ?: throw IllegalStateException("Empty download stream")
                val total = body.contentLength()
                val digest = MessageDigest.getInstance("SHA-256")
                var bytesRead = 0L

                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buf = ByteArray(64 * 1024)
                        var count: Int
                        while (input.read(buf).also { count = it } != -1) {
                            output.write(buf, 0, count)
                            digest.update(buf, 0, count)
                            bytesRead += count
                            _downloadProgress.value = ModelDownloadProgress(modelId, bytesRead, total)
                        }
                        output.flush()
                        output.fd.sync()
                    }
                }

                val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                if (!Sha256Verifier.matches(actualSha, expectedSha256)) {
                    throw IllegalStateException("SHA-256 mismatch")
                }

                moveVerifiedModelFile(tempFile, destFile)
                downloadingEntity.copy(
                    filePath = destFile.absolutePath,
                    fileSizeBytes = bytesRead,
                    actualSha256 = actualSha,
                    status = "VERIFIED",
                    isActive = existing?.isActive ?: false,
                    errorMessage = "",
                    updatedAt = System.currentTimeMillis()
                )
            }

            localModelDao.upsertModel(updated)
            val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "AMMS",
                    actionName = "download_model",
                    inputPayload = downloadUrl.take(220),
                    outputPayload = "Verified (${updated.fileSizeBytes} bytes, SHA256=${updated.actualSha256.take(16)}...)",
                    success = true,
                    durationMs = duration
                )
            )
            Result.success(updated)
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                if (existing != null) {
                    localModelDao.upsertModel(existing)
                } else {
                    localModelDao.upsertModel(downloadingEntity.copy(status = "CATALOG", errorMessage = "Cancelled"))
                }
            }
            throw e
        } catch (e: Exception) {
            val errMsg = e.localizedMessage ?: "Download failed"
            if (existing != null) {
                localModelDao.upsertModel(existing.copy(errorMessage = errMsg))
            } else {
                localModelDao.upsertModel(downloadingEntity.copy(status = "ERROR", errorMessage = errMsg))
            }
            val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "AMMS",
                    actionName = "download_model",
                    inputPayload = downloadUrl.take(220),
                    outputPayload = errMsg,
                    success = false,
                    durationMs = duration
                )
            )
            Result.failure(e)
        } finally {
            runCatching { tempFile.delete() }
            _downloadProgress.value = null
        }
    }

    private fun moveVerifiedModelFile(tempFile: File, destFile: File) {
        try {
            Files.move(
                tempFile.toPath(),
                destFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (unsupported: AtomicMoveNotSupportedException) {
            Files.move(
                tempFile.toPath(),
                destFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (unsupported: UnsupportedOperationException) {
            Files.move(
                tempFile.toPath(),
                destFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }

    suspend fun loadModel(modelId: String, backendOverride: String? = null): Result<String> {
        val start = SystemClock.elapsedRealtime()
        val model = localModelDao.getModelById(modelId)
            ?: return Result.failure(IllegalStateException("ไม่พบข้อมูลโมเดลใน AMMS"))
        val backend = backendOverride ?: model.backend
        val result = localInferenceEngine.initializeModel(
            modelId = model.id,
            modelName = model.name,
            modelPath = model.filePath,
            backendName = backend
        )
        val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)

        result.onSuccess { guardMsg ->
            localModelDao.setActiveModel(
                model.copy(
                    backend = backend,
                    status = "LOADED",
                    isActive = true,
                    errorMessage = "",
                    updatedAt = System.currentTimeMillis()
                )
            )
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "AMMS",
                    actionName = "load_model",
                    inputPayload = "${model.name} ($backend)",
                    outputPayload = guardMsg,
                    success = true,
                    durationMs = duration
                )
            )
        }.onFailure { err ->
            localModelDao.upsertModel(
                model.copy(
                    status = "ERROR",
                    isActive = false,
                    errorMessage = err.localizedMessage ?: "Load failed",
                    updatedAt = System.currentTimeMillis()
                )
            )
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "AMMS",
                    actionName = "load_model",
                    inputPayload = "${model.name} ($backend)",
                    outputPayload = err.localizedMessage ?: "Load failed",
                    success = false,
                    durationMs = duration
                )
            )
        }
        return result
    }

    suspend fun unloadActiveModel() {
        localInferenceEngine.unload()
        localModelDao.clearActiveFlags()
        auditLogDao.insertLog(
            AuditLogEntity(
                category = "AMMS",
                actionName = "unload_model",
                inputPayload = "active_engine",
                outputPayload = "Local LiteRT-LM session released cleanly",
                success = true,
                durationMs = 1L
            )
        )
    }

    suspend fun unloadOnLowMemory(reason: String): Boolean {
        val released = localInferenceEngine.unloadIfLowMemory(reason)
        if (released) {
            localModelDao.clearActiveFlags()
            runCatching {
                auditLogDao.insertLog(
                    AuditLogEntity(
                        category = "AMMS",
                        actionName = "auto_unload_low_ram",
                        inputPayload = reason.take(160),
                        outputPayload = "Released LiteRT-LM RAM automatically via ResourceGuard",
                        success = true,
                        durationMs = 1L
                    )
                )
            }
        }
        return released
    }

    suspend fun deleteLocalFile(modelId: String) {
        val model = localModelDao.getModelById(modelId) ?: return
        if (model.isActive) {
            localInferenceEngine.unload()
        }
        if (model.filePath.isNotBlank()) {
            File(model.filePath).delete()
        }
        if (model.id.startsWith("local_") || model.id.startsWith("custom_")) {
            localModelDao.deleteModel(model.id)
        } else {
            localModelDao.upsertModel(
                model.copy(
                    filePath = "",
                    fileSizeBytes = 0L,
                    actualSha256 = "",
                    status = "CATALOG",
                    isActive = false,
                    errorMessage = "",
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }

    private fun resolveFileMeta(uri: Uri): Pair<String?, Long> {
        var displayName: String? = null
        var sizeBytes = -1L
        runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0) {
                        displayName = cursor.getString(nameIdx)
                    }
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        sizeBytes = cursor.getLong(sizeIdx)
                    }
                }
            }
        }
        if (displayName.isNullOrBlank()) {
            displayName = uri.lastPathSegment
        }
        return displayName to sizeBytes
    }

    companion object {
        fun formatBytes(bytes: Long): String {
            if (bytes <= 0L) return "0 B"
            val gb = bytes / (1024.0 * 1024.0 * 1024.0)
            if (gb >= 1.0) return String.format(java.util.Locale.US, "%.2f GB", gb)
            val mb = bytes / (1024.0 * 1024.0)
            if (mb >= 1.0) return String.format(java.util.Locale.US, "%.1f MB", mb)
            val kb = bytes / 1024.0
            return String.format(java.util.Locale.US, "%.0f KB", kb.coerceAtLeast(1.0))
        }
    }
}
