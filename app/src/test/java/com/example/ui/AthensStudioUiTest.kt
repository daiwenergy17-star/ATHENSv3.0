package com.example.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.AthensApplication
import com.example.MainActivity
import com.example.core.voice.GeminiLiveSessionState
import com.example.core.voice.VoiceCortexState
import com.example.ui.screens.AthensStudioContent
import com.example.ui.screens.UnifiedAthensChatContent
import com.example.ui.theme.AthensTheme
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AthensStudioUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun tearDown() {
        val app = ApplicationProvider.getApplicationContext<Context>() as? AthensApplication
        if (app != null) {
            runBlocking { withTimeout(5_000) { app.shutdownForTests() } }
        }
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun emptyStudioWorkspace_rendersThreeVisionActionsAndDispatchesCallbacks() {
        var cameraClicked = false
        var screenClicked = false
        var galleryClicked = false
        var backClicked = false

        composeRule.setContent {
            AthensTheme {
                AthensStudioContent(
                    state = StudioUiState(),
                    promptText = "",
                    onPromptChange = {},
                    onSubmitPrompt = {},
                    onBack = { backClicked = true },
                    onScanCamera = { cameraClicked = true },
                    onScanScreen = { screenClicked = true },
                    onPickFromGalleryEmpty = { galleryClicked = true },
                    onAttachFromGallery = {},
                    onUndo = {},
                    onShareHtml = {},
                    onRunOnTermux = {},
                    onCopyAllCode = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("athens_studio_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("studio_empty_title").assertIsDisplayed()
        composeRule.onNodeWithTag("studio_scan_camera_button").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("studio_scan_screen_button").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("studio_from_gallery_button").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("studio_back_button").assertIsDisplayed().performClick()

        assertTrue(cameraClicked)
        assertTrue(screenClicked)
        assertTrue(galleryClicked)
        assertTrue(backClicked)
    }

    @Test
    fun populatedStudio_switchesPreviewCodeCopiesUndoesAndSubmitsRefine() {
        val sampleHtml = "<!DOCTYPE html><html><body><h1>ATHENS Live</h1></body></html>"
        var prompt by mutableStateOf("")
        var submittedPrompt = ""
        var copied = false
        var undone = false
        var shared = false
        var termuxSynced = false

        composeRule.setContent {
            AthensTheme {
                AthensStudioContent(
                    state = StudioUiState(
                        htmlCode = sampleHtml,
                        versionHistory = listOf("<!DOCTYPE html><html><body>Old</body></html>"),
                        versionNumber = 2,
                        lastSummaryChip = "สร้างจาก Screen • v2 (1.8s)"
                    ),
                    promptText = prompt,
                    onPromptChange = { prompt = it },
                    onSubmitPrompt = { submittedPrompt = prompt },
                    onBack = {},
                    onScanCamera = {},
                    onScanScreen = {},
                    onPickFromGalleryEmpty = {},
                    onAttachFromGallery = {},
                    onUndo = { undone = true },
                    onShareHtml = { shared = true },
                    onRunOnTermux = { termuxSynced = true },
                    onCopyAllCode = { copied = true }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("studio_webview_preview").assertIsDisplayed()
        composeRule.onNodeWithTag("studio_summary_chip").assertIsDisplayed()

        // Switch to Code view and click Copy All
        composeRule.onNodeWithTag("studio_mode_code").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("studio_code_viewer").assertIsDisplayed()
        composeRule.onNodeWithTag("studio_copy_code_button").assertIsDisplayed().performClick()
        assertTrue(copied)

        // Undo button
        composeRule.onNodeWithTag("studio_undo_button").assertIsDisplayed().performClick()
        assertTrue(undone)

        // Export dropdown: Share .html and Run on Termux
        composeRule.onNodeWithTag("studio_export_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("studio_share_html_action").assertIsDisplayed().performClick()
        assertTrue(shared)

        composeRule.onNodeWithTag("studio_export_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("studio_run_termux_action").assertIsDisplayed().performClick()
        assertTrue(termuxSynced)

        // Bottom Refine Composer input & send
        composeRule.onNodeWithTag("studio_prompt_input").performTextInput("เพิ่มปุ่ม Dark Mode")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("studio_send_button").performClick()
        assertEquals("เพิ่มปุ่ม Dark Mode", submittedPrompt)
    }

    @Test
    fun generatingStudio_showsBorderlessBrainDotsIndicator() {
        composeRule.setContent {
            AthensTheme {
                AthensStudioContent(
                    state = StudioUiState(
                        isGenerating = true,
                        statusStepText = "กำลังสร้างเว็บ..."
                    ),
                    promptText = "",
                    onPromptChange = {},
                    onSubmitPrompt = {},
                    onBack = {},
                    onScanCamera = {},
                    onScanScreen = {},
                    onPickFromGalleryEmpty = {},
                    onAttachFromGallery = {},
                    onUndo = {},
                    onShareHtml = {},
                    onRunOnTermux = {},
                    onCopyAllCode = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("brain_dots_thinking_indicator").assertIsDisplayed()
        composeRule.onNodeWithText("กำลังสร้างเว็บ...").assertIsDisplayed()
    }

    @Test
    fun navigationDrawer_exposesAthensStudioLauncher() {
        var studioOpened = false

        composeRule.setContent {
            AthensTheme {
                UnifiedAthensChatContent(
                    messages = emptyList(),
                    streamState = ChatStreamUiState.Idle,
                    voiceState = VoiceCortexState(),
                    liveSessionState = GeminiLiveSessionState(),
                    onSendPrompt = {},
                    onStopGeneration = {},
                    onOpenStudio = { studioOpened = true }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("top_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("drawer_action_athens_studio").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(studioOpened)
    }

    @Test
    fun studioBackButton_closesPopulatedWebViewAndReturnsToChatCleanly() {
        var currentDestination by mutableStateOf(AthensScreenDestination.UNIFIED_CHAT)
        val populatedStudioState = StudioUiState(
            htmlCode = "<!DOCTYPE html><html><body><h1>Live Preview</h1></body></html>",
            versionNumber = 1,
            lastSummaryChip = "สร้างจาก Prompt • v1 (1.0s)"
        )

        composeRule.setContent {
            AthensTheme {
                if (currentDestination == AthensScreenDestination.ATHENS_STUDIO) {
                    AthensStudioContent(
                        state = populatedStudioState,
                        promptText = "",
                        onPromptChange = {},
                        onSubmitPrompt = {},
                        onBack = { currentDestination = AthensScreenDestination.UNIFIED_CHAT },
                        onScanCamera = {},
                        onScanScreen = {},
                        onPickFromGalleryEmpty = {},
                        onAttachFromGallery = {},
                        onUndo = {},
                        onShareHtml = {},
                        onRunOnTermux = {},
                        onCopyAllCode = {}
                    )
                } else {
                    UnifiedAthensChatContent(
                        messages = emptyList(),
                        streamState = ChatStreamUiState.Idle,
                        voiceState = VoiceCortexState(),
                        liveSessionState = GeminiLiveSessionState(),
                        onSendPrompt = {},
                        onStopGeneration = {},
                        onOpenStudio = { currentDestination = AthensScreenDestination.ATHENS_STUDIO }
                    )
                }
            }
        }

        // 1) Open Drawer and launch ATHENS Studio
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("unified_chat_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("top_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("drawer_action_athens_studio").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // 2) Verify Studio & WebView preview are displayed
        assertEquals(AthensScreenDestination.ATHENS_STUDIO, currentDestination)
        composeRule.onNodeWithTag("athens_studio_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("studio_webview_preview").assertIsDisplayed()

        // 3) Tap top-left Back button (<-) and verify Studio is unmounted & Chat is cleanly back
        composeRule.onNodeWithTag("studio_back_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(AthensScreenDestination.UNIFIED_CHAT, currentDestination)
        composeRule.onNodeWithTag("athens_studio_screen").assertDoesNotExist()
        composeRule.onNodeWithTag("unified_chat_screen").assertIsDisplayed()
    }

    @Test
    fun studioBackButton_exitsImmediatelyWhileGeneratingAndClearsPendingCapture() {
        var backInvoked = false
        com.example.core.studio.StudioCaptureBus.emitCapture(
            com.example.core.studio.StudioIncomingCapture(
                sourceType = "SCREEN",
                imageBase64 = "AQID",
                mimeType = "image/jpeg",
                prompt = "Test Screen"
            )
        )

        composeRule.setContent {
            AthensTheme {
                AthensStudioContent(
                    state = StudioUiState(
                        htmlCode = "<!DOCTYPE html><html><body><h1>Busy</h1></body></html>",
                        isGenerating = true,
                        statusStepText = "กำลังแก้ไขหน้าเว็บ..."
                    ),
                    promptText = "เปลี่ยนธีมเป็นสีทอง",
                    onPromptChange = {},
                    onSubmitPrompt = {},
                    onBack = {
                        com.example.core.studio.StudioCaptureBus.clear()
                        backInvoked = true
                    },
                    onScanCamera = {},
                    onScanScreen = {},
                    onPickFromGalleryEmpty = {},
                    onAttachFromGallery = {},
                    onUndo = {},
                    onShareHtml = {},
                    onRunOnTermux = {},
                    onCopyAllCode = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("studio_back_button").assertIsDisplayed().performClick()
        assertTrue(backInvoked)
        assertEquals(null, com.example.core.studio.StudioCaptureBus.consumeCapture())
    }

    @Test
    fun coldStartIntentGuard_ignoresLauncherRecentsAndRestoredStateButAllowsLiveCapture() {
        val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
            putExtra(MainActivity.EXTRA_OPEN_STUDIO, true)
        }
        val recentsIntent = Intent().apply {
            putExtra(MainActivity.EXTRA_OPEN_STUDIO, true)
            addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        }
        val liveCaptureIntent = Intent().apply {
            putExtra(MainActivity.EXTRA_OPEN_STUDIO, true)
        }

        assertFalse(MainActivity.shouldConsumeStudioLaunchIntent(null, null))
        assertFalse(MainActivity.shouldConsumeStudioLaunchIntent(launcherIntent, null))
        assertFalse(MainActivity.shouldConsumeStudioLaunchIntent(recentsIntent, null))
        assertFalse(MainActivity.shouldConsumeStudioLaunchIntent(liveCaptureIntent, Bundle()))
        assertTrue(MainActivity.shouldConsumeStudioLaunchIntent(liveCaptureIntent, null))
    }

    @Test
    fun studioViewModel_coldStartOpensMainChatAndExitStudioReturnsSynchronously() {
        val app = ApplicationProvider.getApplicationContext<Context>() as AthensApplication
        val viewModel = AthensViewModel(
            repository = app.container.repository,
            voiceCortexCoordinator = app.container.voiceCortexCoordinator
        )

        assertEquals(AthensScreenDestination.UNIFIED_CHAT, viewModel.currentDestination.value)

        viewModel.openStudio()
        assertEquals(AthensScreenDestination.ATHENS_STUDIO, viewModel.currentDestination.value)

        viewModel.exitStudio()
        assertEquals(AthensScreenDestination.UNIFIED_CHAT, viewModel.currentDestination.value)
        assertFalse(viewModel.studioState.value.isGenerating)
        assertEquals(null, com.example.core.studio.StudioCaptureBus.consumeCapture())
    }

    @Test
    fun studioSystemBackHandler_exitsPopulatedWebViewImmediately() {
        var currentDestination by mutableStateOf(AthensScreenDestination.ATHENS_STUDIO)
        var backDispatcher: androidx.activity.OnBackPressedDispatcher? = null

        composeRule.setContent {
            AthensTheme {
                backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
                if (currentDestination == AthensScreenDestination.ATHENS_STUDIO) {
                    AthensStudioContent(
                        state = StudioUiState(
                            htmlCode = "<!DOCTYPE html><html><body><h1>System Back</h1></body></html>",
                            versionNumber = 1
                        ),
                        promptText = "",
                        onPromptChange = {},
                        onSubmitPrompt = {},
                        onBack = { currentDestination = AthensScreenDestination.UNIFIED_CHAT },
                        onScanCamera = {},
                        onScanScreen = {},
                        onPickFromGalleryEmpty = {},
                        onAttachFromGallery = {},
                        onUndo = {},
                        onShareHtml = {},
                        onRunOnTermux = {},
                        onCopyAllCode = {}
                    )
                } else {
                    UnifiedAthensChatContent(
                        messages = emptyList(),
                        streamState = ChatStreamUiState.Idle,
                        voiceState = VoiceCortexState(),
                        liveSessionState = GeminiLiveSessionState(),
                        onSendPrompt = {},
                        onStopGeneration = {}
                    )
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("athens_studio_screen").assertIsDisplayed()
        composeRule.runOnUiThread {
            backDispatcher?.onBackPressed()
        }
        composeRule.waitForIdle()

        assertEquals(AthensScreenDestination.UNIFIED_CHAT, currentDestination)
        composeRule.onNodeWithTag("athens_studio_screen").assertDoesNotExist()
        composeRule.onNodeWithTag("unified_chat_screen").assertIsDisplayed()
    }
}
