package com.example.core.ai

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.AthensApplication
import com.example.core.autonomous.DynamicScriptSandbox
import com.example.core.memory.TotalRecallMemoryManager
import com.example.core.proactive.ProactiveAlertBus
import com.example.core.studio.StudioWebGenerator
import com.example.core.telemetry.DeviceTelemetryCollector
import com.example.core.telemetry.ResourceGuard
import com.example.core.tools.SovereignToolRegistry
import com.example.data.local.AthensDatabase
import com.example.data.local.AuditLogDao
import com.example.data.local.ChatMessageEntity
import com.example.data.repository.AthensRepository
import com.example.data.local.SovereignPreferences
import com.example.data.local.SovereignSettings
import com.example.core.vision.SensoryCortexSnapshot
import com.example.core.voice.VoiceCortexCoordinator
import com.example.core.voice.VoiceCortexState
import com.example.ui.AthensViewModel
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import com.example.ui.ChatStatusFormatter
import com.example.ui.ChatStreamUiState
import com.example.ui.components.BrainDotsLoader
import com.example.ui.components.CollapsibleToolSummaryPill
import com.example.ui.components.LiveStatusPill
import com.example.ui.screens.ChatScreen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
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
    private val testDispatcher: ExecutorCoroutineDispatcher =
        Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val testScope = CoroutineScope(SupervisorJob() + testDispatcher)
    private val viewModelStore = ViewModelStore()
    private val testVoiceCoordinators = mutableListOf<VoiceCortexCoordinator>()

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
        viewModelStore.clear()
        testVoiceCoordinators.forEach { it.shutdownForTests() }
        testVoiceCoordinators.clear()
        runBlocking { testScope.coroutineContext[kotlinx.coroutines.Job]?.cancelAndJoin() }
        testDispatcher.close()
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
    fun sendPrompt_cancelledPreviousOwnerCannotOverwriteImmediatelyStartedPrompt() = runBlocking {
        val firstStarted = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()
        val completeSecond = CompletableDeferred<Unit>()
        val viewModel = createRecoveryViewModel(localInvoker = { _, _ -> Result.success("return 42") })
        viewModel.chatStreamOverrideForTests = { prompt ->
            flow {
                if (prompt == "first prompt") {
                    firstStarted.complete(Unit)
                    awaitCancellation()
                } else {
                    secondStarted.complete(Unit)
                    completeSecond.await()
                    emit(RouterStreamEvent.Completed(
                        engine = ResolvedEngine.CLOUD_GEMINI,
                        fullText = "second prompt completed",
                        toolsUsed = emptyList(),
                        latencyMs = 1L
                    ))
                }
            }
        }

        viewModel.sendPrompt("first prompt")
        withTimeout(5_000L) { firstStarted.await() }
        viewModel.stopGeneration()
        viewModel.sendPrompt("second prompt")
        withTimeout(5_000L) { secondStarted.await() }
        assertTrue(
            "The cancelled first prompt must not replace the second prompt's Routing state",
            viewModel.chatStreamState.value is ChatStreamUiState.Routing
        )

        completeSecond.complete(Unit)
        withTimeout(5_000L) { viewModel.chatStreamState.first { it is ChatStreamUiState.Idle } }
        assertTrue("The second prompt must complete after cancellation", viewModel.chatStreamState.value is ChatStreamUiState.Idle)
    }

    @Test
    fun sendPrompt_exceptionReleasesOwnerAndAcceptsNextPrompt() = runBlocking {
        val invocationCount = AtomicInteger()
        val viewModel = createRecoveryViewModel(localInvoker = { _, _ -> Result.success("return 42") })
        viewModel.chatStreamOverrideForTests = {
            flow {
                if (invocationCount.incrementAndGet() == 1) {
                    throw IllegalStateException("Injected prompt stream failure")
                }
                emit(RouterStreamEvent.Completed(
                    engine = ResolvedEngine.CLOUD_GEMINI,
                    fullText = "recovered prompt",
                    toolsUsed = emptyList(),
                    latencyMs = 1L
                ))
            }
        }

        viewModel.sendPrompt("prompt that fails")
        val error = withTimeout(5_000L) {
            viewModel.chatStreamState.first { it is ChatStreamUiState.Error }
        }
        assertTrue("Unexpected prompt failure must be surfaced", error is ChatStreamUiState.Error)

        viewModel.sendPrompt("prompt after failure")
        withTimeout(5_000L) { viewModel.chatStreamState.first { it is ChatStreamUiState.Idle } }
        assertEquals("A subsequent prompt must reach the stream provider", 2, invocationCount.get())
    }

    @Test
    fun runStudioGeneration_unexpectedExceptionClearsGeneratingAndRecordsLastError() = runBlocking {
        val studioGenerator = StudioWebGenerator(
            storageRootDir = File(context.cacheDir, "studio-state-integrity-${System.nanoTime()}")
        )
        val viewModel = createRecoveryViewModel(
            localInvoker = { _, _ -> Result.success("return 42") },
            studioWebGenerator = studioGenerator
        )
        viewModel.studioGenerationOverrideForTests = {
            throw IllegalStateException("Injected unexpected Studio generation failure")
        }

        viewModel.submitStudioPrompt("generate a test page")
        withTimeout(5_000L) {
            viewModel.studioState.first { it.lastError != null && !it.isGenerating }
        }
        assertFalse("Unexpected Studio exceptions must clear the generating indicator", viewModel.studioState.value.isGenerating)
        assertEquals(
            "Unexpected Studio exceptions must be retained as lastError",
            "Injected unexpected Studio generation failure",
            viewModel.studioState.value.lastError
        )
        assertTrue(viewModel.studioState.value.isFeedbackError)
    }

    @Test
    fun dualBrainViewModel_recoversChatAndAcceptsNextPromptAfterPipelineException() = runBlocking {
        val viewModel = createRecoveryViewModel(
            localInvoker = { _, _ -> Result.success("return 42") },
            pipelineAuditDao = failingAuditLogDao()
        )

        viewModel.runDualBrainPipeline("OFFLINE_DIRECT", "force audit persistence failure")
        val failedState = withTimeout(5_000L) {
            viewModel.chatStreamState.first { it is ChatStreamUiState.Error }
        }
        assertTrue("Dual-Brain exception should surface as a recoverable chat error", failedState is ChatStreamUiState.Error)

        val nextPrompt = "prompt after Dual-Brain failure"
        viewModel.sendPrompt(nextPrompt)
        val nextPromptObserved = CompletableDeferred<Unit>()
        launch {
            viewModel.chatMessages.first { messages ->
                messages.any { it.role == "user" && it.content.contains(nextPrompt) }
            }
            nextPromptObserved.complete(Unit)
        }
        withTimeout(5_000L) {
            while (!nextPromptObserved.isCompleted) {
                ShadowLooper.idleMainLooper()
                kotlinx.coroutines.delay(10L)
            }
            nextPromptObserved.await()
        }
        withTimeout(5_000L) {
            viewModel.chatStreamState.first { it is ChatStreamUiState.Error || it is ChatStreamUiState.Idle }
        }
        Unit
    }

    @Test
    fun dualBrainViewModel_cancelledOldJobCannotOverwriteNewJobState() = runBlocking {
        val firstStarted = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()
        val completeSecond = CompletableDeferred<Result<String>>()
        val invocationCount = AtomicInteger()
        val viewModel = createRecoveryViewModel(
            localInvoker = { _, _ ->
                when (invocationCount.incrementAndGet()) {
                    1 -> {
                        firstStarted.complete(Unit)
                        awaitCancellation()
                    }
                    else -> {
                        secondStarted.complete(Unit)
                        completeSecond.await()
                    }
                }
            }
        )

        viewModel.runDualBrainPipeline("OFFLINE_DIRECT", "first cancellable run")
        withTimeout(5_000L) { firstStarted.await() }
        viewModel.stopGeneration()

        viewModel.runDualBrainPipeline("OFFLINE_DIRECT", "new run after cancellation")
        withTimeout(5_000L) { secondStarted.await() }
        assertTrue(
            "The new job must retain Routing while its predecessor finishes cancellation",
            viewModel.chatStreamState.value is ChatStreamUiState.Routing
        )

        completeSecond.complete(Result.success("return 42"))
        withTimeout(5_000L) {
            viewModel.chatStreamState.first { it is ChatStreamUiState.Idle }
        }
        Unit
    }

    private fun failingAuditLogDao(): AuditLogDao {
        val delegate = db.auditLogDao()
        return Proxy.newProxyInstance(
            AuditLogDao::class.java.classLoader,
            arrayOf(AuditLogDao::class.java)
        ) { _, method, args ->
            if (method.name == "insertLog") {
                throw IllegalStateException("Injected Dual-Brain audit persistence failure")
            }
            try {
                method.invoke(delegate, *(args ?: emptyArray()))
            } catch (error: InvocationTargetException) {
                throw error.targetException
            }
        } as AuditLogDao
    }

    private fun createRecoveryViewModel(
        localInvoker: DualBrainLocalInvoker,
        pipelineAuditDao: AuditLogDao = db.auditLogDao(),
        studioWebGenerator: StudioWebGenerator? = null
    ): AthensViewModel {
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
            auditLogDao = pipelineAuditDao,
            dynamicScriptSandbox = sandbox,
            customLocalInvoker = localInvoker
        )
        val router = IntelligenceRouter(
            preferences = preferences,
            telemetryCollector = telemetry,
            geminiRestClient = geminiClient,
            localInferenceEngine = localEngine,
            auditLogDao = db.auditLogDao(),
            totalRecallMemoryManager = memoryManager
        )
        val ammsModelManager = AmmsModelManager(
            context = context,
            localModelDao = db.localModelDao(),
            auditLogDao = db.auditLogDao(),
            resourceGuard = guard,
            localInferenceEngine = localEngine
        )
        val repository = AthensRepository(
            database = db,
            preferences = preferences,
            telemetryCollector = telemetry,
            router = router,
            ammsModelManager = ammsModelManager,
            localInferenceEngine = localEngine,
            geminiRestClient = geminiClient,
            totalRecallMemoryManager = memoryManager,
            dynamicScriptSandbox = sandbox,
            dualBrainOrchestrator = orchestrator,
            studioWebGenerator = studioWebGenerator
        )
        val voiceCoordinator = VoiceCortexCoordinator(
            context = context,
            preferences = preferences,
            repository = repository,
            auditLogDao = db.auditLogDao()
        )
        testVoiceCoordinators += voiceCoordinator
        return AthensViewModel(repository, voiceCoordinator).also {
            viewModelStore.put("dual-brain-recovery", it)
        }
    }

}
