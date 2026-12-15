package com.example.core.ai

import com.example.data.local.SovereignSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class UniversalCloudRouterFailoverTest {
    @Test fun universalHubFirst_ordersActiveSecondaryGeminiLiteRt() {
        val settings = SovereignSettings(
            cloudRoutingPriority = CloudRoutingPriority.UNIVERSAL_HUB_FIRST,
            activeProvider = CloudProviderPreset.NVIDIA_NIM,
            secondaryFailoverProvider = CloudProviderPreset.OPENROUTER,
            customGeminiApiKey = "gemini-test-key",
            providerApiKeyAvailability = mapOf("NVIDIA_NIM" to true, "OPENROUTER" to true)
        )
        assertEquals(listOf("NVIDIA_NIM", "OPENROUTER", "GEMINI", "LITERT"), cloudFailoverOrder(settings))
    }

    @Test fun geminiFirst_ordersGeminiBeforeReadyHubProviders() {
        val settings = SovereignSettings(
            cloudRoutingPriority = CloudRoutingPriority.GEMINI_FIRST,
            activeProvider = CloudProviderPreset.NVIDIA_NIM,
            secondaryFailoverProvider = CloudProviderPreset.OPENROUTER,
            customGeminiApiKey = "gemini-test-key",
            providerApiKeyAvailability = mapOf("NVIDIA_NIM" to true)
        )
        assertEquals(listOf("GEMINI", "NVIDIA_NIM", "LITERT"), cloudFailoverOrder(settings))
    }

    @Test fun customProviderRequiresValidBaseUrlButNoKey() {
        val settings = SovereignSettings(
            cloudRoutingPriority = CloudRoutingPriority.UNIVERSAL_HUB_FIRST,
            activeProvider = CloudProviderPreset.CUSTOM_OPENAI,
            customCloudBaseUrl = "https://localhost:8080/v1"
        )
        assertEquals(listOf("CUSTOM_OPENAI", "LITERT"), cloudFailoverOrder(settings))
    }

    @Test fun cancellationStopsBeforeSecondaryProvider() = runBlocking {
        val attempts = mutableListOf<String>()
        try {
            executeFailoverSequence(listOf("active", "secondary", "GEMINI", "LITERT")) { value ->
                attempts += value
                throw CancellationException("cancel")
            }
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            assertEquals(listOf("active"), attempts)
        }
    }

    @Test fun ordinaryFailuresContinueThroughLiteRt() = runBlocking {
        val attempts = mutableListOf<String>()
        val output = executeFailoverSequence(listOf("active", "secondary", "GEMINI", "LITERT")) { value ->
            attempts += value
            if (value != "LITERT") throw IllegalStateException("unavailable")
            "local output"
        }
        assertEquals("local output", output)
        assertEquals(listOf("active", "secondary", "GEMINI", "LITERT"), attempts)
    }
}
