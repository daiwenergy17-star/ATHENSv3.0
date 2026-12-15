package com.example.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.AthensApplication
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.semantics.SemanticsProperties
import com.example.core.ai.CloudProviderPreset
import com.example.core.ai.CloudRoutingPriority
import com.example.core.evolution.EvolutionSuiteState
import com.example.core.voice.VoiceCortexState
import com.example.data.local.SovereignSettings
import com.example.ui.screens.PureSettingsScreen
import com.example.ui.screens.SettingsPalette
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
class UniversalCloudHubSettingsUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @After
    fun tearDown() {
        try {
            runBlocking {
                withTimeout(5_000) {
                    (ApplicationProvider.getApplicationContext<Context>() as? AthensApplication)
                        ?.shutdownForTests()
                }
            }
        } finally {
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun allTwelveProviderPresetsAreSelectable() {
        var selected = CloudProviderPreset.NVIDIA_NIM
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme {
                    PureSettingsScreen(
                        settings = SovereignSettings(), voiceState = VoiceCortexState(),
                        isShizukuConnected = false, memoryCount = 0, evolutionState = EvolutionSuiteState(),
                        onBack = {}, onToggleSovereignOverride = {}, onRequestShizukuPermission = {},
                        onToggleHandsFreeBargeIn = {}, onToggleAmbientLoop = {}, onToggleProactiveWorker = {},
                        onSelectActiveProvider = { selected = it }
                    )
                }
            }
        }
        CloudProviderPreset.entries.forEach { provider ->
            composeRule.onNodeWithTag("cloud_provider_${provider.name}").performScrollTo().assertIsDisplayed().performClick()
            assertEquals(provider, selected)
        }
    }

    @Test
    fun routingPriorityAndSecondaryFailoverCanBeChanged() {
        var priority = CloudRoutingPriority.GEMINI_FIRST
        var secondary: CloudProviderPreset? = null
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme {
                    PureSettingsScreen(
                        settings = SovereignSettings(), voiceState = VoiceCortexState(),
                        isShizukuConnected = false, memoryCount = 0, evolutionState = EvolutionSuiteState(),
                        onBack = {}, onToggleSovereignOverride = {}, onRequestShizukuPermission = {},
                        onToggleHandsFreeBargeIn = {}, onToggleAmbientLoop = {}, onToggleProactiveWorker = {},
                        onSelectCloudRoutingPriority = { priority = it },
                        onSelectSecondaryFailoverProvider = { secondary = it }
                    )
                }
            }
        }
        composeRule.onNodeWithTag("cloud_priority_UNIVERSAL_HUB_FIRST").performScrollTo().performClick()
        composeRule.onNodeWithTag("cloud_secondary_GROQ").performScrollTo().performClick()
        assertEquals(CloudRoutingPriority.UNIVERSAL_HUB_FIRST, priority)
        assertEquals(CloudProviderPreset.GROQ, secondary)
    }

    @Test
    fun savingKeyClearsTransientInputAndUiStateOnlyExposesAvailability() {
        var savedProvider: CloudProviderPreset? = null
        var savedKey = ""
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme {
                    PureSettingsScreen(
                        settings = SovereignSettings(), voiceState = VoiceCortexState(),
                        isShizukuConnected = false, memoryCount = 0, evolutionState = EvolutionSuiteState(),
                        onBack = {}, onToggleSovereignOverride = {}, onRequestShizukuPermission = {},
                        onToggleHandsFreeBargeIn = {}, onToggleAmbientLoop = {}, onToggleProactiveWorker = {},
                        onSaveProviderApiKey = { provider, key -> savedProvider = provider; savedKey = key }
                    )
                }
            }
        }
        composeRule.onNodeWithTag("cloud_provider_key_input").performScrollTo().performTextInput("  test-secret  ")
        composeRule.onNodeWithTag("cloud_provider_key_save").performScrollTo().performClick()
        val clearedInput = composeRule.onNodeWithTag("cloud_provider_key_input").fetchSemanticsNode().config[SemanticsProperties.EditableText]
        assertTrue(clearedInput.text.isEmpty())
        assertEquals("test-secret", savedKey)
        assertEquals(CloudProviderPreset.NVIDIA_NIM, savedProvider)
        assertTrue(SovereignSettings().providerApiKeyAvailability.values.none { it })
    }

    @Test
    fun syncAndModelSelectionCallbacksWorkAndPaletteIsRestricted() {
        var synced: CloudProviderPreset? = null
        var primary = ""
        var fallback = ""
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme {
                    PureSettingsScreen(
                        settings = SovereignSettings(), voiceState = VoiceCortexState(),
                        isShizukuConnected = false, memoryCount = 0, evolutionState = EvolutionSuiteState(),
                        onBack = {}, onToggleSovereignOverride = {}, onRequestShizukuPermission = {},
                        onToggleHandsFreeBargeIn = {}, onToggleAmbientLoop = {}, onToggleProactiveWorker = {},
                        onSelectPrimaryModel = { primary = it }, onSelectFastFallbackModel = { fallback = it },
                        onSyncProviderModels = { synced = it }
                    )
                }
            }
        }
        composeRule.onNodeWithTag("cloud_primary_model_input").performScrollTo().performTextInput("model-primary")
        composeRule.onNodeWithTag("cloud_primary_model_save").performScrollTo().performClick()
        composeRule.onNodeWithTag("cloud_fallback_model_input").performScrollTo().performTextInput("model-fast")
        composeRule.onNodeWithTag("cloud_fallback_model_save").performScrollTo().performClick()
        composeRule.onNodeWithTag("cloud_sync_models").performScrollTo().performClick()
        assertEquals("model-primary", primary)
        assertEquals("model-fast", fallback)
        assertEquals(CloudProviderPreset.NVIDIA_NIM, synced)
        val allowed = setOf(
            androidx.compose.ui.graphics.Color(0xFF000000),
            androidx.compose.ui.graphics.Color(0xFF0F0E0D),
            androidx.compose.ui.graphics.Color(0xFFEDE0CE),
            androidx.compose.ui.graphics.Color(0xFF8C7E6D),
            androidx.compose.ui.graphics.Color(0xFFE6C687),
            androidx.compose.ui.graphics.Color(0xFFD8B992)
        )
        assertTrue(SettingsPalette.all { it in allowed })
    }
}
