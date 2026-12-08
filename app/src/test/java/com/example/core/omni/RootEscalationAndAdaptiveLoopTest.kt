package com.example.core.omni

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.AthensApplication
import com.example.core.automation.CrossAppAutomationController
import com.example.core.bridge.HttpWebhookBridge
import com.example.core.memory.TotalRecallMemoryManager
import com.example.core.proactive.ProactiveAlertBus
import com.example.core.telemetry.DeviceTelemetryCollector
import com.example.core.tools.SovereignToolRegistry
import com.example.data.local.AthensDatabase
import com.example.data.local.SovereignPreferences
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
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
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RootEscalationAndAdaptiveLoopTest {

    private lateinit var context: Context
    private lateinit var db: AthensDatabase
    private lateinit var preferences: SovereignPreferences
    private lateinit var memoryManager: TotalRecallMemoryManager
    private lateinit var shellBridge: SystemShellBridge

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
        preferences = SovereignPreferences(context)
        memoryManager = TotalRecallMemoryManager(
            memoryDao = db.memoryDao(),
            auditLogDao = db.auditLogDao(),
            selfPackageName = context.packageName,
            knowledgeGraphDao = db.knowledgeGraphDao()
        )
        shellBridge = SystemShellBridge(preferences = preferences, auditLogDao = db.auditLogDao())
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

    @Test
    fun probeAvailableTiers_reportsAllFourTiersAndVerifiesRootAndShizuku() = runBlocking {
        // 1) Default JVM/device probe completes cleanly without crashing
        val realProbeEngine = RootEscalationEngine(
            context = context,
            preferences = preferences,
            auditLogDao = db.auditLogDao(),
            systemShellBridge = shellBridge
        )
        val defaultReport = realProbeEngine.probeAvailableTiers(verifyRootLive = false)
        assertEquals(4, defaultReport.tiers.size)
        assertTrue(defaultReport.tiers.any { it.tier == AccessTier.APP_INTENT && it.available })
        assertTrue(defaultReport.tiers.any { it.tier == AccessTier.PRIVILEGED_SHELL })

        // 2) Simulated Magisk + Shizuku + ADB + Accessibility environment verifies UID 0
        val rootedEngine = RootEscalationEngine(
            context = context,
            preferences = preferences,
            auditLogDao = db.auditLogDao(),
            systemShellBridge = shellBridge,
            accessibilityConnectedProvider = { true },
            shizukuDetector = { ShizukuDetectionInfo(installed = true, rishBinaryPath = "/data/local/tmp/rish") },
            adbDetector = { AdbDetectionInfo(active = true, adbTcpPort = 5555) },
            rootDetector = { RootDetectionInfo(suBinaryPath = "/sbin/su", rootFlavor = "MAGISK", detectedPaths = listOf("/data/adb/magisk", "/sbin/su")) },
            processRunner = { cmd, _ ->
                if (cmd == listOf("/sbin/su", "-c", "id")) {
                    ShellProcessResult(success = true, exitCode = 0, stdout = "uid=0(root) gid=0(root) context=u:r:magisk:s0")
                } else {
                    ShellProcessResult(success = false, exitCode = 1, stderr = "unexpected")
                }
            }
        )
        val rootedReport = rootedEngine.probeAvailableTiers(verifyRootLive = true)
        assertTrue(rootedReport.isRootVerified)
        assertTrue(rootedReport.hasAccessibilityService)
        assertTrue(rootedReport.hasShizuku)
        assertTrue(rootedReport.hasAdbShell)
        assertEquals("MAGISK", rootedReport.rootFlavor)
        assertEquals("/sbin/su", rootedReport.suBinaryPath)
        assertEquals(AccessTier.ROOT_SU, rootedReport.highestAvailableTier)

        val omniLogs = db.auditLogDao().getLatestLogs(10).filter { it.category == "OMNI" }
        assertTrue(omniLogs.any { it.actionName == "probe_access_tiers" && it.success })
    }

    @Test
    fun adaptiveExecutionLoop_escalatesOnPermissionDeniedAndLearnsWinningTier() = runBlocking {
        val engine = RootEscalationEngine(
            context = context,
            preferences = preferences,
            auditLogDao = db.auditLogDao(),
            systemShellBridge = shellBridge,
            accessibilityConnectedProvider = { false },
            rootDetector = { RootDetectionInfo(suBinaryPath = "/system/xbin/su", rootFlavor = "KERNELSU") },
            privilegedShellOverride = { cmd, _, _, _ ->
                SystemShellResult(
                    success = false,
                    modeUsed = ShellExecutionMode.ANDROID_SH,
                    command = cmd,
                    exitCode = 13,
                    stderr = "sh: /sys/kernel/debug: Permission denied (EACCES)"
                )
            },
            processRunner = { cmd, _ ->
                assertEquals("/system/xbin/su", cmd.first())
                ShellProcessResult(
                    success = true,
                    exitCode = 0,
                    stdout = "uid=0(root) kernel_param=enabled"
                )
            }
        )
        val loop = AdaptiveExecutionLoop(
            escalationEngine = engine,
            auditLogDao = db.auditLogDao(),
            memoryManager = memoryManager
        )

        val req = AdaptiveExecutionRequest(
            targetAction = "read_kernel_debug",
            commandOrPayload = "cat /sys/kernel/debug/info"
        )
        val firstReport = loop.execute(req)
        assertTrue(firstReport.success)
        assertEquals(AccessTier.ROOT_SU, firstReport.winningTier)
        assertEquals("SUCCEEDED", firstReport.stoppedReason)
        assertEquals(3, firstReport.attempts.size)
        assertEquals(AccessTier.APP_INTENT, firstReport.attempts[0].tier)
        assertEquals(EscalationFailureReason.UNAVAILABLE, firstReport.attempts[0].failureReason)
        assertEquals(AccessTier.PRIVILEGED_SHELL, firstReport.attempts[1].tier)
        assertEquals(EscalationFailureReason.PERMISSION_DENIED, firstReport.attempts[1].failureReason)
        assertEquals(AccessTier.ROOT_SU, firstReport.attempts[2].tier)
        assertTrue(firstReport.attempts[2].success)
        assertTrue(firstReport.finalOutput.contains("uid=0(root)"))

        // Learned winningTier persisted to TotalRecallMemoryManager & AuditLog
        val recalled = memoryManager.searchMemories("escalation read_kernel_debug", 5)
        assertTrue(recalled.any { it.sourceType == "ESCALATION" && it.content.contains("winning_tier=ROOT_SU") })
        val omniLogs = db.auditLogDao().getLatestLogs(10).filter { it.category == "OMNI" }
        assertTrue(omniLogs.any { it.actionName == "adaptive_escalation" && it.success })

        // Second execution uses learned winningTier shortcut on attempt #1
        val secondReport = loop.execute(req)
        assertTrue(secondReport.success)
        assertEquals(AccessTier.ROOT_SU, secondReport.learnedShortcutTier)
        assertEquals(1, secondReport.attempts.size)
        assertTrue(secondReport.attempts[0].usedLearnedShortcut)
        assertEquals(AccessTier.ROOT_SU, secondReport.attempts[0].tier)
    }

    @Test
    fun adaptiveExecutionLoop_stopsCleanlyAtMaxAttemptsAndTimeoutBudget() = runBlocking {
        val alwaysFailingEngine = RootEscalationEngine(
            context = context,
            preferences = preferences,
            auditLogDao = db.auditLogDao(),
            systemShellBridge = shellBridge,
            accessibilityConnectedProvider = { false },
            privilegedShellOverride = { cmd, _, _, _ ->
                SystemShellResult(
                    success = false,
                    modeUsed = ShellExecutionMode.ANDROID_SH,
                    command = cmd,
                    exitCode = 1,
                    errorMessage = "EPERM operation not permitted"
                )
            },
            rootDetector = { RootDetectionInfo() }
        )
        val loop = AdaptiveExecutionLoop(alwaysFailingEngine, db.auditLogDao(), memoryManager)

        // 1) Bounded by maxAttempts = 2
        val cappedReport = loop.execute(
            AdaptiveExecutionRequest(
                targetAction = "locked_op",
                commandOrPayload = "restricted_cmd",
                maxAttempts = 2
            )
        )
        assertFalse(cappedReport.success)
        assertEquals(2, cappedReport.attempts.size)
        assertEquals("MAX_ATTEMPTS_REACHED", cappedReport.stoppedReason)

        // 2) Bounded by timeoutMs = 500ms when attempts are slow
        val slowEngine = RootEscalationEngine(
            context = context,
            preferences = preferences,
            auditLogDao = db.auditLogDao(),
            systemShellBridge = shellBridge,
            accessibilityConnectedProvider = { false },
            appTierOverride = {
                delay(550L)
                TierExecutionOutcome(
                    tier = AccessTier.APP_INTENT,
                    mechanism = "SlowApp",
                    success = false,
                    errorMessage = "Slow failure"
                )
            },
            privilegedShellOverride = { cmd, _, _, _ ->
                SystemShellResult(false, ShellExecutionMode.ANDROID_SH, cmd, 1, errorMessage = "should not reach")
            }
        )
        val slowLoop = AdaptiveExecutionLoop(slowEngine, db.auditLogDao(), memoryManager)
        val timedReport = slowLoop.execute(
            AdaptiveExecutionRequest(
                targetAction = "slow_budget_test",
                commandOrPayload = "noop",
                maxAttempts = 6,
                timeoutMs = 500L
            )
        )
        assertFalse(timedReport.success)
        assertEquals("TIMEOUT_BUDGET_EXHAUSTED", timedReport.stoppedReason)
        assertEquals(1, timedReport.attempts.size)
    }

    @Test
    fun adaptiveExecutionLoop_fallsBackToRealLoopbackTier4HttpWebhook() = runBlocking {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val executor = Executors.newSingleThreadExecutor()
        val future = executor.submit<String> {
            runCatching {
                server.soTimeout = 5000
                server.accept().use { client ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(1024)
                    val n = client.getInputStream().read(buf)
                    if (n > 0) out.write(buf, 0, n)
                    val body = """{"tier4":"ok","device":"bridge-node"}"""
                    val headers = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n"
                    client.getOutputStream().write((headers + body).toByteArray(StandardCharsets.UTF_8))
                    client.getOutputStream().flush()
                    out.toString(StandardCharsets.UTF_8.name())
                }
            }.getOrDefault("")
        }

        try {
            val httpBridge = HttpWebhookBridge(preferences = preferences, auditLogDao = db.auditLogDao())
            val engine = RootEscalationEngine(
                context = context,
                preferences = preferences,
                auditLogDao = db.auditLogDao(),
                systemShellBridge = shellBridge,
                httpWebhookBridge = httpBridge,
                accessibilityConnectedProvider = { false },
                privilegedShellOverride = { cmd, _, _, _ ->
                    SystemShellResult(false, ShellExecutionMode.ANDROID_SH, cmd, 13, stderr = "Permission denied")
                },
                rootDetector = { RootDetectionInfo() }
            )
            val loop = AdaptiveExecutionLoop(engine, db.auditLogDao(), memoryManager)

            val report = loop.execute(
                AdaptiveExecutionRequest(
                    targetAction = "remote_fallback_test",
                    commandOrPayload = """{"ping":true}""",
                    remoteUrl = "http://127.0.0.1:${server.localPort}/control"
                )
            )
            val receivedRequest = future.get()
            assertTrue(receivedRequest.contains("POST /control"))
            assertTrue(report.success)
            assertEquals(AccessTier.REMOTE_PROTOCOL, report.winningTier)
            assertTrue(report.finalOutput.contains("\"tier4\":\"ok\""))
            assertEquals(4, report.attempts.size)
        } finally {
            runCatching { server.close() }
            executor.shutdownNow()
            runCatching { executor.awaitTermination(1, TimeUnit.SECONDS) }
        }
    }

    @Test
    fun sovereignToolRegistry_exposesAndDispatchesProbeAndEscalationTools() = runBlocking {
        val telemetry = DeviceTelemetryCollector(context)
        val automation = CrossAppAutomationController(context, db.auditLogDao())
        val registry = SovereignToolRegistry(
            telemetryCollector = telemetry,
            auditLogDao = db.auditLogDao(),
            localModelDao = db.localModelDao(),
            preferences = preferences,
            memoryManager = memoryManager,
            context = context,
            automationController = automation
        )

        val declarations = registry.geminiToolDeclarations()[0]
            .jsonObject["functionDeclarations"]!!.jsonArray
            .map { it.jsonObject["name"]!!.jsonPrimitive.content }
            .toSet()
        assertTrue(declarations.contains("probe_system_access_tiers"))
        assertTrue(declarations.contains("execute_with_escalation"))
        assertTrue(SovereignToolRegistry.OFFLINE_TOOL_NAMES.containsAll(setOf("probe_system_access_tiers", "execute_with_escalation")))
        assertTrue(registry.offlineToolPromptCatalog().contains("probe_system_access_tiers"))
        assertTrue(registry.offlineToolPromptCatalog().contains("execute_with_escalation"))

        val probeEvent = registry.executeCloudTool("probe_system_access_tiers", buildJsonObject {
            put("verify_root_live", false)
        })
        assertTrue(probeEvent.success)
        val probeJson = Json.parseToJsonElement(probeEvent.resultJson).jsonObject
        assertTrue(probeJson["success"]?.jsonPrimitive?.booleanOrNull == true)
        assertNotNull(probeJson["highestAvailableTier"])

        val execEvent = registry.executeOfflineTool("execute_with_escalation", buildJsonObject {
            put("target_action", "echo_check")
            put("command_or_payload", "echo athens_escalation_ok")
        })
        assertTrue(execEvent.success)
        val execJson = Json.parseToJsonElement(execEvent.resultJson).jsonObject
        assertTrue(execJson["success"]?.jsonPrimitive?.booleanOrNull == true)
        assertEquals("PRIVILEGED_SHELL", execJson["winningTier"]?.jsonPrimitive?.content)
        assertTrue(execJson["finalOutput"]?.jsonPrimitive?.content.orEmpty().contains("athens_escalation_ok"))
    }

    @Test
    fun shellProcessesDrainLargeStdoutWithoutPipeDeadlockAndKeepDefaultTimeout() = runBlocking {
        val outputCommand = "i=0; while [ \"\$i\" -lt 20000 ]; do printf '0123456789'; i=\$((i + 1)); done"

        assertEquals(15_000L, SystemShellBridge.DEFAULT_TIMEOUT_MS)

        val shellResult = withTimeout(5_000L) {
            shellBridge.executeCommand(
                command = outputCommand,
                modeRaw = "ANDROID_SH",
                timeoutMs = 5_000L
            )
        }
        assertTrue("Android shell should complete after draining >128KB stdout", shellResult.success)
        assertEquals(8192, shellResult.stdout.length)

        val rootResult = withTimeout(5_000L) {
            RootEscalationEngine.defaultRunProcess(
                command = listOf("sh", "-c", outputCommand),
                timeoutMs = 5_000L
            )
        }
        assertTrue("Root process runner should complete after draining >128KB stdout", rootResult.success)
        assertEquals(8192, rootResult.stdout.length)
    }

    @Test
    fun classifyFailure_mapsRealWorldErrorPatternsCorrectly() {
        assertEquals(EscalationFailureReason.PERMISSION_DENIED, AdaptiveExecutionLoop.classifyFailure("avc: denied for uid 10245"))
        assertEquals(EscalationFailureReason.TIMEOUT, AdaptiveExecutionLoop.classifyFailure("Operation timed out after 5000ms", timedOut = true))
        assertEquals(EscalationFailureReason.CONNECTION_REFUSED, AdaptiveExecutionLoop.classifyFailure("java.net.ConnectException: ECONNREFUSED"))
        assertEquals(EscalationFailureReason.HTTP_ERROR, AdaptiveExecutionLoop.classifyFailure("Bad gateway", httpStatusCode = 502))
        assertEquals(EscalationFailureReason.UNAVAILABLE, AdaptiveExecutionLoop.classifyFailure("AthensAccessibilityService unavailable"))
        assertEquals(EscalationFailureReason.NON_ZERO_EXIT, AdaptiveExecutionLoop.classifyFailure("Command failed", exitCode = 2))
    }
}
