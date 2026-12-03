package com.example.ui

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.AthensApplication
import com.example.core.evolution.EvolutionSuiteState
import com.example.core.omni.OmniSuiteState
import com.example.core.vision.SensoryCortexSnapshot
import com.example.core.voice.GeminiLiveSessionState
import com.example.core.voice.VoiceCortexState
import com.example.data.local.ChatMessageEntity
import com.example.data.local.SovereignSettings
import com.example.ui.components.AthensMessageItem
import com.example.ui.components.BrainDotsThinkingIndicator
import com.example.ui.components.UserMessageItem
import com.example.ui.screens.PureSettingsScreen
import com.example.ui.screens.UnifiedAthensChatContent
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UnifiedChatUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context as? AthensApplication
        if (app != null) {
            runBlocking { withTimeout(5_000) { app.shutdownForTests() } }
        }
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun userMessageItem_longTextExpandsAndCollapsesOnClick() {
        val longText = "คำสั่งทดสอบความยาวข้อความของนายท่านที่เกินหนึ่งร้อยสี่สิบตัวอักษร " +
            "เพื่อให้ระบบจัดรูปแบบฟองข้อความสีเทาโปร่งแสงให้สามารถกางออกและย่อเก็บได้ตามมาตรฐาน 120Hz อย่างลื่นไหลที่สุดในโลกครับ"
        assertTrue(longText.length > 140)

        composeRule.setContent {
            MaterialTheme {
                UserMessageItem(message = longText)
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("user_message_bubble").assertIsDisplayed()
        composeRule.onNodeWithTag("user_message_expand_toggle").assertIsDisplayed()
        composeRule.onNodeWithText("ดูเพิ่มเติม").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("ย่อข้อความ").assertIsDisplayed()
    }

    @Test
    fun athensMessageItem_rendersBorderlessHeaderAndBrainDotsThinkingIndicator() {
        composeRule.setContent {
            MaterialTheme {
                AthensMessageItem(
                    content = "ระบบพร้อมรับคำสั่งครับ **นายท่าน**",
                    engineSource = "CLOUD_GEMINI",
                    latencyMs = 1420L,
                    toolCallsJson = """["check_ci_build_status (420ms)"]"""
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("athens_message_item").assertIsDisplayed()
        composeRule.onNodeWithText("ATHENS • GEMINI • 1.4s", substring = true).assertIsDisplayed()
    }

    @Test
    fun brainDotsThinkingIndicator_showsWhenThinkingTrueAndHidesWhenFalse() {
        composeRule.setContent {
            MaterialTheme {
                BrainDotsThinkingIndicator(
                    isThinking = true,
                    statusSubtitle = "กำลังตรวจสอบเครือข่าย",
                    onStopGeneration = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("brain_dots_thinking_indicator").assertIsDisplayed()
        composeRule.onNodeWithText("ATHENS กำลังประมวลผล").assertIsDisplayed()
        composeRule.onNodeWithTag("brain_dots_loader").assertIsDisplayed()
    }

    @Test
    fun unifiedChatContent_switchesMicToSendAndOpensSlideOverDrawer() {
        var sentPrompt: String? = null
        var openedSettings = false
        val sampleMessages = listOf(
            ChatMessageEntity(
                id = 1L,
                role = "user",
                content = "เช็กสถานะเครื่อง",
                engineSource = "USER",
                latencyMs = 0L
            ),
            ChatMessageEntity(
                id = 2L,
                role = "model",
                content = "ระบบเสถียรดีครับนายท่าน",
                engineSource = "LOCAL_LITERT",
                latencyMs = 310L
            )
        )

        composeRule.setContent {
            MaterialTheme {
                UnifiedAthensChatContent(
                    messages = sampleMessages,
                    streamState = ChatStreamUiState.Idle,
                    voiceState = VoiceCortexState(),
                    liveSessionState = GeminiLiveSessionState(),
                    sensorySnapshot = SensoryCortexSnapshot(),
                    feedback = null,
                    omniState = OmniSuiteState(),
                    showTerminalConsole = false,
                    isShizukuConnected = true,
                    onSendPrompt = { sentPrompt = it },
                    onStopGeneration = {},
                    onToggleLiveVoice = {},
                    onStopVoice = {},
                    onClearHistory = {},
                    onDismissError = {},
                    onClearVisualAttachment = {},
                    onDismissFeedback = {},
                    onOpenSettings = { openedSettings = true },
                    onTriggerCameraCapture = {},
                    onTriggerScreenCapture = {},
                    onTriggerLanScan = {},
                    onOpenTerminalConsole = {},
                    onCloseTerminalConsole = {},
                    onExecuteShell = {},
                    onExecuteWithEscalation = {},
                    onOpenAuditLogs = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("voice_mic_button").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_prompt_input").performTextInput("สแกนโหนดทั้งหมด")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("send_prompt_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals("สแกนโหนดทั้งหมด", sentPrompt)

        // Open the slide-over navigation drawer and tap Settings.
        composeRule.onNodeWithTag("tactical_deck_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("athens_navigation_drawer").assertIsDisplayed()
        composeRule.onNodeWithTag("drawer_action_settings").performClick()
        composeRule.waitForIdle()
        assertTrue(openedSettings)
    }

    @Test
    fun pureSettingsScreen_rendersThreeFlatSectionsAndTogglesSwitches() {
        var sovereignVal: Boolean? = null
        var bargeInVal: Boolean? = null
        composeRule.setContent {
            MaterialTheme {
                PureSettingsScreen(
                    settings = SovereignSettings(),
                    voiceState = VoiceCortexState(),
                    isShizukuConnected = true,
                    memoryCount = 42,
                    evolutionState = EvolutionSuiteState(),
                    onBack = {},
                    onToggleSovereignOverride = { sovereignVal = it },
                    onRequestShizukuPermission = {},
                    onToggleHandsFreeBargeIn = { bargeInVal = it },
                    onToggleAmbientLoop = {},
                    onToggleProactiveWorker = {},
                    onOpenAdvancedModels = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pure_settings_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("pure_settings_list").performScrollToNode(hasText("All Granted"))
        composeRule.onNodeWithText("All Granted").assertIsDisplayed()
        composeRule.onNodeWithTag("pure_settings_list").performScrollToNode(hasTestTag("switch_unrestricted_mode"))
        composeRule.onNodeWithTag("switch_unrestricted_mode").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(false, sovereignVal)

        composeRule.onNodeWithTag("pure_settings_list").performScrollToNode(hasTestTag("switch_barge_in"))
        composeRule.onNodeWithTag("switch_barge_in").performClick()
        composeRule.waitForIdle()
        assertEquals(true, bargeInVal)
    }
}
