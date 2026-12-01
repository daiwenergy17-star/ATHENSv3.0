package com.example.core.autonomous

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Data
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import com.example.AthensApplication
import com.example.core.ai.OfflineIntentFastPath
import com.example.core.memory.TotalRecallMemoryManager
import com.example.core.proactive.ProactiveAlertBus
import com.example.core.telemetry.DeviceTelemetryCollector
import com.example.core.tools.SovereignToolRegistry
import com.example.core.tools.ToolExecutionEvent
import com.example.data.local.AthensDatabase
import com.example.data.local.SovereignPreferences
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AutonomousAndSandboxTest {

    private lateinit var context: Context
    private lateinit var db: AthensDatabase
    private lateinit var telemetryCollector: DeviceTelemetryCollector
    private lateinit var memoryManager: TotalRecallMemoryManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AthensDatabase::class.java)
            .allowMainThreadQueries()
            .addMigrations(
                AthensDatabase.MIGRATION_1_2,
                AthensDatabase.MIGRATION_2_3,
                AthensDatabase.MIGRATION_3_4,
                AthensDatabase.MIGRATION_4_5
            )
            .addCallback(AthensDatabase.TOTAL_RECALL_CALLBACK)
            .build()
        telemetryCollector = DeviceTelemetryCollector(context)
        memoryManager = TotalRecallMemoryManager(
            memoryDao = db.memoryDao(),
            auditLogDao = db.auditLogDao(),
            selfPackageName = context.packageName,
            knowledgeGraphDao = db.knowledgeGraphDao()
        )
        runBlocking { ProactiveAlertBus.resetForTests() }
    }

    @After
    fun tearDown() {
        db.close()
        runBlocking {
            ProactiveAlertBus.resetForTests()
            val app = context as? AthensApplication
            if (app != null) {
                withTimeout(5_000) { app.shutdownForTests() }
            }
        }
    }

    @Test
    fun sandboxAthensScript_executesVariablesTelemetryControlFlowAndConversion() = runBlocking {
        val sandbox = DynamicScriptSandbox(
            telemetryCollector = telemetryCollector,
            auditLogDao = db.auditLogDao(),
            memoryManager = memoryManager
        )

        val script = """
            let sum = 0
            repeat(4) {
                sum = sum + 10
            }
            if (sum >= 40 && battery >= 0) {
                emit("Total=${'$'}{sum}|C2F=" + convert("38 C to F") + "|Arg=${'$'}{custom_tag}")
            }
            return sum + 2
        """.trimIndent()

        val result = sandbox.execute(
            SandboxExecutionRequest(
                script = script,
                language = SandboxLanguage.ATHENS_SCRIPT,
                timeoutMs = 3_000L,
                inputs = mapOf("custom_tag" to "ALPHA")
            )
        )

        assertTrue(result.errorMessage, result.success)
        assertFalse(result.timedOut)
        assertEquals("42", result.output)
        assertEquals(1, result.logs.size)
        assertTrue(result.logs.single().contains("Total=40"))
        assertTrue(result.logs.single().contains("100.4 f"))
        assertTrue(result.logs.single().contains("Arg=ALPHA"))

        val logs = db.auditLogDao().getLatestLogs(10)
        assertTrue(logs.any { it.category == "SANDBOX" && it.success && it.actionName.contains("athens_script") })
    }

    @Test
    fun sandboxExecution_enforcesTimeoutAndLogsTimeoutAudit() = runBlocking {
        val sandbox = DynamicScriptSandbox(
            telemetryCollector = telemetryCollector,
            auditLogDao = db.auditLogDao()
        )

        val result = sandbox.execute(
            SandboxExecutionRequest(
                script = "pause(3000)\nreturn 99",
                language = SandboxLanguage.ATHENS_SCRIPT,
                timeoutMs = 150L
            )
        )

        assertFalse(result.success)
        assertTrue(result.timedOut)
        assertTrue(result.errorMessage.contains("เกินเวลา") || result.errorMessage.contains("Timeout"))

        val logs = db.auditLogDao().getLatestLogs(10)
        assertTrue(
            logs.any {
                it.category == "SANDBOX" &&
                    !it.success &&
                    it.actionName.contains("[TIMEOUT]")
            }
        )
    }

    @Test
    fun sandboxExecution_enforcesInfiniteLoopGuardAndIsolatesErrors() = runBlocking {
        val sandbox = DynamicScriptSandbox(
            telemetryCollector = telemetryCollector,
            auditLogDao = db.auditLogDao()
        )

        val loopResult = sandbox.execute(
            SandboxExecutionRequest(
                script = "let i = 0\nwhile (true) { i = i + 1 }",
                language = SandboxLanguage.ATHENS_SCRIPT,
                timeoutMs = 4_000L
            )
        )
        assertFalse(loopResult.success)
        assertFalse(loopResult.timedOut)
        assertTrue(loopResult.errorMessage.contains("Loop guard"))

        val divZeroResult = sandbox.execute(
            SandboxExecutionRequest(
                script = "return 10 / 0",
                language = SandboxLanguage.ATHENS_SCRIPT,
                timeoutMs = 2_000L
            )
        )
        assertFalse(divZeroResult.success)
        assertTrue(divZeroResult.errorMessage.contains("Division by zero"))

        val dslBlockedResult = sandbox.execute(
            SandboxExecutionRequest(
                script = "telemetry\nwebhook GET http://127.0.0.1:8123",
                language = SandboxLanguage.COMMAND_PIPELINE,
                offlineOnly = true
            )
        )
        assertFalse(dslBlockedResult.success)
        assertTrue(dslBlockedResult.errorMessage.contains("Offline"))
        assertTrue(dslBlockedResult.output.contains("[telemetry] OK"))
    }

    @Test
    fun planner_supportsRetriesSkipOnErrorContextChainingAndMemoryPersistence() = runBlocking {
        val sandbox = DynamicScriptSandbox(
            telemetryCollector = telemetryCollector,
            auditLogDao = db.auditLogDao(),
            memoryManager = memoryManager
        )
        val flakyAttempts = AtomicInteger(0)
        val planner = AutonomousTaskPlanner(
            auditLogDao = db.auditLogDao(),
            dynamicScriptSandbox = sandbox,
            memoryManager = memoryManager,
            toolExecutor = { toolName, _, _ ->
                when (toolName) {
                    "flaky_probe" -> {
                        val attempt = flakyAttempts.incrementAndGet()
                        if (attempt == 1) {
                            ToolExecutionEvent(toolName, "{}", """{"error":"transient"}""", false, 2L)
                        } else {
                            ToolExecutionEvent(toolName, "{}", """{"value":21}""", true, 2L)
                        }
                    }
                    "optional_failing_step" -> ToolExecutionEvent(
                        toolName, "{}", """{"error":"non-critical failure"}""", false, 2L
                    )
                    else -> ToolExecutionEvent(toolName, "{}", """{"ok":true}""", true, 1L)
                }
            }
        )

        val steps = listOf(
            AutonomousPlanStep(
                id = "probe",
                title = "Flaky Probe",
                kind = AutonomousStepKind.TOOL,
                toolName = "flaky_probe",
                maxRetries = 2,
                retryDelayMs = 10L,
                continueOnError = false
            ),
            AutonomousPlanStep(
                id = "optional",
                title = "Optional Step",
                kind = AutonomousStepKind.TOOL,
                toolName = "optional_failing_step",
                maxRetries = 0,
                continueOnError = true
            ),
            AutonomousPlanStep(
                id = "calc",
                title = "Chain Context In Sandbox",
                kind = AutonomousStepKind.SCRIPT,
                scriptLanguage = SandboxLanguage.ATHENS_SCRIPT,
                scriptSource = """
                    let extracted = json_get(prev_output, "value")
                    return extracted * 2
                """.trimIndent(),
                continueOnError = false
            )
        )

        val report = planner.planAndExecute(
            goal = "ทดสอบ Retry และ Context Chaining",
            stepsJson = AutonomousJsonCodec.encodeSteps(steps),
            saveReportToMemory = true,
            speakSummary = false
        )

        assertEquals(AutonomousTaskStatus.PARTIAL_SUCCESS, report.status)
        assertEquals(2, flakyAttempts.get())
        assertTrue(report.stepOutcomes[0].success)
        assertEquals(2, report.stepOutcomes[0].attempts)
        assertFalse(report.stepOutcomes[1].success)
        assertFalse(report.stepOutcomes[1].skipped)
        assertTrue(report.stepOutcomes[2].success)
        assertEquals("42", report.stepOutcomes[2].output)
        assertNotNull(report.memoryEntryId)
        assertTrue(report.butlerSummary.contains("ผม"))
        assertTrue(report.butlerSummary.contains("นายท่าน"))
        assertTrue(report.butlerSummary.contains("ครับ"))

        val recallHits = memoryManager.searchMemories("Context Chaining", 5)
        assertTrue(recallHits.any { it.sourceType == "AUTONOMOUS_RND" })

        val auditLogs = db.auditLogDao().getLatestLogs(10)
        assertTrue(auditLogs.any { it.category == "AUTONOMOUS" && it.success })
    }

    @Test
    fun planner_haltsOnCriticalFailureAndMarksTimeoutsCleanly() = runBlocking {
        val sandbox = DynamicScriptSandbox(
            telemetryCollector = telemetryCollector,
            auditLogDao = db.auditLogDao()
        )
        val planner = AutonomousTaskPlanner(
            auditLogDao = db.auditLogDao(),
            dynamicScriptSandbox = sandbox,
            toolExecutor = { toolName, _, _ ->
                if (toolName == "slow_tool") {
                    delay(1_200L)
                    ToolExecutionEvent(toolName, "{}", """{"ok":true}""", true, 1200L)
                } else {
                    ToolExecutionEvent(toolName, "{}", """{"error":"fatal"}""", false, 2L)
                }
            }
        )

        val criticalSteps = listOf(
            AutonomousPlanStep(
                id = "crit",
                title = "Critical Step",
                kind = AutonomousStepKind.TOOL,
                toolName = "critical_fail",
                maxRetries = 0,
                continueOnError = false
            ),
            AutonomousPlanStep(
                id = "after",
                title = "Downstream Step",
                kind = AutonomousStepKind.TOOL,
                toolName = "never_runs"
            )
        )

        val failedReport = planner.planAndExecute(
            goal = "ทดสอบ Critical Halt",
            stepsJson = AutonomousJsonCodec.encodeSteps(criticalSteps),
            saveReportToMemory = false
        )
        assertEquals(AutonomousTaskStatus.FAILED, failedReport.status)
        assertFalse(failedReport.stepOutcomes[0].success)
        assertTrue(failedReport.stepOutcomes[1].skipped)

        val timeoutSteps = listOf(
            AutonomousPlanStep(
                id = "slow",
                title = "Slow Step",
                kind = AutonomousStepKind.TOOL,
                toolName = "slow_tool",
                maxRetries = 0,
                timeoutMs = 3_000L
            ),
            AutonomousPlanStep(
                id = "next",
                title = "Remaining Step",
                kind = AutonomousStepKind.SCRIPT,
                scriptSource = "return 1"
            )
        )

        val timeoutPlan = AutonomousTaskPlan(
            taskId = "timeout_test",
            goal = "ทดสอบ Task Timeout",
            steps = timeoutSteps,
            saveReportToMemory = false,
            overallTimeoutMs = 500L
        )
        val timedOutReport = planner.executePlan(timeoutPlan)
        assertEquals(AutonomousTaskStatus.TIMED_OUT, timedOutReport.status)
        assertTrue(timedOutReport.stepOutcomes.any { it.timedOut && it.skipped })
    }

    @Test
    fun workManagerWorkerAndScheduler_executeAndQueueCleanly() = runBlocking {
        val sandbox = DynamicScriptSandbox(
            telemetryCollector = telemetryCollector,
            auditLogDao = db.auditLogDao(),
            memoryManager = memoryManager
        )
        val planner = AutonomousTaskPlanner(
            auditLogDao = db.auditLogDao(),
            dynamicScriptSandbox = sandbox,
            memoryManager = memoryManager,
            toolExecutor = { toolName, _, _ ->
                ToolExecutionEvent(toolName, "{}", """{"tool":"$toolName","ok":true}""", true, 1L)
            }
        )

        val input = Data.Builder()
            .putString(AutonomousRnDWorker.KEY_TASK_ID, "test_bg_01")
            .putString(AutonomousRnDWorker.KEY_GOAL, "ตรวจสุขภาพระบบและความจำ")
            .putBoolean(AutonomousRnDWorker.KEY_OFFLINE_ONLY, true)
            .putLong(AutonomousRnDWorker.KEY_TIMEOUT_MS, 10_000L)
            .putBoolean(AutonomousRnDWorker.KEY_NOTIFY_ON_COMPLETE, true)
            .build()

        val result = AutonomousRnDWorker.executeWorkerTask(
            appContext = context,
            planner = planner,
            sandbox = sandbox,
            inputData = input
        )

        assertTrue(result is ListenableWorker.Result.Success)
        val outData = (result as ListenableWorker.Result.Success).outputData
        assertEquals(AutonomousTaskStatus.COMPLETED.name, outData.getString(AutonomousRnDWorker.KEY_RESULT_STATUS))
        assertTrue(outData.getString(AutonomousRnDWorker.KEY_RESULT_SUMMARY).orEmpty().contains("นายท่าน"))

        val stoppedResult = AutonomousRnDWorker.executeWorkerTask(
            appContext = context,
            planner = planner,
            sandbox = sandbox,
            inputData = input,
            isStoppedCheck = { true }
        )
        assertTrue(stoppedResult is ListenableWorker.Result.Success)
        assertEquals(
            AutonomousTaskStatus.CANCELLED.name,
            (stoppedResult as ListenableWorker.Result.Success).outputData.getString(AutonomousRnDWorker.KEY_RESULT_STATUS)
        )

        val scheduler = AutonomousWorkScheduler(context)
        val enqueueRes = scheduler.enqueueGoal("Background Telemetry Check", offlineOnly = true)
        assertTrue(enqueueRes.exceptionOrNull()?.toString() ?: "enqueue failed", enqueueRes.isSuccess)
        val state = scheduler.latestWorkState()
        assertNotNull(state)
        assertTrue("Unexpected state: $state", state != WorkInfo.State.FAILED)
        val cancelRes = scheduler.cancelAll()
        assertTrue(cancelRes.exceptionOrNull()?.toString() ?: "cancel failed", cancelRes.isSuccess)
    }

    @Test
    fun sovereignToolRegistryAndFastPath_exposeAndDispatchPhase5Tools() = runBlocking {
        val preferences = SovereignPreferences(context)
        val registry = SovereignToolRegistry(
            telemetryCollector = telemetryCollector,
            auditLogDao = db.auditLogDao(),
            localModelDao = db.localModelDao(),
            preferences = preferences,
            memoryManager = memoryManager,
            context = context
        )

        val declaredNames = registry.geminiToolDeclarations()
            .first()
            .jsonObject["functionDeclarations"]!!
            .jsonArray
            .mapNotNull { it.jsonObject["name"]?.jsonPrimitive?.content }
            .toSet()
        assertTrue(declaredNames.containsAll(setOf("run_autonomous_task", "execute_sandbox_script", "list_autonomous_tasks")))
        assertTrue(SovereignToolRegistry.OFFLINE_TOOL_NAMES.containsAll(setOf("run_autonomous_task", "execute_sandbox_script", "list_autonomous_tasks")))

        val scriptEvent = registry.executeOfflineTool(
            name = "execute_sandbox_script",
            args = buildJsonObject {
                put("script", "let a = 6 * 7\nreturn a")
                put("language", "ATHENS_SCRIPT")
            }
        )
        assertTrue(scriptEvent.resultJson, scriptEvent.success)
        assertTrue(scriptEvent.resultJson.contains("\"output\":\"42\""))

        val offlineSshBlocked = registry.executeOfflineTool(
            name = "execute_sandbox_script",
            args = buildJsonObject {
                put("script", "uname -a")
                put("language", "TERMUX_SSH")
            }
        )
        assertFalse(offlineSshBlocked.success)

        val autonomousEvent = registry.executeCloudTool(
            name = "run_autonomous_task",
            args = buildJsonObject {
                put("goal", "ตรวจเวลาและสถานะระบบ")
            }
        )
        assertTrue(autonomousEvent.resultJson, autonomousEvent.success)
        assertTrue(autonomousEvent.resultJson.contains("COMPLETED") || autonomousEvent.resultJson.contains("PARTIAL_SUCCESS"))

        val listEvent = registry.executeOfflineTool(
            name = "list_autonomous_tasks",
            args = buildJsonObject {}
        )
        assertTrue(listEvent.success)
        assertTrue(listEvent.resultJson.contains("ตรวจเวลาและสถานะระบบ"))

        val scriptFastPath = OfflineIntentFastPath.detect("รันสคริปต์ let x = 6 * 7; return x")
        assertEquals(listOf("execute_sandbox_script"), scriptFastPath.map { it.toolName })

        val plannerFastPath = OfflineIntentFastPath.detect("วางแผนวิจัย ตรวจสุขภาพระบบ")
        assertEquals(listOf("run_autonomous_task"), plannerFastPath.map { it.toolName })
    }
}
