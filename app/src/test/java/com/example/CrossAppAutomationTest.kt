package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.automation.CrossAppAutomationController
import com.example.core.automation.isSafeUiNode
import com.example.core.automation.UiTreeBudget
import com.example.core.telemetry.DeviceTelemetryCollector
import com.example.core.tools.SovereignToolRegistry
import com.example.data.local.AthensDatabase
import com.example.data.local.SovereignPreferences
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CrossAppAutomationTest {
    @Test
    fun `password nodes are excluded from accessibility serialization policy`() {
        assertFalse(isSafeUiNode(isPassword = true))
        assertTrue(isSafeUiNode(isPassword = false))
        val budget = UiTreeBudget(maxDepth = 2, maxNodes = 3)
        assertTrue(budget.consume(0))
        assertTrue(budget.consume(1))
        assertTrue(budget.consume(2))
        assertFalse(budget.consume(2))
        assertTrue(budget.truncated)
        assertFalse(UiTreeBudget(maxDepth = 1, maxNodes = 20).consume(2))
    }

    @Test(timeout = 30_000)
    fun `disabled accessibility service returns guidance and tools are registered`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AthensDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val controller = CrossAppAutomationController(context, db.auditLogDao())
            val screenResult = controller.readActiveScreenTree().getOrThrow()
            assertTrue(screenResult.contains("\"available\":false"))
            assertTrue(screenResult.contains("Enable ATHENS Accessibility Service in Android Accessibility settings first."))

            val registry = SovereignToolRegistry(
                telemetryCollector = DeviceTelemetryCollector(context),
                auditLogDao = db.auditLogDao(),
                localModelDao = db.localModelDao(),
                preferences = SovereignPreferences(context),
                context = context,
                automationController = controller
            )
            val declarations = registry.geminiToolDeclarations().toString()
            listOf(
                "read_screen_ui",
                "click_ui_element",
                "input_ui_text",
                "scroll_screen",
                "global_nav_action",
                "open_app"
            ).forEach { assertTrue("Missing tool declaration: $it", declarations.contains(it)) }

            val event = registry.executeCloudTool("read_screen_ui", buildJsonObject {})
            assertFalse(event.success)
            assertTrue(event.resultJson.contains("\"available\":false"))
        } finally {
            db.close()
        }
    }
}
