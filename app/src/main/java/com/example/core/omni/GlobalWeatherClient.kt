package com.example.core.omni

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
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

class GlobalWeatherClient(
    private val auditLogDao: AuditLogDao,
    sensoryCortexManager: SensoryCortexManager? = null,
    private val baseClient: OkHttpClient? = null,
    private val geocodingBaseUrl: String = DEFAULT_GEOCODING_URL,
    private val forecastBaseUrl: String = DEFAULT_FORECAST_URL,
    rainViewerBaseUrl: String = DEFAULT_RAINVIEWER_URL
) {
    private val client: OkHttpClient by lazy { baseClient ?: OkHttpClient.Builder().dns(AthensBoundedDns).build() }

    suspend fun getGlobalWeather(
        locationOrCoords: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): GlobalWeatherReport {
        val start = SystemClock.elapsedRealtime()
        val effectiveTimeout = normalizeTimeoutMs(timeoutMs)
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

    companion object {
        const val DEFAULT_TIMEOUT_MS = 12_000L
        private const val MIN_TIMEOUT_MS = 250L
        private const val MAX_TIMEOUT_MS = 15_000L

        internal fun normalizeTimeoutMs(timeoutMs: Long): Long =
            timeoutMs.coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)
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
