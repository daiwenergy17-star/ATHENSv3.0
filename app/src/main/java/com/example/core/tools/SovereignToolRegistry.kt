package com.example.core.tools

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.example.core.autonomous.AutonomousTaskPlanner
import com.example.core.autonomous.AutonomousWorkScheduler
import com.example.core.autonomous.DynamicScriptSandbox
import com.example.core.autonomous.SandboxExecutionRequest
import com.example.core.autonomous.SandboxLanguage
import com.example.core.bridge.HttpWebhookBridge
import com.example.core.bridge.MqttIoTBridge
import com.example.core.bridge.MqttPublishRequest
import com.example.core.bridge.TermuxSshBridge
import com.example.core.automation.CrossAppAutomationController
import com.example.core.automation.SystemIntentController
import com.example.core.media.MediaPipelineManager
import com.example.core.media.YouTubeMusicLauncher
import com.example.core.memory.MemoryIngestResult
import com.example.core.memory.TotalRecallMemoryManager
import com.example.core.protocol.ProtocolEngine
import com.example.core.protocol.ProtocolJsonCodec
import com.example.core.proactive.ProactiveAlertBus
import com.example.core.telemetry.DeviceTelemetryCollector
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.LocalModelDao
import com.example.data.local.ProtocolDao
import com.example.data.local.ProtocolEntity
import com.example.data.local.SovereignPreferences
import com.google.ai.edge.litertlm.Tool
import com.google.ai.edge.litertlm.ToolParam
import com.google.ai.edge.litertlm.ToolSet
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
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

/**
 * Normalize values crossing the LiteRT-LM tool boundary.
 * LiteRT-LM does not accept Kotlin Long values in structured payloads.
 */
internal fun sanitizePayload(data: Any?): Any? = when (data) {
    null -> null
    is Long -> data.toString()
    is Int, is Float, is Double, is Boolean, is String -> data
    is Map<*, *> -> data.entries.associate { (key, value) ->
        key.toString() to sanitizePayload(value)
    }
    is Iterable<*> -> data.map { sanitizePayload(it) }
    is Array<*> -> data.map { sanitizePayload(it) }
    else -> data.toString()
}

class SovereignToolRegistry(
    private val telemetryCollector: DeviceTelemetryCollector,
    private val auditLogDao: AuditLogDao,
    private val localModelDao: LocalModelDao,
    private val preferences: SovereignPreferences,
    private val memoryManager: TotalRecallMemoryManager? = null,
    private val context: Context? = null,
    private val mediaPipelineManager: MediaPipelineManager? = null,
    private val protocolEngine: ProtocolEngine? = null,
    private val protocolDao: ProtocolDao? = null,
    private val httpWebhookBridge: HttpWebhookBridge? = null,
    private val termuxSshBridge: TermuxSshBridge? = null,
    private val automationController: CrossAppAutomationController? = null,
    private val systemIntentController: SystemIntentController? = null,
    private val mqttIoTBridge: MqttIoTBridge? = null,
    private val dynamicScriptSandbox: DynamicScriptSandbox? = null,
    private val autonomousTaskPlanner: AutonomousTaskPlanner? = null,
    private val autonomousWorkScheduler: AutonomousWorkScheduler? = null
) {
    private val effectiveSandbox: DynamicScriptSandbox by lazy {
        dynamicScriptSandbox ?: DynamicScriptSandbox(
            telemetryCollector = telemetryCollector,
            auditLogDao = auditLogDao,
            memoryManager = memoryManager,
            protocolEngine = protocolEngine,
            httpWebhookBridge = httpWebhookBridge,
            termuxSshBridge = termuxSshBridge,
            toolExecutor = { toolName, args, offline ->
                if (offline) executeOfflineTool(toolName, args) else executeCloudTool(toolName, args)
            }
        )
    }

    private val effectivePlanner: AutonomousTaskPlanner by lazy {
        autonomousTaskPlanner ?: AutonomousTaskPlanner(
            auditLogDao = auditLogDao,
            dynamicScriptSandbox = effectiveSandbox,
            memoryManager = memoryManager,
            protocolEngine = protocolEngine,
            httpWebhookBridge = httpWebhookBridge,
            termuxSshBridge = termuxSshBridge,
            toolExecutor = { toolName, args, offline ->
                if (offline) executeOfflineTool(toolName, args) else executeCloudTool(toolName, args)
            }
        )
    }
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
                add(buildJsonObject {
                    put("name", "list_protocols")
                    put(
                        "description",
                        "List all saved ATHENS macro Protocols including their names, aliases, execution mode, and step counts."
                    )
                })
                add(buildJsonObject {
                    put("name", "run_protocol")
                    put(
                        "description",
                        "Execute an ATHENS macro Protocol (multi-step routine such as Morning Briefing, Focus Vibes, System Sweep, or custom user macros) immediately."
                    )
                    putJsonObject("parameters") {
                        put("type", "OBJECT")
                        putJsonObject("properties") {
                            putJsonObject("protocol_name") {
                                put("type", "STRING")
                                put("description", "Protocol ID, exact name, or Thai/English alias (e.g. 'Morning Briefing', 'สรุปเช้า', 'Focus Vibes').")
                            }
                        }
                        putJsonArray("required") {
                            add(kotlinx.serialization.json.JsonPrimitive("protocol_name"))
                        }
                    }
                })
                add(buildJsonObject {
                    put("name", "create_protocol")
                    put(
                        "description",
                        "Create and save a reusable multi-step ATHENS macro Protocol in Room database."
                    )
                    putJsonObject("parameters") {
                        put("type", "OBJECT")
                        putJsonObject("properties") {
                            putJsonObject("name") {
                                put("type", "STRING")
                                put("description", "Human-friendly Protocol name.")
                            }
                            putJsonObject("description") {
                                put("type", "STRING")
                                put("description", "Short description of what this macro automates.")
                            }
                            putJsonObject("steps_json") {
                                put("type", "STRING")
                                put("description", "JSON array of ProtocolStep objects with fields like type (TELEMETRY, DATETIME, RECALL_DIGEST, MODEL_STATUS, YOUTUBE_MUSIC, HTTP_WEBHOOK, SSH_COMMAND, SPEAK_SUMMARY), label, queryOrTopic, url, httpMethod, bodyJson, sshCommand.")
                            }
                            putJsonObject("run_concurrently") {
                                put("type", "BOOLEAN")
                                put("description", "True to run independent steps in parallel; false for sequential execution.")
                            }
                            putJsonObject("speak_summary") {
                                put("type", "BOOLEAN")
                                put("description", "True to speak the aggregated result summary via TTS.")
                            }
                        }
                        putJsonArray("required") {
                            add(kotlinx.serialization.json.JsonPrimitive("name"))
                            add(kotlinx.serialization.json.JsonPrimitive("steps_json"))
                        }
                    }
                })
                add(buildJsonObject {
                    put("name", "http_webhook_request")
                    put(
                        "description",
                        "Send a real HTTP/Webhook request (GET, POST, PUT, PATCH, DELETE) to Smart Home / Home Assistant / IoT devices or a local Termux HTTP server."
                    )
                    putJsonObject("parameters") {
                        put("type", "OBJECT")
                        putJsonObject("properties") {
                            putJsonObject("url") {
                                put("type", "STRING")
                                put("description", "Full http/https URL or relative endpoint path if a default Webhook Base URL is configured.")
                            }
                            putJsonObject("method") {
                                put("type", "STRING")
                                put("description", "HTTP method: GET, POST, PUT, PATCH, or DELETE (defaults to POST).")
                            }
                            putJsonObject("body_json") {
                                put("type", "STRING")
                                put("description", "Optional JSON request body string.")
                            }
                            putJsonObject("headers_json") {
                                put("type", "STRING")
                                put("description", "Optional JSON object string of custom HTTP headers.")
                            }
                        }
                        putJsonArray("required") {
                            add(kotlinx.serialization.json.JsonPrimitive("url"))
                        }
                    }
                })
                add(buildJsonObject {
                    put("name", "execute_ssh_command")
                    put(
                        "description",
                        "Execute a shell command over SSH against Termux (e.g. 127.0.0.1:8022), a local workstation, or a remote Linux server."
                    )
                    putJsonObject("parameters") {
                        put("type", "OBJECT")
                        putJsonObject("properties") {
                            putJsonObject("command") {
                                put("type", "STRING")
                                put("description", "Shell command to execute remotely or in Termux.")
                            }
                            putJsonObject("host") {
                                put("type", "STRING")
                                put("description", "Optional SSH host/IP; empty falls back to saved Bridge SSH Host.")
                            }
                            putJsonObject("port") {
                                put("type", "INTEGER")
                                put("description", "Optional SSH port (e.g. 8022 for Termux, 22 for Linux); 0 uses saved Bridge port.")
                            }
                            putJsonObject("username") {
                                put("type", "STRING")
                                put("description", "Optional SSH username; empty uses saved Bridge username.")
                            }
                            putJsonObject("password") {
                                put("type", "STRING")
                                put("description", "Optional SSH password; empty uses saved Bridge credentials.")
                            }
                        }
                        putJsonArray("required") {
                            add(kotlinx.serialization.json.JsonPrimitive("command"))
                        }
                    }
                })
                add(buildJsonObject {
                    put("name", "read_screen_ui")
                    put("description", "Read a compact, bounded summary of the active app UI. Password fields are excluded. Requires ATHENS Accessibility Service enabled.")
                })
                add(buildJsonObject {
                    put("name", "click_ui_element")
                    put("description", "Click a visible clickable UI element by its text or content description.")
                    putJsonObject("parameters") { put("type", "OBJECT"); putJsonObject("properties") { putJsonObject("query") { put("type", "STRING"); put("description", "Visible label to click.") } }; putJsonArray("required") { add(kotlinx.serialization.json.JsonPrimitive("query")) } }
                })
                add(buildJsonObject {
                    put("name", "input_ui_text")
                    put("description", "Enter text into a focused editable field. Password fields are never targeted and input is redacted from audit logs.")
                    putJsonObject("parameters") { put("type", "OBJECT"); putJsonObject("properties") { putJsonObject("text") { put("type", "STRING") }; putJsonObject("label") { put("type", "STRING") } }; putJsonArray("required") { add(kotlinx.serialization.json.JsonPrimitive("text")) } }
                })
                add(buildJsonObject {
                    put("name", "scroll_screen")
                    put("description", "Scroll the active screen forward or backward.")
                    putJsonObject("parameters") { put("type", "OBJECT"); putJsonObject("properties") { putJsonObject("direction") { put("type", "STRING"); put("enum", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("forward")); add(kotlinx.serialization.json.JsonPrimitive("backward")) }) } }; putJsonArray("required") { add(kotlinx.serialization.json.JsonPrimitive("direction")) } }
                })
                add(buildJsonObject {
                    put("name", "global_nav_action")
                    put("description", "Perform Android system navigation BACK, HOME, RECENTS, or NOTIFICATIONS.")
                    putJsonObject("parameters") { put("type", "OBJECT"); putJsonObject("properties") { putJsonObject("action") { put("type", "STRING"); put("enum", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("BACK")); add(kotlinx.serialization.json.JsonPrimitive("HOME")); add(kotlinx.serialization.json.JsonPrimitive("RECENTS")); add(kotlinx.serialization.json.JsonPrimitive("NOTIFICATIONS")) }) } }; putJsonArray("required") { add(kotlinx.serialization.json.JsonPrimitive("action")) } }
                })
                add(buildJsonObject {
                    put("name", "open_app")
                    put("description", "Launch an installed Android app by package name or visible app label.")
                    putJsonObject("parameters") { put("type", "OBJECT"); putJsonObject("properties") { putJsonObject("package_or_name") { put("type", "STRING") } }; putJsonArray("required") { add(kotlinx.serialization.json.JsonPrimitive("package_or_name")) } }
                })
                add(functionTool("dial_phone", "Open the Android dialer with a phone number.", listOf(Triple("phone_number", "STRING", "Phone number to dial."))))
                add(functionTool("send_sms", "Open the SMS composer with recipient and prefilled message; it does not send automatically.", listOf(Triple("phone_number", "STRING", "Recipient phone number."), Triple("message", "STRING", "Message body."))))
                add(functionTool("open_navigation", "Open a navigation app with a destination.", listOf(Triple("destination", "STRING", "Place name or address."))))
                add(functionTool("set_alarm", "Open Android alarm clock to create an alarm.", listOf(Triple("hour", "INTEGER", "Hour 0-23."), Triple("minute", "INTEGER", "Minute 0-59."), Triple("label", "STRING", "Alarm label."))))
                add(functionTool("create_calendar_event", "Open calendar editor with event title and epoch-millisecond times.", listOf(Triple("title", "STRING", "Event title."), Triple("begin_millis", "INTEGER", "Start epoch milliseconds."), Triple("end_millis", "INTEGER", "End epoch milliseconds."))))
                add(functionTool("get_upcoming_calendar_events", "Read today's and tomorrow's calendar events. If READ_CALENDAR is not granted, return permission guidance without crashing.", emptyList()))
                add(functionTool("test_proactive_alert", "ทดสอบระบบแจ้งเตือนเชิงรุก: publish a diagnostic event to the ATHENS Floating HUD and TTS pipeline.", emptyList()))
                add(functionTool("query_knowledge_graph", "Search ATHENS predictive knowledge graph and return related entities and weighted relationships.", listOf(Triple("query", "STRING", "Entity name or topic to search."))))
                add(functionTool("upsert_knowledge_relation", "Store a relationship between two knowledge entities.", listOf(Triple("subject", "STRING", "Source entity name."), Triple("relation", "STRING", "Relationship label."), Triple("target", "STRING", "Target entity name."), Triple("weight", "NUMBER", "Relationship strength from 0 to 1."))))
                add(functionTool("publish_mqtt_message", "Publish an MQTT 3.1.1 message over TCP/TLS with QoS 0/1 and bounded timeout.", listOf(Triple("host", "STRING", "Broker host."), Triple("port", "INTEGER", "Broker port."), Triple("topic", "STRING", "MQTT topic."), Triple("payload", "STRING", "Message payload."), Triple("username", "STRING", "Optional username."), Triple("password", "STRING", "Optional password."), Triple("qos", "INTEGER", "QoS 0 or 1."), Triple("use_tls", "BOOLEAN", "Use TLS."), Triple("timeout_ms", "INTEGER", "Timeout 500-30000 ms.")), listOf("host", "topic", "payload")))
                add(functionTool(
                    name = "run_autonomous_task",
                    description = "Plan and autonomously execute a multi-step R&D or system workflow across tools, protocols, sandbox scripts, and bridges with transient retries and timeout guards (immediately or queued in background WorkManager).",
                    properties = listOf(
                        Triple("goal", "STRING", "High-level R&D or operational goal in Thai or English."),
                        Triple("steps_json", "STRING", "Optional JSON array of AutonomousPlanStep objects to override auto-decomposition."),
                        Triple("run_in_background", "BOOLEAN", "True to enqueue asynchronously via WorkManager; false to run immediately and return report."),
                        Triple("timeout_ms", "INTEGER", "Optional overall timeout in milliseconds (1000-180000).")
                    ),
                    required = listOf("goal")
                ))
                add(functionTool(
                    name = "execute_sandbox_script",
                    description = "Execute a dynamic ATHENS_SCRIPT, COMMAND_PIPELINE, or TERMUX_SSH script/command inside a strictly bounded timeout sandbox with AuditLog telemetry.",
                    properties = listOf(
                        Triple("script", "STRING", "Script source code or command pipeline lines to execute."),
                        Triple("language", "STRING", "Sandbox language: ATHENS_SCRIPT, COMMAND_PIPELINE, or TERMUX_SSH."),
                        Triple("timeout_ms", "INTEGER", "Timeout in milliseconds (100-30000, default 5000)."),
                        Triple("inputs_json", "STRING", "Optional JSON object of scalar input variables for ATHENS_SCRIPT.")
                    ),
                    required = listOf("script")
                ))
                add(functionTool(
                    name = "list_autonomous_tasks",
                    description = "Inspect active autonomous R&D execution status, WorkManager background queue state, and recent autonomous task reports.",
                    properties = emptyList()
                ))
            }
        })
    }

    private fun functionTool(
        name: String,
        description: String,
        properties: List<Triple<String, String, String>>,
        required: List<String> = properties.map { it.first }
    ): JsonObject = buildJsonObject {
        put("name", name)
        put("description", description)
        putJsonObject("parameters") {
            put("type", "OBJECT")
            putJsonObject("properties") {
                properties.forEach { (key, type, detail) ->
                    putJsonObject(key) {
                        put("type", type)
                        put("description", detail)
                    }
                }
            }
            putJsonArray("required") {
                required.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
            }
        }
    }

    suspend fun executeCloudTool(name: String, args: JsonObject): ToolExecutionEvent {
        val start = SystemClock.elapsedRealtime()
        var success = true
        val resultString = try {
            when (name) {
                "test_proactive_alert" -> {
                    val published = ProactiveAlertBus.publish(
                        key = "manual-test-${System.currentTimeMillis()}",
                        message = "ทดสอบระบบแจ้งเตือนเชิงรุก: Floating HUD และ TTS ทำงานแล้ว",
                        cooldownMs = 0L,
                        speak = true
                    )
                    buildJsonObject {
                        put("published", published)
                        put("message", "ทดสอบระบบแจ้งเตือนเชิงรุก")
                        put("hudAndTts", "Event queued; verify the Ambient Service is running and proactive/voice auto-speak settings are enabled.")
                    }.toString()
                }
                "get_upcoming_calendar_events" -> {
                    val ctx = context
                    val manager = memoryManager
                    if (ctx == null || manager == null) {
                        """{"available":false,"message":"Calendar context service is not initialized"}"""
                    } else {
                        val events = com.example.core.proactive.CalendarContextIngestor(ctx, manager).upcomingEvents()
                        events.fold(
                            onSuccess = { items ->
                                kotlinx.serialization.json.buildJsonArray {
                                    items.forEach { item ->
                                        add(buildJsonObject {
                                            put("title", item.title)
                                            put("beginAt", item.beginAt)
                                            put("endAt", item.endAt)
                                        })
                                    }
                                }.toString()
                            },
                            onFailure = { """{"available":false,"message":"${it.localizedMessage ?: "Calendar permission or provider unavailable"}"}""" }
                        )
                    }
                }
                "query_knowledge_graph" -> memoryManager?.queryKnowledgeGraph(
                    args["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
                ) ?: "Knowledge Graph is not initialized"
                "upsert_knowledge_relation" -> memoryManager?.upsertKnowledgeRelation(
                    subject = args["subject"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    relation = args["relation"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    target = args["target"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    weight = args["weight"]?.jsonPrimitive?.contentOrNull?.toFloatOrNull() ?: 1f
                ) ?: "Knowledge Graph is not initialized"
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
                "list_protocols" -> handleListProtocols()
                "run_protocol" -> {
                    val nameOrId = args["protocol_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    handleRunProtocol(nameOrId)
                }
                "create_protocol" -> {
                    val name = args["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val desc = args["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val stepsJson = args["steps_json"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val concurrent = args["run_concurrently"]?.jsonPrimitive?.booleanOrNull ?: false
                    val speak = args["speak_summary"]?.jsonPrimitive?.booleanOrNull ?: true
                    handleCreateProtocol(name, desc, stepsJson, concurrent, speak)
                }
                "http_webhook_request" -> {
                    val url = args["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val method = args["method"]?.jsonPrimitive?.contentOrNull ?: "POST"
                    val bodyJson = args["body_json"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val headersJson = args["headers_json"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    handleHttpWebhook(url, method, bodyJson, headersJson)
                }
                "execute_ssh_command" -> {
                    val cmd = args["command"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val host = args["host"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val port = args["port"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
                    val user = args["username"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val pass = args["password"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    handleSshCommand(cmd, host, port, user, pass)
                }
                "read_screen_ui" -> automationController?.readActiveScreenTree()?.getOrElse { """{"available":false,"error":"${it.localizedMessage ?: "Automation failed"}"}""" }
                    ?: """{"available":false,"message":"Cross-App Automation is not initialized"}"""
                "click_ui_element" -> automationController?.performAction("clickByText", query = args["query"]?.jsonPrimitive?.contentOrNull.orEmpty())?.getOrElse { """{"success":false,"error":"${it.localizedMessage ?: "Automation failed"}"}""" }
                    ?: """{"available":false,"message":"Cross-App Automation is not initialized"}"""
                "input_ui_text" -> automationController?.performAction("inputText", query = args["label"]?.jsonPrimitive?.contentOrNull.orEmpty(), text = args["text"]?.jsonPrimitive?.contentOrNull.orEmpty())?.getOrElse { """{"success":false,"error":"${it.localizedMessage ?: "Automation failed"}"}""" }
                    ?: """{"available":false,"message":"Cross-App Automation is not initialized"}"""
                "scroll_screen" -> {
                    val direction = args["direction"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    automationController?.performAction(if (direction.equals("backward", true)) "scrollBackward" else "scrollForward")?.getOrElse { """{"success":false,"error":"${it.localizedMessage ?: "Automation failed"}"}""" }
                        ?: """{"available":false,"message":"Cross-App Automation is not initialized"}"""
                }
                "global_nav_action" -> {
                    val action = args["action"]?.jsonPrimitive?.contentOrNull.orEmpty().uppercase()
                    automationController?.performAction(action)?.getOrElse { """{"success":false,"error":"${it.localizedMessage ?: "Automation failed"}"}""" }
                        ?: """{"available":false,"message":"Cross-App Automation is not initialized"}"""
                }
                "open_app" -> automationController?.performAction("openApp", packageName = args["package_or_name"]?.jsonPrimitive?.contentOrNull.orEmpty())?.getOrElse { """{"success":false,"error":"${it.localizedMessage ?: "Automation failed"}"}""" }
                    ?: """{"available":false,"message":"Cross-App Automation is not initialized"}"""
                "dial_phone" -> systemIntentController?.dialPhone(args["phone_number"]?.jsonPrimitive?.contentOrNull.orEmpty())
                    ?: """{"success":false,"error":"OS Intent controller unavailable"}"""
                "send_sms" -> systemIntentController?.sendSms(args["phone_number"]?.jsonPrimitive?.contentOrNull.orEmpty(), args["message"]?.jsonPrimitive?.contentOrNull.orEmpty())
                    ?: """{"success":false,"error":"OS Intent controller unavailable"}"""
                "open_navigation" -> systemIntentController?.openNavigation(args["destination"]?.jsonPrimitive?.contentOrNull.orEmpty())
                    ?: """{"success":false,"error":"OS Intent controller unavailable"}"""
                "set_alarm" -> systemIntentController?.setAlarm(args["hour"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: -1, args["minute"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: -1, args["label"]?.jsonPrimitive?.contentOrNull.orEmpty())
                    ?: """{"success":false,"error":"OS Intent controller unavailable"}"""
                "create_calendar_event" -> systemIntentController?.createCalendarEvent(args["title"]?.jsonPrimitive?.contentOrNull.orEmpty(), args["begin_millis"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L, args["end_millis"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L)
                    ?: """{"success":false,"error":"OS Intent controller unavailable"}"""
                "publish_mqtt_message" -> {
                    val request = MqttPublishRequest(
                        host = args["host"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        port = args["port"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 1883,
                        topic = args["topic"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        payload = args["payload"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        username = args["username"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        password = args["password"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        qos = args["qos"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0,
                        useTls = args["use_tls"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false,
                        timeoutMs = args["timeout_ms"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 5_000
                    )
                    mqttIoTBridge?.publish(request)?.toJson()
                        ?: """{"success":false,"error":"MQTT bridge unavailable"}"""
                }
                "run_autonomous_task" -> {
                    val goal = args["goal"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val stepsJson = args["steps_json"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val runBg = args["run_in_background"]?.jsonPrimitive?.booleanOrNull ?: false
                    val timeoutMs = args["timeout_ms"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 60_000L
                    handleRunAutonomousTask(goal, stepsJson, runBg, timeoutMs, offlineOnly = false)
                }
                "execute_sandbox_script" -> {
                    val script = args["script"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val lang = args["language"]?.jsonPrimitive?.contentOrNull ?: "ATHENS_SCRIPT"
                    val timeoutMs = args["timeout_ms"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: SandboxExecutionRequest.DEFAULT_SANDBOX_TIMEOUT_MS
                    val inputsJson = args["inputs_json"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    handleExecuteSandboxScript(script, lang, timeoutMs, inputsJson, offlineOnly = false)
                }
                "list_autonomous_tasks" -> handleListAutonomousTasks()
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
        val argsStr = when (name) {
            "input_ui_text" -> """{"text":"[REDACTED]","label":"${args["label"]?.jsonPrimitive?.contentOrNull.orEmpty()}"}"""
            "send_sms" -> """{"phone_number":"[REDACTED]","message":"[REDACTED]"}"""
            "publish_mqtt_message" -> """{"host":"${args["host"]?.jsonPrimitive?.contentOrNull.orEmpty()}","topic":"${args["topic"]?.jsonPrimitive?.contentOrNull.orEmpty()}","payload":"[REDACTED]","username":"[REDACTED]","password":"[REDACTED]"}"""
            else -> args.toString()
        }
        if (name in setOf("read_screen_ui", "click_ui_element", "input_ui_text", "scroll_screen", "global_nav_action", "open_app",
                "dial_phone", "send_sms", "open_navigation", "set_alarm", "create_calendar_event", "publish_mqtt_message",
                "run_autonomous_task", "execute_sandbox_script") &&
            (resultString.contains("\"success\":false") || resultString.contains("\"available\":false"))) {
            success = false
        }
        auditLogDao.insertLog(
            AuditLogEntity(
                category = "TOOL",
                actionName = name,
                inputPayload = argsStr.take(500),
                outputPayload = if (name == "read_screen_ui") "Screen tree captured; screen contents intentionally omitted from audit log." else resultString.take(1200),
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

    fun offlineToolPromptCatalog(): String = """
        [OFFLINE TOOLS AVAILABLE]
        When you need verified device status, time, math, memory, protocols, or offline Android OS actions, output ONLY:
        <tool_call>{"name":"TOOL_NAME","arguments":{...}}</tool_call>
        Then wait for <tool_response> before giving your final answer.
        Available offline tools:
        - get_device_telemetry()
        - get_current_datetime()
        - evaluate_math_or_unit(expression)
        - search_audit_logs(query, limit)
        - get_model_status()
        - test_proactive_alert()
        - search_total_recall_memory(query, limit)
        - save_memory_note(title, content, tags)
        - summarize_recent_context(topic, limit)
        - list_protocols()
        - run_protocol(protocol_name) // offline-safe steps only
        - read_screen_ui()
        - click_ui_element(query)
        - input_ui_text(text, label)
        - scroll_screen(direction: "forward"|"backward")
        - global_nav_action(action: "BACK"|"HOME"|"RECENTS"|"NOTIFICATIONS")
        - open_app(package_or_name)
        - dial_phone(phone_number)
        - send_sms(phone_number, message)
        - open_navigation(destination)
        - set_alarm(hour, minute, label)
        - create_calendar_event(title, begin_millis, end_millis)
        - run_autonomous_task(goal, steps_json, run_in_background, timeout_ms)
        - execute_sandbox_script(script, language, timeout_ms, inputs_json)
        - list_autonomous_tasks()
    """.trimIndent()

    suspend fun executeOfflineTool(name: String, args: JsonObject): ToolExecutionEvent {
        val normalized = name.trim()
        if (normalized !in OFFLINE_TOOL_NAMES) {
            val errorJson = """{"success":false,"error":"Tool '$normalized' is unavailable in Offline LiteRT-LM mode."}"""
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "TOOL",
                    actionName = "$normalized [Offline]",
                    inputPayload = args.toString().take(500),
                    outputPayload = errorJson,
                    success = false,
                    durationMs = 1L
                )
            )
            return ToolExecutionEvent(
                toolName = normalized,
                argumentsJson = args.toString(),
                resultJson = errorJson,
                success = false,
                durationMs = 1L
            )
        }
        if (normalized == "run_protocol") {
            val start = SystemClock.elapsedRealtime()
            val nameOrId = args["protocol_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val resultString = handleRunOfflineProtocol(nameOrId)
            val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            val ok = !resultString.contains("\"success\":false")
            val argsStr = args.toString()
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "TOOL",
                    actionName = "run_protocol [Offline]",
                    inputPayload = argsStr.take(500),
                    outputPayload = resultString.take(1200),
                    success = ok,
                    durationMs = duration
                )
            )
            return ToolExecutionEvent(
                toolName = normalized,
                argumentsJson = argsStr,
                resultJson = resultString,
                success = ok,
                durationMs = duration
            )
        }
        if (normalized == "run_autonomous_task") {
            val start = SystemClock.elapsedRealtime()
            val goal = args["goal"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val stepsJson = args["steps_json"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val runBg = args["run_in_background"]?.jsonPrimitive?.booleanOrNull ?: false
            val timeoutMs = args["timeout_ms"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 60_000L
            val resultString = handleRunAutonomousTask(goal, stepsJson, runBg, timeoutMs, offlineOnly = true)
            val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            val ok = !resultString.contains("\"success\":false")
            val argsStr = args.toString()
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "TOOL",
                    actionName = "run_autonomous_task [Offline]",
                    inputPayload = argsStr.take(500),
                    outputPayload = resultString.take(1200),
                    success = ok,
                    durationMs = duration
                )
            )
            return ToolExecutionEvent(normalized, argsStr, resultString, ok, duration)
        }
        if (normalized == "execute_sandbox_script") {
            val start = SystemClock.elapsedRealtime()
            val script = args["script"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val lang = args["language"]?.jsonPrimitive?.contentOrNull ?: "ATHENS_SCRIPT"
            val timeoutMs = args["timeout_ms"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: SandboxExecutionRequest.DEFAULT_SANDBOX_TIMEOUT_MS
            val inputsJson = args["inputs_json"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val resultString = handleExecuteSandboxScript(script, lang, timeoutMs, inputsJson, offlineOnly = true)
            val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            val ok = !resultString.contains("\"success\":false")
            val argsStr = args.toString()
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "TOOL",
                    actionName = "execute_sandbox_script [Offline]",
                    inputPayload = argsStr.take(500),
                    outputPayload = resultString.take(1200),
                    success = ok,
                    durationMs = duration
                )
            )
            return ToolExecutionEvent(normalized, argsStr, resultString, ok, duration)
        }
        return executeCloudTool(normalized, args)
    }



    fun createLiteRtToolSet(
        offlineOnly: Boolean = true,
        onToolExecuted: (ToolExecutionEvent) -> Unit = {}
    ): ToolSet = if (offlineOnly) LiteRtOfflineToolSet(onToolExecuted) else LiteRtSovereignToolSet(onToolExecuted)

    inner class LiteRtOfflineToolSet(
        private val onToolExecuted: (ToolExecutionEvent) -> Unit
    ) : ToolSet {
        @Tool(description = "Read local Android telemetry: battery, RAM, storage, CPU and network state.")
        fun get_device_telemetry(): String = executeSync("get_device_telemetry", "{}") { handleDeviceTelemetry() }

        @Tool(description = "Get current device-local date and time.")
        fun get_current_datetime(): String = executeSync("get_current_datetime", "{}") { handleCurrentDatetime() }

        @Tool(description = "Evaluate arithmetic or unit conversion locally.")
        fun evaluate_math_or_unit(@ToolParam(description = "Arithmetic or conversion expression.") expression: String): String =
            executeSync("evaluate_math_or_unit", """{"expression":"$expression"}""") { handleMathOrUnit(expression) }

        @Tool(description = "Search local ATHENS audit logs.")
        fun search_audit_logs(@ToolParam(description = "Keyword or empty for recent entries.") query: String): String =
            executeSync("search_audit_logs", """{"query":"$query"}""") { handleSearchAuditLogs(query, 6) }

        @Tool(description = "Read current local model and router state.")
        fun get_model_status(): String = executeSync("get_model_status", "{}") { handleModelStatus() }

        @Tool(description = "Search local Total Recall memory.")
        fun search_total_recall_memory(@ToolParam(description = "Search keywords.") query: String): String =
            executeSync("search_total_recall_memory", """{"query":"$query"}""") { handleSearchMemories(query, 6) }

        @Tool(description = "Save a note to local Total Recall memory.")
        fun save_memory_note(@ToolParam(description = "Short title.") title: String, @ToolParam(description = "Note details.") content: String): String =
            executeSync("save_memory_note", """{"title":"$title","content":"[REDACTED]"}""") { handleSaveMemory(title, content, "manual") }

        @Tool(description = "Summarize local notification, vision and memory context.")
        fun summarize_recent_context(@ToolParam(description = "Topic keyword.") topic: String): String =
            executeSync("summarize_recent_context", """{"topic":"$topic"}""") { handleSummarizeRecentContext(topic, 6) }

        @Tool(description = "List locally stored protocols.")
        fun list_protocols(): String = executeSync("list_protocols", "{}") { handleListProtocols() }

        @Tool(description = "Run a protocol only when every step is local/offline-safe; network actions are blocked.")
        fun run_protocol(@ToolParam(description = "Protocol name or ID.") protocol_name: String): String =
            executeSync("run_protocol", """{"protocol_name":"$protocol_name"}""") { handleRunOfflineProtocol(protocol_name) }

        @Tool(description = "Read active app UI; password fields are excluded.")
        fun read_screen_ui(): String = executeSync("read_screen_ui", "{}") {
            automationController?.readActiveScreenTree()?.getOrElse { """{"available":false}""" }
                ?: """{"available":false,"message":"Enable ATHENS Accessibility Service in Settings."}"""
        }

        @Tool(description = "Click a visible UI element by label.")
        fun click_ui_element(@ToolParam(description = "Visible label.") query: String): String =
            executeSync("click_ui_element", """{"query":"$query"}""") {
                automationController?.performAction("clickByText", query = query)?.getOrElse { """{"success":false}""" }
                    ?: """{"available":false}"""
            }

        @Tool(description = "Enter text into the focused editable field; password fields are excluded.")
        fun input_ui_text(@ToolParam(description = "Text to enter.") text: String, @ToolParam(description = "Optional field label.") label: String): String =
            executeSync("input_ui_text", """{"text":"[REDACTED]","label":"$label"}""") {
                automationController?.performAction("inputText", query = label, text = text)?.getOrElse { """{"success":false}""" }
                    ?: """{"available":false}"""
            }

        @Tool(description = "Scroll active app screen.")
        fun scroll_screen(@ToolParam(description = "forward or backward") direction: String): String =
            executeSync("scroll_screen", """{"direction":"$direction"}""") {
                automationController?.performAction(if (direction.equals("backward", true)) "scrollBackward" else "scrollForward")?.getOrElse { """{"success":false}""" }
                    ?: """{"available":false}"""
            }

        @Tool(description = "Perform Android global navigation BACK, HOME, RECENTS or NOTIFICATIONS.")
        fun global_nav_action(@ToolParam(description = "BACK, HOME, RECENTS or NOTIFICATIONS") action: String): String =
            executeSync("global_nav_action", """{"action":"$action"}""") {
                automationController?.performAction(action.uppercase())?.getOrElse { """{"success":false}""" }
                    ?: """{"available":false}"""
            }

        @Tool(description = "Open an installed Android app by package name or label.")
        fun open_app(@ToolParam(description = "App package or label.") package_or_name: String): String =
            executeSync("open_app", """{"package_or_name":"$package_or_name"}""") {
                automationController?.performAction("openApp", packageName = package_or_name)?.getOrElse { """{"success":false}""" }
                    ?: """{"available":false}"""
            }

        @Tool(description = "Open the Android dialer with a phone number.")
        fun dial_phone(@ToolParam(description = "Phone number.") phone_number: String): String =
            executeSync("dial_phone", """{"phone_number":"[REDACTED]"}""") {
                systemIntentController?.dialPhone(phone_number) ?: """{"success":false}"""
            }

        @Tool(description = "Open SMS composer with recipient and prefilled message.")
        fun send_sms(@ToolParam(description = "Recipient number.") phone_number: String, @ToolParam(description = "Message body.") message: String): String =
            executeSync("send_sms", """{"phone_number":"[REDACTED]","message":"[REDACTED]"}""") {
                systemIntentController?.sendSms(phone_number, message) ?: """{"success":false}"""
            }

        @Tool(description = "Open navigation app with destination.")
        fun open_navigation(@ToolParam(description = "Destination place or address.") destination: String): String =
            executeSync("open_navigation", """{"destination":"$destination"}""") {
                systemIntentController?.openNavigation(destination) ?: """{"success":false}"""
            }

        @Tool(description = "Open Android alarm clock to create an alarm.")
        fun set_alarm(@ToolParam(description = "Hour 0-23.") hour: Int, @ToolParam(description = "Minute 0-59.") minute: Int, @ToolParam(description = "Alarm label.") label: String): String =
            executeSync("set_alarm", """{"hour":$hour,"minute":$minute,"label":"$label"}""") {
                systemIntentController?.setAlarm(hour, minute, label) ?: """{"success":false}"""
            }

        @Tool(description = "Open calendar editor with event title and epoch-millisecond time range supplied as decimal strings.")
        fun create_calendar_event(
            @ToolParam(description = "Event title.")
            title: String,
            @ToolParam(description = "Start epoch milliseconds as a decimal string.")
            begin_millis: String,
            @ToolParam(description = "End epoch milliseconds as a decimal string.")
            end_millis: String
        ): String = executeSync(
            "create_calendar_event",
            buildJsonObject {
                put("title", title)
                put("begin_millis", begin_millis)
                put("end_millis", end_millis)
            }.toString()
        ) {
            val beginMillis = begin_millis.toLongOrNull()
            val endMillis = end_millis.toLongOrNull()
            if (beginMillis == null || endMillis == null || endMillis <= beginMillis) {
                buildJsonObject {
                    put("success", false)
                    put("error", "begin_millis and end_millis must be valid increasing epoch-millisecond strings.")
                }.toString()
            } else {
                systemIntentController?.createCalendarEvent(title, beginMillis, endMillis)
                    ?: """{"success":false,"error":"OS Intent controller unavailable"}"""
            }
        }

        @Tool(description = "Run a multi-step autonomous R&D workflow using local tools and offline sandbox.")
        fun run_autonomous_task(@ToolParam(description = "Goal in Thai or English.") goal: String): String =
            executeSync("run_autonomous_task", """{"goal":"$goal"}""") {
                handleRunAutonomousTask(goal, "", false, 45_000L, offlineOnly = true)
            }

        @Tool(description = "Execute a safe local ATHENS_SCRIPT or COMMAND_PIPELINE script with timeout.")
        fun execute_sandbox_script(@ToolParam(description = "Script source code.") script: String): String =
            executeSync("execute_sandbox_script", """{"script":"${script.take(120)}"}""") {
                handleExecuteSandboxScript(script, "ATHENS_SCRIPT", 5_000L, "", offlineOnly = true)
            }

        @Tool(description = "List active or recent autonomous R&D tasks.")
        fun list_autonomous_tasks(): String =
            executeSync("list_autonomous_tasks", "{}") { handleListAutonomousTasks() }

        private fun executeSync(name: String, argsJson: String, block: suspend () -> String): String = runBlocking {
            val start = SystemClock.elapsedRealtime()
            val output = runCatching { block() }.getOrElse { """{"success":false,"error":"${it.localizedMessage ?: "Execution error"}"}""" }
            val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            val ok = !output.contains("\"success\":false") && !output.contains("\"available\":false")
            auditLogDao.insertLog(AuditLogEntity(
                category = "TOOL", actionName = "$name [LiteRT]", inputPayload = argsJson.take(500),
                outputPayload = output.take(1200), success = ok, durationMs = duration
            ))
            onToolExecuted(ToolExecutionEvent(name, argsJson, output, ok, duration))
            output
        }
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

        @Tool(description = "ทดสอบระบบแจ้งเตือนเชิงรุก โดยส่งข้อความทดสอบไปยัง Floating HUD และ TTS")
        fun test_proactive_alert(): String = executeSync("test_proactive_alert", "{}") {
            val published = ProactiveAlertBus.publish(
                key = "manual-test-${System.currentTimeMillis()}",
                message = "ทดสอบระบบแจ้งเตือนเชิงรุก: Floating HUD และ TTS ทำงานแล้ว",
                cooldownMs = 0L,
                speak = true
            )
            buildJsonObject {
                put("published", published)
                put("message", "ทดสอบระบบแจ้งเตือนเชิงรุก")
            }.toString()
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

        @Tool(description = "List all saved ATHENS macro protocols.")
        fun list_protocols(): String = executeSync("list_protocols", "{}") {
            handleListProtocols()
        }

        @Tool(description = "Run a saved ATHENS macro protocol by name, ID, or alias.")
        fun run_protocol(
            @ToolParam(description = "Protocol name, ID, or alias (e.g. Morning Briefing, สรุปเช้า).")
            protocol_name: String
        ): String = executeSync("run_protocol", """{"protocol_name":"$protocol_name"}""") {
            handleRunProtocol(protocol_name)
        }

        @Tool(description = "Send an HTTP or Webhook request to Smart Home, IoT, or Termux local HTTP server.")
        fun http_webhook_request(
            @ToolParam(description = "Full HTTP/HTTPS URL or relative path.")
            url: String,
            @ToolParam(description = "HTTP method such as GET or POST.")
            method: String,
            @ToolParam(description = "Optional JSON payload string.")
            body_json: String
        ): String = executeSync("http_webhook_request", """{"url":"$url","method":"$method"}""") {
            handleHttpWebhook(url, method, body_json, "")
        }

        @Tool(description = "Execute a shell command over SSH against Termux or a remote Linux node.")
        fun execute_ssh_command(
            @ToolParam(description = "Shell command to run.")
            command: String
        ): String = executeSync("execute_ssh_command", """{"command":"$command"}""") {
            handleSshCommand(command, "", 0, "", "")
        }

        @Tool(description = "Read a compact active-screen tree with password fields excluded.")
        fun read_screen_ui(): String = executeSync("read_screen_ui", "{}") {
            automationController?.readActiveScreenTree()?.getOrElse { """{"available":false}""" }
                ?: """{"available":false,"message":"Enable ATHENS Accessibility Service in Settings."}"""
        }
        @Tool(description = "Click a visible UI element by label.")
        fun click_ui_element(@ToolParam(description = "Visible label.") query: String): String =
            executeSync("click_ui_element", """{"query":"$query"}""") {
                automationController?.performAction("clickByText", query = query)?.getOrElse { """{"success":false}""" }
                    ?: """{"available":false,"message":"Enable ATHENS Accessibility Service in Settings."}"""
            }
        @Tool(description = "Enter text into the focused editable field. Password fields are excluded.")
        fun input_ui_text(@ToolParam(description = "Text to enter.") text: String, @ToolParam(description = "Optional field label.") label: String): String =
            executeSync("input_ui_text", """{"text":"[REDACTED]"}""") {
                automationController?.performAction("inputText", query = label, text = text)?.getOrElse { """{"success":false}""" }
                    ?: """{"available":false,"message":"Enable ATHENS Accessibility Service in Settings."}"""
            }
        @Tool(description = "Scroll the active screen forward or backward.")
        fun scroll_screen(@ToolParam(description = "forward or backward") direction: String): String =
            executeSync("scroll_screen", """{"direction":"$direction"}""") {
                automationController?.performAction(if (direction.equals("backward", true)) "scrollBackward" else "scrollForward")?.getOrElse { """{"success":false}""" }
                    ?: """{"available":false,"message":"Enable ATHENS Accessibility Service in Settings."}"""
            }
        @Tool(description = "Perform Android global navigation BACK, HOME, RECENTS, or NOTIFICATIONS.")
        fun global_nav_action(@ToolParam(description = "BACK, HOME, RECENTS, or NOTIFICATIONS") action: String): String =
            executeSync("global_nav_action", """{"action":"$action"}""") {
                automationController?.performAction(action.uppercase())?.getOrElse { """{"success":false}""" }
                    ?: """{"available":false,"message":"Enable ATHENS Accessibility Service in Settings."}"""
            }
        @Tool(description = "Launch an installed app by package name or label.")
        fun open_app(@ToolParam(description = "Package name or app label") package_or_name: String): String =
            executeSync("open_app", """{"package_or_name":"$package_or_name"}""") {
                automationController?.performAction("openApp", packageName = package_or_name)?.getOrElse { """{"success":false}""" }
                    ?: """{"available":false,"message":"Enable ATHENS Accessibility Service in Settings."}"""
            }

        @Tool(description = "Run a multi-step autonomous R&D workflow across tools, protocols, sandbox, and bridges.")
        fun run_autonomous_task(@ToolParam(description = "Goal in Thai or English.") goal: String): String =
            executeSync("run_autonomous_task", """{"goal":"$goal"}""") {
                handleRunAutonomousTask(goal, "", false, 60_000L, offlineOnly = false)
            }

        @Tool(description = "Execute a script in ATHENS_SCRIPT, COMMAND_PIPELINE, or TERMUX_SSH sandbox.")
        fun execute_sandbox_script(
            @ToolParam(description = "Script source or commands.") script: String,
            @ToolParam(description = "ATHENS_SCRIPT, COMMAND_PIPELINE, or TERMUX_SSH.") language: String
        ): String = executeSync("execute_sandbox_script", """{"language":"$language"}""") {
            handleExecuteSandboxScript(script, language, 5_000L, "", offlineOnly = false)
        }

        @Tool(description = "List active and recent autonomous R&D tasks.")
        fun list_autonomous_tasks(): String =
            executeSync("list_autonomous_tasks", "{}") { handleListAutonomousTasks() }

        private fun executeSync(
            name: String,
            argsJson: String,
            block: suspend () -> String
        ): String {
            return runBlocking {
                val start = SystemClock.elapsedRealtime()
                var success = true
                val output = try {
                    val rawOutput = block()
                    (sanitizePayload(rawOutput) as? String) ?: rawOutput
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

    private suspend fun handleListProtocols(): String {
        val dao = protocolDao ?: return """{"error":"Protocol DAO not initialized"}"""
        val protocols = dao.getAllProtocols()
        val arr = buildJsonArray {
            protocols.forEach { p ->
                val steps = ProtocolJsonCodec.decodeSteps(p.stepsJson)
                add(buildJsonObject {
                    put("id", p.id)
                    put("name", p.name)
                    put("aliases", p.aliases)
                    put("description", p.description)
                    put("stepCount", steps.size)
                    put("runConcurrently", p.runConcurrently)
                    put("isPinned", p.isPinned)
                })
            }
        }
        return buildJsonObject {
            put("count", protocols.size)
            put("protocols", arr)
        }.toString()
    }

    private suspend fun handleRunOfflineProtocol(nameOrId: String): String {
        val engine = protocolEngine ?: return """{"success":false,"error":"Protocol Engine not initialized"}"""
        return engine.executeOfflineProtocolByNameOrId(nameOrId).fold(
            onSuccess = { report ->
                buildJsonObject {
                    put("success", report.success)
                    put("protocol", report.protocolName)
                    put("spokenSummary", report.spokenSummary)
                    put("steps", report.stepResults.size)
                }.toString()
            },
            onFailure = { error ->
                buildJsonObject {
                    put("success", false)
                    put("error", error.localizedMessage ?: "Offline protocol failed")
                }.toString()
            }
        )
    }

    private suspend fun handleRunProtocol(nameOrId: String): String {
        val engine = protocolEngine ?: return """{"error":"ProtocolEngine not initialized"}"""
        return engine.executeProtocolByNameOrId(nameOrId).fold(
            onSuccess = { report ->
                val stepsArr = buildJsonArray {
                    report.stepResults.forEach { sr ->
                        add(buildJsonObject {
                            put("step", sr.stepType.name)
                            put("label", sr.label)
                            put("success", sr.success)
                            put("summary", sr.summary)
                            put("durationMs", sr.durationMs)
                        })
                    }
                }
                buildJsonObject {
                    put("protocolId", report.protocolId)
                    put("protocolName", report.protocolName)
                    put("success", report.success)
                    put("concurrentMode", report.concurrentMode)
                    put("spokenViaTts", report.spokenViaTts)
                    put("spokenSummary", report.spokenSummary)
                    put("totalDurationMs", report.totalDurationMs)
                    put("steps", stepsArr)
                }.toString()
            },
            onFailure = { err ->
                buildJsonObject {
                    put("success", false)
                    put("error", err.localizedMessage ?: "Failed to run protocol")
                }.toString()
            }
        )
    }

    private suspend fun handleCreateProtocol(
        name: String,
        description: String,
        stepsJson: String,
        runConcurrently: Boolean,
        speakSummary: Boolean
    ): String {
        val dao = protocolDao ?: return """{"error":"Protocol DAO not initialized"}"""
        val cleanName = name.trim()
        if (cleanName.isBlank()) {
            return """{"created":false,"error":"Protocol name cannot be blank."}"""
        }
        val parsedSteps = ProtocolJsonCodec.decodeSteps(stepsJson)
        if (parsedSteps.isEmpty()) {
            return """{"created":false,"error":"Valid non-empty steps_json array is required."}"""
        }
        val slug = cleanName.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .ifBlank { "macro_${System.currentTimeMillis()}" }
        val entity = ProtocolEntity(
            id = "proto_$slug",
            name = cleanName,
            aliases = cleanName.lowercase(Locale.ROOT),
            description = description.ifBlank { "Custom macro (${parsedSteps.size} steps)" },
            stepsJson = ProtocolJsonCodec.encodeSteps(parsedSteps),
            runConcurrently = runConcurrently,
            speakSummary = speakSummary,
            isPinned = true,
            isBuiltIn = false
        )
        dao.upsertProtocol(entity)
        return buildJsonObject {
            put("created", true)
            put("id", entity.id)
            put("name", entity.name)
            put("stepCount", parsedSteps.size)
        }.toString()
    }

    private suspend fun handleHttpWebhook(
        url: String,
        method: String,
        bodyJson: String,
        headersJson: String
    ): String {
        val bridge = httpWebhookBridge ?: return """{"error":"HttpWebhookBridge not initialized"}"""
        val res = bridge.executeRequest(
            url = url,
            method = method,
            bodyJson = bodyJson,
            headersJson = headersJson
        )
        return buildJsonObject {
            put("success", res.success)
            put("statusCode", res.statusCode)
            put("url", res.url)
            put("method", res.method)
            put("responseBody", res.responseBody.take(1000))
            put("durationMs", res.durationMs)
            if (res.errorMessage.isNotBlank()) put("error", res.errorMessage)
        }.toString()
    }

    private suspend fun handleSshCommand(
        command: String,
        host: String,
        port: Int,
        username: String,
        password: String
    ): String {
        val bridge = termuxSshBridge ?: return """{"error":"TermuxSshBridge not initialized"}"""
        val res = bridge.executeCommand(
            command = command,
            host = host,
            port = port,
            username = username,
            password = password
        )
        return buildJsonObject {
            put("success", res.success)
            put("host", res.host)
            put("port", res.port)
            put("username", res.username)
            put("exitStatus", res.exitStatus)
            put("stdout", res.stdout.take(1500))
            put("stderr", res.stderr.take(600))
            put("durationMs", res.durationMs)
            if (res.errorMessage.isNotBlank()) put("error", res.errorMessage)
        }.toString()
    }

    private suspend fun handleRunAutonomousTask(
        goal: String,
        stepsJson: String,
        runInBackground: Boolean,
        timeoutMs: Long,
        offlineOnly: Boolean
    ): String {
        if (runInBackground) {
            val scheduler = autonomousWorkScheduler
            if (scheduler != null) {
                return scheduler.enqueueGoal(
                    goal = goal,
                    stepsJson = stepsJson,
                    offlineOnly = offlineOnly,
                    timeoutMs = timeoutMs
                ).fold(
                    onSuccess = { workId ->
                        buildJsonObject {
                            put("success", true)
                            put("queued", true)
                            put("taskId", workId)
                            put("goal", goal)
                            put("message", "ส่งภารกิจ '$goal' เข้าคิวเบื้องหลัง WorkManager แล้วครับนายท่าน")
                        }.toString()
                    },
                    onFailure = { err ->
                        buildJsonObject {
                            put("success", false)
                            put("error", err.localizedMessage ?: "Failed to enqueue background WorkManager task")
                        }.toString()
                    }
                )
            }
        }
        val report = effectivePlanner.planAndExecute(
            goal = goal,
            stepsJson = stepsJson,
            offlineOnly = offlineOnly,
            overallTimeoutMs = timeoutMs
        )
        val stepsArr = buildJsonArray {
            report.stepOutcomes.forEach { step ->
                add(buildJsonObject {
                    put("stepId", step.stepId)
                    put("title", step.title)
                    put("attempts", step.attempts)
                    put("success", step.success)
                    put("skipped", step.skipped)
                    put("timedOut", step.timedOut)
                    put("output", step.output.take(240))
                    if (step.errorMessage.isNotBlank()) put("error", step.errorMessage.take(180))
                })
            }
        }
        val ok = report.status == com.example.core.autonomous.AutonomousTaskStatus.COMPLETED ||
            report.status == com.example.core.autonomous.AutonomousTaskStatus.PARTIAL_SUCCESS
        return buildJsonObject {
            put("success", ok)
            put("taskId", report.taskId)
            put("goal", report.goal)
            put("status", report.status.name)
            put("butlerSummary", report.butlerSummary)
            put("durationMs", report.totalDurationMs)
            put("steps", stepsArr)
        }.toString()
    }

    private suspend fun handleExecuteSandboxScript(
        script: String,
        languageRaw: String,
        timeoutMs: Long,
        inputsJson: String,
        offlineOnly: Boolean
    ): String {
        val lang = SandboxLanguage.fromString(languageRaw)
        val inputsMap = runCatching {
            if (inputsJson.isBlank()) emptyMap()
            else Json.parseToJsonElement(inputsJson).let { elem ->
                (elem as? JsonObject)?.mapValues { (_, v) ->
                    v.jsonPrimitive.contentOrNull ?: v.toString()
                }.orEmpty()
            }
        }.getOrDefault(emptyMap())

        val res = effectiveSandbox.execute(
            SandboxExecutionRequest(
                script = script,
                language = lang,
                timeoutMs = timeoutMs,
                inputs = inputsMap,
                offlineOnly = offlineOnly
            )
        )
        effectivePlanner.recordSandboxResult(res)
        return buildJsonObject {
            put("success", res.success)
            put("language", res.language.name)
            put("output", res.output.take(1200))
            put("timedOut", res.timedOut)
            put("durationMs", res.durationMs)
            if (res.logs.isNotEmpty()) {
                putJsonArray("logs") {
                    res.logs.take(12).forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
                }
            }
            if (res.errorMessage.isNotBlank()) put("error", res.errorMessage)
        }.toString()
    }

    private fun handleListAutonomousTasks(): String {
        val state = effectivePlanner.state.value
        val bgState = autonomousWorkScheduler?.latestWorkState()?.name ?: "NONE"
        val recentArr = buildJsonArray {
            state.recentReports.take(6).forEach { r ->
                add(buildJsonObject {
                    put("taskId", r.taskId)
                    put("goal", r.goal)
                    put("status", r.status.name)
                    put("durationMs", r.totalDurationMs)
                    put("summary", r.butlerSummary.take(220))
                })
            }
        }
        return buildJsonObject {
            put("status", state.status.name)
            put("activeGoal", state.activeGoal)
            put("backgroundWorkerState", bgState)
            put("recentCount", state.recentReports.size)
            put("recentTasks", recentArr)
        }.toString()
    }

    companion object {
        const val YOUTUBE_MUSIC_PACKAGE = YouTubeMusicLauncher.YOUTUBE_MUSIC_PACKAGE
        internal val OFFLINE_TOOL_NAMES = setOf(
                "get_device_telemetry", "get_current_datetime", "evaluate_math_or_unit", "search_audit_logs", "test_proactive_alert",
                "get_model_status", "search_total_recall_memory", "save_memory_note", "summarize_recent_context",
                "list_protocols", "run_protocol", "read_screen_ui", "click_ui_element", "input_ui_text",
                "scroll_screen", "global_nav_action", "open_app", "dial_phone", "send_sms",
                "open_navigation", "set_alarm", "create_calendar_event",
                "run_autonomous_task", "execute_sandbox_script", "list_autonomous_tasks"
            )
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
