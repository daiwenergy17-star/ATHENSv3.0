package com.example

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.core.proactive.ProactiveNotificationHelper
import com.example.core.voice.VoiceCortexState
import com.example.service.AthensAmbientService
import com.example.service.FloatingHudRoot
import com.example.service.ProactiveAlertBanner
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProactiveHudAndNotificationTest {

    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun tearDown() {
        AthensAmbientService.isServiceActive = false
        val app = ApplicationProvider.getApplicationContext<Context>() as? AthensApplication
        if (app != null) {
            runBlocking { withTimeout(5_000) { app.shutdownForTests() } }
        }
    }

    @Test
    fun floatingHudRoot_orbTogglesDirectActionButtonsWithoutBlockingPanel() {
        var expanded by mutableStateOf(false)
        var liveToggled = false
        var cameraLaunched = false
        var screenCaptured = false
        var clonedToStudio = false
        var appOpened = false
        var hudClosed = false

        composeRule.setContent {
            AthensTheme {
                FloatingHudRoot(
                    state = VoiceCortexState(isHudExpanded = expanded),
                    onToggleExpanded = { expanded = !expanded },
                    onCollapse = { expanded = false },
                    onToggleLiveSession = { liveToggled = true },
                    onLaunchCameraX = { cameraLaunched = true },
                    onCaptureScreen = { screenCaptured = true },
                    onCloneToStudio = { clonedToStudio = true },
                    onOpenApp = { appOpened = true },
                    onCloseHud = { hudClosed = true }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hud_orb_button").assertIsDisplayed()
        composeRule.onNodeWithTag("hud_action_menu").assertDoesNotExist()

        // Tap "A" orb to unfurl direct-action pills
        composeRule.onNodeWithTag("hud_orb_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hud_action_menu").assertIsDisplayed()
        composeRule.onNodeWithTag("hud_live_mode_toggle").assertIsDisplayed().performClick()
        assertTrue(liveToggled)

        composeRule.onNodeWithTag("hud_camerax_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(cameraLaunched)
        composeRule.onNodeWithTag("hud_action_menu").assertDoesNotExist()

        // Re-open and test Screen Reading, Clone to Studio, Open App, and Close HUD
        composeRule.onNodeWithTag("hud_orb_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hud_screen_button").assertIsDisplayed().performClick()
        assertTrue(screenCaptured)

        composeRule.onNodeWithTag("hud_orb_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hud_clone_studio_button").assertIsDisplayed().performClick()
        assertTrue(clonedToStudio)

        composeRule.onNodeWithTag("hud_orb_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hud_open_app_button").assertIsDisplayed().performClick()
        assertTrue(appOpened)

        composeRule.onNodeWithTag("hud_orb_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hud_close_button").assertIsDisplayed().performClick()
        assertTrue(hudClosed)
    }

    @Test
    fun proactiveBannerDismissButtonInvokesCallback() {
        var dismissedCount = 0
        composeRule.setContent {
            AthensTheme {
                ProactiveAlertBanner(
                    alertText = "แบตเตอรี่ลดลงเหลือ 18% ครับนายท่าน",
                    revision = 1L,
                    onDismiss = { dismissedCount++ }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hud_proactive_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("hud_proactive_dismiss_button").performClick()
        composeRule.waitForIdle()

        assertEquals(1, dismissedCount)
    }

    @Test
    fun proactiveBannerAutoDismissesAfterNineSecondsAndResetsOnRevisionIncrement() {
        var alertText by mutableStateOf<String?>("แบตเตอรี่ลดลงเหลือ 15%")
        var revision by mutableLongStateOf(1L)
        var dismissCount = 0

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            AthensTheme {
                ProactiveAlertBanner(
                    alertText = alertText,
                    revision = revision,
                    onDismiss = {
                        dismissCount++
                        alertText = null
                    }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(6_000L)
        composeRule.waitForIdle()
        assertEquals(0, dismissCount)

        // New alert with incremented revision restarts the 9-second auto-dismiss window.
        revision = 2L
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(4_000L)
        composeRule.waitForIdle()
        assertEquals(0, dismissCount)

        composeRule.mainClock.advanceTimeBy(5_100L)
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
    }

    @Test
    fun proactiveFallbackNotificationPostsWhenServiceInactiveAndSuppressesWhenActive() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNotificationManager = Shadows.shadowOf(notificationManager)
        notificationManager.cancelAll()

        AthensAmbientService.isServiceActive = true
        assertFalse(
            ProactiveNotificationHelper.postFallbackNotificationIfServiceInactive(
                context = app,
                key = "battery-low",
                message = "Should be handled by active HUD service"
            )
        )
        assertEquals(0, shadowNotificationManager.allNotifications.size)

        AthensAmbientService.isServiceActive = false
        assertTrue(
            ProactiveNotificationHelper.postFallbackNotificationIfServiceInactive(
                context = app,
                key = "battery-low",
                message = "แบตเตอรี่เหลือ 15% กรุณาเสียบสายชาร์จครับนายท่าน"
            )
        )
        val posted = shadowNotificationManager.allNotifications
        assertEquals(1, posted.size)
        assertEquals(ProactiveNotificationHelper.CHANNEL_ID, posted.single().channelId)
    }
}
