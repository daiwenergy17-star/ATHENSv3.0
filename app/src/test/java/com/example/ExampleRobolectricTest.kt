package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.telemetry.DeviceTelemetryCollector
import com.example.core.telemetry.ResourceGuard
import com.example.core.tools.SovereignToolRegistry
import com.example.data.local.AthensDatabase
import com.example.data.local.AuditLogEntity
import com.example.data.local.SovereignPreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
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

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var db: AthensDatabase

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AthensDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `read app name string from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("ATHENS", appName)
    }

    @Test
    fun `sovereign tool registry executes telemetry and persists audit log`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val telemetry = DeviceTelemetryCollector(context)
        val prefs = SovereignPreferences(context)
        val registry = SovereignToolRegistry(
            telemetryCollector = telemetry,
            auditLogDao = db.auditLogDao(),
            localModelDao = db.localModelDao(),
            preferences = prefs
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

        val logs = db.auditLogDao().observeAuditLogs().first()
        assertEquals(2, logs.size)
        assertEquals("TOOL", logs.first().category)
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
    fun `command center bottom navigation switches tabs`() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("nav_chat").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_prompt_input").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_models").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("test_gemini_connection_button").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_audit").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("audit_filter_all").assertIsDisplayed()
    }
}
