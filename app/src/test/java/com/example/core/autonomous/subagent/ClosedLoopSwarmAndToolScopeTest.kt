package com.example.core.autonomous.subagent

import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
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

class ClosedLoopSwarmAndToolScopeTest {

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

    private val allBuiltInTools: Set<String> =
        SubAgentProfileStore.BUILT_IN_PROFILES.flatMap { it.allowedTools }.toSet()

    @Test
    fun allowedToolScopeStripsRecursiveAndBlankTools() {
        val orchestrator = SubAgentOrchestrator(profileStore = newStore())
        val scope = orchestrator.sanitizeSubAgentToolScope(
            listOf(
                " save_memory_note ",
                "delegate_to_sub_agents",
                "run_closed_loop_swarm",
                "",
                "execute_system_shell"
            )
        )
        assertEquals(setOf("save_memory_note", "execute_system_shell"), scope)
    }

    @Test
    fun closedLoopSwarm_runsResearcherDoerVerifier_andStopsWhenVerifierPasses() = runBlocking {
        val capturedRequests = Collections.synchronizedList(mutableListOf<SubAgentExecutionRequest>())
        val verifierCalls = AtomicInteger(0)

        val orchestrator = SubAgentOrchestrator(
            profileStore = newStore(),
            auditLogDao = FakeAuditLogDao(),
            registeredToolsProvider = { allBuiltInTools },
            subAgentExecutor = { request ->
                capturedRequests += request
                when (request.agentName) {
                    "Researcher" -> "fact A"
                    "Builder" -> "did work"
                    "Verifier" -> if (verifierCalls.incrementAndGet() == 1) {
                        "issues found\nVERDICT: FAIL"
                    } else {
                        "looks good\nVERDICT: PASS"
                    }
                    else -> "unexpected agent ${request.agentName}"
                }
            },
            synthesizerExecutor = { goal, results -> "swarm report for '$goal' with ${results.size} stages" }
        )

        val report = orchestrator.executeClosedLoopSwarm("เขียนฟังก์ชันคำนวณและบันทึกสรุปผล")

        assertTrue(report.success)
        assertEquals("PASS", report.verdict)
        assertEquals(1, report.revisionRounds)
        assertEquals(2, report.maxRevisionRounds)
        assertEquals(5, report.stageResults.size)
        assertEquals(
            listOf("Researcher", "Builder", "Verifier", "Builder", "Verifier"),
            report.stageResults.map { it.agentName }
        )
        assertTrue(report.synthesizedAnswer.isNotBlank())

        capturedRequests.forEach { request ->
            assertTrue(
                "allowedTools must be non-empty for ${request.agentName}",
                request.allowedTools.isNotEmpty()
            )
            assertTrue(
                "recursive swarm tool must never reach runtime scope for ${request.agentName}",
                "run_closed_loop_swarm" !in request.allowedTools &&
                    "delegate_to_sub_agents" !in request.allowedTools
            )
        }

        val researcherRequest = capturedRequests.first { it.agentName == "Researcher" }
        assertTrue("search_total_recall_memory" in researcherRequest.allowedTools)
        assertFalse("execute_system_shell" in researcherRequest.allowedTools)

        val verifierRequest = capturedRequests.last { it.agentName == "Verifier" }
        assertTrue("verify_code_with_gemini" in verifierRequest.allowedTools)
        assertFalse("execute_system_shell" in verifierRequest.allowedTools)

        val builderRequest = capturedRequests.first { it.agentName == "Builder" }
        assertTrue("execute_sandbox_script" in builderRequest.allowedTools)
    }

    @Test
    fun closedLoopSwarm_routesToSystemOpsForDeviceGoals() = runBlocking {
        assertEquals("system_ops", selectClosedLoopDoerProfile("เปิดแอปและกดปุ่มบนหน้าจอเครื่อง", ""))

        val capturedRequests = Collections.synchronizedList(mutableListOf<SubAgentExecutionRequest>())
        val orchestrator = SubAgentOrchestrator(
            profileStore = newStore(),
            registeredToolsProvider = { allBuiltInTools },
            subAgentExecutor = { request ->
                capturedRequests += request
                when (request.agentName) {
                    "Researcher" -> "device facts"
                    "System Ops" -> "ops done"
                    "Verifier" -> "VERDICT: PASS"
                    else -> "unexpected agent ${request.agentName}"
                }
            },
            synthesizerExecutor = { _, results -> "done ${results.size}" }
        )

        val report = orchestrator.executeClosedLoopSwarm("เปิดแอปและกดปุ่มบนหน้าจอเครื่อง")

        assertTrue(report.success)
        assertEquals("PASS", report.verdict)
        assertEquals(0, report.revisionRounds)
        assertEquals(3, report.stageResults.size)
        assertEquals(
            listOf("Researcher", "System Ops", "Verifier"),
            report.stageResults.map { it.agentName }
        )
        assertTrue(capturedRequests.any { it.agentName == "System Ops" })
        assertFalse(capturedRequests.any { it.agentName == "Builder" })
    }

    @Test
    fun closedLoopSwarm_stopsAfterMaxTwoRevisionRoundsWhenVerifierKeepsFailing() = runBlocking {
        val orchestrator = SubAgentOrchestrator(
            profileStore = newStore(),
            registeredToolsProvider = { allBuiltInTools },
            subAgentExecutor = { request ->
                when (request.agentName) {
                    "Researcher" -> "facts"
                    "Builder" -> "work"
                    "Verifier" -> "still broken\nVERDICT: FAIL"
                    else -> "unexpected agent ${request.agentName}"
                }
            },
            synthesizerExecutor = { _, results -> "finished ${results.size}" }
        )

        val report = orchestrator.executeClosedLoopSwarm("วิเคราะห์ข้อมูลและสร้างรายงานสรุป")

        assertFalse(report.success)
        assertEquals("FAIL", report.verdict)
        assertEquals(2, report.revisionRounds)
        assertEquals(2, report.maxRevisionRounds)
        assertEquals(7, report.stageResults.size)
        assertEquals(
            listOf("Researcher", "Builder", "Verifier", "Builder", "Verifier", "Builder", "Verifier"),
            report.stageResults.map { it.agentName }
        )
        assertTrue(report.errorMessage?.orEmpty().isNotBlank())
        assertFalse(orchestrator.runState.value.isRunning)
    }

    @Test
    fun closedLoopSwarm_blankGoalReturnsFailure() = runBlocking {
        val orchestrator = SubAgentOrchestrator(
            profileStore = newStore(),
            registeredToolsProvider = { allBuiltInTools },
            subAgentExecutor = { error("must not run any stage for a blank goal") }
        )

        val report = orchestrator.executeClosedLoopSwarm("   ")

        assertFalse(report.success)
        assertEquals("FAIL", report.verdict)
        assertTrue(report.stageResults.isEmpty())
        assertTrue(report.synthesizedAnswer.contains("กรุณาระบุเป้าหมายสำหรับฝูงปิดวง"))
        assertFalse(orchestrator.runState.value.isRunning)
    }

    @Test
    fun parseClosedLoopVerdict_handlesMarkersAndJson() {
        assertTrue(parseClosedLoopVerdict("blah\nVERDICT: PASS"))
        assertFalse(parseClosedLoopVerdict("VERDICT: FAIL"))
        assertTrue(parseClosedLoopVerdict("{\"verdict\":\"pass\"}"))
        assertFalse(parseClosedLoopVerdict("FAIL ... FAIL"))
        assertTrue(parseClosedLoopVerdict("VERDICT: FAIL then later VERDICT: PASS"))
    }

    @Test
    fun recursiveSwarmToolIsRejectedFromSubAgentAllowlists() {
        val validation = SubAgentToolValidator.validateAllowedTools(
            requestedTools = listOf("run_closed_loop_swarm", "delegate_to_sub_agents", "check_ci_build_status"),
            registeredTools = setOf("run_closed_loop_swarm", "check_ci_build_status")
        )
        assertEquals(listOf("check_ci_build_status"), validation.allowedTools)
        assertTrue("run_closed_loop_swarm" in validation.rejectedRecursiveTools)
        assertTrue("delegate_to_sub_agents" in validation.rejectedRecursiveTools)
    }

    @Test
    fun closedLoopReport_dataClassFields() {
        val stage = SubAgentResult(
            taskId = "swarm-abc12345-stage-0",
            agentName = "Researcher",
            success = true,
            output = "facts",
            durationMs = 12L
        )
        val report = ClosedLoopSwarmReport(
            runId = "swarm-abc12345",
            goal = "goal",
            success = true,
            verdict = "PASS",
            revisionRounds = 1,
            maxRevisionRounds = 2,
            stageResults = listOf(stage),
            synthesizedAnswer = "summary",
            durationMs = 100L
        )
        assertEquals("swarm-abc12345", report.runId)
        assertEquals("goal", report.goal)
        assertTrue(report.success)
        assertEquals("PASS", report.verdict)
        assertEquals(1, report.revisionRounds)
        assertEquals(2, report.maxRevisionRounds)
        assertEquals(1, report.stageResults.size)
        assertEquals("summary", report.synthesizedAnswer)
        assertEquals(100L, report.durationMs)
        assertEquals(null, report.errorMessage)
    }
}