package com.example.core.omni

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class GlobalWeatherReport(
    val success: Boolean,
    val locationName: String,
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val timezone: String = "UTC",
    val temperatureC: Double = 0.0,
    val apparentTemperatureC: Double = 0.0,
    val humidityPercent: Int = 0,
    val windSpeedKmh: Double = 0.0,
    val windDirectionDeg: Int = 0,
    val windGustsKmh: Double = 0.0,
    val cloudCoverPercent: Int = 0,
    val pressureHpa: Double = 0.0,
    val precipitationMm: Double = 0.0,
    val weatherCode: Int = -1,
    val conditionLabel: String = "",
    val visibilityMeters: Double = 0.0,
    val source: String = "Open-Meteo",
    val durationMs: Long = 1L,
    val errorMessage: String = ""
)

@Serializable
data class SatelliteLayerReport(
    val success: Boolean,
    val locationName: String,
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val layerType: String = "radar_cloud",
    val cloudTotalPercent: Int = 0,
    val cloudLowPercent: Int = 0,
    val cloudMidPercent: Int = 0,
    val cloudHighPercent: Int = 0,
    val shortwaveRadiationWm2: Double = 0.0,
    val directNormalIrradianceWm2: Double = 0.0,
    val tileZoom: Int = 6,
    val tileX: Int = 0,
    val tileY: Int = 0,
    val radarTileUrl: String = "",
    val infraredTileUrl: String = "",
    val timestampEpochSec: Long = 0L,
    val attachedToVision: Boolean = false,
    val attachmentBase64Bytes: Int = 0,
    val durationMs: Long = 1L,
    val errorMessage: String = ""
)

@Serializable
enum class RemoteCameraKind(val displayLabel: String) {
    HTTP_SNAPSHOT("HTTP Snapshot"),
    MJPEG_STREAM("MJPEG Stream"),
    PUBLIC_WEBCAM("Public Webcam"),
    RTSP_GATEWAY("RTSP / Gateway");

    companion object {
        fun infer(url: String, explicit: String = ""): RemoteCameraKind {
            val cleanExplicit = explicit.trim().uppercase()
            entries.firstOrNull { it.name == cleanExplicit }?.let { return it }
            val lower = url.trim().lowercase()
            return when {
                lower.startsWith("rtsp://") || lower.startsWith("rtsps://") -> RTSP_GATEWAY
                lower.contains("mjpeg") || lower.contains("mjpg") || lower.contains("video") -> MJPEG_STREAM
                else -> HTTP_SNAPSHOT
            }
        }
    }
}

@Serializable
data class RemoteCameraNode(
    val id: String,
    val name: String,
    val streamUrl: String,
    val kind: RemoteCameraKind = RemoteCameraKind.HTTP_SNAPSHOT,
    val locationTag: String = "",
    val username: String = "",
    val password: String = "",
    val lastCapturedAtMs: Long = 0L,
    val lastStatus: String = "READY"
)

data class StreamCaptureResult(
    val success: Boolean,
    val cameraId: String,
    val cameraName: String,
    val streamUrl: String,
    val sourceKind: RemoteCameraKind,
    val widthPx: Int = 0,
    val heightPx: Int = 0,
    val compressedBase64Bytes: Int = 0,
    val attachedToVision: Boolean = false,
    val contentType: String = "",
    val durationMs: Long = 1L,
    val errorMessage: String = ""
)

object OmniCameraCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(cameras: List<RemoteCameraNode>): String = json.encodeToString(cameras)

    fun decode(raw: String): List<RemoteCameraNode> {
        if (raw.isBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<RemoteCameraNode>>(raw) }
            .getOrDefault(emptyList())
    }
}

@Serializable
data class DiscoveredLanHost(
    val ipAddress: String,
    val hostName: String = "",
    val macAddress: String = "",
    val openPorts: List<Int> = emptyList(),
    val detectedServices: List<String> = emptyList(),
    val discoverySource: String = "PROBE"
)

@Serializable
data class LanScanReport(
    val success: Boolean,
    val localInterfaces: List<String> = emptyList(),
    val scannedTarget: String = "",
    val hostsScannedCount: Int = 0,
    val hosts: List<DiscoveredLanHost> = emptyList(),
    val durationMs: Long = 1L,
    val errorMessage: String = ""
)

data class RawSocketResult(
    val success: Boolean,
    val host: String,
    val port: Int,
    val protocol: String,
    val bytesSent: Int = 0,
    val responseText: String = "",
    val durationMs: Long = 1L,
    val errorMessage: String = ""
)

@Serializable
enum class ShellExecutionMode(val displayLabel: String) {
    AUTO("AUTO"),
    LOCAL_SOCKET("Local Socket"),
    TERMUX_SSH("Termux SSH"),
    ANDROID_SH("Android Shell");

    companion object {
        fun fromString(raw: String): ShellExecutionMode {
            val clean = raw.trim().uppercase()
            return entries.firstOrNull { it.name == clean } ?: when (clean) {
                "SOCKET", "UNIX", "LOCAL" -> LOCAL_SOCKET
                "SSH", "TERMUX" -> TERMUX_SSH
                "SH", "ANDROID", "PROCESS" -> ANDROID_SH
                else -> AUTO
            }
        }
    }
}

data class SystemShellResult(
    val success: Boolean,
    val modeUsed: ShellExecutionMode,
    val command: String,
    val exitCode: Int = -1,
    val stdout: String = "",
    val stderr: String = "",
    val durationMs: Long = 1L,
    val errorMessage: String = ""
)

data class OmniSuiteState(
    val isBusy: Boolean = false,
    val activeOperation: String = "",
    val lastWeather: GlobalWeatherReport? = null,
    val lastSatellite: SatelliteLayerReport? = null,
    val cameras: List<RemoteCameraNode> = emptyList(),
    val lastStreamCapture: StreamCaptureResult? = null,
    val lastLanScan: LanScanReport? = null,
    val lastShellResult: SystemShellResult? = null
)
