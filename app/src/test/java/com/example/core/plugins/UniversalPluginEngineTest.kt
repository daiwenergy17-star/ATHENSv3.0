package com.example.core.plugins

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.AthensApplication
import com.example.core.memory.TotalRecallMemoryManager
import com.example.core.omni.ShellExecutionMode
import com.example.core.omni.SystemShellResult
import com.example.core.proactive.ProactiveAlertBus
import com.example.core.telemetry.DeviceTelemetryCollector
import com.example.core.tools.SovereignToolRegistry
import com.example.data.local.AthensDatabase
import com.example.data.local.SovereignPreferences
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UniversalPluginEngineTest {

    private lateinit var context: Context
    private lateinit var db: AthensDatabase
    private lateinit var preferences: SovereignPreferences
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AthensDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .addMigrations(
                AthensDatabase.MIGRATION_1_2,
                AthensDatabase.MIGRATION_2_3,
                AthensDatabase.MIGRATION_3_4,
                AthensDatabase.MIGRATION_4_5
            )
            .addCallback(AthensDatabase.TOTAL_RECALL_CALLBACK)
            .build()
        preferences = SovereignPreferences(context)
        runBlocking { ProactiveAlertBus.resetForTests() }
    }

    @After
    fun tearDown() {
        runCatching { db.close() }
        runBlocking {
            ProactiveAlertBus.resetForTests()
            val app = context as? AthensApplication
            if (app != null) {
                withTimeout(5_000) { app.shutdownForTests() }
            }
        }
        ShadowLooper.idleMainLooper()
    }

    @Test(timeout = 25_000)
    fun mcpPluginClient_discoversToolsAndInvokesHotLoadedToolViaRegistry() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "mcp-test-http").apply { isDaemon = true } }
        try {
            server.executor = executor
            server.createContext("/mcp") { exchange ->
                try {
                    val body = exchange.requestBody.bufferedReader().readText()
                    val req = json.parseToJsonElement(body).jsonObject
                    val id = req["id"]?.jsonPrimitive?.content ?: "1"
                    val method = req["method"]?.jsonPrimitive?.content.orEmpty()
                    val respText = when (method) {
                        "initialize" -> """{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2024-11-05","capabilities":{"tools":{}}}}"""
                        "tools/list" -> """
                            {
                              "jsonrpc": "2.0",
                              "id": $id,
                              "result": {
                                "tools": [
                                  {
                                    "name": "query_stock_price",
                                    "description": "Lookup ticker quote",
                                    "inputSchema": {
                                      "type": "object",
                                      "properties": {
                                        "symbol": {"type": "string", "description": "Ticker symbol"}
                                      },
                                      "required": ["symbol"]
                                    }
                                  }
                                ]
                              }
                            }
                        """.trimIndent()
                        "tools/call" -> {
                            val symbol = req["params"]?.jsonObject?.get("arguments")?.jsonObject
                                ?.get("symbol")?.jsonPrimitive?.content ?: "UNKNOWN"
                            """{"jsonrpc":"2.0","id":$id,"result":{"content":[{"type":"text","text":"$symbol=245.50 USD"}]}}"""
                        }
                        else -> """{"jsonrpc":"2.0","id":$id,"error":{"code":-32601,"message":"Method not found"}}"""
                    }
                    val bytes = respText.toByteArray()
                    exchange.responseHeaders.add("Content-Type", "application/json")
                    exchange.responseHeaders.add("Connection", "close")
                    exchange.sendResponseHeaders(200, bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                } finally {
                    exchange.close()
                }
            }
            server.start()

            val mcpUrl = "http://127.0.0.1:${server.address.port}/mcp"
            val pluginManager = UniversalPluginManager(
                pluginDao = db.pluginDao(),
                auditLogDao = db.auditLogDao()
            )
            val registry = SovereignToolRegistry(
                telemetryCollector = DeviceTelemetryCollector(context),
                auditLogDao = db.auditLogDao(),
                localModelDao = db.localModelDao(),
                preferences = preferences,
                memoryManager = TotalRecallMemoryManager(db.memoryDao(), db.auditLogDao(), context.packageName),
                context = context,
                universalPluginManager = pluginManager
            )

            val installRes = pluginManager.installPlugin(
                sourceTypeRaw = "MCP",
                endpointOrSpec = mcpUrl,
                customName = "Market MCP"
            )
            assertTrue(installRes.success)
            assertEquals(1, installRes.discoveredTools.size)
            val dynamicToolName = installRes.discoveredTools.first().toolName
            assertTrue(dynamicToolName.startsWith("mcp_"))

            // Hot-loaded immediately into Gemini declarations without rebuild
            val decls = registry.geminiToolDeclarations().toString()
            assertTrue(decls.contains(dynamicToolName))

            // Invoke directly via SovereignToolRegistry
            val execEvent = registry.executeCloudTool(
                dynamicToolName,
                buildJsonObject { put("symbol", "GOOG") }
            )
            assertTrue(execEvent.success)
            assertTrue(execEvent.resultJson.contains("GOOG=245.50 USD"))

            // Disabling plugin removes it from Gemini declarations immediately
            assertTrue(pluginManager.togglePlugin(installRes.plugin!!.id, false))
            assertFalse(registry.geminiToolDeclarations().toString().contains(dynamicToolName))
        } finally {
            runCatching { server.stop(0) }
            executor.shutdownNow()
            executor.awaitTermination(2, TimeUnit.SECONDS)
        }
    }

    @Test(timeout = 25_000)
    fun openApiPluginImporter_parsesSchemaAndExecutesLiveEndpoint() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "openapi-test-http").apply { isDaemon = true } }
        try {
            server.executor = executor
            val portRef = server.address.port
            server.createContext("/spec.json") { exchange ->
                try {
                    val spec = """
                        {
                          "openapi": "3.0.0",
                          "info": {"title": "Home Thermostat API", "description": "Control home climate"},
                          "servers": [{"url": "http://127.0.0.1:$portRef"}],
                          "paths": {
                            "/rooms/{roomId}/temp": {
                              "post": {
                                "operationId": "setRoomTemp",
                                "summary": "Set target room temperature",
                                "parameters": [
                                  {"name": "roomId", "in": "path", "required": true, "schema": {"type": "string"}}
                                ],
                                "requestBody": {
                                  "content": {
                                    "application/json": {
                                      "schema": {
                                        "type": "object",
                                        "properties": {
                                          "celsius": {"type": "number", "description": "Target C"}
                                        },
                                        "required": ["celsius"]
                                      }
                                    }
                                  }
                                }
                              }
                            }
                          }
                        }
                    """.trimIndent()
                    val bytes = spec.toByteArray()
                    exchange.responseHeaders.add("Content-Type", "application/json")
                    exchange.responseHeaders.add("Connection", "close")
                    exchange.sendResponseHeaders(200, bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                } finally {
                    exchange.close()
                }
            }
            server.createContext("/rooms/studio/temp") { exchange ->
                try {
                    val reqBody = exchange.requestBody.bufferedReader().readText()
                    val payload = """{"updated":true,"room":"studio","received":$reqBody}""".toByteArray()
                    exchange.responseHeaders.add("Content-Type", "application/json")
                    exchange.responseHeaders.add("Connection", "close")
                    exchange.sendResponseHeaders(200, payload.size.toLong())
                    exchange.responseBody.use { it.write(payload) }
                } finally {
                    exchange.close()
                }
            }
            server.start()

            val pluginManager = UniversalPluginManager(
                pluginDao = db.pluginDao(),
                auditLogDao = db.auditLogDao()
            )
            val installRes = pluginManager.installPlugin(
                sourceTypeRaw = "OPENAPI",
                endpointOrSpec = "http://127.0.0.1:$portRef/spec.json",
                customName = "Thermostat"
            )
            assertTrue(installRes.success)
            val toolName = installRes.discoveredTools.first().toolName
            assertTrue(toolName.startsWith("api_"))

            val execRes = pluginManager.executeTool(
                toolOrPluginId = toolName,
                arguments = buildJsonObject {
                    put("roomId", "studio")
                    put("celsius", 23)
                }
            )
            assertTrue(execRes.success)
            assertEquals(200, execRes.httpStatus)
            assertTrue(execRes.output.contains("\"room\":\"studio\""))
            assertTrue(execRes.output.contains("23"))
        } finally {
            runCatching { server.stop(0) }
            executor.shutdownNow()
            executor.awaitTermination(2, TimeUnit.SECONDS)
        }
    }

    @Test
    fun termuxPluginHarvester_installsAndRunsInOfflineMode() = runBlocking {
        val executedCommands = mutableListOf<String>()
        val harvester = TermuxPluginHarvester(
            customShellRunner = { command, _, _ ->
                executedCommands += command
                SystemShellResult(
                    success = true,
                    modeUsed = ShellExecutionMode.ANDROID_SH,
                    command = command,
                    stdout = "termux-cli-ok: yt-dlp v2026",
                    exitCode = 0
                )
            }
        )
        val pluginManager = UniversalPluginManager(
            pluginDao = db.pluginDao(),
            auditLogDao = db.auditLogDao(),
            termuxHarvester = harvester
        )
        val registry = SovereignToolRegistry(
            telemetryCollector = DeviceTelemetryCollector(context),
            auditLogDao = db.auditLogDao(),
            localModelDao = db.localModelDao(),
            preferences = preferences,
            context = context,
            universalPluginManager = pluginManager
        )

        val res = pluginManager.installPlugin(
            sourceTypeRaw = "TERMUX_CLI",
            endpointOrSpec = "pip:yt-dlp",
            customName = "Media Fetcher",
            offlineOnly = true
        )
        assertTrue(res.success)
        assertTrue(executedCommands.first().contains(".athens/plugins/"))
        val cliToolName = res.discoveredTools.first().toolName

        val offlineExec = registry.executeOfflineTool(
            cliToolName,
            buildJsonObject { put("args", "--version") }
        )
        assertTrue(offlineExec.success)
        assertTrue(offlineExec.resultJson.contains("yt-dlp v2026"))

        val pluginLogs = db.auditLogDao().observeByCategory("PLUGIN").first()
        assertTrue(pluginLogs.isNotEmpty())
    }

    @Test
    fun migration4To5_createsPluginsTableAndIndexes() {
        val callback = object : SupportSQLiteOpenHelper.Callback(4) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS chat_messages (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, role TEXT NOT NULL, content TEXT NOT NULL, engineSource TEXT NOT NULL, toolCallsJson TEXT NOT NULL, latencyMs INTEGER NOT NULL, timestamp INTEGER NOT NULL)")
            }
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(null)
                .callback(callback)
                .build()
        )
        try {
            val writable = helper.writableDatabase
            AthensDatabase.MIGRATION_4_5.migrate(writable)
            val cols = mutableListOf<String>()
            writable.query("PRAGMA table_info(`plugins`)").use { c ->
                val idx = c.getColumnIndexOrThrow("name")
                while (c.moveToNext()) cols += c.getString(idx)
            }
            assertEquals(
                listOf(
                    "id",
                    "name",
                    "description",
                    "sourceType",
                    "endpointOrPath",
                    "authHeaderOrEnvJson",
                    "toolManifestJson",
                    "isEnabled",
                    "installedAt",
                    "lastInvokedAt"
                ),
                cols
            )
        } finally {
            helper.close()
        }
    }
}
