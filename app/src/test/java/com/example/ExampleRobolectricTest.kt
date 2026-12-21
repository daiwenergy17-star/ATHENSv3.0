package com.example

import android.app.Application
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import android.graphics.Bitmap
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.media.MediaPipelineManager
import com.example.core.memory.MemoryIngestResult
import com.example.core.memory.NotificationCandidate
import com.example.core.memory.TotalRecallMemoryManager
import com.example.core.telemetry.DeviceTelemetryCollector
import com.example.core.telemetry.ResourceGuard
import com.example.core.tools.SovereignToolRegistry
import com.example.core.vision.SensoryCortexManager
import com.example.data.local.AthensDatabase
import com.example.data.local.AuditLogEntity
import com.example.data.local.SovereignPreferences
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    private val composeRule = createAndroidComposeRule<MainActivity>()

    private val shutdownRule = object : org.junit.rules.TestWatcher() {
        override fun finished(description: org.junit.runner.Description) {
            val app = ApplicationProvider.getApplicationContext<Context>() as? AthensApplication
            if (app != null) {
                runBlocking { withTimeout(5_000) { app.shutdownForTests() } }
            }
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
        }
    }

    @get:Rule
    val ruleChain: org.junit.rules.RuleChain =
        org.junit.rules.RuleChain.outerRule(shutdownRule).around(composeRule)

    private lateinit var db: AthensDatabase

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AthensDatabase::class.java)
            .addCallback(AthensDatabase.TOTAL_RECALL_CALLBACK)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        if (::db.isInitialized) db.close()
    }

    @Test
    fun `read app name string from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("ATHENS", appName)
    }

    @Test
    fun `sovereign tool registry executes telemetry, memory tools, and persists audit log`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val telemetry = DeviceTelemetryCollector(context)
        val prefs = SovereignPreferences(context)
        val memoryManager = TotalRecallMemoryManager(
            memoryDao = db.memoryDao(),
            auditLogDao = db.auditLogDao(),
            selfPackageName = context.packageName
        )
        val mediaPipelineManager = MediaPipelineManager(
            context = context,
            auditLogDao = db.auditLogDao(),
            memoryManager = memoryManager
        )
        val registry = SovereignToolRegistry(
            telemetryCollector = telemetry,
            auditLogDao = db.auditLogDao(),
            localModelDao = db.localModelDao(),
            preferences = prefs,
            memoryManager = memoryManager,
            mediaPipelineManager = mediaPipelineManager,
            context = context
        )

        val toolEvent = registry.executeCloudTool("get_device_telemetry", buildJsonObject {})
        assertTrue(toolEvent.success)
        assertTrue(toolEvent.resultJson.contains("availableRamMb"))

        val mathEvent = registry.executeCloudTool(
            "evaluate_math_or_unit",
            buildJsonObject { put("expression", "12 * 4 + sqrt(16)") }
        )
        assertTrue(mathEvent.success)
        assertTrue(mathEvent.resultJson.contains("52.0"))

        val saveMemEvent = registry.executeCloudTool(
            "save_memory_note",
            buildJsonObject {
                put("title", "Home Server IP")
                put("content", "Tailscale node 100.64.0.12 runs Ubuntu")
                put("tags", "server,mesh")
            }
        )
        assertTrue(saveMemEvent.success)
        assertTrue(saveMemEvent.resultJson.contains("\"saved\":true"))

        val searchMemEvent = registry.executeCloudTool(
            "search_total_recall_memory",
            buildJsonObject { put("query", "Tailscale") }
        )
        assertTrue(searchMemEvent.success)
        assertTrue(searchMemEvent.resultJson.contains("Home Server IP"))

        val declJson = registry.geminiToolDeclarations().toString()
        assertTrue(declJson.contains("play_youtube_music"))
        assertTrue(declJson.contains("summarize_recent_context"))

        val summarizeEvent = registry.executeCloudTool(
            "summarize_recent_context",
            buildJsonObject {
                put("topic", "Tailscale")
                put("limit", 5)
            }
        )
        assertTrue(summarizeEvent.success)
        assertTrue(summarizeEvent.resultJson.contains("Home Server IP"))

        val musicEvent = registry.executeCloudTool(
            "play_youtube_music",
            buildJsonObject {
                put("query", "Daft Punk")
                put("is_playlist", false)
            }
        )
        assertTrue(musicEvent.success)
        assertTrue(musicEvent.resultJson.contains("\"launched\":true"))
        val startedSongIntent = org.robolectric.Shadows.shadowOf(context as Application).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, startedSongIntent.action)
        assertTrue((startedSongIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
        assertTrue(startedSongIntent.dataString.orEmpty().contains("https://music.youtube.com/search?q=Daft+Punk"))

        val playlistEvent = registry.executeCloudTool(
            "play_youtube_music",
            buildJsonObject {
                put("query", "Focus Jazz")
                put("is_playlist", true)
            }
        )
        assertTrue(playlistEvent.success)
        val startedPlaylistIntent = org.robolectric.Shadows.shadowOf(context).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, startedPlaylistIntent.action)
        assertTrue(startedPlaylistIntent.dataString.orEmpty().contains("Focus+Jazz+playlist"))

        val openHomeIntent = registry.buildYouTubeMusicIntent("", isPlaylist = false)
        assertEquals("vnd.youtube.music://", openHomeIntent.dataString)

        val logs = db.auditLogDao().observeAuditLogs().first()
        assertTrue(logs.any { it.category == "TOOL" && it.actionName == "save_memory_note" })
        assertTrue(logs.any { it.category == "TOOL" && it.actionName == "play_youtube_music" })
    }

    @Test
    fun `total recall memory ingests, deduplicates, links same-app context, and searches`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = TotalRecallMemoryManager(
            memoryDao = db.memoryDao(),
            auditLogDao = db.auditLogDao(),
            selfPackageName = context.packageName
        )

        val first = manager.ingestNotification(
            NotificationCandidate(
                packageName = "com.google.android.gm",
                appLabel = "Gmail",
                title = "Architecture Review",
                text = "Meeting scheduled for Friday 14:00",
                category = Notification.CATEGORY_EMAIL
            )
        )
        assertTrue(first is MemoryIngestResult.Stored)

        val duplicate = manager.ingestNotification(
            NotificationCandidate(
                packageName = "com.google.android.gm",
                appLabel = "Gmail",
                title = "Architecture Review",
                text = "Meeting scheduled for Friday 14:00",
                category = Notification.CATEGORY_EMAIL
            )
        )
        assertTrue(duplicate is MemoryIngestResult.Skipped)

        val sensitive = manager.ingestNotification(
            NotificationCandidate(
                packageName = "com.bank.kplus",
                appLabel = "Bank",
                title = "Security Alert",
                text = "Your verification code OTP is 931042"
            )
        )
        assertTrue(sensitive is MemoryIngestResult.Skipped)

        val followUp = manager.ingestNotification(
            NotificationCandidate(
                packageName = "com.google.android.gm",
                appLabel = "Gmail",
                title = "Room Changed",
                text = "Architecture Review moved to Room B2",
                category = Notification.CATEGORY_EMAIL
            )
        )
        assertTrue(followUp is MemoryIngestResult.Stored)
        assertTrue((followUp as MemoryIngestResult.Stored).linkedCount >= 1)

        val searchHits = manager.searchMemories("Architecture", limit = 5)
        assertEquals(2, searchHits.size)

        val compact = manager.buildCompactContextBlock("Architecture Friday")
        assertTrue(compact.contains("CROSS-CONTEXT RECALL"))
        assertTrue(compact.contains("Gmail"))
    }

    @Test
    fun `sensory cortex attaches one-shot jpeg frame and persists vision recall summary`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val memoryManager = TotalRecallMemoryManager(
            memoryDao = db.memoryDao(),
            auditLogDao = db.auditLogDao(),
            selfPackageName = context.packageName
        )
        val sensory = SensoryCortexManager(
            auditLogDao = db.auditLogDao(),
            memoryManager = memoryManager
        )

        val sampleBitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val attached = sensory.attachCapturedBitmap(
            bitmap = sampleBitmap,
            sourceType = "SCREEN",
            label = "Test Frame"
        )
        sampleBitmap.recycle()

        assertEquals("SCREEN", attached.sourceType)
        assertTrue(attached.imageBase64.isNotBlank())
        assertNotNull(sensory.snapshot.value.pendingAttachment)

        val consumed = sensory.consumePendingAttachment()
        assertNotNull(consumed)
        assertNull(sensory.consumePendingAttachment())

        sensory.recordVisualAnalysisSummary(
            sourceType = "SCREEN",
            userPrompt = "สรุปหน้าจอ",
            modelSummary = "พบหน้าต่างโค้ด ATHENS และแจ้งเตือน LINE จากคุณสมชาย"
        )

        val visionMemories = memoryManager.searchMemories("ATHENS", limit = 5)
        assertTrue(visionMemories.any { it.sourceType == "VISION" })

        val crossBlock = memoryManager.buildCrossContextBlock(
            userPrompt = "ATHENS",
            activeVisualSummary = sensory.snapshot.value.lastVisualSummary,
            pendingVisualSource = null
        )
        assertTrue(crossBlock.contains("CROSS-CONTEXT RECALL"))
        assertTrue(crossBlock.contains("VISION"))

        val visionAuditLogs = db.auditLogDao().observeByCategory("VISION").first()
        assertTrue(visionAuditLogs.isNotEmpty())
    }

    @Test(timeout = 30_000)
    fun `room migration 1 to 2 preserves existing v1 rows and enables total recall tables`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "athens_migration_test_${System.currentTimeMillis()}.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        val legacySqlite = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            legacySqlite.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `chat_messages` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `role` TEXT NOT NULL,
                    `content` TEXT NOT NULL,
                    `engineSource` TEXT NOT NULL,
                    `toolCallsJson` TEXT NOT NULL,
                    `latencyMs` INTEGER NOT NULL,
                    `timestamp` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            legacySqlite.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `local_models` (
                    `id` TEXT NOT NULL PRIMARY KEY,
                    `name` TEXT NOT NULL,
                    `description` TEXT NOT NULL,
                    `downloadUrl` TEXT NOT NULL,
                    `filePath` TEXT NOT NULL,
                    `fileSizeBytes` INTEGER NOT NULL,
                    `expectedSha256` TEXT NOT NULL,
                    `actualSha256` TEXT NOT NULL,
                    `backend` TEXT NOT NULL,
                    `status` TEXT NOT NULL,
                    `isActive` INTEGER NOT NULL,
                    `errorMessage` TEXT NOT NULL,
                    `updatedAt` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            legacySqlite.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `audit_logs` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `category` TEXT NOT NULL,
                    `actionName` TEXT NOT NULL,
                    `inputPayload` TEXT NOT NULL,
                    `outputPayload` TEXT NOT NULL,
                    `success` INTEGER NOT NULL,
                    `durationMs` INTEGER NOT NULL,
                    `timestamp` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            legacySqlite.execSQL(
                "INSERT INTO `chat_messages` (`role`, `content`, `engineSource`, `toolCallsJson`, `latencyMs`, `timestamp`) VALUES ('user', 'Legacy greeting', 'SYSTEM', '', 0, 1700000000000)"
            )
            legacySqlite.version = 1
        } finally {
            legacySqlite.close()
        }

        val migratedDb = Room.databaseBuilder(context, AthensDatabase::class.java, dbName)
            .addMigrations(AthensDatabase.MIGRATION_1_2, AthensDatabase.MIGRATION_2_3, AthensDatabase.MIGRATION_3_4, AthensDatabase.MIGRATION_4_5)
            .addCallback(AthensDatabase.TOTAL_RECALL_CALLBACK)
            .allowMainThreadQueries()
            .build()

        try {
            val preservedMessages = migratedDb.chatDao().getRecentMessages(5)
            assertEquals(1, preservedMessages.size)
            assertEquals("Legacy greeting", preservedMessages.first().content)

            val mgr = TotalRecallMemoryManager(
                memoryDao = migratedDb.memoryDao(),
                auditLogDao = migratedDb.auditLogDao(),
                selfPackageName = context.packageName
            )
            val saved = mgr.saveManualOrSystemMemory("Migrated Note", "FTS5 memory ready after v1->v2")
            assertTrue(saved is MemoryIngestResult.Stored)
            val found = mgr.searchMemories("FTS5", limit = 5)
            assertEquals(1, found.size)
        } finally {
            try {
                migratedDb.close()
            } finally {
                dbFile.delete()
            }
        }
    }

    @Test
    fun `resource guard evaluates model load safely`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val telemetry = DeviceTelemetryCollector(context)
        val guard = ResourceGuard(telemetry)
        val decision = guard.evaluateModelLoad(100_000_000L)
        assertTrue(decision.message.isNotBlank())
    }

    @Test
    fun `voice cortex selects deterministic offline voice for locked locale`() {
        val thLocale = com.example.core.voice.VoiceCortexCoordinator.resolvePreferredLocale("th-TH")
        val gbLocale = com.example.core.voice.VoiceCortexCoordinator.resolvePreferredLocale("en-GB")
        val voices = setOf(
            android.speech.tts.Voice("th-th-x-network", java.util.Locale.forLanguageTag("th-TH"), 400, 200, true, emptySet()),
            android.speech.tts.Voice("th-th-x-mol-local", java.util.Locale.forLanguageTag("th-TH"), 400, 200, false, emptySet()),
            android.speech.tts.Voice("en-gb-x-gbd-local", java.util.Locale.UK, 400, 200, false, emptySet())
        )
        val chosenThai = com.example.core.voice.VoiceCortexCoordinator.selectConsistentVoice(
            voices = voices,
            defaultVoice = null,
            targetLocale = thLocale
        )
        assertEquals("th-th-x-mol-local", chosenThai?.name)

        val chosenUk = com.example.core.voice.VoiceCortexCoordinator.selectConsistentVoice(
            voices = voices,
            defaultVoice = null,
            targetLocale = gbLocale
        )
        assertEquals("en-gb-x-gbd-local", chosenUk?.name)
    }

    @Test
    fun `room audit dao inserts and filters logs`() = runTest {
        db.auditLogDao().insertLog(
            AuditLogEntity(
                category = "ROUTER",
                actionName = "route_CLOUD_GEMINI",
                inputPayload = "hello",
                outputPayload = "routed",
                success = true,
                durationMs = 5L
            )
        )
        val routerLogs = db.auditLogDao().observeByCategory("ROUTER").first()
        assertEquals(1, routerLogs.size)
        assertEquals("route_CLOUD_GEMINI", routerLogs.first().actionName)
    }

    @Test
    fun `amms imports litertlm or bin file to external models dir and router selects local engine`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val telemetry = DeviceTelemetryCollector(context)
        val guard = ResourceGuard(telemetry)
        val prefs = SovereignPreferences(context)
        val memoryManager = TotalRecallMemoryManager(
            memoryDao = db.memoryDao(),
            auditLogDao = db.auditLogDao(),
            selfPackageName = context.packageName
        )
        val registry = SovereignToolRegistry(
            telemetryCollector = telemetry,
            auditLogDao = db.auditLogDao(),
            localModelDao = db.localModelDao(),
            preferences = prefs,
            memoryManager = memoryManager,
            context = context
        )
        val localEngine = com.example.core.ai.LocalInferenceEngine(guard, registry)
        val amms = com.example.core.ai.AmmsModelManager(
            context = context,
            localModelDao = db.localModelDao(),
            auditLogDao = db.auditLogDao(),
            resourceGuard = guard,
            localInferenceEngine = localEngine
        )

        // Simulate picking a Qwen3.5-4B.bin file via SAF URI
        val sourceTemp = java.io.File(context.cacheDir, "Qwen3.5-4B.bin")
        sourceTemp.writeBytes(ByteArray(4096) { 0x42 })
        val uri = android.net.Uri.fromFile(sourceTemp)

        val importResult = amms.importModelFromUri(uri, expectedSha256 = "", backend = "CPU")
        assertTrue(importResult.isSuccess)
        val imported = importResult.getOrThrow()
        assertEquals("Qwen3.5-4B", imported.name)
        assertEquals("VERIFIED", imported.status)
        assertEquals(4096L, imported.fileSizeBytes)
        assertTrue(imported.filePath.contains("/models/"))
        assertTrue(java.io.File(imported.filePath).exists())

        // Attempt to initialize a dummy file safely returns failure via runCatching without crashing JVM/device
        val initRes = localEngine.initializeModel(imported.id, imported.name, imported.filePath, "CPU")
        assertTrue(initRes.isFailure)
        assertEquals(false, localEngine.state.value.isLoaded)

        // Unload & low-memory cleanup works cleanly without error
        amms.unloadActiveModel()
        assertEquals(false, amms.unloadOnLowMemory("Test threshold"))

        // Verify IntelligenceRouter routes offline & LOCAL_ONLY to LOCAL_LITERT when loaded
        val router = com.example.core.ai.IntelligenceRouter(
            preferences = prefs,
            telemetryCollector = telemetry,
            geminiRestClient = com.example.core.ai.GeminiRestClient(registry, db.auditLogDao()),
            localInferenceEngine = localEngine,
            auditLogDao = db.auditLogDao(),
            totalRecallMemoryManager = memoryManager
        )
        val offlineRoute = router.decideRoute(
            settings = com.example.data.local.SovereignSettings(
                routingPolicy = com.example.data.local.RoutingPolicy.AUTO,
                customGeminiApiKey = "AIzaTestKey"
            ),
            isOnline = false,
            isLocalLoaded = true,
            prompt = "สรุปรายงาน"
        )
        assertEquals(com.example.core.ai.ResolvedEngine.LOCAL_LITERT, offlineRoute.first)

        val localOnlyRoute = router.decideRoute(
            settings = com.example.data.local.SovereignSettings(
                routingPolicy = com.example.data.local.RoutingPolicy.LOCAL_ONLY,
                customGeminiApiKey = "AIzaTestKey"
            ),
            isOnline = true,
            isLocalLoaded = true,
            prompt = "สวัสดี"
        )
        assertEquals(com.example.core.ai.ResolvedEngine.LOCAL_LITERT, localOnlyRoute.first)

        amms.deleteLocalFile(imported.id)
        sourceTemp.delete()
    }

    @Test(timeout = 30_000)
    fun `room migration 2 to 3 preserves v2 rows and enables protocols table`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "athens_migration_2_3_test_${System.currentTimeMillis()}.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        val v2Sqlite = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            v2Sqlite.execSQL("CREATE TABLE IF NOT EXISTS `chat_messages` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `role` TEXT NOT NULL, `content` TEXT NOT NULL, `engineSource` TEXT NOT NULL, `toolCallsJson` TEXT NOT NULL, `latencyMs` INTEGER NOT NULL, `timestamp` INTEGER NOT NULL)")
            v2Sqlite.execSQL("CREATE TABLE IF NOT EXISTS `local_models` (`id` TEXT NOT NULL PRIMARY KEY, `name` TEXT NOT NULL, `description` TEXT NOT NULL, `downloadUrl` TEXT NOT NULL, `filePath` TEXT NOT NULL, `fileSizeBytes` INTEGER NOT NULL, `expectedSha256` TEXT NOT NULL, `actualSha256` TEXT NOT NULL, `backend` TEXT NOT NULL, `status` TEXT NOT NULL, `isActive` INTEGER NOT NULL, `errorMessage` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL)")
            v2Sqlite.execSQL("CREATE TABLE IF NOT EXISTS `audit_logs` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `category` TEXT NOT NULL, `actionName` TEXT NOT NULL, `inputPayload` TEXT NOT NULL, `outputPayload` TEXT NOT NULL, `success` INTEGER NOT NULL, `durationMs` INTEGER NOT NULL, `timestamp` INTEGER NOT NULL)")
            v2Sqlite.execSQL("CREATE TABLE IF NOT EXISTS `memory_entries` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `content` TEXT NOT NULL, `sourceType` TEXT NOT NULL, `sourcePackage` TEXT NOT NULL, `sourceAppLabel` TEXT NOT NULL, `tags` TEXT NOT NULL, `importance` INTEGER NOT NULL, `contentHash` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)")
            v2Sqlite.execSQL("CREATE TABLE IF NOT EXISTS `context_links` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `fromMemoryId` INTEGER NOT NULL, `toMemoryId` INTEGER NOT NULL, `relationType` TEXT NOT NULL, `weight` REAL NOT NULL, `createdAt` INTEGER NOT NULL, FOREIGN KEY(`fromMemoryId`) REFERENCES `memory_entries`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE, FOREIGN KEY(`toMemoryId`) REFERENCES `memory_entries`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)")
            v2Sqlite.execSQL("CREATE INDEX IF NOT EXISTS `index_memory_entries_contentHash` ON `memory_entries` (`contentHash`)")
            v2Sqlite.execSQL("CREATE INDEX IF NOT EXISTS `index_memory_entries_createdAt` ON `memory_entries` (`createdAt`)")
            v2Sqlite.execSQL("CREATE INDEX IF NOT EXISTS `index_memory_entries_sourceType` ON `memory_entries` (`sourceType`)")
            v2Sqlite.execSQL("CREATE INDEX IF NOT EXISTS `index_memory_entries_sourcePackage` ON `memory_entries` (`sourcePackage`)")
            v2Sqlite.execSQL("CREATE INDEX IF NOT EXISTS `index_context_links_fromMemoryId` ON `context_links` (`fromMemoryId`)")
            v2Sqlite.execSQL("CREATE INDEX IF NOT EXISTS `index_context_links_toMemoryId` ON `context_links` (`toMemoryId`)")
            v2Sqlite.execSQL("INSERT INTO `memory_entries` (`title`, `content`, `sourceType`, `sourcePackage`, `sourceAppLabel`, `tags`, `importance`, `contentHash`, `createdAt`, `updatedAt`) VALUES ('v2 Note', 'Existing v2 memory intact', 'MANUAL', 'com.example', 'ATHENS', 'test', 2, 'hash123', 1700000000000, 1700000000000)")
            v2Sqlite.version = 2
        } finally {
            v2Sqlite.close()
        }

        val migratedDb = Room.databaseBuilder(context, AthensDatabase::class.java, dbName)
            .addMigrations(AthensDatabase.MIGRATION_1_2, AthensDatabase.MIGRATION_2_3, AthensDatabase.MIGRATION_3_4, AthensDatabase.MIGRATION_4_5)
            .addCallback(AthensDatabase.TOTAL_RECALL_CALLBACK)
            .allowMainThreadQueries()
            .build()

        try {
            val memories = migratedDb.memoryDao().getRecentMemories(5)
            assertEquals(1, memories.size)
            assertEquals("Existing v2 memory intact", memories.first().content)

            migratedDb.protocolDao().insertIfAbsent(AthensDatabase.defaultProtocols)
            val protocols = migratedDb.protocolDao().getAllProtocols()
            assertEquals(3, protocols.size)
            assertTrue(protocols.any { it.id == "morning_briefing" })
        } finally {
            try {
                migratedDb.close()
            } finally {
                dbFile.delete()
            }
        }
    }

    @Test(timeout = 45_000)
    fun `protocol engine executes parallel macro with loopback webhook, safe ssh handling, and tts summary`() = runBlocking(Dispatchers.Default) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val telemetry = DeviceTelemetryCollector(context)
        val prefs = SovereignPreferences(context)
        val memoryManager = TotalRecallMemoryManager(
            memoryDao = db.memoryDao(),
            auditLogDao = db.auditLogDao(),
            selfPackageName = context.packageName
        )
        val mediaPipelineManager = MediaPipelineManager(
            context = context,
            auditLogDao = db.auditLogDao(),
            memoryManager = memoryManager
        )
        val webhookBridge = com.example.core.bridge.HttpWebhookBridge(prefs, db.auditLogDao())
        val sshBridge = com.example.core.bridge.TermuxSshBridge(prefs, db.auditLogDao())

        val spokenCollector = mutableListOf<String>()
        val protocolEngine = com.example.core.protocol.ProtocolEngine(
            context = context,
            protocolDao = db.protocolDao(),
            auditLogDao = db.auditLogDao(),
            telemetryCollector = telemetry,
            localModelDao = db.localModelDao(),
            preferences = prefs,
            memoryManager = memoryManager,
            mediaPipelineManager = mediaPipelineManager,
            httpWebhookBridge = webhookBridge,
            termuxSshBridge = sshBridge,
            onSpeakSummary = { text -> spokenCollector.add(text) }
        )

        db.protocolDao().insertIfAbsent(AthensDatabase.defaultProtocols)

        // Use a daemon executor and a bounded loopback server for this integration test.
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        val serverExecutor = Executors.newSingleThreadExecutor { task ->
            Thread(task, "athens-test-http").apply { isDaemon = true }
        }
        try {
            server.executor = serverExecutor
            server.createContext("/iot/light") { exchange ->
                try {
                    val payload = """{"status":"ok","light":"on"}""".toByteArray()
                    exchange.responseHeaders.add("Connection", "close")
                    // Explicit Content-Length; use closes the response output stream.
                    exchange.sendResponseHeaders(200, payload.size.toLong())
                    exchange.responseBody.use { it.write(payload) }
                } finally {
                    exchange.close()
                }
            }
            server.start()
            val webhookUrl = "http://127.0.0.1:${server.address.port}/iot/light"
            val registry = SovereignToolRegistry(
                telemetryCollector = telemetry,
                auditLogDao = db.auditLogDao(),
                localModelDao = db.localModelDao(),
                preferences = prefs,
                memoryManager = memoryManager,
                mediaPipelineManager = mediaPipelineManager,
                context = context,
                protocolEngine = protocolEngine,
                protocolDao = db.protocolDao(),
                httpWebhookBridge = webhookBridge,
                termuxSshBridge = sshBridge
            )

            val decls = registry.geminiToolDeclarations().toString()
            assertTrue(decls.contains("run_protocol"))
            assertTrue(decls.contains("http_webhook_request"))
            assertTrue(decls.contains("execute_ssh_command"))

            // Create and execute a custom macro combining Telemetry + HTTP Webhook + TTS; avoid launching external UI from Robolectric.
            val stepsJson = com.example.core.protocol.ProtocolJsonCodec.encodeSteps(
                listOf(
                    com.example.core.protocol.ProtocolStep(type = com.example.core.protocol.ProtocolActionType.TELEMETRY),
                    com.example.core.protocol.ProtocolStep(
                        type = com.example.core.protocol.ProtocolActionType.HTTP_WEBHOOK,
                        url = webhookUrl,
                        httpMethod = "POST",
                        bodyJson = """{"power":true}""",
                        timeoutMs = 5_000
                    ),
                    com.example.core.protocol.ProtocolStep(type = com.example.core.protocol.ProtocolActionType.SPEAK_SUMMARY)
                )
            )
            val createdEvent = registry.executeCloudTool(
                "create_protocol",
                buildJsonObject {
                    put("name", "Evening Studio")
                    put("description", "Telemetry + IoT light + TTS")
                    put("steps_json", stepsJson)
                    put("run_concurrently", true)
                    put("speak_summary", true)
                }
            )
            assertTrue(createdEvent.success)
            assertTrue(createdEvent.resultJson.contains("\"created\":true"))

            val runEvent = withTimeout(25_000) {
                registry.executeCloudTool(
                    "run_protocol",
                    buildJsonObject { put("protocol_name", "ATHENS, เริ่มโปรโตคอล Evening Studio") }
                )
            }
            assertTrue(runEvent.success)
            assertTrue(runEvent.resultJson.contains("\"spokenViaTts\":true"))
            assertTrue(runEvent.resultJson.contains("HTTP 200"))
            assertTrue(spokenCollector.isNotEmpty())

            // Port 1 is a closed loopback TCP port on the GitHub runner.
            // JSch's default 12s connect timeout is shorter than this 15s real-time bound.
            val sshEvent = withTimeout(15_000) {
                registry.executeCloudTool(
                    "execute_ssh_command",
                    buildJsonObject {
                        put("command", "uname -a")
                        put("host", java.net.InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)).hostAddress)
                        put("port", 1)
                        put("username", "athens-test")
                    }
                )
            }
            assertTrue(sshEvent.success)
            assertTrue(sshEvent.resultJson.contains("\"success\":false"))
            assertTrue(sshEvent.resultJson.contains("refused", ignoreCase = true))

            val protocolLogs = db.auditLogDao().observeByCategory("PROTOCOL").first()
            assertTrue(protocolLogs.isNotEmpty())
            val bridgeLogs = db.auditLogDao().observeByCategory("BRIDGE").first()
            assertTrue(bridgeLogs.any { it.actionName == "http_webhook" && it.success })
            assertTrue(bridgeLogs.any { it.actionName == "ssh_execute" && !it.success })
        } finally {
            runCatching { server.stop(0) }
            serverExecutor.shutdownNow()
            serverExecutor.awaitTermination(2, TimeUnit.SECONDS)
        }
    }

    @Test
    fun `unified chat drawer navigates settings, advanced models, audit logs, and terminal sheet`() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("unified_chat_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("top_menu_button").assertIsDisplayed()
        composeRule.onNodeWithTag("top_sentinel_button").assertIsDisplayed()
        composeRule.onNodeWithTag("athens_monogram_background").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_prompt_input").assertIsDisplayed()
        composeRule.onNodeWithTag("composer_plus_toggle").assertIsDisplayed()
        composeRule.onNodeWithTag("mode_switch_chip").assertIsDisplayed()
        composeRule.onNodeWithTag("dictation_mic_button").assertIsDisplayed()
        composeRule.onNodeWithTag("live_voice_button").assertIsDisplayed()

        // Open Obsidian Gold Drawer -> AI Engine (PureSettingsScreen) -> Local Models (AMMS) -> Back.
        composeRule.onNodeWithTag("top_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("athens_navigation_drawer").assertIsDisplayed()
        composeRule.onNodeWithTag("drawer_setting_ai_engine").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("pure_settings_screen").assertIsDisplayed()
        val settingsList = composeRule.onNodeWithTag("pure_settings_list")
        settingsList.performScrollToNode(hasTestTag("switch_unrestricted_mode"))
        composeRule.onNodeWithTag("switch_unrestricted_mode").assertIsDisplayed()
        settingsList.performScrollToNode(hasTestTag("switch_barge_in"))
        composeRule.onNodeWithTag("switch_barge_in").assertIsDisplayed()
        composeRule.onNodeWithTag("switch_ambient_loop").assertIsDisplayed()
        settingsList.performScrollToNode(hasTestTag("info_total_recall_memory"))
        composeRule.onNodeWithTag("info_total_recall_memory").assertIsDisplayed()
        settingsList.performScrollToNode(hasTestTag("switch_proactive_worker"))
        composeRule.onNodeWithTag("switch_proactive_worker").assertIsDisplayed()

        settingsList.performScrollToNode(hasTestTag("setting_local_models"))
        composeRule.onNodeWithTag("setting_local_models").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("models_screen_list").performScrollToNode(hasTestTag("test_gemini_connection_button"))
        composeRule.onNodeWithTag("test_gemini_connection_button").assertIsDisplayed()
        composeRule.onNodeWithTag("models_back_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pure_settings_screen").assertIsDisplayed()

        // Navigate to Audit Logs from Settings -> Back to Chat.
        settingsList.performScrollToNode(hasTestTag("setting_audit_logs"))
        composeRule.onNodeWithTag("setting_audit_logs").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("audit_filter_all").assertIsDisplayed()
        composeRule.onNodeWithTag("audit_filter_protocol").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("audit_filter_bridge").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("audit_filter_memory").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("audit_filter_vision").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("audit_back_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("unified_chat_screen").assertIsDisplayed()

        // Open Terminal Console via Drawer -> Settings -> UID 2000 Privileged Console.
        composeRule.onNodeWithTag("top_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("athens_navigation_drawer").assertIsDisplayed()
        composeRule.onNodeWithTag("drawer_setting_privacy_security").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pure_settings_list").performScrollToNode(hasTestTag("setting_terminal_console"))
        composeRule.onNodeWithTag("setting_terminal_console").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("terminal_command_input").assertIsDisplayed()
        composeRule.onNodeWithTag("terminal_run_shell_button").assertIsDisplayed()
        composeRule.onNodeWithTag("terminal_escalate_button").assertIsDisplayed()
    }

    @Test
    fun `sovereign preferences persists selected rest and live gemini model ids with normalization`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = SovereignPreferences(context)

        val initial = prefs.currentSettings()
        assertEquals("gemini-2.5-flash", initial.geminiModelId)
        assertEquals("models/gemini-2.0-flash-live-001", initial.liveModelId)

        prefs.setGeminiModelId("models/gemini-2.5-pro")
        prefs.setLiveModelId("gemini-2.5-flash-native-audio-preview-12-2025")

        val updated = prefs.currentSettings()
        assertEquals("gemini-2.5-pro", updated.geminiModelId)
        assertEquals("models/gemini-2.5-flash-native-audio-preview-12-2025", updated.liveModelId)

        prefs.setGeminiModelId("   ")
        prefs.setLiveModelId("   ")
        val reset = prefs.currentSettings()
        assertEquals(com.example.data.local.SovereignSettings.DEFAULT_GEMINI_MODEL, reset.geminiModelId)
        assertEquals(com.example.data.local.SovereignSettings.DEFAULT_LIVE_MODEL, reset.liveModelId)
    }
}
