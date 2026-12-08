package com.example.core.vision

import android.graphics.Bitmap
import android.util.Base64
import com.example.core.memory.TotalRecallMemoryManager
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.ByteArrayOutputStream
import kotlin.math.max

data class VisualContextAttachment(
    val sourceType: String, // "CAMERA" or "SCREEN"
    val imageBase64: String,
    val mimeType: String = "image/jpeg",
    val capturedAtMs: Long = System.currentTimeMillis(),
    val label: String = ""
)

data class SensoryCortexSnapshot(
    val activeSourceType: String = "NONE", // "CAMERA", "SCREEN", "NONE"
    val pendingAttachment: VisualContextAttachment? = null,
    val lastVisualSummary: String = "",
    val lastCapturedAtMs: Long = 0L,
    val isScreenProjectionActive: Boolean = false,
    val statusNote: String = "Sensory Cortex Ready"
)

class SensoryCortexManager(
    private val auditLogDao: AuditLogDao,
    private val memoryManager: TotalRecallMemoryManager
) {
    private val _snapshot = MutableStateFlow(SensoryCortexSnapshot())
    val snapshot: StateFlow<SensoryCortexSnapshot> = _snapshot.asStateFlow()

    suspend fun attachCapturedBitmap(
        bitmap: Bitmap,
        sourceType: String,
        label: String
    ): VisualContextAttachment {
        val compressedBase64 = encodeResizedJpegBase64(bitmap)
        val now = System.currentTimeMillis()
        val attachment = VisualContextAttachment(
            sourceType = sourceType,
            imageBase64 = compressedBase64,
            mimeType = "image/jpeg",
            capturedAtMs = now,
            label = label
        )
        _snapshot.update {
            it.copy(
                activeSourceType = sourceType,
                pendingAttachment = attachment,
                lastCapturedAtMs = now,
                statusNote = "Attached $sourceType frame (${compressedBase64.length / 1024} KB)"
            )
        }
        runCatching {
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "VISION",
                    actionName = "capture_${sourceType.lowercase()}",
                    inputPayload = label.ifBlank { sourceType }.take(160),
                    outputPayload = "JPEG Base64 ready (${compressedBase64.length / 1024} KB)",
                    success = true,
                    durationMs = 1L
                )
            )
        }
        return attachment
    }

    fun peekPendingAttachment(): VisualContextAttachment? {
        val current = _snapshot.value.pendingAttachment ?: return null
        val isFresh = (System.currentTimeMillis() - current.capturedAtMs) <= ATTACHMENT_TTL_MS
        return current.takeIf { isFresh }
    }

    fun clearPendingAttachmentIfMatches(capturedAtMs: Long): Boolean {
        while (true) {
            val current = _snapshot.value
            if (current.pendingAttachment?.capturedAtMs != capturedAtMs) return false
            val updated = current.copy(
                pendingAttachment = null,
                statusNote = "Visual attachment cleared"
            )
            if (_snapshot.compareAndSet(current, updated)) return true
        }
    }

    fun consumePendingAttachment(): VisualContextAttachment? {
        val current = _snapshot.value.pendingAttachment ?: return null
        val isFresh = (System.currentTimeMillis() - current.capturedAtMs) <= ATTACHMENT_TTL_MS
        _snapshot.update { it.copy(pendingAttachment = null) }
        return current.takeIf { isFresh }
    }

    fun clearPendingAttachment() {
        _snapshot.update {
            it.copy(pendingAttachment = null, statusNote = "Visual attachment cleared")
        }
    }

    fun setScreenProjectionActive(active: Boolean) {
        _snapshot.update {
            it.copy(
                isScreenProjectionActive = active,
                statusNote = if (active) "MediaProjection active" else "MediaProjection stopped"
            )
        }
    }

    suspend fun recordVisualAnalysisSummary(
        sourceType: String,
        userPrompt: String,
        modelSummary: String
    ) {
        val cleanSummary = modelSummary.replace('\n', ' ').trim().take(260)
        if (cleanSummary.isBlank()) return
        val now = System.currentTimeMillis()
        _snapshot.update {
            it.copy(
                activeSourceType = sourceType,
                lastVisualSummary = cleanSummary,
                lastCapturedAtMs = now,
                statusNote = "Cross-context synced ($sourceType)"
            )
        }
        runCatching {
            memoryManager.saveManualOrSystemMemory(
                title = "Visual Recall ($sourceType)",
                content = "${userPrompt.take(70)} -> $cleanSummary",
                sourceType = "VISION",
                sourceAppLabel = if (sourceType == "CAMERA") "CameraX" else "Screen Capture",
                tags = "vision,${sourceType.lowercase()},cross_context",
                importance = 3
            )
        }
    }

    companion object {
        private const val MAX_DIMENSION_PX = 1024
        private const val JPEG_QUALITY = 76
        private const val ATTACHMENT_TTL_MS = 180_000L

        fun encodeResizedJpegBase64(bitmap: Bitmap): String {
            val w = bitmap.width.coerceAtLeast(1)
            val h = bitmap.height.coerceAtLeast(1)
            val maxDim = max(w, h)
            val scaled = if (maxDim > MAX_DIMENSION_PX) {
                val ratio = MAX_DIMENSION_PX.toFloat() / maxDim.toFloat()
                Bitmap.createScaledBitmap(
                    bitmap,
                    (w * ratio).toInt().coerceAtLeast(1),
                    (h * ratio).toInt().coerceAtLeast(1),
                    true
                )
            } else {
                bitmap
            }

            val stream = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, stream)
            if (scaled !== bitmap) {
                scaled.recycle()
            }
            return Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
        }
    }
}
