package com.example.core.autonomous.subagent

import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.RoutingPolicy
import com.example.data.local.SovereignSettings
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

class SubAgentOrchestratorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeAuditLogDao : AuditLogDao {
        val inserted = Collections.synchronizedList(mutableListOf<AuditLogEntity>())
        private val flow = MutableStateFlow<List<AuditLogEntity>>(emptyList())

        override fun observeAuditLogs(): Flow<List<AuditLogEntity>> = flow
        override fun observeByCategory(category: String): Flow<List<AuditLogEntity>> = flow
        override suspend fun getLatestLogs(limit: Int): List<AuditLogEntity> = inserted.takeLast(limit)
        override suspend fun searchLogs(query: String, limit: Int): List<AuditLogEntity> = inserted.takeLast(limit)
        override suspend fun insertLog(log: AuditLogEntity): Long {
            inserted.add(log)
            flow.value = inserted.toList()
            return inserted.size.toLong()
        }
        override suspend fun clearLogs() {
            inserted.clear()
            flow.value = emptyList()
        }
    }

    private fun newStore(): SubAgentProfileStore =
        SubAgentProfileStore(File(tempFolder.root, "profiles_${System.nanoTime()}.json"))

    private val sampleRegisteredTools = setOf(
        "scan_local_network",
        "send_raw_socket_command",
        "execute_sandbox_script",
        "get_device_telemetry",
        "verify_code_with_gemini",
        "delegate_to_sub_agents",
        "create_sub_agent",
        "delete_sub_agent"
    )

    @Test
    fun placeholderApiKeyIsRejectedInsteadOfBeingSentToGemini() {
        val orchestrator = SubAgentOrchestrator(profileStore = newStore())
        assertEquals(null, orchestrator.resolveCloudCredentials(
            SovereignSettings(customGeminiApiKey = "MY_GEMINI_API_KEY")
        ))
    }

    @Test
    fun localOnlyPolicyNeverResolvesCloudCredentialsEvenWhenKeyExists() {
        val orchestrator = SubAgentOrchestrator(profileStore = newStore())
        assertEquals(null, orchestrator.resolveCloudCredentials(
            SovereignSettings(
                routingPolicy = RoutingPolicy.LOCAL_ONLY,
                customGeminiApiKey = "valid-test-key"
            )
        ))
    }

    @Test
    fun executeMission_conjuresEphemeralSubAgentWithValidatedToolsAndLogsAudit() = runBlocking {
        val fakeAudit = FakeAuditLogDao()
        var capturedRequest: SubAgentExecutionRequest? = null

        val orchestrator = SubAgentOrchestrator(
            profileStore = newStore(),
            auditLogDao = fakeAudit,
            registeredToolsProvider = { sampleRegisteredTools },
            plannerExecutor = { _, _, _, _ ->
                listOf(
                    SubAgentTask(
                        id = "t1",
                        profileIdOrName = "",
                        customName = "LAN Debugger",
                        customSystemPrompt = "Inspect LAN ports and isolate latency spikes.",
                        customAllowedTools = listOf(
                            "scan_local_network",
                            "delegate_to_sub_agents",
                            "create_sub_agent",
                            "nonexistent_tool"
                        ),
                        instruction = "Probe local subnet gateways"
                    )
                )
            },
            subAgentExecutor = { req ->
                capturedRequest = req
                "Found gateway 192.168.1.1 responsive on port 80"
            },
            synthesizerExecutor = { goal, results ->
                "รายงานสำหรับ '$goal': ${results.first().agentName} -> ${results.first().output}"
            }
        )

        val report = orchestrator.executeMission("ตรวจสอบปัญหา LAN บนเครือข่ายบ้าน")

        assertTrue(report.success)
        assertFalse(report.cancelled)
        assertEquals(1, report.results.size)
        assertEquals("LAN Debugger", capturedRequest?.agentName)
        assertEquals(listOf("scan_local_network"), capturedRequest?.allowedTools)
        assertTrue(report.synthesizedAnswer.contains("LAN Debugger"))
        assertFalse(orchestrator.runState.value.isRunning)

        // Verify AuditLogEntity recorded with category = SUB_AGENT
        val subAgentLogs = fakeAudit.inserted.filter { it.category == SubAgentOrchestrator.AUDIT_CATEGORY }
        assertEquals(1, subAgentLogs.size)
        assertTrue(subAgentLogs.first().success)
    }

    @Test
    fun executeMission_enforcesSemaphoreOfTwoConcurrentSubAgents() = runBlocking {
        val currentActive = AtomicInteger(0)
        val peakActive = AtomicInteger(0)

        val orchestrator = SubAgentOrchestrator(
            profileStore = newStore(),
            registeredToolsProvider = { sampleRegisteredTools },
            plannerExecutor = { _, _, _, _ ->
                listOf(
                    SubAgentTask(id = "t1", profileIdOrName = "researcher", instruction = "Task 1"),
                    SubAgentTask(id = "t2", profileIdOrName = "builder", instruction = "Task 2"),
                    SubAgentTask(id = "t3", profileIdOrName = "system_ops", instruction = "Task 3"),
                    SubAgentTask(id = "t4", profileIdOrName = "verifier", instruction = "Task 4")
                )
            },
            subAgentExecutor = { req ->
                val activeNow = currentActive.incrementAndGet()
                peakActive.updateAndGet { prev -> maxOf(prev, activeNow) }
                try {
                    delay(120L)
                    "Done ${req.task.id}"
                } finally {
                    currentActive.decrementAndGet()
                }
            },
            synthesizerExecutor = { _, results -> "Completed ${results.size} tasks" }
        )

        val report = orchestrator.executeMission("รันงานขนาน 4 สาย")

        assertTrue(report.success)
        assertEquals(4, report.results.size)
        assertTrue(report.results.all { it.success })
        assertTrue("Peak concurrency was ${peakActive.get()}, expected <= 2", peakActive.get() <= 2)
        assertTrue("Expected parallel execution of 2 sub-agents, got peak ${peakActive.get()}", peakActive.get() == 2)
    }

    @Test
    fun executeMission_respectsDependencyOrderAndPassesIsolatedUpstreamContext() = runBlocking {
        val executionOrder = Collections.synchronizedList(mutableListOf<String>())
        var downstreamContext = ""

        val orchestrator = SubAgentOrchestrator(
            profileStore = newStore(),
            registeredToolsProvider = { sampleRegisteredTools },
            plannerExecutor = { _, _, _, _ ->
                listOf(
                    SubAgentTask(
                        id = "t2",
                        profileIdOrName = "verifier",
                        instruction = "Verify drafted script",
                        dependsOnTaskId = "t1"
                    ),
                    SubAgentTask(
                        id = "t1",
                        profileIdOrName = "builder",
                        instruction = "Draft diagnostic script"
                    )
                )
            },
            subAgentExecutor = { req ->
                if (req.task.id == "t1") {
                    delay(80L)
                    executionOrder.add("t1")
                    "SCRIPT_PAYLOAD_OK_42"
                } else {
                    downstreamContext = req.isolatedContext
                    executionOrder.add("t2")
                    "VERIFIED_CLEAN"
                }
            },
            synthesizerExecutor = { _, _ -> "All verified" }
        )

        val report = orchestrator.executeMission("สร้างและตรวจสอบสคริปต์")

        assertTrue(report.success)
        assertEquals(listOf("t1", "t2"), executionOrder)
        assertTrue(downstreamContext.contains("SCRIPT_PAYLOAD_OK_42"))
        assertTrue(downstreamContext.contains("UPSTREAM DEPENDENCY RESULT"))
    }

    @Test
    fun executeMission_isolatesTimeoutAndFailureWithoutBlockingSiblingSubAgents() = runBlocking {
        val orchestrator = SubAgentOrchestrator(
            profileStore = newStore(),
            subAgentTimeoutMs = 150L,
            registeredToolsProvider = { sampleRegisteredTools },
            plannerExecutor = { _, _, _, _ ->
                listOf(
                    SubAgentTask(id = "t_timeout", profileIdOrName = "researcher", instruction = "Slow step"),
                    SubAgentTask(id = "t_crash", profileIdOrName = "system_ops", instruction = "Failing step"),
                    SubAgentTask(id = "t_ok", profileIdOrName = "verifier", instruction = "Healthy step")
                )
            },
            subAgentExecutor = { req ->
                when (req.task.id) {
                    "t_timeout" -> {
                        delay(1_500L)
                        "Never reached"
                    }
                    "t_crash" -> throw IllegalStateException("Simulated socket error")
                    else -> "Healthy verification passed"
                }
            },
            synthesizerExecutor = { _, results ->
                "OK=${results.count { it.success }}, FAIL=${results.count { !it.success }}"
            }
        )

        val report = orchestrator.executeMission("ทดสอบการแยกความผิดพลาด")

        assertTrue(report.success)
        assertEquals(3, report.results.size)

        val timedOut = report.results.first { it.taskId == "t_timeout" }
        val crashed = report.results.first { it.taskId == "t_crash" }
        val healthy = report.results.first { it.taskId == "t_ok" }

        assertFalse(timedOut.success)
        assertTrue(timedOut.errorMessage.orEmpty().contains("Timeout"))
        assertFalse(crashed.success)
        assertTrue(crashed.errorMessage.orEmpty().contains("Simulated socket error"))
        assertTrue(healthy.success)
        assertEquals("Healthy verification passed", healthy.output)
    }

    @Test
    fun cancelCurrentMission_stopsRunningSubAgentsImmediatelyAndResetsRunState() = runBlocking {
        val orchestrator = SubAgentOrchestrator(
            profileStore = newStore(),
            subAgentTimeoutMs = 10_000L,
            registeredToolsProvider = { sampleRegisteredTools },
            plannerExecutor = { _, _, _, _ ->
                listOf(
                    SubAgentTask(id = "t1", profileIdOrName = "researcher", instruction = "Long wait 1"),
                    SubAgentTask(id = "t2", profileIdOrName = "builder", instruction = "Long wait 2")
                )
            },
            subAgentExecutor = {
                delay(5_000L)
                "Should have been cancelled"
            }
        )

        val missionDeferred = async {
            orchestrator.executeMission("งานที่ใช้เวลานาน")
        }

        // Wait until the mission transitions into active running state
        var waitedMs = 0L
        while (!orchestrator.runState.value.isRunning && waitedMs < 2_000L) {
            delay(20L)
            waitedMs += 20L
        }
        assertTrue("Mission should be running before cancel", orchestrator.runState.value.isRunning)

        val cancelled = orchestrator.cancelCurrentMission()
        assertTrue(cancelled)
        assertFalse(orchestrator.runState.value.isRunning)
        assertTrue(orchestrator.runState.value.activeAgentNames.isEmpty())

        val report = missionDeferred.await()
        assertTrue(report.cancelled)
        assertFalse(report.success)
        assertFalse(orchestrator.runState.value.isRunning)
    }
}
