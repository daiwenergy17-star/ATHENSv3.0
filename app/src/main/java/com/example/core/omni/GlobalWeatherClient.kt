package com.example.core.omni

import android.graphics.BitmapFactory
import android.os.SystemClock
import com.example.core.vision.SensoryCortexManager
import com.example.core.network.AthensBoundedDns
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

class GlobalWeatherClient(
    private val auditLogDao: AuditLogDao,
    private val sensoryCortexManager: SensoryCortexManager? = null,
    private val baseClient: OkHttpClient? = null,
    private val geocodingBaseUrl: String = DEFAULT_GEOCODING_URL,
    private val forecastBaseUrl: String = DEFAULT_FORECAST_URL,
    private val rainViewerBaseUrl: String = DEFAULT_RAINVIEWER_URL
) {
    private val client: OkHttpClient by lazy { baseClient ?: OkHttpClient.Builder().dns(AthensBoundedDns).build() }

    suspend fun getGlobalWeather(
        locationOrCoords: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): GlobalWeatherReport {
        val start = SystemClock.elapsedRealtime()
        val effectiveTimeout = timeoutMs.coerceIn(250L, 3_000L)
        val cleanInput = locationOrCoords.trim().ifBlank { "Bangkok" }

        val report = try {
            withTimeout(effectiveTimeout) {
                withContext(Dispatchers.IO) {
                    val resolved = resolveCoordinates(cleanInput, effectiveTimeout)
                    val forecastUrl = buildString {
                        append(forecastBaseUrl.trimEnd('/'))
                        append("/v1/forecast?latitude=")
                        append(String.format(Locale.US, "%.4f", resolved.latitude))
                        append("&longitude=")
                        append(String.format(Locale.US, "%.4f", resolved.longitude))
                        append("&current=temperature_2m,relative_humidity_2m,apparent_temperature,precipitation,weather_code,cloud_cover,surface_pressure,wind_speed_10m,wind_direction_10m,wind_gusts_10m")
                        append("&hourly=visibility&forecast_days=1&timezone=auto")
                    }
                    val body = executeHttpGet(forecastUrl, effectiveTimeout)
                    val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                    parseWeatherForecastResponse(
                        rawJson = body,
                        locationName = resolved.displayName,
                        fallbackLat = resolved.latitude,
                        fallbackLon = resolved.longitude,
                        durationMs = dur
                    )
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            GlobalWeatherReport(
                success = false,
                locationName = cleanInput,
                durationMs = dur,
                errorMessage = "Weather request timed out after ${effectiveTimeout}ms (${timeout.message ?: "timeout"})"
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            GlobalWeatherReport(
                success = false,
                locationName = cleanInput,
                durationMs = dur,
                errorMessage = t.localizedMessage ?: "Failed to retrieve global weather telemetry"
            )
        }

        runCatching {
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "OMNI",
                    actionName = "global_weather",
                    inputPayload = cleanInput.take(180),
                    outputPayload = if (report.success) {
                        "${report.locationName}: ${report.temperatureC}°C, ${report.conditionLabel}, Wind ${report.windSpeedKmh}km/h, Cloud ${report.cloudCoverPercent}%"
                    } else {
                        report.errorMessage.take(360)
                    },
                    success = report.success,
                    durationMs = report.durationMs
                )
            )
        }
        return report
    }

    suspend fun fetchSatelliteLayer(
        locationOrCoords: String,
        layerType: String = "radar_cloud",
        attachToVision: Boolean = false,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): SatelliteLayerReport {
        val start = SystemClock.elapsedRealtime()
        val effectiveTimeout = timeoutMs.coerceIn(1_500L, 25_000L)
        val cleanInput = locationOrCoords.trim().ifBlank { "Bangkok" }
        val cleanLayer = layerType.trim().lowercase(Locale.US).ifBlank { "radar_cloud" }

        val report = try {
            withTimeout(effectiveTimeout) {
                withContext(Dispatchers.IO) {
                    val resolved = resolveCoordinates(cleanInput, effectiveTimeout)
                    val atmosUrl = buildString {
                        append(forecastBaseUrl.trimEnd('/'))
                        append("/v1/forecast?latitude=")
                        append(String.format(Locale.US, "%.4f", resolved.latitude))
                        append("&longitude=")
                        append(String.format(Locale.US, "%.4f", resolved.longitude))
                        append("&current=cloud_cover&hourly=cloud_cover_low,cloud_cover_mid,cloud_cover_high,shortwave_radiation,direct_normal_irradiance&forecast_days=1&timezone=auto")
                    }
                    val atmosJson = executeHttpGet(atmosUrl, effectiveTimeout)
                    val rvJson = runCatching {
                        executeHttpGet("${rainViewerBaseUrl.trimEnd('/')}/public/weather-maps.json", effectiveTimeout)
                    }.getOrNull()

                    val (z, x, y) = latLonToSlippyTile(resolved.latitude, resolved.longitude, DEFAULT_TILE_ZOOM)
                    var parsed = parseSatelliteAndRadarResponse(
                        atmosJson = atmosJson,
                        rainViewerJson = rvJson,
                        locationName = resolved.displayName,
                        latitude = resolved.latitude,
                        longitude = resolved.longitude,
                        layerType = cleanLayer,
                        zoom = DEFAULT_TILE_ZOOM,
                        tileX = x,
                        tileY = y,
                        durationMs = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                    )

                    if (attachToVision && sensoryCortexManager != null) {
                        val candidateTileUrl = when {
                            cleanLayer.contains("infra") && parsed.infraredTileUrl.isNotBlank() -> parsed.infraredTileUrl
                            parsed.radarTileUrl.isNotBlank() -> parsed.radarTileUrl
                            else -> parsed.infraredTileUrl
                        }
                        if (candidateTileUrl.startsWith("http")) {
                            val tileBytes = runCatching { executeHttpGetBytes(candidateTileUrl, effectiveTimeout) }.getOrNull()
                            val bitmap = tileBytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                            if (bitmap != null) {
                                try {
                                    val attachment = sensoryCortexManager.attachCapturedBitmap(
                                        bitmap = bitmap,
                                        sourceType = "SATELLITE",
                                        label = "Satellite $cleanLayer (${resolved.displayName})"
                                    )
                                    parsed = parsed.copy(
                                        attachedToVision = true,
                                        attachmentBase64Bytes = attachment.imageBase64.length
                                    )
                                } finally {
                                    bitmap.recycle()
                                }
                            }
                        }
                    }

                    parsed.copy(durationMs = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L))
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            SatelliteLayerReport(
                success = false,
                locationName = cleanInput,
                layerType = cleanLayer,
                durationMs = dur,
                errorMessage = "Satellite layer request timed out after ${effectiveTimeout}ms (${timeout.message ?: "timeout"})"
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            val dur = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            SatelliteLayerReport(
                success = false,
                locationName = cleanInput,
                layerType = cleanLayer,
                durationMs = dur,
                errorMessage = t.localizedMessage ?: "Failed to fetch satellite telemetry"
            )
        }

        runCatching {
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "OMNI",
                    actionName = "satellite_layer",
                    inputPayload = "$cleanInput layer=$cleanLayer attach=$attachToVision".take(180),
                    outputPayload = if (report.success) {
                        "${report.locationName}: cloud=${report.cloudTotalPercent}% (L${report.cloudLowPercent}/M${report.cloudMidPercent}/H${report.cloudHighPercent}) tile=${report.tileZoom}/${report.tileX}/${report.tileY}"
                    } else {
                        report.errorMessage.take(360)
                    },
                    success = report.success,
                    durationMs = report.durationMs
                )
            )
        }
        return report
    }

    private data class ResolvedGeoPoint(
        val displayName: String,
        val latitude: Double,
        val longitude: Double
    )

    private fun resolveCoordinates(rawInput: String, timeoutMs: Long): ResolvedGeoPoint {
        parseDirectLatLon(rawInput)?.let { (lat, lon) ->
            return ResolvedGeoPoint(
                displayName = String.format(Locale.US, "%.4f, %.4f", lat, lon),
                latitude = lat,
                longitude = lon
            )
        }
        val encoded = URLEncoder.encode(rawInput, "UTF-8")
        val geoUrl = "${geocodingBaseUrl.trimEnd('/')}/v1/search?name=$encoded&count=1&language=en&format=json"
        val geoJson = executeHttpGet(geoUrl, timeoutMs)
        return parseGeocodingResponse(geoJson, rawInput)
            ?: throw IllegalArgumentException("ไม่พบพิกัดสถานที่สำหรับ '$rawInput' ครับนายท่าน")
    }

    private fun executeHttpGet(url: String, timeoutMs: Long): String {
        val callClient = client.newBuilder()
            .dns(AthensBoundedDns)
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "ATHENS-Sovereign-OS/3.0")
            .get()
            .build()
        return callClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code}: ${resp.message}")
            }
            body
        }
    }

    private fun executeHttpGetBytes(url: String, timeoutMs: Long): ByteArray {
        val callClient = client.newBuilder()
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "ATHENS-Sovereign-OS/3.0")
            .get()
            .build()
        return callClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            resp.body?.bytes() ?: ByteArray(0)
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 10_000L
        private const val DEFAULT_TILE_ZOOM = 6
        const val DEFAULT_GEOCODING_URL = "https://geocoding-api.open-meteo.com"
        const val DEFAULT_FORECAST_URL = "https://api.open-meteo.com"
        const val DEFAULT_RAINVIEWER_URL = "https://api.rainviewer.com"

        internal fun parseDirectLatLon(raw: String): Pair<Double, Double>? {
            val match = Regex("""^\s*([-+]?\d+(?:\.\d+)?)\s*[,;\s]\s*([-+]?\d+(?:\.\d+)?)\s*$""").matchEntire(raw)
                ?: return null
            val lat = match.groupValues[1].toDoubleOrNull() ?: return null
            val lon = match.groupValues[2].toDoubleOrNull() ?: return null
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
            return lat to lon
        }

        internal fun latLonToSlippyTile(latDeg: Double, lonDeg: Double, zoom: Int): Triple<Int, Int, Int> {
            val clampedLat = latDeg.coerceIn(-85.0511, 85.0511)
            val n = 1 shl zoom
            val x = floor((lonDeg + 180.0) / 360.0 * n).toInt().coerceIn(0, n - 1)
            val latRad = Math.toRadians(clampedLat)
            val y = floor((1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * n)
                .toInt().coerceIn(0, n - 1)
            return Triple(zoom, x, y)
        }

        private fun parseGeocodingResponse(rawJson: String, fallbackName: String): ResolvedGeoPoint? {
            val root = runCatching { Json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
            val results = root["results"]?.jsonArray ?: return null
            val first = results.firstOrNull()?.jsonObject ?: return null
            val lat = first["latitude"]?.jsonPrimitive?.doubleOrNull ?: return null
            val lon = first["longitude"]?.jsonPrimitive?.doubleOrNull ?: return null
            val city = first["name"]?.jsonPrimitive?.content ?: fallbackName
            val country = first["country"]?.jsonPrimitive?.content.orEmpty()
            val label = if (country.isNotBlank() && !city.equals(country, true)) "$city, $country" else city
            return ResolvedGeoPoint(label, lat, lon)
        }

        internal fun parseWeatherForecastResponse(
            rawJson: String,
            locationName: String,
            fallbackLat: Double = 0.0,
            fallbackLon: Double = 0.0,
            durationMs: Long = 1L
        ): GlobalWeatherReport {
            val root = Json.parseToJsonElement(rawJson).jsonObject
            val current = root["current"]?.jsonObject
                ?: throw IllegalStateException("Missing 'current' weather telemetry object")
            val code = current["weather_code"]?.jsonPrimitive?.intOrNull ?: -1
            val visibility = root["hourly"]?.jsonObject
                ?.get("visibility")?.jsonArray
                ?.firstOrNull()?.jsonPrimitive?.doubleOrNull ?: 0.0

            return GlobalWeatherReport(
                success = true,
                locationName = locationName,
                latitude = root["latitude"]?.jsonPrimitive?.doubleOrNull ?: fallbackLat,
                longitude = root["longitude"]?.jsonPrimitive?.doubleOrNull ?: fallbackLon,
                timezone = root["timezone"]?.jsonPrimitive?.content ?: "UTC",
                temperatureC = current["temperature_2m"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                apparentTemperatureC = current["apparent_temperature"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                humidityPercent = current["relative_humidity_2m"]?.jsonPrimitive?.intOrNull ?: 0,
                windSpeedKmh = current["wind_speed_10m"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                windDirectionDeg = current["wind_direction_10m"]?.jsonPrimitive?.intOrNull ?: 0,
                windGustsKmh = current["wind_gusts_10m"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                cloudCoverPercent = current["cloud_cover"]?.jsonPrimitive?.intOrNull ?: 0,
                pressureHpa = current["surface_pressure"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                precipitationMm = current["precipitation"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                weatherCode = code,
                conditionLabel = wmoCodeToDescription(code),
                visibilityMeters = visibility
            ).copy(durationMs = durationMs)
        }

        internal fun parseSatelliteAndRadarResponse(
            atmosJson: String,
            rainViewerJson: String?,
            locationName: String,
            latitude: Double,
            longitude: Double,
            layerType: String,
            zoom: Int,
            tileX: Int,
            tileY: Int,
            durationMs: Long = 1L
        ): SatelliteLayerReport {
            val root = Json.parseToJsonElement(atmosJson).jsonObject
            val currentCloud = root["current"]?.jsonObject?.get("cloud_cover")?.jsonPrimitive?.intOrNull ?: 0
            val hourly = root["hourly"]?.jsonObject
            val cloudLow = hourly?.get("cloud_cover_low")?.jsonArray?.firstOrNull()?.jsonPrimitive?.intOrNull ?: 0
            val cloudMid = hourly?.get("cloud_cover_mid")?.jsonArray?.firstOrNull()?.jsonPrimitive?.intOrNull ?: 0
            val cloudHigh = hourly?.get("cloud_cover_high")?.jsonArray?.firstOrNull()?.jsonPrimitive?.intOrNull ?: 0
            val swRad = hourly?.get("shortwave_radiation")?.jsonArray?.firstOrNull()?.jsonPrimitive?.doubleOrNull ?: 0.0
            val dni = hourly?.get("direct_normal_irradiance")?.jsonArray?.firstOrNull()?.jsonPrimitive?.doubleOrNull ?: 0.0

            var radarTileUrl = ""
            var infraredTileUrl = ""
            var frameTime = 0L

            if (!rainViewerJson.isNullOrBlank()) {
                runCatching {
                    val rvRoot = Json.parseToJsonElement(rainViewerJson).jsonObject
                    val host = rvRoot["host"]?.jsonPrimitive?.content?.trimEnd('/') ?: "https://tilecache.rainviewer.com"
                    val radarObj = rvRoot["radar"]?.jsonObject
                    val pastRadar = radarObj?.get("past")?.jsonArray?.lastOrNull()?.jsonObject
                    val satObj = rvRoot["satellite"]?.jsonObject
                    val pastIr = satObj?.get("infrared")?.jsonArray?.lastOrNull()?.jsonObject

                    pastRadar?.get("path")?.jsonPrimitive?.content?.let { path ->
                        radarTileUrl = "$host$path/256/$zoom/$tileX/$tileY/2/1_1.png"
                        frameTime = pastRadar["time"]?.jsonPrimitive?.longOrNull ?: frameTime
                    }
                    pastIr?.get("path")?.jsonPrimitive?.content?.let { path ->
                        infraredTileUrl = "$host$path/256/$zoom/$tileX/$tileY/0/0_0.png"
                        if (frameTime == 0L) {
                            frameTime = pastIr["time"]?.jsonPrimitive?.longOrNull ?: 0L
                        }
                    }
                }
            }

            return SatelliteLayerReport(
                success = true,
                locationName = locationName,
                latitude = root["latitude"]?.jsonPrimitive?.doubleOrNull ?: latitude,
                longitude = root["longitude"]?.jsonPrimitive?.doubleOrNull ?: longitude,
                layerType = layerType,
                cloudTotalPercent = currentCloud,
                cloudLowPercent = cloudLow,
                cloudMidPercent = cloudMid,
                cloudHighPercent = cloudHigh,
                shortwaveRadiationWm2 = swRad,
                directNormalIrradianceWm2 = dni,
                tileZoom = zoom,
                tileX = tileX,
                tileY = tileY,
                radarTileUrl = radarTileUrl,
                infraredTileUrl = infraredTileUrl,
                timestampEpochSec = frameTime,
                durationMs = durationMs
            )
        }

        fun wmoCodeToDescription(code: Int): String = when (code) {
            0 -> "Clear sky"
            1 -> "Mainly clear"
            2 -> "Partly cloudy"
            3 -> "Overcast"
            45, 48 -> "Fog"
            51, 53, 55 -> "Drizzle"
            56, 57 -> "Freezing drizzle"
            61, 63, 65 -> "Rain"
            66, 67 -> "Freezing rain"
            71, 73, 75 -> "Snowfall"
            77 -> "Snow grains"
            80, 81, 82 -> "Rain showers"
            85, 86 -> "Snow showers"
            95 -> "Thunderstorm"
            96, 99 -> "Thunderstorm with hail"
            else -> "Code $code"
        }
    }
}
