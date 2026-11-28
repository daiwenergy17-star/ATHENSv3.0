package com.example

import com.example.core.ai.Sha256Verifier
import com.example.core.tools.MathExpressionEvaluator
import com.example.data.local.RoutingPolicy
import com.example.data.local.SovereignSettings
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
        assertEquals("gemini-3.8-flash", placeholderSettings.geminiModelId)
        // Unless injected via .env, MY_GEMINI_API_KEY placeholder should not count as valid key
        if (BuildConfig.GEMINI_API_KEY == "MY_GEMINI_API_KEY" || BuildConfig.GEMINI_API_KEY.isBlank()) {
            assertFalse(placeholderSettings.hasValidGeminiKey)
        }
        val customSettings = placeholderSettings.copy(customGeminiApiKey = "AIzaSyTestKey123")
        assertTrue(customSettings.hasValidGeminiKey)
        assertEquals("AIzaSyTestKey123", customSettings.resolveEffectiveApiKey())
    }
}
