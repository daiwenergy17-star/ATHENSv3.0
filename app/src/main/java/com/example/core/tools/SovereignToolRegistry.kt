package com.example.core.tools

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.example.core.media.MediaPipelineManager
import com.example.core.media.YouTubeMusicLauncher
import com.example.core.memory.MemoryIngestResult
import com.example.core.memory.TotalRecallMemoryManager
import com.example.core.telemetry.DeviceTelemetryCollector
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.LocalModelDao
import com.example.data.local.SovereignPreferences
import com.google.ai.edge.litertlm.Tool
import com.google.ai.edge.litertlm.ToolParam
import com.google.ai.edge.litertlm.ToolSet
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class ToolExecutionEvent(
    val toolName: String,
    val argumentsJson: String,
    val resultJson: String,
    val success: Boolean,
    val durationMs: Long
)

class SovereignToolRegistry(
    private val telemetryCollector: DeviceTelemetryCollector,
    private val auditLogDao: AuditLogDao,
    private val localModelDao: LocalModelDao,
    private val preferences: SovereignPreferences,
    private val memoryManager: TotalRecallMemoryManager? = null,
    private val context: Context? = null,
    private val mediaPipelineManager: MediaPipelineManager? = null
) {
    fun geminiToolDeclarations(): JsonArray = buildJsonArray {
        add(buildJsonObject {
            putJsonArray("functionDeclarations") {
                add(buildJsonObject {
                    put("name", "get_device_telemetry")
                    put(
                        "description",
                        "Read real-time Android hardware telemetry: battery percent, charging state, temperature, RAM usage, storage free GB, CPU cores, and network status."
                    )
                })
                add(buildJsonObject {
                    put("name", "get_current_datetime")
                    put(
                        "description",
                        "Get the exact current local date, time, timezone, and Unix epoch timestamp from the Android device."
                    )
                })
                add(buildJsonObject {
                    put("name", "evaluate_math_or_unit")
                    put(
                        "description",
                        "Evaluate arithmetic expressions (e.g. '256 * 1.5 + sqrt(144)') or convert units (e.g. '38.5 C to F', '10 km to mi', '5 gb to mb', '70 kg to lb')."
                    )
                    putJsonObject("parameters") {
                        put("type", "OBJECT")
                        putJsonObject("properties") {
                            putJsonObject("expression") {
                                put("type", "STRING")
                                put("description", "Arithmetic expression or unit conversion string.")
                            }
                        }
                        putJsonArray("required") {
                            add(kotlinx.serialization.json.JsonPrimitive("expression"))
                        }
                    }
                })
                add(buildJsonObject {
                    put("name", "search_audit_logs")
                    put(
                        "description",
                        "Search ATHENS Room Audit Telemetry database for recent tool calls, router events, or AMMS actions."
                    )
                    putJsonObject("parameters") {
                        put("type", "OBJECT")
                        putJsonObject("properties") {
                            putJsonObject("query") {
                                put("type", "STRING")
                                put("description", "Optional keyword filter; empty returns the latest logs.")
                            }
                            putJsonObject("limit") {
                                put("type", "INTEGER")
                                put("description", "Maximum number of audit records to return (1-20).")
                            }
                        }
                    }
                })
                add(buildJsonObject {
                    put("name", "get_model_status")
                    put(
                        "description",
                        "Inspect AMMS local LiteRT-LM model status, active model name/backend, routing policy, and Cloud Gemini REST API configuration."
                    )
                })
                add(buildJsonObject {
                    put("name", "search_total_recall_memory")
                    put(
                        "description",
                        "Search ATHENS Total Recall Memory database (FTS5 + context graph) for past captured notifications, events, or remembered user notes."
                    )
                    putJsonObject("parameters") {
                        put("type", "OBJECT")
                        putJsonObject("properties") {
                            putJsonObject("query") {
                                put("type", "STRING")
                                put("description", "Keywords or topic to search; empty returns the most recent memories.")
                            }
                            putJsonObject("limit") {
                                put("type", "INTEGER")
                                put("description", "Maximum number of memory entries to return (1-15).")
                            }
                        }
                    }
                })
                add(buildJsonObject {
                    put("name", "save_memory_note")
                    put(
                        "description",
                        "Persist an important fact, preference, reminder, or context note from นายท่าน into ATHENS Total Recall Memory."
                    )
                    putJsonObject("parameters") {
                        put("type", "OBJECT")
                        putJsonObject("properties") {
                            putJsonObject("title") {
                                put("type", "STRING")
                                put("description", "Short title for the memory note.")
                            }
                            putJsonObject("content") {
                                put("type", "STRING")
                                put("description", "Detailed fact or instruction to remember.")
                            }
                            putJsonObject("tags") {
                                put("type", "STRING")
                                put("description", "Optional comma-separated tags.")
                            }
                        }
                        putJsonArray("required") {
                            add(kotlinx.serialization.json.JsonPrimitive("title"))
                            add(kotlinx.serialization.json.JsonPrimitive("content"))
                        }
                    }
                })
                add(buildJsonObject {
                    put("name", "play_youtube_music")
                    put(
                        "description",
                        "Launch YouTube Music on Android to play or search for a song, artist, album, or playlist."
                    )
                    putJsonObject("parameters") {
                        put("type", "OBJECT")
                        putJsonObject("properties") {
                            putJsonObject("query") {
                                put("type", "STRING")
                                put("description", "Song, artist, or playlist name to play or search on YouTube Music.")
                            }
                            putJsonObject("is_playlist") {
                                put("type", "BOOLEAN")
                                put("description", "True when requesting a playlist or mix; false for tracks or general search.")
                            }
                        }
                        putJsonArray("required") {
                            add(kotlinx.serialization.json.JsonPrimitive("query"))
                            add(kotlinx.serialization.json.JsonPrimitive("is_playlist"))
                        }
                    }
                })
                add(buildJsonObject {
                    put("name", "summarize_recent_context")
                    put(
                        "description",
                        "Gather and correlate recent Cross-Context Recall memories across Notifications, CameraX/Screen Vision summaries, Media playback, and Manual notes for accurate summarization."
                    )
                    putJsonObject("parameters") {
                        put("type", "OBJECT")
                        putJsonObject("properties") {
                            putJsonObject("topic") {
                                put("type", "STRING")
                                put("description", "Optional topic or keyword to focus the cross-context digest; empty returns the latest events.")
                            }
                            putJsonObject("limit") {
                                put("type", "INTEGER")
                                put("description", "Maximum entries to gather (1-12).")
                            }
                        }
                    }
                })
            }
        })
    }

    suspend fun executeCloudTool(name: String, args: JsonObject): ToolExecutionEvent {
        val start = SystemClock.elapsedRealtime()
        var success = true
        val resultString = try {
            when (name) {
                "get_device_telemetry" -> handleDeviceTelemetry()
                "get_current_datetime" -> handleCurrentDatetime()
                "evaluate_math_or_unit" -> {
                    val expr = args["expression"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    handleMathOrUnit(expr)
                }
                "search_audit_logs" -> {
                    val query = args["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val limit = args["limit"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()?.coerceIn(1, 20) ?: 6
                    handleSearchAuditLogs(query, limit)
                }
                "get_model_status" -> handleModelStatus()
                "search_total_recall_memory" -> {
                    val query = args["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val limit = args["limit"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()?.coerceIn(1, 15) ?: 6
                    handleSearchMemories(query, limit)
                }
                "save_memory_note" -> {
                    val title = args["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val content = args["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val tags = args["tags"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    handleSaveMemory(title, content, tags)
                }
                "play_youtube_music" -> {
                    val query = args["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val isPlaylist = args["is_playlist"]?.jsonPrimitive?.booleanOrNull ?: false
                    handlePlayYouTubeMusic(query, isPlaylist)
                }
                "summarize_recent_context" -> {
                    val topic = args["topic"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val limit = args["limit"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()?.coerceIn(1, 12) ?: 8
                    handleSummarizeRecentContext(topic, limit)
                }
                else -> {
                    success = false
                    """{"error":"Unknown sovereign tool: $name"}"""
                }
            }
        } catch (e: Exception) {
            success = false
            """{"error":"${e.localizedMessage?.replace("\"", "'") ?: "Tool execution failed"}"}"""
        }

        val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
        val argsStr = args.toString()
        auditLogDao.insertLog(
            AuditLogEntity(
                category = "TOOL",
                actionName = name,
                inputPayload = argsStr.take(500),
                outputPayload = resultString.take(1200),
                success = success,
                durationMs = duration
            )
        )
        return ToolExecutionEvent(
            toolName = name,
            argumentsJson = argsStr,
            resultJson = resultString,
            success = success,
            durationMs = duration
        )
    }

    fun createLiteRtToolSet(onToolExecuted: (ToolExecutionEvent) -> Unit = {}): ToolSet {
        return LiteRtSovereignToolSet(onToolExecuted)
    }

    inner class LiteRtSovereignToolSet(
        private val onToolExecuted: (ToolExecutionEvent) -> Unit
    ) : ToolSet {

        @Tool(description = "Read real-time Android hardware telemetry: battery, RAM, storage, CPU, and network.")
        fun get_device_telemetry(): String = executeSync("get_device_telemetry", "{}") {
            handleDeviceTelemetry()
        }

        @Tool(description = "Get the exact current local date, time, timezone, and Unix timestamp.")
        fun get_current_datetime(): String = executeSync("get_current_datetime", "{}") {
            handleCurrentDatetime()
        }

        @Tool(description = "Evaluate an arithmetic expression or unit conversion string.")
        fun evaluate_math_or_unit(
            @ToolParam(description = "Expression such as '42 * 3.5' or '38 C to F'.")
            expression: String
        ): String = executeSync("evaluate_math_or_unit", """{"expression":"$expression"}""") {
            handleMathOrUnit(expression)
        }

        @Tool(description = "Search ATHENS audit telemetry logs for recent actions.")
        fun search_audit_logs(
            @ToolParam(description = "Keyword filter, or empty string for latest entries.")
            query: String
        ): String = executeSync("search_audit_logs", """{"query":"$query"}""") {
            handleSearchAuditLogs(query, 6)
        }

        @Tool(description = "Get current AMMS local model and Cloud Gemini router status.")
        fun get_model_status(): String = executeSync("get_model_status", "{}") {
            handleModelStatus()
        }

        @Tool(description = "Search ATHENS Total Recall Memory for past notifications or remembered notes.")
        fun search_total_recall_memory(
            @ToolParam(description = "Search query or empty string for recent memories.")
            query: String
        ): String = executeSync("search_total_recall_memory", """{"query":"$query"}""") {
            handleSearchMemories(query, 6)
        }

        @Tool(description = "Save a fact or note into ATHENS Total Recall Memory.")
        fun save_memory_note(
            @ToolParam(description = "Short memory title.")
            title: String,
            @ToolParam(description = "Details to remember.")
            content: String
        ): String = executeSync("save_memory_note", """{"title":"$title"}""") {
            handleSaveMemory(title, content, "manual")
        }

        @Tool(description = "Launch YouTube Music on Android to search or play music or playlists.")
        fun play_youtube_music(
            @ToolParam(description = "Song, artist, or playlist query.")
            query: String,
            @ToolParam(description = "True for playlist search, false otherwise.")
            is_playlist: Boolean
        ): String = executeSync("play_youtube_music", """{"query":"$query","is_playlist":$is_playlist}""") {
            handlePlayYouTubeMusic(query, is_playlist)
        }

        @Tool(description = "Gather recent cross-context memories across notifications, vision, and notes.")
        fun summarize_recent_context(
            @ToolParam(description = "Topic keyword or empty for latest context.")
            topic: String
        ): String = executeSync("summarize_recent_context", """{"topic":"$topic"}""") {
            handleSummarizeRecentContext(topic, 8)
        }

        private fun executeSync(
            name: String,
            argsJson: String,
            block: suspend () -> String
        ): String {
            return runBlocking {
                val start = SystemClock.elapsedRealtime()
                var success = true
                val output = try {
                    block()
                } catch (e: Exception) {
                    success = false
                    """{"error":"${e.localizedMessage ?: "Execution error"}"}"""
                }
                val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                auditLogDao.insertLog(
                    AuditLogEntity(
                        category = "TOOL",
                        actionName = "$name [LiteRT]",
                        inputPayload = argsJson,
                        outputPayload = output.take(1200),
                        success = success,
                        durationMs = duration
                    )
                )
                onToolExecuted(
                    ToolExecutionEvent(
                        toolName = name,
                        argumentsJson = argsJson,
                        resultJson = output,
                        success = success,
                        durationMs = duration
                    )
                )
                output
            }
        }
    }

    internal fun handleDeviceTelemetry(): String {
        val t = telemetryCollector.capture()
        return buildJsonObject {
            put("deviceModel", t.deviceModel)
            put("androidVersion", t.androidVersion)
            put("cpuCores", t.cpuCores)
            put("availableRamMb", t.availableRamMb)
            put("totalRamMb", t.totalRamMb)
            put("ramUsagePercent", t.ramUsagePercent)
            put("isLowMemory", t.isLowMemory)
            put("freeStorageGb", t.freeStorageGb)
            put("totalStorageGb", t.totalStorageGb)
            put("batteryPercent", t.batteryPercent)
            put("isCharging", t.isCharging)
            put("batteryTempCelsius", t.batteryTempCelsius)
            put("networkStatus", t.networkStatus)
            put("isOnline", t.isOnline)
        }.toString()
    }

    internal fun handleCurrentDatetime(): String {
        val now = Date()
        val tz = TimeZone.getDefault()
        val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply {
            timeZone = tz
        }
        val readableFormat = SimpleDateFormat("EEEE, d MMM yyyy HH:mm:ss", Locale.ENGLISH).apply {
            timeZone = tz
        }
        return buildJsonObject {
            put("iso8601", isoFormat.format(now))
            put("readable", readableFormat.format(now))
            put("timezone", tz.id)
            put("unixEpochMs", now.time)
        }.toString()
    }

    internal fun handleMathOrUnit(rawExpression: String): String {
        val expr = rawExpression.trim()
        if (expr.isEmpty()) {
            return """{"error":"Empty expression provided."}"""
        }

        val unitRegex = Regex(
            """^\s*([-+]?\d+(?:\.\d+)?)\s*([a-zA-Z]+)\s+(?:to|in)\s+([a-zA-Z]+)\s*$""",
            RegexOption.IGNORE_CASE
        )
        val unitMatch = unitRegex.matchEntire(expr)
        if (unitMatch != null) {
            val value = unitMatch.groupValues[1].toDouble()
            val from = unitMatch.groupValues[2].lowercase(Locale.US)
            val to = unitMatch.groupValues[3].lowercase(Locale.US)
            val converted = convertUnits(value, from, to)
            return if (converted != null) {
                buildJsonObject {
                    put("input", expr)
                    put("result", Math.round(converted * 10000.0) / 10000.0)
                    put("unit", to)
                }.toString()
            } else {
                """{"error":"Unsupported unit conversion: $from -> $to"}"""
            }
        }

        val result = MathExpressionEvaluator.evaluate(expr)
        return buildJsonObject {
            put("expression", expr)
            put("result", result)
        }.toString()
    }

    private suspend fun handleSearchAuditLogs(query: String, limit: Int): String {
        val logs = if (query.isBlank()) {
            auditLogDao.getLatestLogs(limit)
        } else {
            auditLogDao.searchLogs(query.trim(), limit)
        }
        val arr = buildJsonArray {
            logs.forEach { log ->
                add(buildJsonObject {
                    put("id", log.id)
                    put("category", log.category)
                    put("actionName", log.actionName)
                    put("success", log.success)
                    put("durationMs", log.durationMs)
                    put("outputPreview", log.outputPayload.take(180))
                    put("timestamp", log.timestamp)
                })
            }
        }
        return buildJsonObject {
            put("count", logs.size)
            put("logs", arr)
        }.toString()
    }

    private suspend fun handleModelStatus(): String {
        val settings = preferences.currentSettings()
        val activeLocal = localModelDao.getActiveModel()
        return buildJsonObject {
            put("routingPolicy", settings.routingPolicy.name)
            put("sovereignOverrideEnabled", settings.sovereignOverrideEnabled)
            put("automaticToolCalling", settings.automaticToolCalling)
            put("cloudGeminiModel", settings.geminiModelId)
            put("cloudAuthMode", "Direct Gemini REST API Key")
            put("cloudReady", settings.hasValidGeminiKey)
            put("activeLocalModelName", activeLocal?.name ?: "NONE")
            put("activeLocalModelStatus", activeLocal?.status ?: "UNLOADED")
            put("activeLocalBackend", activeLocal?.backend ?: settings.preferredBackend)
        }.toString()
    }

    private suspend fun handleSearchMemories(query: String, limit: Int): String {
        val mgr = memoryManager ?: return """{"error":"Total Recall Memory manager not initialized"}"""
        val hits = mgr.searchMemories(query, limit)
        val timeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val arr = buildJsonArray {
            hits.forEach { m ->
                add(buildJsonObject {
                    put("id", m.id)
                    put("sourceType", m.sourceType)
                    put("app", m.sourceAppLabel)
                    put("title", m.title)
                    put("content", m.content.take(260))
                    put("tags", m.tags)
                    put("recordedAt", timeFmt.format(Date(m.createdAt)))
                })
            }
        }
        return buildJsonObject {
            put("count", hits.size)
            put("memories", arr)
        }.toString()
    }

    private suspend fun handleSaveMemory(title: String, content: String, tags: String): String {
        val mgr = memoryManager ?: return """{"error":"Total Recall Memory manager not initialized"}"""
        return when (
            val res = mgr.saveManualOrSystemMemory(
                title = title,
                content = content,
                sourceType = "MANUAL",
                tags = tags.ifBlank { "manual,voice" }
            )
        ) {
            is MemoryIngestResult.Stored -> buildJsonObject {
                put("saved", true)
                put("memoryId", res.memoryId)
                put("linkedCount", res.linkedCount)
            }.toString()
            is MemoryIngestResult.Skipped -> buildJsonObject {
                put("saved", false)
                put("reason", res.reason)
            }.toString()
        }
    }

    internal fun buildYouTubeMusicIntent(
        query: String,
        isPlaylist: Boolean,
        preferNativePackage: Boolean = true
    ): Intent = YouTubeMusicLauncher.buildIntent(query, isPlaylist, preferNativePackage)

    private suspend fun handlePlayYouTubeMusic(query: String, isPlaylist: Boolean): String {
        val result = if (mediaPipelineManager != null) {
            mediaPipelineManager.playYouTubeMusic(query, isPlaylist)
        } else {
            val appContext = context
                ?: throw IllegalStateException("Android Context is unavailable for launching YouTube Music Intent.")
            YouTubeMusicLauncher.launch(appContext, query, isPlaylist)
        }

        return buildJsonObject {
            put("launched", result.launched)
            put("query", result.query)
            put("is_playlist", result.isPlaylist)
            put("target", result.target)
            put("uri", result.uri)
            put("confirmation", result.confirmationMessage)
        }.toString()
    }

    private suspend fun handleSummarizeRecentContext(topic: String, limit: Int): String {
        val mgr = memoryManager ?: return """{"error":"Total Recall Memory manager not initialized"}"""
        val items = mgr.summarizeRecentContext(topic, limit)
        val timeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val modalities = items.map { it.memory.sourceType }.distinct()
        val arr = buildJsonArray {
            items.forEach { item ->
                val m = item.memory
                add(buildJsonObject {
                    put("id", m.id)
                    put("sourceType", m.sourceType)
                    put("app", m.sourceAppLabel)
                    put("title", m.title)
                    put("content", m.content.take(260))
                    put("tags", m.tags)
                    put("linkedEdges", item.relatedLinksCount)
                    put("recordedAt", timeFmt.format(Date(m.createdAt)))
                })
            }
        }
        return buildJsonObject {
            put("topic", topic)
            put("count", items.size)
            put("modalities", modalities.joinToString(","))
            put("entries", arr)
        }.toString()
    }

    companion object {
        const val YOUTUBE_MUSIC_PACKAGE = YouTubeMusicLauncher.YOUTUBE_MUSIC_PACKAGE
    }

    private fun convertUnits(value: Double, from: String, to: String): Double? {
        return when (from to to) {
            "c" to "f", "celsius" to "fahrenheit" -> (value * 9.0 / 5.0) + 32.0
            "f" to "c", "fahrenheit" to "celsius" -> (value - 32.0) * 5.0 / 9.0
            "km" to "mi" -> value * 0.621371
            "mi" to "km" -> value / 0.621371
            "kg" to "lb" -> value * 2.20462
            "lb" to "kg" -> value / 2.20462
            "gb" to "mb" -> value * 1024.0
            "mb" to "gb" -> value / 1024.0
            "tb" to "gb" -> value * 1024.0
            "gb" to "tb" -> value / 1024.0
            else -> null
        }
    }
}

internal object MathExpressionEvaluator {
    fun evaluate(input: String): Double = Parser(input).parse()

    private class Parser(private val input: String) {
        private var pos = -1
        private var ch = 0

        fun parse(): Double {
            nextChar()
            val value = parseExpression()
            while (ch == ' '.code) nextChar()
            if (pos < input.length) {
                throw IllegalArgumentException("Unexpected trailing input at position $pos")
            }
            return value
        }

        private fun nextChar() {
            ch = if (++pos < input.length) input[pos].code else -1
        }

        private fun eat(charToEat: Int): Boolean {
            while (ch == ' '.code) nextChar()
            if (ch == charToEat) {
                nextChar()
                return true
            }
            return false
        }

        private fun parseExpression(): Double {
            var x = parseTerm()
            while (true) {
                x = when {
                    eat('+'.code) -> x + parseTerm()
                    eat('-'.code) -> x - parseTerm()
                    else -> return x
                }
            }
        }

        private fun parseTerm(): Double {
            var x = parseFactor()
            while (true) {
                x = when {
                    eat('*'.code) -> x * parseFactor()
                    eat('/'.code) -> {
                        val divisor = parseFactor()
                        require(divisor != 0.0) { "Division by zero" }
                        x / divisor
                    }
                    eat('%'.code) -> x % parseFactor()
                    else -> return x
                }
            }
        }

        private fun parseFactor(): Double {
            if (eat('+'.code)) return parseFactor()
            if (eat('-'.code)) return -parseFactor()

            var x: Double
            val startPos = pos
            if (eat('('.code)) {
                x = parseExpression()
                require(eat(')'.code)) { "Missing closing parenthesis" }
            } else if ((ch in '0'.code..'9'.code) || ch == '.'.code) {
                while ((ch in '0'.code..'9'.code) || ch == '.'.code) nextChar()
                x = input.substring(startPos, pos).toDouble()
            } else if (ch in 'a'.code..'z'.code || ch in 'A'.code..'Z'.code) {
                while (ch in 'a'.code..'z'.code || ch in 'A'.code..'Z'.code) nextChar()
                val func = input.substring(startPos, pos).lowercase(Locale.US)
                x = parseFactor()
                x = when (func) {
                    "sqrt" -> sqrt(x)
                    "sin" -> sin(Math.toRadians(x))
                    "cos" -> cos(Math.toRadians(x))
                    else -> throw IllegalArgumentException("Unknown function: $func")
                }
            } else {
                throw IllegalArgumentException("Unexpected character: ${ch.toChar()}")
            }

            if (eat('^'.code)) x = x.pow(parseFactor())
            return x
        }
    }
}
