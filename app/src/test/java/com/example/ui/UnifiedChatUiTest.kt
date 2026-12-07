package com.example.ui

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.AthensApplication
import com.example.core.evolution.EvolutionSuiteState
import com.example.core.omni.OmniSuiteState
import com.example.core.vision.SensoryCortexSnapshot
import com.example.core.voice.GeminiLiveSessionState
import com.example.core.voice.VoiceCortexState
import com.example.core.voice.VoicePhase
import com.example.data.local.ChatMessageEntity
import com.example.data.local.RoutingPolicy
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
        composeRule.onNodeWithTag("athens_summary_chip").assertIsDisplayed()
        composeRule.onNodeWithText("ATHENS • GEMINI • 1.4s", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("athens_summary_chip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("expanded_tools_details").assertIsDisplayed()
    }

    @Test
    fun brainDotsThinkingIndicator_showsWhenThinkingTrueAndHidesWhenFalse() {
        var thinking by mutableStateOf(true)
        composeRule.setContent {
            MaterialTheme {
                BrainDotsThinkingIndicator(
                    isThinking = thinking,
                    statusSubtitle = "GEMINI ANALYST กำลังตรวจสอบเครือข่าย",
                    onStopGeneration = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("brain_dots_thinking_indicator").assertIsDisplayed()
        composeRule.onNodeWithTag("brain_dots_loader").assertIsDisplayed()
        composeRule.onNodeWithTag("brain_thinking_status_text").assertIsDisplayed()
        composeRule.onNodeWithText("กำลังตรวจสอบเครือข่าย").assertIsDisplayed()
        composeRule.onNodeWithText("ATHENS กำลังประมวลผล", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("GEMINI ANALYST", substring = true).assertDoesNotExist()
        composeRule.onNodeWithTag("stop_generation_button").assertDoesNotExist()

        thinking = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("brain_dots_thinking_indicator").assertDoesNotExist()
    }

    @Test
    fun unifiedChat_state1AndState2_idleMonogramTopBarModeSwitchToastAndDictationToast() {
        var sentPrompt: String? = null
        var hudToggled = false
        var currentSettings by mutableStateOf(SovereignSettings(routingPolicy = RoutingPolicy.LOCAL_ONLY))
        var currentVoiceState by mutableStateOf(VoiceCortexState(phase = VoicePhase.IDLE))

        composeRule.setContent {
            MaterialTheme {
                UnifiedAthensChatContent(
                    messages = emptyList(),
                    streamState = ChatStreamUiState.Idle,
                    voiceState = currentVoiceState,
                    liveSessionState = GeminiLiveSessionState(),
                    sensorySnapshot = SensoryCortexSnapshot(),
                    feedback = null,
                    omniState = OmniSuiteState(),
                    settings = currentSettings,
                    onSendPrompt = { sentPrompt = it },
                    onStopGeneration = {},
                    onToggleRoutingMode = {
                        val next = if (currentSettings.routingPolicy == RoutingPolicy.LOCAL_ONLY) {
                            RoutingPolicy.AUTO
                        } else {
                            RoutingPolicy.LOCAL_ONLY
                        }
                        currentSettings = currentSettings.copy(routingPolicy = next)
                        next
                    },
                    onToggleFloatingHud = { hudToggled = true }
                )
            }
        }

        composeRule.waitForIdle()
        // State 1 checks
        composeRule.onNodeWithTag("top_menu_button").assertIsDisplayed()
        composeRule.onNodeWithTag("top_sentinel_button").assertIsDisplayed().performClick()
        assertTrue(hudToggled)
        composeRule.onNodeWithTag("athens_monogram_background").assertIsDisplayed()
        composeRule.onNodeWithTag("composer_plus_toggle").assertIsDisplayed()
        composeRule.onNodeWithTag("mode_switch_chip").assertIsDisplayed()
        composeRule.onNodeWithTag("dictation_mic_button").assertIsDisplayed()
        composeRule.onNodeWithTag("live_voice_button").assertIsDisplayed()

        // State 2: toggle Local -> Cloud Hybrid and observe Top Pill Toast
        composeRule.onNodeWithTag("mode_switch_chip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("top_pill_toast").assertIsDisplayed()
        composeRule.onNodeWithText("สลับเป็น ☁️ Cloud Hybrid").assertIsDisplayed()

        // Toggle back to Local
        composeRule.onNodeWithTag("mode_switch_chip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("สลับเป็น ⚡ Local AI (LiteRT)").assertIsDisplayed()

        // Dictation active toast overrides pill
        currentVoiceState = VoiceCortexState(phase = VoicePhase.LISTENING)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("กำลังรับเสียงพิมพ์คำสั่ง...").assertIsDisplayed()

        // Typing switches Live Voice waveform button -> Send button
        composeRule.onNodeWithTag("chat_prompt_input").performTextInput("สแกนโหนดทั้งหมด")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("send_prompt_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals("สแกนโหนดทั้งหมด", sentPrompt)
    }

    @Test
    fun unifiedChat_state3AndState4_actionPopoverAndLiveVoiceOverlay() {
        var cameraClicked = false
        var galleryClicked = false
        var filesClicked = false
        var agentsClicked = false
        var memoryClicked = false
        var modelsClicked = false
        var startedLive = false
        var stoppedLive = false

        composeRule.setContent {
            MaterialTheme {
                UnifiedAthensChatContent(
                    messages = emptyList(),
                    streamState = ChatStreamUiState.Idle,
                    voiceState = VoiceCortexState(),
                    liveSessionState = GeminiLiveSessionState(),
                    onSendPrompt = {},
                    onStopGeneration = {},
                    onTriggerCameraCapture = { cameraClicked = true },
                    onPickGalleryImage = { galleryClicked = true },
                    onPickDocumentFile = { filesClicked = true },
                    onOpenAgents = { agentsClicked = true },
                    onOpenMemoryVault = { memoryClicked = true },
                    onOpenModels = { modelsClicked = true },
                    onStartLiveVoice = { startedLive = true },
                    onStopLiveVoice = { stoppedLive = true }
                )
            }
        }

        composeRule.waitForIdle()
        // State 3: Open Popover and verify all 6 options
        composeRule.onNodeWithTag("composer_plus_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("action_popover_menu").assertIsDisplayed()
        composeRule.onNodeWithTag("popover_action_camera").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("popover_action_gallery").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("popover_action_files").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("popover_action_agents").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("popover_action_memory").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("popover_action_models").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(modelsClicked)
        composeRule.onNodeWithTag("action_popover_menu").assertDoesNotExist()

        // Verify remaining popover triggers cleanly
        composeRule.onNodeWithTag("composer_plus_toggle").performClick()
        composeRule.onNodeWithTag("popover_action_camera").performScrollTo().performClick()
        assertTrue(cameraClicked)
        composeRule.onNodeWithTag("composer_plus_toggle").performClick()
        composeRule.onNodeWithTag("popover_action_gallery").performScrollTo().performClick()
        assertTrue(galleryClicked)
        composeRule.onNodeWithTag("composer_plus_toggle").performClick()
        composeRule.onNodeWithTag("popover_action_files").performScrollTo().performClick()
        assertTrue(filesClicked)
        composeRule.onNodeWithTag("composer_plus_toggle").performClick()
        composeRule.onNodeWithTag("popover_action_agents").performScrollTo().performClick()
        assertTrue(agentsClicked)
        composeRule.onNodeWithTag("composer_plus_toggle").performClick()
        composeRule.onNodeWithTag("popover_action_memory").performScrollTo().performClick()
        assertTrue(memoryClicked)

        // State 4: Open Fullscreen Live Voice Overlay & close it
        composeRule.onNodeWithTag("live_voice_button").performClick()
        composeRule.waitForIdle()
        assertTrue(startedLive)
        composeRule.onNodeWithTag("live_voice_overlay").assertIsDisplayed()
        composeRule.onNodeWithText("ATHENS LIVE VOICE").assertIsDisplayed()
        composeRule.onNodeWithTag("close_live_voice_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(stoppedLive)
        composeRule.onNodeWithTag("live_voice_overlay").assertDoesNotExist()
    }

    @Test
    fun unifiedChat_state5_drawerShowsRecentSevenSettingsRowsAndFooterStatus() {
        var newChatClicked = false
        var settingsOpened = false
        val sampleMessages = listOf(
            ChatMessageEntity(
                id = 1L,
                role = "user",
                content = "Local AI Setup",
                engineSource = "USER",
                latencyMs = 0L
            ),
            ChatMessageEntity(
                id = 2L,
                role = "model",
                content = "พร้อมใช้งานครับนายท่าน",
                engineSource = "LOCAL_LITERT",
                latencyMs = 280L
            )
        )

        composeRule.setContent {
            MaterialTheme {
                UnifiedAthensChatContent(
                    messages = sampleMessages,
                    streamState = ChatStreamUiState.Idle,
                    voiceState = VoiceCortexState(),
                    liveSessionState = GeminiLiveSessionState(),
                    settings = SovereignSettings(routingPolicy = RoutingPolicy.LOCAL_ONLY),
                    readinessLabel = "Local Ready",
                    onSendPrompt = {},
                    onStopGeneration = {},
                    onClearHistory = { newChatClicked = true },
                    onOpenSettings = { settingsOpened = true }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("top_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("athens_navigation_drawer").assertIsDisplayed()
        composeRule.onNodeWithTag("drawer_action_new_chat").assertIsDisplayed()
        composeRule.onNodeWithTag("drawer_recent_item_1").assertIsDisplayed()
        composeRule.onNodeWithTag("drawer_setting_ai_engine").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("drawer_setting_local_models").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("drawer_setting_agent_routing").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("drawer_setting_memory_vault").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("drawer_setting_voice_audio").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("drawer_setting_appearance").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("drawer_setting_privacy_security").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("drawer_footer_status").assertIsDisplayed()
        composeRule.onNodeWithText("Founder").assertIsDisplayed()
        composeRule.onNodeWithText("Local Ready").assertIsDisplayed()

        composeRule.onNodeWithTag("drawer_action_new_chat").performClick()
        composeRule.waitForIdle()
        assertTrue(newChatClicked)

        composeRule.onNodeWithTag("top_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("drawer_setting_ai_engine").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(settingsOpened)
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
