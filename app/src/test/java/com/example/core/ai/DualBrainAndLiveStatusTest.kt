package com.example.core.ai

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.AthensApplication
import com.example.core.autonomous.DynamicScriptSandbox
import com.example.core.memory.TotalRecallMemoryManager
import com.example.core.proactive.ProactiveAlertBus
import com.example.core.telemetry.DeviceTelemetryCollector
import com.example.core.telemetry.ResourceGuard
import com.example.core.tools.SovereignToolRegistry
import com.example.data.local.AthensDatabase
import com.example.data.local.ChatMessageEntity
import com.example.data.local.SovereignPreferences
import com.example.data.local.SovereignSettings
import com.example.core.vision.SensoryCortexSnapshot
import com.example.core.voice.VoiceCortexState
import com.example.ui.ChatStatusFormatter
import com.example.ui.ChatStreamUiState
import com.example.ui.components.BrainDotsLoader
import com.example.ui.components.CollapsibleToolSummaryPill
import com.example.ui.components.LiveStatusPill
import com.example.ui.screens.ChatScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DualBrainAndLiveStatusTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: AthensDatabase
    private lateinit var preferences: SovereignPreferences
    private lateinit var telemetry: DeviceTelemetryCollector
    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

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
        telemetry = DeviceTelemetryCollector(context)
        runBlocking { ProactiveAlertBus.resetForTests() }
    }

    @After
    fun tearDown() {
        runBlocking { testScope.coroutineContext[kotlinx.coroutines.Job]?.cancelAndJoin() }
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

    @Test
    fun dualBrainOrchestrator_runsAnalyzeThenCodeAndCodeThenVerifyAndPreservesLoopBreaker() = runBlocking {
        val guard = ResourceGuard(telemetry)
        val memoryManager = TotalRecallMemoryManager(db.memoryDao(), db.auditLogDao(), context.packageName)
        val registry = SovereignToolRegistry(
            telemetryCollector = telemetry,
            auditLogDao = db.auditLogDao(),
            localModelDao = db.localModelDao(),
            preferences = preferences,
            memoryManager = memoryManager,
            context = context
        )
        val localEngine = LocalInferenceEngine(guard, registry)
        val geminiClient = GeminiRestClient(registry, db.auditLogDao())
        val sandbox = DynamicScriptSandbox(telemetry, db.auditLogDao(), memoryManager)

        val orchestrator = DualBrainOrchestrator(
            preferences = preferences,
            telemetryCollector = telemetry,
            geminiRestClient = geminiClient,
            localInferenceEngine = localEngine,
            auditLogDao = db.auditLogDao(),
            dynamicScriptSandbox = sandbox,
            customCloudInvoker = { prompt, _ ->
                if (prompt.contains("Summarize concise implementation")) {
                    Result.success("1. Read device telemetry\n2. Return concise status")
                } else {
                    Result.success("""{"approved":true,"findings":"โค้ดผ่านการตรวจสอบจาก Gemini Analyst แล้วครับนายท่าน","improvedCode":"return 42"}""")
                }
            },
            customLocalInvoker = { _, _ ->
                // Simulate Qwen emitting valid script followed by Thai diacritic loop
                Result.success("```athens\nlet x = 21 * 2\nreturn x\n```นั้น้น้น้น่น้น้")
            }
        )
        registry.attachDualBrainOrchestrator(orchestrator)

        val phases = mutableListOf<String>()
        val analyzeCodeReport = orchestrator.runPipeline(
            mode = DualBrainPipeline.ANALYZE_THEN_CODE,
            prompt = "คำนวณค่าคูณและส่งกลับ",
            language = "ATHENS_SCRIPT",
            executeSandbox = true,
            onProgress = { role, text -> phases += "${role.badge}:$text" }
        )
        assertTrue(analyzeCodeReport.success)
        assertTrue(analyzeCodeReport.handoffs.contains("GEMINI_ANALYST -> QWEN_CODER"))
        assertTrue(analyzeCodeReport.coderOutput?.loopBreakerTriggered == true)
        assertTrue(phases.any { it.contains("GEMINI ANALYST") })
        assertTrue(phases.any { it.contains("QWEN CODER") })

        val verifyReport = orchestrator.runPipeline(
            mode = DualBrainPipeline.CODE_THEN_VERIFY,
            prompt = "ตรวจสอบสคริปต์",
            language = "ATHENS_SCRIPT"
        )
        assertTrue(verifyReport.success)
        assertEquals(true, verifyReport.verification?.approved)
        assertTrue(verifyReport.handoffs.contains("QWEN_CODER -> GEMINI_ANALYST"))

        // Offline Direct dispatches fast-path telemetry directly
        val offlineReport = orchestrator.runPipeline(
            mode = DualBrainPipeline.OFFLINE_DIRECT,
            prompt = "เช็คแบตเตอรี่ตอนนี้"
        )
        assertTrue(offlineReport.success)
        assertTrue(offlineReport.finalAnswer.contains("แบตเตอรี่"))

        // Tools callable via SovereignToolRegistry
        val coderEvent = registry.executeOfflineTool(
            "delegate_to_qwen_coder",
            buildJsonObject {
                put("task", "echo status")
                put("language", "SHELL")
            }
        )
        assertTrue(coderEvent.success)

        val dualBrainLogs = db.auditLogDao().observeByCategory("DUAL_BRAIN").first()
        assertTrue(dualBrainLogs.size >= 3)
    }

    @Test
    fun liveStatusFormatter_mapsToolsToConciseThaiLabels() {
        assertEquals("กำลังเช็ก CI Build ล่าสุด...", ChatStatusFormatter.friendlyToolStatus("check_ci_build_status"))
        assertEquals("กำลังสร้าง Branch & PR...", ChatStatusFormatter.friendlyToolStatus("propose_self_patch"))
        assertEquals("QWEN CODER กำลังร่างสคริปต์...", ChatStatusFormatter.friendlyToolStatus("delegate_to_qwen_coder"))
        assertEquals("GEMINI ANALYST กำลังตรวจแก้โค้ด...", ChatStatusFormatter.friendlyToolStatus("verify_code_with_gemini"))
        assertEquals("SELF-EVOLUTION", ChatStatusFormatter.badgeForTool("check_ci_build_status"))
        assertEquals("QWEN CODER", ChatStatusFormatter.badgeForTool("delegate_to_qwen_coder"))
    }

    @Test
    fun cleanChatUi_rendersBrainDotsLiveStatusAndCollapsibleToolPill() {
        val assistantMsg = ChatMessageEntity(
            id = 10L,
            role = "model",
            content = "ตรวจสอบ CI เรียบร้อยแล้วครับนายท่าน **ผ่าน 100%**",
            engineSource = "CLOUD_GEMINI",
            toolCallsJson = """["check_ci_build_status (1420ms)"]""",
            latencyMs = 1420L
        )
        composeRule.setContent {
            MaterialTheme {
                ChatScreen(
                    messages = listOf(assistantMsg),
                    streamState = ChatStreamUiState.ExecutingTool(
                        toolName = "delegate_to_qwen_coder",
                        toolsSoFar = emptyList()
                    ),
                    voiceState = VoiceCortexState(),
                    settings = SovereignSettings(),
                    sensorySnapshot = SensoryCortexSnapshot(),
                    onSendPrompt = {},
                    onStopGeneration = {},
                    onToggleVoiceMic = {},
                    onStopVoice = {},
                    onClearHistory = {},
                    onDismissError = {}
                )
            }
        }

        composeRule.waitForIdle()
        // Live Status Pill & Brain Dots are visible with QWEN CODER status
        composeRule.onNodeWithTag("live_status_pill").assertIsDisplayed()
        composeRule.onNodeWithTag("brain_dots_loader").assertIsDisplayed()
        composeRule.onNodeWithText("QWEN CODER กำลังร่างสคริปต์...").assertIsDisplayed()

        // Completed message has collapsed summary pill initially, and expands on click
        composeRule.onNodeWithTag("collapsed_tools_pill").assertIsDisplayed()
        composeRule.onNodeWithTag("collapsed_tools_pill").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("expanded_tools_details").assertIsDisplayed()
    }

    @Test
    fun dualBrainPipeline_clearsActiveStatusWhenAuditPersistenceThrows() = runBlocking {
        val orchestrator = createRecoveryTestOrchestrator(
            localInvoker = { _, _ -> Result.success("return 42") }
        )
        db.close()

        val failure = runCatching {
            orchestrator.runPipeline(
                mode = DualBrainPipeline.OFFLINE_DIRECT,
                prompt = "ทดสอบการกู้คืนสถานะเมื่อบันทึก Audit ล้มเหลว"
            )
        }

        assertTrue("Expected Room persistence to fail after database close", failure.isFailure)
        assertFalse("Dual-Brain status must not remain active after an exception", orchestrator.status.value.isActive)
    }

    @Test
    fun dualBrainPipeline_clearsActiveStatusWhenCoroutineIsCancelled() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val orchestrator = createRecoveryTestOrchestrator(
            localInvoker = { _, _ ->
                started.complete(Unit)
                awaitCancellation()
            }
        )
        val job = testScope.launch {
            orchestrator.runPipeline(
                mode = DualBrainPipeline.OFFLINE_DIRECT,
                prompt = "ทดสอบ Cancellation ระหว่าง Local Coder"
            )
        }

        withTimeout(5_000L) { started.await() }
        job.cancelAndJoin()

        assertFalse("Dual-Brain status must be inactive after cancellation", orchestrator.status.value.isActive)
    }

    private fun createRecoveryTestOrchestrator(
        localInvoker: DualBrainLocalInvoker
    ): DualBrainOrchestrator {
        val guard = ResourceGuard(telemetry)
        val memoryManager = TotalRecallMemoryManager(db.memoryDao(), db.auditLogDao(), context.packageName)
        val registry = SovereignToolRegistry(
            telemetryCollector = telemetry,
            auditLogDao = db.auditLogDao(),
            localModelDao = db.localModelDao(),
            preferences = preferences,
            memoryManager = memoryManager,
            context = context
        )
        val localEngine = LocalInferenceEngine(guard, registry)
        val geminiClient = GeminiRestClient(registry, db.auditLogDao())
        val sandbox = DynamicScriptSandbox(telemetry, db.auditLogDao(), memoryManager)
        return DualBrainOrchestrator(
            preferences = preferences,
            telemetryCollector = telemetry,
            geminiRestClient = geminiClient,
            localInferenceEngine = localEngine,
            auditLogDao = db.auditLogDao(),
            dynamicScriptSandbox = sandbox,
            customLocalInvoker = localInvoker
        )
    }

}
