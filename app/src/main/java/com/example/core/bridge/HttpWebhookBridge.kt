package com.example.core.bridge

import android.os.SystemClock
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.SovereignPreferences
import com.example.core.network.AthensBoundedDns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Locale
import java.util.concurrent.TimeUnit

data class WebhookResult(
    val success: Boolean,
    val statusCode: Int,
    val url: String,
    val method: String,
    val responseBody: String,
    val durationMs: Long,
    val errorMessage: String = ""
)

class HttpWebhookBridge(
    private val preferences: SovereignPreferences,
    private val auditLogDao: AuditLogDao,
    private val baseClient: OkHttpClient? = null
) {
    private val lazyBaseClient: OkHttpClient by lazy { baseClient ?: OkHttpClient() }
    suspend fun executeRequest(
        url: String,
        method: String = "POST",
        bodyJson: String = "",
        headersJson: String = "",
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): WebhookResult {
        val start = SystemClock.elapsedRealtime()
        val effectiveTimeout = timeoutMs.coerceIn(250L, 30_000L)
        val normalizedMethod = method.trim().uppercase(Locale.US).ifBlank { "POST" }
        val settings = preferences.currentSettings()
        val resolvedUrl = resolveTargetUrl(url, settings.defaultWebhookBaseUrl)

        if (resolvedUrl.isBlank() ||
            (!resolvedUrl.startsWith("http://", ignoreCase = true) &&
                !resolvedUrl.startsWith("https://", ignoreCase = true))
        ) {
            val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            val err = "URL ไม่ถูกต้องหรือยังไม่ได้ตั้งค่า Webhook Base URL ครับนายท่าน ($resolvedUrl)"
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "BRIDGE",
                    actionName = "http_webhook",
                    inputPayload = "$normalizedMethod ${url.take(180)}",
                    outputPayload = err,
                    success = false,
                    durationMs = duration
                )
            )
            return WebhookResult(
                success = false,
                statusCode = 0,
                url = resolvedUrl.ifBlank { url },
                method = normalizedMethod,
                responseBody = "",
                durationMs = duration,
                errorMessage = err
            )
        }

        val parsedHeaders = parseHeadersJson(headersJson)
        val result = try {
            withTimeout(effectiveTimeout) {
                withContext(Dispatchers.IO) {
                    val callClient = lazyBaseClient.newBuilder()
                         .dns(AthensBoundedDns)
                        .callTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
                        .connectTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
                        .readTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
                        .writeTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
                        .build()

                    val requestBuilder = Request.Builder().url(resolvedUrl)
                    var hasAuthHeader = false
                    parsedHeaders.forEach { (k, v) ->
                        if (k.equals("Authorization", ignoreCase = true)) {
                            hasAuthHeader = true
                        }
                        requestBuilder.addHeader(k, v)
                    }
                    if (!hasAuthHeader && settings.defaultWebhookToken.isNotBlank()) {
                        requestBuilder.addHeader("Authorization", "Bearer ${settings.defaultWebhookToken}")
                    }

                    val requiresBody = normalizedMethod in setOf("POST", "PUT", "PATCH")
                    val mediaType = "application/json; charset=utf-8".toMediaType()
                    val bodyPayload = if (requiresBody) {
                        bodyJson.ifBlank { "{}" }.toRequestBody(mediaType)
                    } else if (normalizedMethod == "DELETE" && bodyJson.isNotBlank()) {
                        bodyJson.toRequestBody(mediaType)
                    } else {
                        null
                    }

                    when (normalizedMethod) {
                        "GET" -> requestBuilder.get()
                        "DELETE" -> if (bodyPayload != null) requestBuilder.delete(bodyPayload) else requestBuilder.delete()
                        "PUT" -> requestBuilder.put(bodyPayload!!)
                        "PATCH" -> requestBuilder.patch(bodyPayload!!)
                        else -> requestBuilder.post(bodyPayload!!)
                    }

                    callClient.newCall(requestBuilder.build()).execute().use { response ->
                        val responseText = runCatching {
                            response.body?.string().orEmpty().take(MAX_BODY_CHARS)
                        }.getOrDefault("")
                        val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                        WebhookResult(
                            success = response.isSuccessful,
                            statusCode = response.code,
                            url = resolvedUrl,
                            method = normalizedMethod,
                            responseBody = responseText,
                            durationMs = duration,
                            errorMessage = if (response.isSuccessful) "" else "HTTP ${response.code}: ${response.message}"
                        )
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            WebhookResult(
                success = false,
                statusCode = 0,
                url = resolvedUrl,
                method = normalizedMethod,
                responseBody = "",
                durationMs = duration,
                errorMessage = t.localizedMessage ?: "HTTP Webhook execution failed"
            )
        }

        auditLogDao.insertLog(
            AuditLogEntity(
                category = "BRIDGE",
                actionName = "http_webhook",
                inputPayload = "$normalizedMethod ${resolvedUrl.take(180)} body=${bodyJson.take(180)}",
                outputPayload = if (result.success) {
                    "HTTP ${result.statusCode}: ${result.responseBody.take(400)}"
                } else {
                    result.errorMessage.take(400)
                },
                success = result.success,
                durationMs = result.durationMs
            )
        )
        return result
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 3_000L
        private const val MAX_BODY_CHARS = 4096

        internal fun resolveTargetUrl(rawUrl: String, defaultBaseUrl: String): String {
            val clean = rawUrl.trim()
            if (clean.startsWith("http://", ignoreCase = true) ||
                clean.startsWith("https://", ignoreCase = true)
            ) {
                return clean
            }
            val base = defaultBaseUrl.trim().trimEnd('/')
            if (base.isBlank()) return clean
            if (clean.isBlank()) return base
            val suffix = if (clean.startsWith("/")) clean else "/$clean"
            return "$base$suffix"
        }

        internal fun parseHeadersJson(headersJson: String): Map<String, String> {
            val clean = headersJson.trim()
            if (clean.isBlank()) return emptyMap()
            return runCatching {
                val obj = Json.parseToJsonElement(clean).jsonObject
                obj.entries.mapNotNull { (k, v) ->
                    val value = runCatching { v.jsonPrimitive.contentOrNull }.getOrNull()
                    if (k.isNotBlank() && value != null) k to value else null
                }.toMap()
            }.getOrDefault(emptyMap())
        }
    }
}
