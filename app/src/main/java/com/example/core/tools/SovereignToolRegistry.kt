package com.example.core.tools

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.example.core.ai.DualBrainOrchestrator
import com.example.core.autonomous.AutonomousTaskPlanner
import com.example.core.autonomous.AutonomousWorkScheduler
import com.example.core.autonomous.DynamicScriptSandbox
import com.example.core.autonomous.SandboxExecutionRequest
import com.example.core.autonomous.SandboxLanguage
import com.example.core.autonomous.subagent.SubAgentOrchestrator
import com.example.core.autonomous.subagent.SubAgentToolValidator
import com.example.core.bridge.HttpWebhookBridge
import com.example.core.bridge.MqttIoTBridge
import com.example.core.bridge.MqttPublishRequest
import com.example.core.bridge.TermuxSshBridge
import com.example.core.automation.CrossAppAutomationController
import com.example.core.automation.SystemIntentController
import com.example.core.evolution.CiBuildMonitor
import com.example.core.evolution.GitHubEvolutionClient
import com.example.core.evolution.SelfOtaInstaller
import com.example.core.media.MediaPipelineManager
import com.example.core.media.YouTubeMusicLauncher
import com.example.core.memory.MemoryIngestResult
import com.example.core.memory.TotalRecallMemoryManager
import com.example.core.omni.AccessTier
import com.example.core.omni.AdaptiveExecutionLoop
import com.example.core.omni.AdaptiveExecutionRequest
import com.example.core.omni.GlobalWeatherClient
import com.example.core.omni.LiveWebClient
import com.example.core.omni.NetworkDiscoveryEngine
import com.example.core.omni.OmniDeviceController
import com.example.core.omni.OmniStreamHarvester
import com.example.core.omni.RootEscalationEngine
import com.example.core.omni.SystemShellBridge
import com.example.core.plugins.PluginSchemaSanitizer
import com.example.core.plugins.UniversalPluginManager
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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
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

internal fun serializeToolExecutionError(error: Throwable): String = buildJsonObject {
    put("error", error.localizedMessage ?: "Tool execution failed")
}.toString()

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
    private val autonomousWorkScheduler: AutonomousWorkScheduler? = null,
    private val globalWeatherClient: GlobalWeatherClient? = null,
    private val omniStreamHarvester: OmniStreamHarvester? = null,
    private val networkDiscoveryEngine: NetworkDiscoveryEngine? = null,
    private val systemShellBridge: SystemShellBridge? = null,
    private val rootEscalationEngine: RootEscalationEngine? = null,
    private val adaptiveExecutionLoop: AdaptiveExecutionLoop? = null,
    private val gitHubEvolutionClient: GitHubEvolutionClient? = null,
    private val ciBuildMonitor: CiBuildMonitor? = null,
    private val selfOtaInstaller: SelfOtaInstaller? = null,
    private val universalPluginManager: UniversalPluginManager? = null,
    private var dualBrainOrchestrator: DualBrainOrchestrator? = null,
    private var subAgentOrchestrator: SubAgentOrchestrator? = null,
    private val omniDeviceController: OmniDeviceController? = null
) {
    fun attachDualBrainOrchestrator(orchestrator: DualBrainOrchestrator) {
        dualBrainOrchestrator = orchestrator
    }

    fun attachSubAgentOrchestrator(orchestrator: SubAgentOrchestrator) {
        subAgentOrchestrator = orchestrator
    }
    private val effectiveGitHubClient: GitHubEvolutionClient by lazy {
        gitHubEvolutionClient ?: GitHubEvolutionClient(
            preferences = preferences,
            auditLogDao = auditLogDao
        )
    }

    private val effectiveCiMonitor: CiBuildMonitor by lazy {
        ciBuildMonitor ?: CiBuildMonitor(
            preferences = preferences,
            auditLogDao = auditLogDao,
            memoryManager = memoryManager
        )
    }

    private val effectiveOtaInstaller: SelfOtaInstaller? by lazy {
        selfOtaInstaller ?: context?.let { ctx ->
            effectiveRootEscalation?.let { engine ->
                SelfOtaInstaller(
                    context = ctx,
                    preferences = preferences,
                    auditLogDao = auditLogDao,
                    rootEscalationEngine = engine,
                    memoryManager = memoryManager,
                    ciBuildMonitor = effectiveCiMonitor
                )
            }
        }
    }
    private val effectiveWeatherClient: GlobalWeatherClient by lazy {
        globalWeatherClient ?: GlobalWeatherClient(auditLogDao = auditLogDao)
    }

    private val effectiveStreamHarvester: OmniStreamHarvester by lazy {
        omniStreamHarvester ?: OmniStreamHarvester(preferences = preferences, auditLogDao = auditLogDao)
    }

    private val effectiveNetworkDiscovery: NetworkDiscoveryEngine? by lazy {
        networkDiscoveryEngine ?: context?.let { NetworkDiscoveryEngine(it, auditLogDao) }
    }

    private val effectiveSystemShell: SystemShellBridge by lazy {
        systemShellBridge ?: SystemShellBridge(
            preferences = preferences,
            auditLogDao = auditLogDao,
            termuxSshBridge = termuxSshBridge
        )
    }

    private val effectiveOmniDevice: OmniDeviceController? by lazy {
        omniDeviceController ?: context?.let {
            OmniDeviceController(it, auditLogDao, automationController, effectiveSystemShell, telemetryCollector)
        }
    }

    private val effectiveRootEscalation: RootEscalationEngine? by lazy {
        rootEscalationEngine ?: context?.let { ctx ->
            RootEscalationEngine(
                context = ctx,
                preferences = preferences,
                auditLogDao = auditLogDao,
                systemShellBridge = effectiveSystemShell,
                automationController = automationController,
                systemIntentController = systemIntentController,
                httpWebhookBridge = httpWebhookBridge,
                termuxSshBridge = termuxSshBridge,
                networkDiscoveryEngine = effectiveNetworkDiscovery,
                omniStreamHarvester = effectiveStreamHarvester
            )
        }
    }

    private val effectiveAdaptiveLoop: AdaptiveExecutionLoop? by lazy {
        adaptiveExecutionLoop ?: effectiveRootEscalation?.let { engine ->
            AdaptiveExecutionLoop(
                escalationEngine = engine,
                auditLogDao = auditLogDao,
                memoryManager = memoryManager
            )
        }
    }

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
                add(functionTool(
                    name = "get_global_weather",
                    description = "Fetch real-time global weather telemetry (temperature, feels-like, wind speed/gusts, humidity, cloud cover, pressure, precipitation, visibility) for any city or 'lat,lon' coordinates worldwide.",
                    properties = listOf(
                        Triple("location", "STRING", "City name (e.g. 'Bangkok', 'Tokyo', 'London') or 'lat,lon' coordinates."),
                        Triple("timeout_ms", "INTEGER", "Optional request timeout in milliseconds (250-15000).")
                    ),
                    required = listOf("location")
                ))
                add(functionTool(
                    name = "list_remote_cameras",
                    description = "List, add, or remove configured remote CCTV / IP Camera / MJPEG / Public Webcam nodes in Omniscient Eye ('ตาเทพ').",
                    properties = listOf(
                        Triple("action", "STRING", "Operation: 'list' (default), 'add', or 'remove'."),
                        Triple("name", "STRING", "Camera display name (required for 'add' or 'remove')."),
                        Triple("url", "STRING", "HTTP snapshot, MJPEG stream, or RTSP URL (required for 'add')."),
                        Triple("location", "STRING", "Optional location label (e.g. 'Front Gate', 'Server Room')."),
                        Triple("kind", "STRING", "Optional kind: HTTP_SNAPSHOT, MJPEG_STREAM, PUBLIC_WEBCAM, or RTSP_GATEWAY.")
                    ),
                    required = emptyList()
                ))
                add(functionTool(
                    name = "capture_stream_feed",
                    description = "Capture remote camera frame metadata only; OMNI does not attach remote images to chat or SensoryCortexManager.",
                    properties = listOf(
                        Triple("camera_id_or_url", "STRING", "Saved camera ID/name, or a direct http:// / https:// / rtsp:// stream URL."),
                        Triple("label", "STRING", "Optional display label for this capture."),
                        Triple("timeout_ms", "INTEGER", "Optional capture timeout in milliseconds (1500-25000).")
                    ),
                    required = listOf("camera_id_or_url")
                ))
                add(functionTool(
                    name = "scan_local_network",
                    description = "Scan local Wi-Fi/LAN network interfaces, ARP neighbor cache, mDNS services, and TCP ports (SSH, HTTP, RTSP, MQTT, Termux, Home Assistant, Ollama) to discover active hosts and IoT nodes.",
                    properties = listOf(
                        Triple("target_cidr_or_host", "STRING", "Optional IP, comma-separated hosts, or /24 CIDR (e.g. '192.168.1.0/24'); blank auto-detects local subnet + ARP/mDNS."),
                        Triple("ports_csv", "STRING", "Optional comma-separated TCP ports to probe (e.g. '22,80,554,8022,8123')."),
                        Triple("timeout_ms", "INTEGER", "Optional scan timeout in milliseconds (1000-20000).")
                    ),
                    required = emptyList()
                ))
                add(functionTool(
                    name = "send_raw_socket_command",
                    description = "Send a raw TCP or UDP socket payload directly to a host and port (for custom IoT controllers, relays, local daemons, or network devices) and optionally read the reply.",
                    properties = listOf(
                        Triple("host", "STRING", "Target IP address or hostname."),
                        Triple("port", "INTEGER", "Target TCP/UDP port (1-65535)."),
                        Triple("payload", "STRING", "Raw text payload to send (supports \\r and \\n escapes)."),
                        Triple("protocol", "STRING", "Transport protocol: 'TCP' (default) or 'UDP'."),
                        Triple("read_response", "BOOLEAN", "True (default) to read immediate response bytes."),
                        Triple("timeout_ms", "INTEGER", "Optional socket timeout in milliseconds (300-15000).")
                    ),
                    required = listOf("host", "port", "payload")
                ))
                add(functionTool(
                    name = "execute_system_shell",
                    description = "Execute a shell command via LocalSocket bridge, Termux SSH, or local Android sh process with strict timeout isolation and AuditLog telemetry.",
                    properties = listOf(
                        Triple("command", "STRING", "Shell command to execute."),
                        Triple("mode", "STRING", "Execution mode: 'AUTO' (default), 'LOCAL_SOCKET', 'TERMUX_SSH', or 'ANDROID_SH'."),
                        Triple("socket_name", "STRING", "Optional Android LocalSocket name/path for LOCAL_SOCKET mode."),
                        Triple("tcp_port", "INTEGER", "Optional localhost TCP port on 127.0.0.1 for local daemon bridge."),
                        Triple("timeout_ms", "INTEGER", "Optional timeout in milliseconds (500-30000).")
                    ),
                    required = listOf("command")
                ))
                add(functionTool(
                    name = "tap_screen_coordinates",
                    description = "Dispatch a real touch tap gesture at exact screen coordinates (x, y) via ATHENS Accessibility Service (inspect bounds via read_screen_ui first).",
                    properties = listOf(
                        Triple("x", "NUMBER", "Horizontal screen X coordinate in pixels."),
                        Triple("y", "NUMBER", "Vertical screen Y coordinate in pixels."),
                        Triple("duration_ms", "INTEGER", "Optional press duration in milliseconds (20-1500, default 80).")
                    ),
                    required = listOf("x", "y")
                ))
                add(functionTool(
                    name = "search_web_live",
                    description = "Search the live web (DuckDuckGo Lite, Wikipedia fallback) for current facts, news, prices, or documentation.",
                    properties = listOf(
                        Triple("query", "STRING", "Search query in Thai or English."),
                        Triple("limit", "INTEGER", "Optional max results (1-10, default 5).")
                    ),
                    required = listOf("query")
                ))
                add(functionTool(
                    name = "fetch_webpage_text",
                    description = "Fetch a public http/https webpage and return its visible text (blocks localhost/private IPs).",
                    properties = listOf(
                        Triple("url", "STRING", "Public http/https URL to read."),
                        Triple("max_chars", "INTEGER", "Optional max characters to return (default 4000).")
                    ),
                    required = listOf("url")
                ))
                add(functionTool(
                    name = "type_text_on_screen",
                    description = "Type Thai or English text into the focused/editable field on the current screen via ATHENS Accessibility Service, optionally pressing Enter to submit.",
                    properties = listOf(
                        Triple("text", "STRING", "Text to type (Thai or English)."),
                        Triple("submit", "BOOLEAN", "True to press Enter after typing (default false).")
                    ),
                    required = listOf("text")
                ))
                add(functionTool(
                    name = "tap_element_by_text",
                    description = "Find a visible UI element by its text or content description and tap it live via ATHENS Accessibility Service.",
                    properties = listOf(
                        Triple("targetText", "STRING", "Visible text or content description of the element to tap.")
                    ),
                    required = listOf("targetText")
                ))
                add(functionTool(
                    name = "termux_api_action",
                    description = "Run a curated Termux:API action via the shell bridge: battery, torch (arg on/off), vibrate, clipboard_get, clipboard_set (arg text), tts_speak (arg text), notification (arg text). Battery falls back to real telemetry when termux-api is unavailable.",
                    properties = listOf(
                        Triple("action", "STRING", "One of: battery, torch, vibrate, clipboard_get, clipboard_set, tts_speak, notification."),
                        Triple("arg", "STRING", "Optional argument for the action (e.g. 'on' for torch, text for clipboard_set/tts_speak/notification)."),
                        Triple("timeout_ms", "INTEGER", "Optional timeout in milliseconds (1000-20000).")
                    ),
                    required = listOf("action")
                ))
                add(functionTool(
                    name = "delegate_to_opencode",
                    description = "Delegate a task to the on-device OpenCode CLI in /sdcard/OpenCode/workspace/repos via the shell bridge and return its output.",
                    properties = listOf(
                        Triple("task", "STRING", "Task for OpenCode to execute in the repos workspace."),
                        Triple("timeout_ms", "INTEGER", "Optional timeout in milliseconds (15000-30000).")
                    ),
                    required = listOf("task")
                ))
                add(functionTool(
                    name = "swipe_screen_gesture",
                    description = "Dispatch a real touch swipe gesture from (start_x, start_y) to (end_x, end_y) via ATHENS Accessibility Service.",
                    properties = listOf(
                        Triple("start_x", "NUMBER", "Swipe start X coordinate in pixels."),
                        Triple("start_y", "NUMBER", "Swipe start Y coordinate in pixels."),
                        Triple("end_x", "NUMBER", "Swipe end X coordinate in pixels."),
                        Triple("end_y", "NUMBER", "Swipe end Y coordinate in pixels."),
                        Triple("duration_ms", "INTEGER", "Optional swipe duration in milliseconds (50-2500, default 320).")
                    ),
                    required = listOf("start_x", "start_y", "end_x", "end_y")
                ))
                add(functionTool(
                    name = "probe_system_access_tiers",
                    description = "Probe real device capability across 4 privilege tiers: Tier 1 (App/Accessibility/Intent), Tier 2 (Privileged Shell: Termux/Shizuku/ADB/sh), Tier 3 (Root SU: Magisk/KernelSU/APatch UID 0 check), and Tier 4 (Remote HTTP/SSH/Raw Socket).",
                    properties = listOf(
                        Triple("verify_root_live", "BOOLEAN", "True (default) to verify live UID 0 capability if su binary is found.")
                    ),
                    required = emptyList()
                ))
                add(functionTool(
                    name = "execute_with_escalation",
                    description = "Execute an action or command using ATHENS Iterative Probe-Adapt-Retry escalation across Tiers 1-4 (Accessibility/Intent -> Privileged Shell -> Root su -> Remote HTTP/SSH/Socket), automatically adapting on Permission Denied, Timeout, or Connection Refused and saving the winning tier to Total Recall.",
                    properties = listOf(
                        Triple("target_action", "STRING", "Action label or operation name (e.g. 'read_system_prop', 'click_ui_element', 'restart_service')."),
                        Triple("command_or_payload", "STRING", "Optional shell command, HTTP JSON body, or raw socket payload."),
                        Triple("preferred_start_tier", "STRING", "Optional starting tier: AUTO, APP_INTENT, PRIVILEGED_SHELL, ROOT_SU, or REMOTE_PROTOCOL."),
                        Triple("remote_url", "STRING", "Optional HTTP/HTTPS URL for Tier 4 remote fallback."),
                        Triple("remote_host", "STRING", "Optional remote IP/host for Tier 4 SSH or Raw Socket fallback."),
                        Triple("remote_port", "INTEGER", "Optional remote port (e.g. 22, 8022, 8123) for Tier 4 fallback."),
                        Triple("max_attempts", "INTEGER", "Maximum adaptive escalation attempts (1-12, default 6)."),
                        Triple("timeout_ms", "INTEGER", "Overall timeout budget in milliseconds (500-60000, default 20000).")
                    ),
                    required = listOf("target_action")
                ))
                add(functionTool(
                    name = "inspect_self_code",
                    description = "Inspect ATHENS's own GitHub repository structure or read a specific source file from branch (uses saved GitHub PAT & Repo in Settings).",
                    properties = listOf(
                        Triple("mode", "STRING", "Operation: 'list' (default) to list directory contents, or 'read' to read and decode file content."),
                        Triple("path", "STRING", "Relative repository path (e.g. 'app/src/main/java/com/example/MainActivity.kt' or empty for root)."),
                        Triple("branch", "STRING", "Git branch or ref to inspect (defaults to 'main').")
                    ),
                    required = emptyList()
                ))
                add(functionTool(
                    name = "propose_self_patch",
                    description = "Create an auto-branch (athens-auto/<timestamp>-<slug>) from main, commit a Base64 code patch to that branch, and automatically open a Pull Request (never pushes directly to protected main).",
                    properties = listOf(
                        Triple("slug", "STRING", "Short kebab-case change identifier for the auto-branch name."),
                        Triple("file_path", "STRING", "Target repository file path to create or update."),
                        Triple("new_content", "STRING", "Complete UTF-8 source text of the updated file."),
                        Triple("commit_message", "STRING", "Clear commit message describing the fix or feature."),
                        Triple("pr_title", "STRING", "Optional Pull Request title."),
                        Triple("pr_body", "STRING", "Optional Pull Request summary body."),
                        Triple("base_branch", "STRING", "Optional base branch to fork from (defaults to 'main').")
                    ),
                    required = listOf("slug", "file_path", "new_content", "commit_message")
                ))
                add(functionTool(
                    name = "check_ci_build_status",
                    description = "Check GitHub Actions CI build status for a branch or commit SHA, extract compiler/test failure excerpts for self-healing diagnosis, or discover APK artifact URLs when green.",
                    properties = listOf(
                        Triple("branch", "STRING", "Optional branch filter (e.g. 'main' or 'athens-auto/...')."),
                        Triple("commit_sha", "STRING", "Optional head commit SHA prefix filter."),
                        Triple("max_retries", "INTEGER", "Bounded self-healing retry budget (1-5, default 3)."),
                        Triple("current_retry", "INTEGER", "Current self-healing attempt count (0-5, default 0).")
                    ),
                    required = emptyList()
                ))
                add(functionTool(
                    name = "trigger_self_ota_update",
                    description = "Download the latest green GitHub Actions APK artifact, unzip safely to app cache, and install via 2-tier escalation (Silent Root/Shizuku pm install -r, or Standard FileProvider + REQUEST_INSTALL_PACKAGES).",
                    properties = listOf(
                        Triple("artifact_url", "STRING", "Optional direct GitHub artifact zip or APK download URL; blank auto-picks the latest green CI APK artifact."),
                        Triple("branch", "STRING", "Branch to query for green CI APK artifacts if artifact_url is empty (defaults to 'main').")
                    ),
                    required = emptyList()
                ))
                add(functionTool(
                    name = "delegate_to_qwen_coder",
                    description = "Dual-Brain CODER handoff: Delegate fast code drafting, ATHENS_SCRIPT, Shell/Termux commands, or JSON/Regex transforms to local Qwen Coder.",
                    properties = listOf(
                        Triple("task", "STRING", "Clear coding or scripting task specification."),
                        Triple("language", "STRING", "Target format: ATHENS_SCRIPT, COMMAND_PIPELINE, SHELL, or PYTHON."),
                        Triple("context_spec", "STRING", "Optional Gemini Analyst architectural plan or constraints."),
                        Triple("execute_in_sandbox", "BOOLEAN", "If true and language is ATHENS_SCRIPT/COMMAND_PIPELINE, execute immediately in DynamicScriptSandbox.")
                    ),
                    required = listOf("task")
                ))
                add(functionTool(
                    name = "verify_code_with_gemini",
                    description = "Dual-Brain ANALYST handoff: Audit code drafts, scripts, shell commands, or CI error logs for defects and produce verified fixes.",
                    properties = listOf(
                        Triple("code_or_command", "STRING", "Code, script, or shell command to review."),
                        Triple("goal_or_logs", "STRING", "Original intent or CI/compiler error logs."),
                        Triple("context", "STRING", "Optional project/module context.")
                    ),
                    required = listOf("code_or_command")
                ))
                add(functionTool(
                    name = "install_universal_plugin",
                    description = "Ingest and hot-load an external plugin immediately without rebuilding APK: MCP server (JSON-RPC), OpenAPI/Swagger JSON spec, or Termux CLI/GitHub repo.",
                    properties = listOf(
                        Triple("source_type", "STRING", "Plugin channel: 'MCP', 'OPENAPI', or 'TERMUX_CLI'."),
                        Triple("endpoint_or_spec", "STRING", "MCP server HTTP URL, OpenAPI URL/JSON, or GitHub repo / pip:pkg / npm:pkg / CLI command."),
                        Triple("name", "STRING", "Optional human-friendly plugin name."),
                        Triple("auth_header_json", "STRING", "Optional Bearer token or JSON map of HTTP auth headers.")
                    ),
                    required = listOf("source_type", "endpoint_or_spec")
                ))
                add(functionTool(
                    name = "list_installed_plugins",
                    description = "List all installed Universal Plugins, their enable/disable state, source channel, and hot-loaded dynamic tool names.",
                    properties = emptyList(),
                    required = emptyList()
                ))
                add(functionTool(
                    name = "remove_or_toggle_plugin",
                    description = "Enable, disable, or remove an installed Universal Plugin by ID and refresh active hot-loaded tools immediately.",
                    properties = listOf(
                        Triple("plugin_id", "STRING", "Target plugin ID from list_installed_plugins."),
                        Triple("action", "STRING", "Action: 'toggle' (default) or 'remove'."),
                        Triple("enabled", "BOOLEAN", "For 'toggle': true to enable or false to disable.")
                    ),
                    required = listOf("plugin_id")
                ))
                add(functionTool(
                    name = "execute_dynamic_plugin_tool",
                    description = "Invoke any installed dynamic plugin tool (MCP RPC tool, OpenAPI REST endpoint, or Termux CLI script) by plugin ID or dynamic tool name.",
                    properties = listOf(
                        Triple("tool_or_plugin_id", "STRING", "Dynamic tool name (e.g. mcp_..., api_..., cli_...) or plugin ID."),
                        Triple("action_name", "STRING", "Optional action/tool name override when targeting by plugin ID."),
                        Triple("arguments_json", "STRING", "JSON object string of parameters for the dynamic tool.")
                    ),
                    required = listOf("tool_or_plugin_id")
                ))
                add(functionTool(
                    name = "delegate_to_sub_agents",
                    description = "Orchestrate up to 4 specialist ATHENS sub-agents (existing or newly conjured ephemeral specialists) for complex multi-discipline missions. Do NOT call for simple Q&A or 1-2 step fast-path actions.",
                    properties = listOf(
                        Triple("goal", "STRING", "Complex mission goal requiring multi-specialist collaboration."),
                        Triple("preferredAgents", "STRING", "Optional comma-separated preferred sub-agent IDs or names (e.g. 'Researcher, Builder, Verifier').")
                    ),
                    required = listOf("goal")
                ))
                add(functionTool(
                    name = "create_sub_agent",
                    description = "Create or update a persistent Custom Sub-Agent profile (max 16 custom profiles) with validated non-recursive allowedTools.",
                    properties = listOf(
                        Triple("name", "STRING", "Distinct display name for the new specialist sub-agent (cannot collide with built-ins)."),
                        Triple("description", "STRING", "Short summary of the sub-agent's specialty."),
                        Triple("systemPrompt", "STRING", "Focused system instruction defining the sub-agent's role and output discipline."),
                        Triple("allowedTools", "STRING", "Comma-separated list of allowed Sovereign tool names (unknown and recursive delegation tools are automatically filtered).")
                    ),
                    required = listOf("name", "description", "systemPrompt", "allowedTools")
                ))
                add(functionTool(
                    name = "list_sub_agents",
                    description = "List all Built-in (Researcher, Builder, System Ops, Verifier) and persistent Custom Sub-Agent profiles with their allowed tools.",
                    properties = emptyList(),
                    required = emptyList()
                ))
                add(functionTool(
                    name = "delete_sub_agent",
                    description = "Delete a persistent Custom Sub-Agent profile by ID or name. Built-in profiles cannot be deleted.",
                    properties = listOf(
                        Triple("idOrName", "STRING", "ID or display name of the Custom Sub-Agent to delete.")
                    ),
                    required = listOf("idOrName")
                ))
                add(functionTool(
                    name = "cancel_sub_agents",
                    description = "Immediately cancel any currently running Sub-Agent mission and reset active sub-agent status.",
                    properties = emptyList(),
                    required = emptyList()
                ))
                add(functionTool(
                    name = "run_closed_loop_swarm",
                    description = "Run the ATHENS closed-loop 4-pod swarm for complex goals: Researcher -> Builder or System Ops -> Verifier, auto-revising up to 2 rounds until Verifier returns VERDICT: PASS, then synthesize the final report.",
                    properties = listOf(
                        Triple("goal", "STRING", "Complex mission goal requiring closed-loop multi-pod execution."),
                        Triple("maxRevisionRounds", "INTEGER", "Optional max revision rounds (0-2, default 2).")
                    ),
                    required = listOf("goal")
                ))
                universalPluginManager?.dynamicGeminiFunctionDeclarations()?.forEach { dynamicDecl ->
                    val sanitizedDecl = PluginSchemaSanitizer.sanitizeFunctionDeclaration(dynamicDecl)
                    if (PluginSchemaSanitizer.validateToolSchema(sanitizedDecl).isValid) {
                        add(sanitizedDecl)
                    }
                }
            }
        })
    }

    fun registeredToolNames(): Set<String> {
        val declarations = geminiToolDeclarations()
            .firstOrNull()?.jsonObject
            ?.get("functionDeclarations")?.jsonArray
            .orEmpty()
        return declarations
            .mapNotNull { it.jsonObject["name"]?.jsonPrimitive?.contentOrNull?.trim() }
            .filter { it.isNotBlank() }
            .toSet()
    }

    fun geminiToolDeclarations(allowedToolNames: Set<String>?): JsonArray {
        val full = geminiToolDeclarations()
        if (allowedToolNames == null) return full
        val declarations = full
            .firstOrNull()?.jsonObject
            ?.get("functionDeclarations")?.jsonArray
            .orEmpty()
        val filtered = declarations.filter { decl ->
            val toolName = decl.jsonObject["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            toolName in allowedToolNames && toolName !in SubAgentToolValidator.FORBIDDEN_RECURSIVE_TOOLS
        }
        if (filtered.isEmpty()) return buildJsonArray { }
        return buildJsonArray {
            add(buildJsonObject {
                putJsonArray("functionDeclarations") {
                    filtered.forEach { add(it) }
                }
            })
        }
    }

    private fun functionTool(
        name: String,
        description: String,
        properties: List<Triple<String, String, String>>,
        required: List<String> = properties.map { it.first }
    ): JsonObject = buildJsonObject {
        put("name", name)
        put("description", description)
        if (properties.isNotEmpty()) {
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
                "get_global_weather" -> handleGetGlobalWeather(
                    location = args["location"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    timeoutMs = args["timeout_ms"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: GlobalWeatherClient.DEFAULT_TIMEOUT_MS
                )
                "list_remote_cameras" -> handleRemoteCamerasAction(
                    action = args["action"]?.jsonPrimitive?.contentOrNull ?: "list",
                    name = args["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    url = args["url"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    location = args["location"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    kind = args["kind"]?.jsonPrimitive?.contentOrNull.orEmpty()
                )
                "capture_stream_feed" -> handleCaptureStreamFeed(
                    cameraIdOrUrl = args["camera_id_or_url"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    attachToVision = false,
                    label = args["label"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    timeoutMs = args["timeout_ms"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: OmniStreamHarvester.DEFAULT_TIMEOUT_MS
                )
                "scan_local_network" -> handleScanLocalNetwork(
                    target = args["target_cidr_or_host"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    portsCsv = args["ports_csv"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    timeoutMs = args["timeout_ms"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: NetworkDiscoveryEngine.DEFAULT_SCAN_TIMEOUT_MS
                )
                "send_raw_socket_command" -> handleSendRawSocketCommand(
                    host = args["host"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    port = args["port"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0,
                    payload = args["payload"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    protocol = args["protocol"]?.jsonPrimitive?.contentOrNull ?: "TCP",
                    readResponse = args["read_response"]?.jsonPrimitive?.booleanOrNull ?: true,
                    timeoutMs = args["timeout_ms"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: NetworkDiscoveryEngine.DEFAULT_SOCKET_TIMEOUT_MS
                )
                "execute_system_shell" -> handleExecuteSystemShell(
                    command = args["command"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    mode = args["mode"]?.jsonPrimitive?.contentOrNull ?: "AUTO",
                    socketName = args["socket_name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    tcpPort = args["tcp_port"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0,
                    timeoutMs = args["timeout_ms"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: SystemShellBridge.DEFAULT_TIMEOUT_MS,
                    offlineOnly = false
                )
                "tap_screen_coordinates" -> {
                    val x = args["x"]?.jsonPrimitive?.contentOrNull?.toFloatOrNull() ?: -1f
                    val y = args["y"]?.jsonPrimitive?.contentOrNull?.toFloatOrNull() ?: -1f
                    val durationMs = args["duration_ms"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 80L
                    if (x < 0f || y < 0f) """{"success":false,"error":"Valid non-negative x and y coordinates are required"}"""
                    else automationController?.tapCoordinates(x, y, durationMs)?.getOrElse { """{"success":false,"error":"${it.localizedMessage ?: "Tap failed"}"}""" }
                        ?: """{"available":false,"message":"Cross-App Automation is not initialized"}"""
                }
                "search_web_live" -> LiveWebClient.searchWebLive(
                    args["query"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    args["limit"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 5
                )
                "fetch_webpage_text" -> LiveWebClient.fetchWebpageText(
                    args["url"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    args["max_chars"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 4000
                )
                "type_text_on_screen" -> effectiveOmniDevice?.typeTextOnScreen(
                    args["text"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    args["submit"]?.jsonPrimitive?.booleanOrNull ?: false
                ) ?: """{"success":false,"error":"OmniDeviceController unavailable"}"""
                "tap_element_by_text" -> effectiveOmniDevice?.tapElementByText(
                    args["targetText"]?.jsonPrimitive?.contentOrNull.orEmpty()
                ) ?: """{"success":false,"error":"OmniDeviceController unavailable"}"""
                "termux_api_action" -> effectiveOmniDevice?.termuxApiAction(
                    args["action"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    args["arg"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    args["timeout_ms"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 5000L
                ) ?: """{"success":false,"error":"OmniDeviceController unavailable"}"""
                "delegate_to_opencode" -> effectiveOmniDevice?.delegateToOpenCode(
                    args["task"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    args["timeout_ms"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 15000L
                ) ?: """{"success":false,"error":"OmniDeviceController unavailable"}"""
                "swipe_screen_gesture" -> {
                    val sx = args["start_x"]?.jsonPrimitive?.contentOrNull?.toFloatOrNull() ?: -1f
                    val sy = args["start_y"]?.jsonPrimitive?.contentOrNull?.toFloatOrNull() ?: -1f
                    val ex = args["end_x"]?.jsonPrimitive?.contentOrNull?.toFloatOrNull() ?: -1f
                    val ey = args["end_y"]?.jsonPrimitive?.contentOrNull?.toFloatOrNull() ?: -1f
                    val durationMs = args["duration_ms"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 320L
                    if (sx < 0f || sy < 0f || ex < 0f || ey < 0f) """{"success":false,"error":"Valid non-negative start and end coordinates are required"}"""
                    else automationController?.swipeGesture(sx, sy, ex, ey, durationMs)?.getOrElse { """{"success":false,"error":"${it.localizedMessage ?: "Swipe failed"}"}""" }
                        ?: """{"available":false,"message":"Cross-App Automation is not initialized"}"""
                }
                "probe_system_access_tiers" -> handleProbeSystemAccessTiers(
                    verifyRootLive = args["verify_root_live"]?.jsonPrimitive?.booleanOrNull ?: true,
                    offlineOnly = false
                )
                "execute_with_escalation" -> handleExecuteWithEscalation(
                    targetAction = args["target_action"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    commandOrPayload = args["command_or_payload"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    preferredStartTierRaw = args["preferred_start_tier"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    remoteUrl = args["remote_url"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    remoteHost = args["remote_host"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    remotePort = args["remote_port"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0,
                    maxAttempts = args["max_attempts"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: AdaptiveExecutionRequest.DEFAULT_MAX_ATTEMPTS,
                    timeoutMs = args["timeout_ms"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: AdaptiveExecutionRequest.DEFAULT_TIMEOUT_MS,
                    offlineOnly = false
                )
                "inspect_self_code" -> handleInspectSelfCode(
                    mode = args["mode"]?.jsonPrimitive?.contentOrNull ?: "list",
                    path = args["path"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    branch = args["branch"]?.jsonPrimitive?.contentOrNull ?: "main"
                )
                "propose_self_patch" -> handleProposeSelfPatch(
                    slug = args["slug"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    filePath = args["file_path"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    newContent = args["new_content"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    commitMessage = args["commit_message"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    prTitle = args["pr_title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    prBody = args["pr_body"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    baseBranch = args["base_branch"]?.jsonPrimitive?.contentOrNull ?: "main"
                )
                "check_ci_build_status" -> handleCheckCiBuildStatus(
                    branch = args["branch"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    commitSha = args["commit_sha"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    maxRetries = args["max_retries"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: com.example.core.evolution.CiBuildMonitor.DEFAULT_MAX_RETRIES,
                    currentRetry = args["current_retry"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
                )
                "trigger_self_ota_update" -> handleTriggerSelfOtaUpdate(
                    artifactUrl = args["artifact_url"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    branch = args["branch"]?.jsonPrimitive?.contentOrNull ?: "main"
                )
                "delegate_to_qwen_coder" -> DualBrainAndPluginToolHandlers.handleDelegateToQwenCoder(
                    orchestrator = dualBrainOrchestrator,
                    args = args
                )
                "verify_code_with_gemini" -> DualBrainAndPluginToolHandlers.handleVerifyCodeWithGemini(
                    orchestrator = dualBrainOrchestrator,
                    args = args
                )
                "install_universal_plugin" -> DualBrainAndPluginToolHandlers.handleInstallUniversalPlugin(
                    pluginManager = universalPluginManager,
                    args = args,
                    offlineOnly = false
                )
                "list_installed_plugins" -> DualBrainAndPluginToolHandlers.handleListInstalledPlugins(universalPluginManager)
                "remove_or_toggle_plugin" -> DualBrainAndPluginToolHandlers.handleRemoveOrTogglePlugin(
                    pluginManager = universalPluginManager,
                    args = args
                )
                "execute_dynamic_plugin_tool" -> DualBrainAndPluginToolHandlers.handleExecuteDynamicPluginTool(
                    pluginManager = universalPluginManager,
                    toolOrPluginId = args["tool_or_plugin_id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    actionNameOverride = args["action_name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    rawArgsJson = args["arguments_json"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    directArgs = args,
                    offlineOnly = false
                )
                "delegate_to_sub_agents" -> SubAgentToolHandlers.handleDelegateToSubAgents(
                    orchestrator = subAgentOrchestrator,
                    args = args
                )
                "create_sub_agent" -> SubAgentToolHandlers.handleCreateSubAgent(
                    orchestrator = subAgentOrchestrator,
                    registeredTools = registeredToolNames(),
                    args = args
                )
                "list_sub_agents" -> SubAgentToolHandlers.handleListSubAgents(
                    orchestrator = subAgentOrchestrator
                )
                "delete_sub_agent" -> SubAgentToolHandlers.handleDeleteSubAgent(
                    orchestrator = subAgentOrchestrator,
                    args = args
                )
                "cancel_sub_agents" -> SubAgentToolHandlers.handleCancelSubAgents(
                    orchestrator = subAgentOrchestrator
                )
                "run_closed_loop_swarm" -> SubAgentToolHandlers.handleRunClosedLoopSwarm(
                    orchestrator = subAgentOrchestrator,
                    args = args
                )
                else -> {
                    if (universalPluginManager?.hasDynamicTool(name) == true) {
                        DualBrainAndPluginToolHandlers.handleExecuteDynamicPluginTool(
                            pluginManager = universalPluginManager,
                            toolOrPluginId = name,
                            actionNameOverride = "",
                            rawArgsJson = "",
                            directArgs = args,
                            offlineOnly = false
                        )
                    } else {
                        success = false
                        """{"error":"Unknown sovereign tool: $name"}"""
                    }
                }
            }
        } catch (e: Exception) {
            success = false
            serializeToolExecutionError(e)
        }

        val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
        val argsStr = when (name) {
            "input_ui_text" -> """{"text":"[REDACTED]","label":"${args["label"]?.jsonPrimitive?.contentOrNull.orEmpty()}"}"""
            "send_sms" -> """{"phone_number":"[REDACTED]","message":"[REDACTED]"}"""
            "publish_mqtt_message" -> """{"host":"${args["host"]?.jsonPrimitive?.contentOrNull.orEmpty()}","topic":"${args["topic"]?.jsonPrimitive?.contentOrNull.orEmpty()}","payload":"[REDACTED]","username":"[REDACTED]","password":"[REDACTED]"}"""
            "propose_self_patch" -> """{"slug":"${args["slug"]?.jsonPrimitive?.contentOrNull.orEmpty()}","file_path":"${args["file_path"]?.jsonPrimitive?.contentOrNull.orEmpty()}","commit_message":"${args["commit_message"]?.jsonPrimitive?.contentOrNull.orEmpty().take(120)}"}"""
            else -> args.toString()
        }
        val topLevelOnlyTools = setOf(
            "execute_with_escalation",
            "inspect_self_code",
            "propose_self_patch",
            "check_ci_build_status",
            "trigger_self_ota_update",
            "delegate_to_qwen_coder",
            "verify_code_with_gemini",
            "install_universal_plugin",
            "list_installed_plugins",
            "remove_or_toggle_plugin",
            "execute_dynamic_plugin_tool",
            "delegate_to_sub_agents",
            "create_sub_agent",
            "list_sub_agents",
            "delete_sub_agent",
            "cancel_sub_agents",
            "search_web_live",
            "fetch_webpage_text",
            "type_text_on_screen",
            "tap_element_by_text",
            "termux_api_action",
            "delegate_to_opencode"
        )
        if (name in setOf("read_screen_ui", "click_ui_element", "input_ui_text", "scroll_screen", "global_nav_action", "open_app",
                "dial_phone", "send_sms", "open_navigation", "set_alarm", "create_calendar_event", "publish_mqtt_message",
                "run_autonomous_task", "execute_sandbox_script", "get_global_weather",
                "list_remote_cameras", "capture_stream_feed", "scan_local_network", "send_raw_socket_command",
                "execute_system_shell", "tap_screen_coordinates", "swipe_screen_gesture",
                "probe_system_access_tiers") || name in topLevelOnlyTools) {
            val failedTopLevel = if (name in topLevelOnlyTools) {
                resultString.startsWith("{\"success\":false") || resultString.startsWith("{\"error\"")
            } else {
                resultString.contains("\"success\":false") || resultString.contains("\"available\":false")
            }
            if (failedTopLevel) {
                success = false
            }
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
        - list_remote_cameras()
        - execute_system_shell(command, mode)
        - tap_screen_coordinates(x, y)
        - swipe_screen_gesture(start_x, start_y, end_x, end_y)
        - probe_system_access_tiers(verify_root_live)
        - execute_with_escalation(target_action, command_or_payload, preferred_start_tier)
        - delegate_to_qwen_coder(task, language, context_spec, execute_in_sandbox)
        - list_installed_plugins()
        - remove_or_toggle_plugin(plugin_id, action, enabled)
        - execute_dynamic_plugin_tool(tool_or_plugin_id, action_name, arguments_json)
        - delegate_to_sub_agents(goal, preferredAgents)
        - create_sub_agent(name, description, systemPrompt, allowedTools)
        - list_sub_agents()
        - delete_sub_agent(idOrName)
        - cancel_sub_agents()
    """.trimIndent()

    suspend fun executeOfflineTool(name: String, args: JsonObject): ToolExecutionEvent {
        val normalized = name.trim()
        val isHotLoadedOfflinePlugin = universalPluginManager?.isOfflineCompatibleDynamicTool(normalized) == true
        if (normalized !in OFFLINE_TOOL_NAMES && !isHotLoadedOfflinePlugin) {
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
        if (normalized == "execute_system_shell") {
            val start = SystemClock.elapsedRealtime()
            val cmd = args["command"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val mode = args["mode"]?.jsonPrimitive?.contentOrNull ?: "AUTO"
            val socketName = args["socket_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val tcpPort = args["tcp_port"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
            val timeoutMs = args["timeout_ms"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: SystemShellBridge.DEFAULT_TIMEOUT_MS
            val resultString = handleExecuteSystemShell(cmd, mode, socketName, tcpPort, timeoutMs, offlineOnly = true)
            val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            val ok = !resultString.contains("\"success\":false")
            val argsStr = args.toString()
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "TOOL",
                    actionName = "execute_system_shell [Offline]",
                    inputPayload = argsStr.take(500),
                    outputPayload = resultString.take(1200),
                    success = ok,
                    durationMs = duration
                )
            )
            return ToolExecutionEvent(normalized, argsStr, resultString, ok, duration)
        }
        if (normalized == "probe_system_access_tiers") {
            val start = SystemClock.elapsedRealtime()
            val verifyRoot = args["verify_root_live"]?.jsonPrimitive?.booleanOrNull ?: true
            val resultString = handleProbeSystemAccessTiers(verifyRoot, offlineOnly = true)
            val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            val ok = resultString.startsWith("{\"success\":true")
            val argsStr = args.toString()
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "TOOL",
                    actionName = "probe_system_access_tiers [Offline]",
                    inputPayload = argsStr.take(500),
                    outputPayload = resultString.take(1200),
                    success = ok,
                    durationMs = duration
                )
            )
            return ToolExecutionEvent(normalized, argsStr, resultString, ok, duration)
        }
        if (normalized == "execute_with_escalation") {
            val start = SystemClock.elapsedRealtime()
            val resultString = handleExecuteWithEscalation(
                targetAction = args["target_action"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                commandOrPayload = args["command_or_payload"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                preferredStartTierRaw = args["preferred_start_tier"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                remoteUrl = args["remote_url"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                remoteHost = args["remote_host"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                remotePort = args["remote_port"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0,
                maxAttempts = args["max_attempts"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: AdaptiveExecutionRequest.DEFAULT_MAX_ATTEMPTS,
                timeoutMs = args["timeout_ms"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: AdaptiveExecutionRequest.DEFAULT_TIMEOUT_MS,
                offlineOnly = true
            )
            val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            val ok = resultString.startsWith("{\"success\":true")
            val argsStr = args.toString()
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "TOOL",
                    actionName = "execute_with_escalation [Offline]",
                    inputPayload = argsStr.take(500),
                    outputPayload = resultString.take(1200),
                    success = ok,
                    durationMs = duration
                )
            )
            return ToolExecutionEvent(normalized, argsStr, resultString, ok, duration)
        }
        if (normalized == "execute_dynamic_plugin_tool" || isHotLoadedOfflinePlugin) {
            val start = SystemClock.elapsedRealtime()
            val targetId = if (normalized == "execute_dynamic_plugin_tool") {
                args["tool_or_plugin_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            } else {
                normalized
            }
            val resultString = DualBrainAndPluginToolHandlers.handleExecuteDynamicPluginTool(
                pluginManager = universalPluginManager,
                toolOrPluginId = targetId,
                actionNameOverride = args["action_name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                rawArgsJson = args["arguments_json"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                directArgs = args,
                offlineOnly = true
            )
            val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            val ok = resultString.startsWith("{\"success\":true")
            val argsStr = args.toString()
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "TOOL",
                    actionName = "$normalized [Offline]",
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

        @Tool(description = "List configured remote cameras stored locally.")
        fun list_remote_cameras(): String =
            executeSync("list_remote_cameras", "{}") { handleRemoteCamerasAction("list", "", "", "", "") }

        @Tool(description = "Execute a local Android shell or LocalSocket command safely.")
        fun execute_system_shell(
            @ToolParam(description = "Shell command.") command: String,
            @ToolParam(description = "AUTO, ANDROID_SH, or LOCAL_SOCKET.") mode: String
        ): String = executeSync("execute_system_shell", """{"command":"${command.take(120)}","mode":"$mode"}""") {
            handleExecuteSystemShell(command, mode, "", 0, SystemShellBridge.DEFAULT_TIMEOUT_MS, offlineOnly = true)
        }

        @Tool(description = "Tap screen coordinates (x, y) via Accessibility Service.")
        fun tap_screen_coordinates(
            @ToolParam(description = "Screen X coordinate.") x: Float,
            @ToolParam(description = "Screen Y coordinate.") y: Float
        ): String = executeSync("tap_screen_coordinates", """{"x":$x,"y":$y}""") {
            automationController?.tapCoordinates(x, y)?.getOrElse { """{"success":false}""" }
                ?: """{"available":false}"""
        }

        @Tool(description = "Swipe screen from (start_x, start_y) to (end_x, end_y) via Accessibility Service.")
        fun swipe_screen_gesture(
            @ToolParam(description = "Start X.") start_x: Float,
            @ToolParam(description = "Start Y.") start_y: Float,
            @ToolParam(description = "End X.") end_x: Float,
            @ToolParam(description = "End Y.") end_y: Float
        ): String = executeSync("swipe_screen_gesture", """{"startX":$start_x,"startY":$start_y,"endX":$end_x,"endY":$end_y}""") {
            automationController?.swipeGesture(start_x, start_y, end_x, end_y)?.getOrElse { """{"success":false}""" }
                ?: """{"available":false}"""
        }

        @Tool(description = "Probe local access tiers (App/Accessibility, Privileged Shell/Shizuku/ADB, Root SU).")
        fun probe_system_access_tiers(): String =
            executeSync("probe_system_access_tiers", "{}") {
                handleProbeSystemAccessTiers(verifyRootLive = true, offlineOnly = true)
            }

        @Tool(description = "Execute an action with automatic iterative tier escalation across local tiers.")
        fun execute_with_escalation(
            @ToolParam(description = "Target action label.") target_action: String,
            @ToolParam(description = "Command or payload.") command_or_payload: String
        ): String = executeSync("execute_with_escalation", """{"target_action":"$target_action"}""") {
            handleExecuteWithEscalation(
                targetAction = target_action,
                commandOrPayload = command_or_payload,
                preferredStartTierRaw = "",
                remoteUrl = "",
                remoteHost = "",
                remotePort = 0,
                maxAttempts = AdaptiveExecutionRequest.DEFAULT_MAX_ATTEMPTS,
                timeoutMs = AdaptiveExecutionRequest.DEFAULT_TIMEOUT_MS,
                offlineOnly = true
            )
        }

        private fun executeSync(name: String, argsJson: String, block: suspend () -> String): String = runBlocking {
            val start = SystemClock.elapsedRealtime()
            val output = runCatching { block() }.getOrElse { serializeToolExecutionError(it) }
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

        @Tool(description = "Fetch real-time global weather telemetry for any city or 'lat,lon'.")
        fun get_global_weather(@ToolParam(description = "City name or lat,lon.") location: String): String =
            executeSync("get_global_weather", """{"location":"$location"}""") {
                handleGetGlobalWeather(location, GlobalWeatherClient.DEFAULT_TIMEOUT_MS)
            }

        @Tool(description = "List, add, or remove configured remote CCTV / IP cameras.")
        fun list_remote_cameras(
            @ToolParam(description = "list, add, or remove.") action: String,
            @ToolParam(description = "Camera name.") name: String,
            @ToolParam(description = "Stream URL for add.") url: String
        ): String = executeSync("list_remote_cameras", """{"action":"$action","name":"$name"}""") {
            handleRemoteCamerasAction(action, name, url, "", "")
        }

        @Tool(description = "Capture remote camera frame metadata without attaching images to chat or SensoryCortexManager.")
        fun capture_stream_feed(
            @ToolParam(description = "Saved camera ID/name or direct http/rtsp URL.") camera_id_or_url: String
        ): String = executeSync("capture_stream_feed", """{"camera_id_or_url":"${camera_id_or_url.take(120)}"}""") {
            handleCaptureStreamFeed(camera_id_or_url, false, "", OmniStreamHarvester.DEFAULT_TIMEOUT_MS)
        }

        @Tool(description = "Scan local Wi-Fi/LAN network, ARP cache, mDNS, and TCP ports.")
        fun scan_local_network(@ToolParam(description = "Optional CIDR/IP or empty for auto.") target_cidr_or_host: String): String =
            executeSync("scan_local_network", """{"target":"$target_cidr_or_host"}""") {
                handleScanLocalNetwork(target_cidr_or_host, "", NetworkDiscoveryEngine.DEFAULT_SCAN_TIMEOUT_MS)
            }

        @Tool(description = "Send a raw TCP or UDP socket payload to a host and port.")
        fun send_raw_socket_command(
            @ToolParam(description = "Target IP/host.") host: String,
            @ToolParam(description = "Port 1-65535.") port: Int,
            @ToolParam(description = "Payload string.") payload: String,
            @ToolParam(description = "TCP or UDP.") protocol: String
        ): String = executeSync("send_raw_socket_command", """{"host":"$host","port":$port,"protocol":"$protocol"}""") {
            handleSendRawSocketCommand(host, port, payload, protocol, true, NetworkDiscoveryEngine.DEFAULT_SOCKET_TIMEOUT_MS)
        }

        @Tool(description = "Execute a shell command via LocalSocket, Termux SSH, or Android sh.")
        fun execute_system_shell(
            @ToolParam(description = "Shell command.") command: String,
            @ToolParam(description = "AUTO, LOCAL_SOCKET, TERMUX_SSH, or ANDROID_SH.") mode: String
        ): String = executeSync("execute_system_shell", """{"command":"${command.take(120)}","mode":"$mode"}""") {
            handleExecuteSystemShell(command, mode, "", 0, SystemShellBridge.DEFAULT_TIMEOUT_MS, offlineOnly = false)
        }

        @Tool(description = "Tap exact screen coordinates (x, y) via Accessibility Service.")
        fun tap_screen_coordinates(
            @ToolParam(description = "Screen X coordinate.") x: Float,
            @ToolParam(description = "Screen Y coordinate.") y: Float
        ): String = executeSync("tap_screen_coordinates", """{"x":$x,"y":$y}""") {
            automationController?.tapCoordinates(x, y)?.getOrElse { """{"success":false}""" }
                ?: """{"available":false}"""
        }

        @Tool(description = "Swipe screen from (start_x, start_y) to (end_x, end_y) via Accessibility Service.")
        fun swipe_screen_gesture(
            @ToolParam(description = "Start X.") start_x: Float,
            @ToolParam(description = "Start Y.") start_y: Float,
            @ToolParam(description = "End X.") end_x: Float,
            @ToolParam(description = "End Y.") end_y: Float
        ): String = executeSync("swipe_screen_gesture", """{"startX":$start_x,"startY":$start_y,"endX":$end_x,"endY":$end_y}""") {
            automationController?.swipeGesture(start_x, start_y, end_x, end_y)?.getOrElse { """{"success":false}""" }
                ?: """{"available":false}"""
        }

        @Tool(description = "Probe 4 system access tiers (App/Accessibility, Shell/Shizuku/ADB, Root SU, Remote Protocol).")
        fun probe_system_access_tiers(): String =
            executeSync("probe_system_access_tiers", "{}") {
                handleProbeSystemAccessTiers(verifyRootLive = true, offlineOnly = false)
            }

        @Tool(description = "Execute action or command with iterative Probe-Adapt-Retry escalation across Tiers 1-4.")
        fun execute_with_escalation(
            @ToolParam(description = "Target action name.") target_action: String,
            @ToolParam(description = "Command or payload.") command_or_payload: String,
            @ToolParam(description = "Optional starting tier (AUTO, APP_INTENT, PRIVILEGED_SHELL, ROOT_SU, REMOTE_PROTOCOL).") preferred_start_tier: String
        ): String = executeSync("execute_with_escalation", """{"target_action":"$target_action","tier":"$preferred_start_tier"}""") {
            handleExecuteWithEscalation(
                targetAction = target_action,
                commandOrPayload = command_or_payload,
                preferredStartTierRaw = preferred_start_tier,
                remoteUrl = "",
                remoteHost = "",
                remotePort = 0,
                maxAttempts = AdaptiveExecutionRequest.DEFAULT_MAX_ATTEMPTS,
                timeoutMs = AdaptiveExecutionRequest.DEFAULT_TIMEOUT_MS,
                offlineOnly = false
            )
        }

        @Tool(description = "Inspect ATHENS GitHub repo files or read source code.")
        fun inspect_self_code(
            @ToolParam(description = "list or read") mode: String,
            @ToolParam(description = "Repository file or directory path") path: String,
            @ToolParam(description = "Branch name, e.g. main") branch: String
        ): String = executeSync("inspect_self_code", """{"mode":"$mode","path":"$path","branch":"$branch"}""") {
            handleInspectSelfCode(mode, path, branch)
        }

        @Tool(description = "Create an auto-branch, commit a Base64 patch, and open a PR on GitHub.")
        fun propose_self_patch(
            @ToolParam(description = "Short branch slug") slug: String,
            @ToolParam(description = "Target file path") file_path: String,
            @ToolParam(description = "Updated UTF-8 file text") new_content: String,
            @ToolParam(description = "Commit message") commit_message: String
        ): String = executeSync("propose_self_patch", """{"slug":"$slug","file_path":"$file_path"}""") {
            handleProposeSelfPatch(slug, file_path, new_content, commit_message, "", "", "main")
        }

        @Tool(description = "Check GitHub Actions CI build status, error log excerpt, and APK artifacts.")
        fun check_ci_build_status(
            @ToolParam(description = "Optional branch filter") branch: String,
            @ToolParam(description = "Optional commit SHA prefix") commit_sha: String
        ): String = executeSync("check_ci_build_status", """{"branch":"$branch","commit_sha":"$commit_sha"}""") {
            handleCheckCiBuildStatus(branch, commit_sha, com.example.core.evolution.CiBuildMonitor.DEFAULT_MAX_RETRIES, 0)
        }

        @Tool(description = "Download and install the latest green CI APK OTA update.")
        fun trigger_self_ota_update(
            @ToolParam(description = "Optional direct artifact URL or blank for latest green CI") artifact_url: String,
            @ToolParam(description = "Branch name, e.g. main") branch: String
        ): String = executeSync("trigger_self_ota_update", """{"branch":"$branch"}""") {
            handleTriggerSelfOtaUpdate(artifact_url, branch)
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
                    val rawOutput = block()
                    (sanitizePayload(rawOutput) as? String) ?: rawOutput
                } catch (e: Exception) {
                    success = false
                    serializeToolExecutionError(e)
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

    private suspend fun handleGetGlobalWeather(location: String, timeoutMs: Long): String {
        val r = effectiveWeatherClient.getGlobalWeather(location, timeoutMs)
        return buildJsonObject {
            put("success", r.success)
            put("location", r.locationName)
            put("latitude", r.latitude)
            put("longitude", r.longitude)
            put("timezone", r.timezone)
            put("temperatureC", r.temperatureC)
            put("apparentTemperatureC", r.apparentTemperatureC)
            put("humidityPercent", r.humidityPercent)
            put("windSpeedKmh", r.windSpeedKmh)
            put("windDirectionDeg", r.windDirectionDeg)
            put("windGustsKmh", r.windGustsKmh)
            put("cloudCoverPercent", r.cloudCoverPercent)
            put("pressureHpa", r.pressureHpa)
            put("precipitationMm", r.precipitationMm)
            put("condition", r.conditionLabel)
            put("visibilityMeters", r.visibilityMeters)
            put("source", r.source)
            put("durationMs", r.durationMs)
            if (r.errorMessage.isNotBlank()) put("error", r.errorMessage)
        }.toString()
    }

    private suspend fun handleRemoteCamerasAction(
        action: String,
        name: String,
        url: String,
        location: String,
        kind: String
    ): String {
        val op = action.trim().lowercase(Locale.US).ifBlank { "list" }
        when (op) {
            "add", "upsert", "save" -> {
                val added = runCatching {
                    effectiveStreamHarvester.upsertCamera(name = name, streamUrl = url, kind = kind, locationTag = location)
                }
                added.fold(
                    onSuccess = { cam ->
                        return buildJsonObject {
                            put("success", true)
                            put("action", "add")
                            put("cameraId", cam.id)
                            put("name", cam.name)
                            put("kind", cam.kind.name)
                            put("streamUrl", cam.streamUrl)
                        }.toString()
                    },
                    onFailure = { err ->
                        return buildJsonObject {
                            put("success", false)
                            put("error", err.localizedMessage ?: "Failed to add camera")
                        }.toString()
                    }
                )
            }
            "remove", "delete" -> {
                val removed = effectiveStreamHarvester.removeCamera(name.ifBlank { url })
                return buildJsonObject {
                    put("success", removed)
                    put("action", "remove")
                    put("removed", removed)
                }.toString()
            }
            else -> {
                val cams = effectiveStreamHarvester.listCameras()
                val arr = buildJsonArray {
                    cams.forEach { c ->
                        add(buildJsonObject {
                            put("id", c.id)
                            put("name", c.name)
                            put("kind", c.kind.name)
                            put("locationTag", c.locationTag)
                            put("streamUrl", c.streamUrl)
                            put("lastStatus", c.lastStatus)
                        })
                    }
                }
                return buildJsonObject {
                    put("success", true)
                    put("count", cams.size)
                    put("cameras", arr)
                }.toString()
            }
        }
    }

    private suspend fun handleCaptureStreamFeed(
        cameraIdOrUrl: String,
        attachToVision: Boolean,
        label: String,
        timeoutMs: Long
    ): String {
        val r = effectiveStreamHarvester.captureStreamFeed(cameraIdOrUrl, attachToVision, label, timeoutMs)
        return buildJsonObject {
            put("success", r.success)
            put("cameraId", r.cameraId)
            put("cameraName", r.cameraName)
            put("sourceKind", r.sourceKind.name)
            put("widthPx", r.widthPx)
            put("heightPx", r.heightPx)
            put("compressedBase64Bytes", r.compressedBase64Bytes)
            put("attachedToVision", r.attachedToVision)
            put("contentType", r.contentType)
            put("durationMs", r.durationMs)
            if (r.errorMessage.isNotBlank()) put("error", r.errorMessage)
        }.toString()
    }

    private suspend fun handleScanLocalNetwork(
        target: String,
        portsCsv: String,
        timeoutMs: Long
    ): String {
        val engine = effectiveNetworkDiscovery
            ?: return """{"success":false,"error":"NetworkDiscoveryEngine unavailable (Android context missing)"}"""
        val ports = portsCsv.split(',')
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it in 1..65535 }
            .ifEmpty { NetworkDiscoveryEngine.DEFAULT_SCAN_PORTS }
        val r = engine.scanLocalNetwork(targetCidrOrHost = target, ports = ports, timeoutMs = timeoutMs)
        val hostsArr = buildJsonArray {
            r.hosts.forEach { h ->
                add(buildJsonObject {
                    put("ip", h.ipAddress)
                    put("hostName", h.hostName)
                    put("macAddress", h.macAddress)
                    put("discoverySource", h.discoverySource)
                    putJsonArray("openPorts") { h.openPorts.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
                    putJsonArray("services") { h.detectedServices.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
                })
            }
        }
        return buildJsonObject {
            put("success", r.success)
            put("scannedTarget", r.scannedTarget)
            putJsonArray("localInterfaces") { r.localInterfaces.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
            put("hostsScannedCount", r.hostsScannedCount)
            put("activeHostsCount", r.hosts.size)
            put("hosts", hostsArr)
            put("durationMs", r.durationMs)
            if (r.errorMessage.isNotBlank()) put("error", r.errorMessage)
        }.toString()
    }

    private suspend fun handleSendRawSocketCommand(
        host: String,
        port: Int,
        payload: String,
        protocol: String,
        readResponse: Boolean,
        timeoutMs: Long
    ): String {
        val engine = effectiveNetworkDiscovery
            ?: return """{"success":false,"error":"NetworkDiscoveryEngine unavailable (Android context missing)"}"""
        val r = engine.sendRawSocketCommand(host, port, payload, protocol, readResponse, timeoutMs)
        return buildJsonObject {
            put("success", r.success)
            put("host", r.host)
            put("port", r.port)
            put("protocol", r.protocol)
            put("bytesSent", r.bytesSent)
            put("responseText", r.responseText.take(1500))
            put("durationMs", r.durationMs)
            if (r.errorMessage.isNotBlank()) put("error", r.errorMessage)
        }.toString()
    }

    private suspend fun handleExecuteSystemShell(
        command: String,
        mode: String,
        socketName: String,
        tcpPort: Int,
        timeoutMs: Long,
        offlineOnly: Boolean
    ): String {
        val r = effectiveSystemShell.executeCommand(
            command = command,
            modeRaw = mode,
            socketName = socketName,
            tcpPort = tcpPort,
            timeoutMs = timeoutMs,
            offlineOnly = offlineOnly
        )
        return buildJsonObject {
            put("success", r.success)
            put("modeUsed", r.modeUsed.name)
            put("exitCode", r.exitCode)
            put("stdout", r.stdout.take(1500))
            put("stderr", r.stderr.take(600))
            put("durationMs", r.durationMs)
            if (r.errorMessage.isNotBlank()) put("error", r.errorMessage)
        }.toString()
    }

    private suspend fun handleProbeSystemAccessTiers(
        verifyRootLive: Boolean,
        offlineOnly: Boolean
    ): String {
        val engine = effectiveRootEscalation
            ?: return """{"success":false,"error":"RootEscalationEngine unavailable (Android context missing)"}"""
        val report = engine.probeAvailableTiers(verifyRootLive = verifyRootLive, offlineOnly = offlineOnly)
        val tiersArr = buildJsonArray {
            report.tiers.forEach { t ->
                add(buildJsonObject {
                    put("tier", t.tier.name)
                    put("level", t.tier.level)
                    put("available", t.available)
                    put("activeMechanism", t.activeMechanism)
                    putJsonArray("mechanisms") { t.detectedMechanisms.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
                    put("detail", t.detail)
                })
            }
        }
        return buildJsonObject {
            put("success", true)
            put("highestAvailableTier", report.highestAvailableTier.name)
            put("isRootVerified", report.isRootVerified)
            put("rootFlavor", report.rootFlavor)
            put("suBinaryPath", report.suBinaryPath)
            put("hasAccessibilityService", report.hasAccessibilityService)
            put("hasShizuku", report.hasShizuku)
            put("hasAdbShell", report.hasAdbShell)
            put("hasTermuxSsh", report.hasTermuxSsh)
            put("summary", report.summary)
            put("tiers", tiersArr)
            put("durationMs", report.durationMs)
        }.toString()
    }

    private suspend fun handleExecuteWithEscalation(
        targetAction: String,
        commandOrPayload: String,
        preferredStartTierRaw: String,
        remoteUrl: String,
        remoteHost: String,
        remotePort: Int,
        maxAttempts: Int,
        timeoutMs: Long,
        offlineOnly: Boolean
    ): String {
        val loop = effectiveAdaptiveLoop
            ?: return """{"success":false,"error":"AdaptiveExecutionLoop unavailable (Android context missing)"}"""
        val report = loop.execute(
            AdaptiveExecutionRequest(
                targetAction = targetAction,
                commandOrPayload = commandOrPayload,
                remoteUrl = remoteUrl,
                remoteHost = remoteHost,
                remotePort = remotePort,
                preferredStartTier = AccessTier.fromString(preferredStartTierRaw),
                maxAttempts = maxAttempts,
                timeoutMs = timeoutMs,
                offlineOnly = offlineOnly
            )
        )
        val attemptsArr = buildJsonArray {
            report.attempts.forEach { a ->
                add(buildJsonObject {
                    put("attempt", a.attemptNumber)
                    put("tier", a.tier.name)
                    put("mechanism", a.mechanism)
                    put("success", a.success)
                    put("exitCode", a.exitCode)
                    a.failureReason?.let { put("failureReason", it.name) }
                    if (a.errorMessage.isNotBlank()) put("error", a.errorMessage.take(200))
                    put("durationMs", a.durationMs)
                    put("usedLearnedShortcut", a.usedLearnedShortcut)
                })
            }
        }
        return buildJsonObject {
            put("success", report.success)
            put("action", report.action)
            report.winningTier?.let { put("winningTier", it.name) }
            if (report.winningMechanism.isNotBlank()) put("winningMechanism", report.winningMechanism)
            report.learnedShortcutTier?.let { put("learnedShortcutTier", it.name) }
            put("stoppedReason", report.stoppedReason)
            put("finalOutput", report.finalOutput.take(1500))
            put("summary", report.summary)
            put("totalDurationMs", report.totalDurationMs)
            put("attempts", attemptsArr)
        }.toString()
    }

    private suspend fun handleInspectSelfCode(
        mode: String,
        path: String,
        branch: String
    ): String {
        val op = mode.trim().lowercase(Locale.US).ifBlank { "list" }
        val cleanBranch = branch.trim().ifBlank { "main" }
        return if (op == "read") {
            val res = effectiveGitHubClient.readRepoFile(path = path, ref = cleanBranch)
            buildJsonObject {
                put("success", res.success)
                put("mode", "read")
                put("path", res.path)
                put("branch", res.branch)
                put("sha", res.sha)
                put("sizeBytes", res.sizeBytes)
                put("truncated", res.truncated)
                put("contentText", res.contentText)
                if (res.errorMessage.isNotBlank()) put("error", res.errorMessage)
            }.toString()
        } else {
            effectiveGitHubClient.listRepoFiles(path = path, ref = cleanBranch).fold(
                onSuccess = { nodes ->
                    val arr = buildJsonArray {
                        nodes.take(60).forEach { n ->
                            add(buildJsonObject {
                                put("name", n.name)
                                put("path", n.path)
                                put("type", n.type)
                                put("size", n.size)
                            })
                        }
                    }
                    buildJsonObject {
                        put("success", true)
                        put("mode", "list")
                        put("path", path.trim().trim('/'))
                        put("branch", cleanBranch)
                        put("count", nodes.size)
                        put("nodes", arr)
                    }.toString()
                },
                onFailure = { err ->
                    buildJsonObject {
                        put("success", false)
                        put("mode", "list")
                        put("error", err.localizedMessage ?: "Failed to list repo files")
                    }.toString()
                }
            )
        }
    }

    private suspend fun handleProposeSelfPatch(
        slug: String,
        filePath: String,
        newContent: String,
        commitMessage: String,
        prTitle: String,
        prBody: String,
        baseBranch: String
    ): String {
        val r = effectiveGitHubClient.proposeSelfPatch(
            slug = slug,
            filePath = filePath,
            newContent = newContent,
            commitMessage = commitMessage,
            prTitle = prTitle,
            prBody = prBody,
            baseBranch = baseBranch
        )
        return buildJsonObject {
            put("success", r.success)
            put("repo", r.repo)
            put("branchName", r.branchName)
            put("baseBranch", r.baseBranch)
            put("filePath", r.filePath)
            put("commitSha", r.commitSha)
            put("prNumber", r.prNumber)
            put("prUrl", r.prUrl)
            put("message", r.message)
            put("durationMs", r.durationMs)
            if (r.errorMessage.isNotBlank()) put("error", r.errorMessage)
        }.toString()
    }

    private suspend fun handleCheckCiBuildStatus(
        branch: String,
        commitSha: String,
        maxRetries: Int,
        currentRetry: Int
    ): String {
        val r = effectiveCiMonitor.checkCiStatus(
            branch = branch,
            commitSha = commitSha,
            maxRetries = maxRetries,
            currentRetryAttempt = currentRetry
        )
        val jobsArr = buildJsonArray {
            r.failedJobs.forEach { j ->
                add(buildJsonObject {
                    put("jobId", j.jobId)
                    put("jobName", j.jobName)
                    put("conclusion", j.conclusion)
                    putJsonArray("failedSteps") { j.failedSteps.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
                })
            }
        }
        val artifactsArr = buildJsonArray {
            r.apkArtifacts.forEach { a ->
                add(buildJsonObject {
                    put("artifactId", a.artifactId)
                    put("name", a.name)
                    put("sizeInBytes", a.sizeInBytes)
                    put("archiveDownloadUrl", a.archiveDownloadUrl)
                    put("expired", a.expired)
                })
            }
        }
        return buildJsonObject {
            put("success", r.success)
            put("repo", r.repo)
            put("branch", r.branch)
            put("runId", r.runId)
            put("runNumber", r.runNumber)
            put("workflowName", r.workflowName)
            put("status", r.status)
            put("conclusion", r.conclusion)
            put("commitSha", r.commitSha)
            put("htmlUrl", r.htmlUrl)
            put("retryQuotaRemaining", r.retryQuotaRemaining)
            put("shouldHealRetry", r.shouldHealRetry)
            put("recommendedDownloadUrl", r.recommendedDownloadUrl)
            put("errorLogExcerpt", r.errorLogExcerpt)
            put("failedJobs", jobsArr)
            put("apkArtifacts", artifactsArr)
            put("message", r.message)
            put("durationMs", r.durationMs)
            if (r.errorMessage.isNotBlank()) put("error", r.errorMessage)
        }.toString()
    }

    private suspend fun handleTriggerSelfOtaUpdate(
        artifactUrl: String,
        branch: String
    ): String {
        val installer = effectiveOtaInstaller
            ?: return """{"success":false,"error":"SelfOtaInstaller unavailable (Android context missing)"}"""
        val r = installer.downloadAndInstallOta(
            artifactUrl = artifactUrl,
            branch = branch
        )
        return buildJsonObject {
            put("success", r.success)
            put("methodUsed", r.methodUsed.name)
            put("status", r.status.name)
            put("installed", r.status == com.example.core.evolution.OtaInstallStatus.INSTALLED)
            put("artifactUrl", r.artifactUrl)
            put("extractedApkPath", r.extractedApkPath)
            put("apkSizeBytes", r.apkSizeBytes)
            put("requiresInstallPermission", r.requiresInstallPermission)
            put("installCommandOutput", r.installCommandOutput)
            put("message", r.message)
            put("durationMs", r.durationMs)
            if (r.errorMessage.isNotBlank()) put("error", r.errorMessage)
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
                "run_autonomous_task", "execute_sandbox_script", "list_autonomous_tasks",
                "list_remote_cameras", "execute_system_shell", "tap_screen_coordinates", "swipe_screen_gesture",
                "probe_system_access_tiers", "execute_with_escalation",
                "delegate_to_qwen_coder", "list_installed_plugins",
                "remove_or_toggle_plugin", "execute_dynamic_plugin_tool",
                "delegate_to_sub_agents", "create_sub_agent", "list_sub_agents",
                "delete_sub_agent", "cancel_sub_agents",
                "type_text_on_screen", "tap_element_by_text", "termux_api_action"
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
