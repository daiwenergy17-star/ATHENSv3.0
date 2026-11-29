package com.example

import com.example.core.ai.GeminiRestClient
import com.example.core.ai.Sha256Verifier
import com.example.core.tools.MathExpressionEvaluator
import com.example.data.local.RoutingPolicy
import com.example.data.local.SovereignSettings
import com.example.ui.components.MarkdownSanitizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class AthensCoreUnitTest {

    @Test
    fun `math expression evaluator handles arithmetic and functions`() {
        assertEquals(14.0, MathExpressionEvaluator.evaluate("2 + 3 * 4"), 0.0001)
        assertEquals(20.0, MathExpressionEvaluator.evaluate("(2 + 3) * 4"), 0.0001)
        assertEquals(12.0, MathExpressionEvaluator.evaluate("sqrt(144)"), 0.0001)
        assertEquals(8.0, MathExpressionEvaluator.evaluate("2 ^ 3"), 0.0001)
    }

    @Test
    fun `sha256 verifier computes and compares hex digests accurately`() {
        val sample = "ATHENS_SOVEREIGN_CORE".toByteArray()
        val digest = Sha256Verifier.computeHex(ByteArrayInputStream(sample))
        assertEquals(64, digest.length)
        assertTrue(Sha256Verifier.matches(digest, digest.uppercase()))
        assertTrue(Sha256Verifier.matches(digest, ""))
        assertFalse(Sha256Verifier.matches(digest, "0".repeat(64)))
    }

    @Test
    fun `sovereign settings ignores placeholder gemini key`() {
        val placeholderSettings = SovereignSettings(
            routingPolicy = RoutingPolicy.AUTO,
            customGeminiApiKey = ""
        )
        assertEquals("gemini-3.5-flash-lite", placeholderSettings.geminiModelId)
        // Unless injected via .env, MY_GEMINI_API_KEY placeholder should not count as valid key
        if (BuildConfig.GEMINI_API_KEY == "MY_GEMINI_API_KEY" || BuildConfig.GEMINI_API_KEY.isBlank()) {
            assertFalse(placeholderSettings.hasValidGeminiKey)
        }
        val customSettings = placeholderSettings.copy(customGeminiApiKey = "AIzaSyTestKey123")
        assertTrue(customSettings.hasValidGeminiKey)
        assertEquals("AIzaSyTestKey123", customSettings.resolveEffectiveApiKey())
    }

    @Test
    fun `markdown sanitizer strips formatting and code blocks for HUD and TTS`() {
        val raw = """
            ### สถานะระบบ
            * **Battery**: `85%` _พร้อมใช้งาน_ *ด่วน*
            ```kotlin
            val x = 42
            ```
        """.trimIndent()

        val hudDisplay = MarkdownSanitizer.stripForDisplay(raw)
        assertFalse(hudDisplay.contains("**"))
        assertFalse(hudDisplay.contains("*"))
        assertFalse(hudDisplay.contains("#"))
        assertFalse(hudDisplay.contains("`"))
        assertTrue(hudDisplay.contains("• Battery: 85% พร้อมใช้งาน ด่วน"))
        assertFalse(hudDisplay.contains("kotlin"))
        assertFalse(hudDisplay.contains("val x"))

        val spoken = MarkdownSanitizer.stripForSpeech(raw)
        assertFalse(spoken.contains("**"))
        assertFalse(spoken.contains("*"))
        assertFalse(spoken.contains("```"))
        assertFalse(spoken.contains("`"))
        assertFalse(spoken.contains("###"))
        assertTrue(spoken.contains("สถานะระบบ"))
        assertTrue(spoken.contains("Battery: 85%"))
        assertFalse(spoken.contains("|"))
    }

    @Test
    fun `gemini rest client locks gemini-3_5-flash-lite, raises maxOutputTokens, and keeps 503 retries`() {
        assertEquals("gemini-3.5-flash-lite", GeminiRestClient.DEFAULT_MODEL_ID)
        assertEquals(65536, GeminiRestClient.MAX_OUTPUT_TOKENS)
        assertEquals(2, GeminiRestClient.RETRY_503_DELAYS_MS.size)
        assertTrue(GeminiRestClient.RETRY_503_DELAYS_MS.all { it in 1000L..2500L })
    }
}
