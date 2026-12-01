package com.example.core.omni

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.SystemClock
import com.example.core.vision.SensoryCortexManager
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.SovereignPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

class OmniStreamHarvester(
    private val preferences: SovereignPreferences,
    private val auditLogDao: AuditLogDao,
    private val sensoryCortexManager: SensoryCortexManager? = null,
    private val baseClient: OkHttpClient? = null
) {
    private val client: OkHttpClient by lazy { baseClient ?: OkHttpClient() }

    suspend fun listCameras(): List<RemoteCameraNode> {
        val raw = preferences.currentSettings().remoteCamerasJson
        return OmniCameraCodec.decode(raw)
    }

    suspend fun upsertCamera(
        name: String,
        streamUrl: String,
        kind: String = "",
        locationTag: String = "",
        username: String = "",
        password: String = "",
        id: String = ""
    ): RemoteCameraNode {
        val cleanUrl = streamUrl.trim()
        require(
            cleanUrl.startsWith("http://", true) ||
                cleanUrl.startsWith("https://", true) ||
                cleanUrl.startsWith("rtsp://", true) ||
                cleanUrl.startsWith("rtsps://", true)
        ) {
            "Camera URL must begin with http://, https://, or rtsp://"
        }
        val cleanName = name.trim().ifBlank { "Omni Node" }
        val resolvedKind = RemoteCameraKind.infer(cleanUrl, kind)
        val node = RemoteCameraNode(
            id = id.trim().ifBlank { "cam_${UUID.randomUUID().toString().take(8)}" },
            name = cleanName,
            streamUrl = cleanUrl,
            kind = resolvedKind,
            locationTag = locationTag.trim(),
            username = username.trim(),
            password = password
        )
        val current = listCameras().toMutableList()
        val idx = current.indexOfFirst { it.id == node.id || it.name.equals(node.name, true) }
        if (idx >= 0) {
            current[idx] = node.copy(id = current[idx].id)
        } else {
            current.add(node)
        }
        preferences.setRemoteCamerasJson(OmniCameraCodec.encode(current))
        return if (idx >= 0) current[idx] else node
    }

    suspend fun removeCamera(idOrName: String): Boolean {
        val target = idOrName.trim()
        val current = listCameras()
        val updated = current.filterNot {
            it.id == target || it.name.equals(target, ignoreCase = true)
        }
        if (updated.size == current.size) return false
        preferences.setRemoteCamerasJson(OmniCameraCodec.encode(updated))
        return true
    }

    suspend fun captureStreamFeed(
        cameraIdOrUrl: String,
        attachToVision: Boolean = true,
        label: String = "",
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): StreamCaptureResult {
        val start = SystemClock.elapsedRealtime()
        val effectiveTimeout = timeoutMs.coerceIn(1_500L, 25_000L)
        val query = cameraIdOrUrl.trim()
        val saved = listCameras()
        val matched = saved.firstOrNull {
            it.id == query || it.name.equals(query, ignoreCase = true)
        } ?: if (query.isBlank()) saved.firstOrNull() else null

        val targetUrl = matched?.streamUrl ?: query
        val cameraId = matched?.id ?: "ad_hoc"
        val cameraName = label.trim().ifBlank { matched?.name ?: "Omni Stream" }
        val kind = matched?.kind ?: RemoteCameraKind.infer(targetUrl)

        if (targetUrl.isBlank()) {
            val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            return StreamCaptureResult(
                success = false,
                cameraId = cameraId,
                cameraName = cameraName,
                streamUrl = "",
                sourceKind = kind,
                durationMs = dur,
                errorMessage = "ยังไม่มี URL หรือกล้องที่บันทึกไว้ครับนายท่าน"
            )
        }

        val result = try {
            withTimeout(effectiveTimeout) {
                withContext(Dispatchers.IO) {
                    if (kind == RemoteCameraKind.RTSP_GATEWAY || targetUrl.startsWith("rtsp", ignoreCase = true)) {
                        captureRtspFrame(
                            url = targetUrl,
                            cameraId = cameraId,
                            cameraName = cameraName,
                            attachToVision = attachToVision,
                            startMs = start
                        )
                    } else {
                        captureHttpFrame(
                            url = targetUrl,
                            cameraId = cameraId,
                            cameraName = cameraName,
                            kind = kind,
                            username = matched?.username.orEmpty(),
                            password = matched?.password.orEmpty(),
                            attachToVision = attachToVision,
                            timeoutMs = effectiveTimeout,
                            startMs = start
                        )
                    }
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            StreamCaptureResult(
                success = false,
                cameraId = cameraId,
                cameraName = cameraName,
                streamUrl = targetUrl,
                sourceKind = kind,
                durationMs = dur,
                errorMessage = "Stream capture timed out after ${effectiveTimeout}ms (${timeout.message ?: "timeout"})"
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            StreamCaptureResult(
                success = false,
                cameraId = cameraId,
                cameraName = cameraName,
                streamUrl = targetUrl,
                sourceKind = kind,
                durationMs = dur,
                errorMessage = t.localizedMessage ?: "Failed to capture remote stream frame"
            )
        }

        if (matched != null) {
            runCatching {
                val refreshed = listCameras().map { node ->
                    if (node.id == matched.id) {
                        node.copy(
                            lastCapturedAtMs = System.currentTimeMillis(),
                            lastStatus = if (result.success) "OK (${result.widthPx}x${result.heightPx})" else "ERR: ${result.errorMessage.take(60)}"
                        )
                    } else node
                }
                preferences.setRemoteCamerasJson(OmniCameraCodec.encode(refreshed))
            }
        }

        runCatching {
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "OMNI",
                    actionName = "capture_stream_feed",
                    inputPayload = "$cameraName -> ${targetUrl.take(180)}",
                    outputPayload = if (result.success) {
                        "Captured ${result.widthPx}x${result.heightPx} (${result.compressedBase64Bytes / 1024} KB Base64) visionAttached=${result.attachedToVision}"
                    } else {
                        result.errorMessage.take(360)
                    },
                    success = result.success,
                    durationMs = result.durationMs
                )
            )
        }
        return result
    }

    private suspend fun captureHttpFrame(
        url: String,
        cameraId: String,
        cameraName: String,
        kind: RemoteCameraKind,
        username: String,
        password: String,
        attachToVision: Boolean,
        timeoutMs: Long,
        startMs: Long
    ): StreamCaptureResult {
        val callClient = client.newBuilder()
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()

        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", "ATHENS-OmniscientEye/3.0")
            .get()
        if (username.isNotBlank()) {
            reqBuilder.header("Authorization", Credentials.basic(username, password))
        }

        return callClient.newCall(reqBuilder.build()).execute().use { resp ->
            val contentType = resp.header("Content-Type").orEmpty().lowercase(Locale.US)
            if (!resp.isSuccessful) {
                val dur = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                return StreamCaptureResult(
                    success = false,
                    cameraId = cameraId,
                    cameraName = cameraName,
                    streamUrl = url,
                    sourceKind = kind,
                    contentType = contentType,
                    durationMs = dur,
                    errorMessage = "HTTP ${resp.code}: ${resp.message}"
                )
            }

            val bodyStream = resp.body?.byteStream()
                ?: throw IllegalStateException("Empty HTTP body from stream endpoint")

            val rawBytes = if (contentType.contains("multipart/x-mixed-replace") || kind == RemoteCameraKind.MJPEG_STREAM) {
                extractFirstJpegFromMjpeg(bodyStream, MAX_FRAME_BYTES)
                    ?: readBoundedBytes(bodyStream, MAX_FRAME_BYTES)
            } else {
                readBoundedBytes(bodyStream, MAX_FRAME_BYTES)
            }

            if (rawBytes.isEmpty()) {
                val dur = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                return StreamCaptureResult(
                    success = false,
                    cameraId = cameraId,
                    cameraName = cameraName,
                    streamUrl = url,
                    sourceKind = kind,
                    contentType = contentType,
                    durationMs = dur,
                    errorMessage = "Stream returned 0 image bytes"
                )
            }

            val bitmap = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
            if (bitmap == null) {
                val dur = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                return StreamCaptureResult(
                    success = false,
                    cameraId = cameraId,
                    cameraName = cameraName,
                    streamUrl = url,
                    sourceKind = kind,
                    contentType = contentType,
                    durationMs = dur,
                    errorMessage = "Unable to decode frame as JPEG/PNG image (${rawBytes.size} bytes, Content-Type='$contentType')"
                )
            }

            return finalizeCapturedBitmap(
                bitmap = bitmap,
                cameraId = cameraId,
                cameraName = cameraName,
                url = url,
                kind = kind,
                contentType = contentType,
                attachToVision = attachToVision,
                startMs = startMs
            )
        }
    }

    private suspend fun captureRtspFrame(
        url: String,
        cameraId: String,
        cameraName: String,
        attachToVision: Boolean,
        startMs: Long
    ): StreamCaptureResult {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(url, emptyMap())
            val frame = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: throw IllegalStateException("RTSP endpoint returned no decodable video frame (verify HTTP snapshot bridge or ffmpeg gateway)")
            finalizeCapturedBitmap(
                bitmap = frame,
                cameraId = cameraId,
                cameraName = cameraName,
                url = url,
                kind = RemoteCameraKind.RTSP_GATEWAY,
                contentType = "video/rtsp",
                attachToVision = attachToVision,
                startMs = startMs
            )
        } finally {
            runCatching { retriever.release() }
        }
    }

    private suspend fun finalizeCapturedBitmap(
        bitmap: Bitmap,
        cameraId: String,
        cameraName: String,
        url: String,
        kind: RemoteCameraKind,
        contentType: String,
        attachToVision: Boolean,
        startMs: Long
    ): StreamCaptureResult {
        return try {
            val width = bitmap.width
            val height = bitmap.height
            val base64Len = if (attachToVision && sensoryCortexManager != null) {
                val attachment = sensoryCortexManager.attachCapturedBitmap(
                    bitmap = bitmap,
                    sourceType = "OMNI_STREAM",
                    label = "ตาเทพ: $cameraName"
                )
                attachment.imageBase64.length
            } else {
                SensoryCortexManager.encodeResizedJpegBase64(bitmap).length
            }
            val dur = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            StreamCaptureResult(
                success = true,
                cameraId = cameraId,
                cameraName = cameraName,
                streamUrl = url,
                sourceKind = kind,
                widthPx = width,
                heightPx = height,
                compressedBase64Bytes = base64Len,
                attachedToVision = attachToVision && sensoryCortexManager != null,
                contentType = contentType,
                durationMs = dur
            )
        } finally {
            bitmap.recycle()
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 10_000L
        private const val MAX_FRAME_BYTES = 4 * 1024 * 1024

        internal fun readBoundedBytes(input: InputStream, maxBytes: Int): ByteArray {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (total < maxBytes) {
                val read = input.read(buf, 0, minOf(buf.size, maxBytes - total))
                if (read <= 0) break
                out.write(buf, 0, read)
                total += read
            }
            return out.toByteArray()
        }

        internal fun extractFirstJpegFromMjpeg(input: InputStream, maxBytes: Int = MAX_FRAME_BYTES): ByteArray? {
            val out = ByteArrayOutputStream()
            var started = false
            var prev = -1
            var scanned = 0
            while (scanned < maxBytes) {
                val cur = input.read()
                if (cur < 0) break
                scanned++
                if (!started) {
                    if (prev == 0xFF && cur == 0xD8) {
                        started = true
                        out.write(0xFF)
                        out.write(0xD8)
                    }
                } else {
                    out.write(cur)
                    if (prev == 0xFF && cur == 0xD9) {
                        return out.toByteArray()
                    }
                }
                prev = cur
            }
            return null
        }
    }
}
