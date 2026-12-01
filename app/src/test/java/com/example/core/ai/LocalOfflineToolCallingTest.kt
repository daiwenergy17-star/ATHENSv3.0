package com.example.core.ai

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.AthensApplication
import com.example.core.telemetry.DeviceTelemetryCollector
import com.example.core.telemetry.ResourceGuard
import com.example.core.tools.SovereignToolRegistry
import com.example.data.local.AthensDatabase
import com.example.data.local.BritishWitLevel
import com.example.data.local.SovereignPreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocalOfflineToolCallingTest {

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
        try {
            val app = ApplicationProvider.getApplicationContext<Context>() as? AthensApplication
            if (app != null) {
                runBlocking { withTimeout(5_000) { app.shutdownForTests() } }
            }
        } finally {
            if (::db.isInitialized) db.close()
        }
    }

    @Test
    fun executeOfflineToolAllowsSafeToolsAndBlocksNetworkToolsWithAuditLog() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val registry = SovereignToolRegistry(
            telemetryCollector = DeviceTelemetryCollector(context),
            auditLogDao = db.auditLogDao(),
            localModelDao = db.localModelDao(),
            preferences = SovereignPreferences(context),
            context = context
        )

        val mathEvent = registry.executeOfflineTool(
            "evaluate_math_or_unit",
            buildJsonObject { put("expression", "15 * 3 + 5") }
        )
        assertTrue(mathEvent.success)
        assertTrue(mathEvent.resultJson.contains("50.0"))

        val blocked = registry.executeOfflineTool(
            "http_webhook_request",
            buildJsonObject { put("url", "http://127.0.0.1/test") }
        )
        assertFalse(blocked.success)
        assertTrue(blocked.resultJson.contains("Offline"))

        val logs = db.auditLogDao().observeAuditLogs().first()
        assertTrue(logs.any { it.category == "TOOL" && it.actionName == "http_webhook_request [Offline]" && !it.success })
    }

    @Test
    fun streamPromptWithRunnerExecutesTwoRoundLocalToolCallingWithoutLeakingRawTag() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val telemetry = DeviceTelemetryCollector(context)
        val registry = SovereignToolRegistry(
            telemetryCollector = telemetry,
            auditLogDao = db.auditLogDao(),
            localModelDao = db.localModelDao(),
            preferences = SovereignPreferences(context),
            context = context
        )
        val engine = LocalInferenceEngine(ResourceGuard(telemetry), registry)

        val seenPrompts = mutableListOf<String>()
        var roundIndex = 0
        val events = engine.streamPromptWithRunner(
            prompt = "ช่วยคำนวณ 12 * 8 ให้หน่อย",
            witLevel = BritishWitLevel.DRY_SARCASM,
            automaticToolCalling = true,
            createRunner = {
                val currentRound = roundIndex++
                object : LocalSessionRunner {
                    override suspend fun streamResponse(
                        chatMlPrompt: String,
                        stopSequences: List<String>,
                        onDelta: (String) -> Unit
                    ) {
                        seenPrompts += chatMlPrompt
                        if (currentRound == 0) {
                            onDelta("<tool_call>\n")
                            onDelta("""{"name":"evaluate_math_or_unit","arguments":{"expression":"12 * 8"}}""")
                            onDelta("\n</tool_call>")
                        } else {
                            onDelta("คำนวณแล้วได้ 96.0 ครับนายท่าน")
                        }
                    }

                    override fun close() = Unit
                }
            }
        ).toList()

        assertEquals(2, seenPrompts.size)
        assertTrue(seenPrompts[1].contains("<tool_response>"))
        assertTrue(seenPrompts[1].contains("96.0"))

        val toolEvents = events.filterIsInstance<LocalStreamEvent.ToolInvoked>()
        assertEquals(1, toolEvents.size)
        assertEquals("evaluate_math_or_unit", toolEvents.single().event.toolName)
        assertTrue(toolEvents.single().event.success)

        val visibleChunks = events.filterIsInstance<LocalStreamEvent.TextDelta>().joinToString("") { it.chunk }
        assertFalse(visibleChunks.contains("<tool_call>"))
        assertTrue(visibleChunks.contains("96.0"))

        val completed = events.filterIsInstance<LocalStreamEvent.Completed>().single()
        assertEquals("คำนวณแล้วได้ 96.0 ครับนายท่าน", completed.fullText)
        assertEquals(1, completed.toolsUsed.size)
    }

    @Test
    fun offlineFastPathExecutesTimeAndTelemetryAndSkipsLlmAndPromptSchemaBloat() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val telemetry = DeviceTelemetryCollector(context)
        val registry = SovereignToolRegistry(
            telemetryCollector = telemetry,
            auditLogDao = db.auditLogDao(),
            localModelDao = db.localModelDao(),
            preferences = SovereignPreferences(context),
            context = context
        )
        val engine = LocalInferenceEngine(ResourceGuard(telemetry), registry)

        val fastPathEvents = engine.streamPrompt(
            prompt = "เช็กเวลา/สถานะเครื่อง",
            witLevel = BritishWitLevel.REFINED,
            automaticToolCalling = true
        ).toList()

        val invoked = fastPathEvents.filterIsInstance<LocalStreamEvent.ToolInvoked>().map { it.event.toolName }
        assertEquals(listOf("get_current_datetime", "get_device_telemetry"), invoked)

        val completed = fastPathEvents.filterIsInstance<LocalStreamEvent.Completed>().single()
        assertTrue(completed.fullText.contains("ผม"))
        assertTrue(completed.fullText.contains("นายท่าน"))
        assertTrue(completed.fullText.endsWith("ครับ"))
        assertEquals(2, completed.toolsUsed.size)

        val logs = db.auditLogDao().observeAuditLogs().first()
        assertTrue(logs.any { it.category == "TOOL" && it.actionName == "get_current_datetime" && it.success })
        assertTrue(logs.any { it.category == "TOOL" && it.actionName == "get_device_telemetry" && it.success })

        // Normal chat path must keep Local system prompt lean without full JSON tool schema
        val capturedPrompts = mutableListOf<String>()
        engine.streamPromptWithRunner(
            prompt = "สวัสดีตอนเช้า",
            witLevel = BritishWitLevel.REFINED,
            automaticToolCalling = true,
            memoryContext = "ข้อมูลทดสอบ",
            createRunner = {
                object : LocalSessionRunner {
                    override suspend fun streamResponse(
                        chatMlPrompt: String,
                        stopSequences: List<String>,
                        onDelta: (String) -> Unit
                    ) {
                        capturedPrompts += chatMlPrompt
                        onDelta("อรุณสวัสดิ์ครับนายท่าน")
                    }

                    override fun close() = Unit
                }
            }
        ).toList()

        assertEquals(1, capturedPrompts.size)
        assertFalse(capturedPrompts.single().contains("OFFLINE_TOOL_NAMES"))
        assertFalse(capturedPrompts.single().contains("evaluate_math_or_unit"))
    }

    @Test
    fun loopBreakerCancelsCorruptedStreamAndRetriesOnceWithMinimalPrompt() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val telemetry = DeviceTelemetryCollector(context)
        val registry = SovereignToolRegistry(
            telemetryCollector = telemetry,
            auditLogDao = db.auditLogDao(),
            localModelDao = db.localModelDao(),
            preferences = SovereignPreferences(context),
            context = context
        )
        val engine = LocalInferenceEngine(ResourceGuard(telemetry), registry)

        val seenPrompts = mutableListOf<String>()
        var cancelCalledCount = 0
        var round = 0
        val events = engine.streamPromptWithRunner(
            prompt = "วันนี้เป็นอย่างไรบ้าง",
            witLevel = BritishWitLevel.REFINED,
            automaticToolCalling = true,
            memoryContext = "บริบทความจำทดสอบที่ควรถูกตัดตอน Retry",
            history = listOf(LocalChatTurn("user", "ข้อความประวัติเก่าที่ควรถูกตัดตอน Retry")),
            createRunner = {
                val r = round++
                object : LocalSessionRunner {
                    override fun cancelGeneration() {
                        cancelCalledCount++
                    }

                    override suspend fun streamResponse(
                        chatMlPrompt: String,
                        stopSequences: List<String>,
                        onDelta: (String) -> Unit
                    ) {
                        seenPrompts += chatMlPrompt
                        if (r == 0) {
                            onDelta("นั้น้น้น้น่น้น้")
                        } else {
                            onDelta("พร้อมรับใช้นายท่านแล้วครับ")
                        }
                    }

                    override fun close() = Unit
                }
            }
        ).toList()

        assertEquals(2, seenPrompts.size)
        assertEquals(1, cancelCalledCount)
        assertTrue(seenPrompts[0].contains("ข้อความประวัติเก่าที่ควรถูกตัดตอน Retry"))
        assertFalse(seenPrompts[1].contains("ข้อความประวัติเก่าที่ควรถูกตัดตอน Retry"))
        assertFalse(seenPrompts[1].contains("บริบทความจำทดสอบที่ควรถูกตัดตอน Retry"))

        val streamedText = events.filterIsInstance<LocalStreamEvent.TextDelta>().joinToString("") { it.chunk }
        assertFalse(streamedText.contains("น้"))
        val completed = events.filterIsInstance<LocalStreamEvent.Completed>().single()
        assertEquals("พร้อมรับใช้นายท่านแล้วครับ", completed.fullText)
    }
}
