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

        val spoken = MarkdownSanitizer.stripForSpeech(raw)
        assertFalse(spoken.contains("**"))
        assertFalse(spoken.contains("*"))
        assertFalse(spoken.contains("```"))
        assertFalse(spoken.contains("`"))
        assertFalse(spoken.contains("###"))
        assertTrue(spoken.contains("สถานะระบบ"))
        assertTrue(spoken.contains("Battery: 85%"))
    }

    @Test
    fun `gemini rest client locks gemini-3_5-flash-lite, raises maxOutputTokens, and keeps 503 retries`() {
        assertEquals("gemini-3.5-flash-lite", GeminiRestClient.DEFAULT_MODEL_ID)
        assertTrue(GeminiRestClient.MAX_OUTPUT_TOKENS >= 8192)
        assertEquals(2, GeminiRestClient.RETRY_503_DELAYS_MS.size)
        assertTrue(GeminiRestClient.RETRY_503_DELAYS_MS.all { it in 1000L..2500L })
    }

    @Test
    fun `notification filter rejects sensitive OTPs, passwords, self, and ongoing events`() {
        val otpCandidate = com.example.core.memory.NotificationCandidate(
            packageName = "com.bank.app",
            appLabel = "Bank",
            title = "ยืนยันรายการ",
            text = "รหัส OTP ของคุณคือ 482910 กรุณาใช้ภายใน 5 นาที"
        )
        val otpDecision = com.example.core.memory.NotificationFilter.evaluate(otpCandidate, "com.example")
        assertTrue(otpDecision is com.example.core.memory.NotificationFilterDecision.Reject)
        assertTrue((otpDecision as com.example.core.memory.NotificationFilterDecision.Reject).isSensitive)

        val ongoingCandidate = com.example.core.memory.NotificationCandidate(
            packageName = "com.spotify.music",
            appLabel = "Spotify",
            title = "Playing Track",
            text = "Artist",
            flags = android.app.Notification.FLAG_ONGOING_EVENT
        )
        assertTrue(
            com.example.core.memory.NotificationFilter.evaluate(ongoingCandidate, "com.example")
                is com.example.core.memory.NotificationFilterDecision.Reject
        )

        val validCandidate = com.example.core.memory.NotificationCandidate(
            packageName = "jp.naver.line.android",
            appLabel = "LINE",
            title = "คุณสมชาย",
            text = "พรุ่งนี้ประชุมสรุปโปรเจกต์เวลา 10:00 น. ครับ",
            category = android.app.Notification.CATEGORY_MESSAGE
        )
        val accepted = com.example.core.memory.NotificationFilter.evaluate(validCandidate, "com.example")
        assertTrue(accepted is com.example.core.memory.NotificationFilterDecision.Accept)
        val acceptObj = accepted as com.example.core.memory.NotificationFilterDecision.Accept
        assertEquals(3, acceptObj.importance)
        assertTrue(acceptObj.tags.contains("schedule"))
        assertEquals(32, acceptObj.contentHash.length)
    }

    @Test
    fun `compact memory context block obeys strict character cap`() {
        val entries = (1..10).map { idx ->
            com.example.data.local.MemoryEntryEntity(
                id = idx.toLong(),
                title = "Event $idx",
                content = "Long detailed reminder payload number $idx ".repeat(4),
                sourceType = "NOTIFICATION",
                sourceAppLabel = "Calendar"
            )
        }
        val block = com.example.core.memory.TotalRecallMemoryManager.formatCompactContextBlock(entries, maxChars = 420)
        assertTrue(block.startsWith("[CROSS-CONTEXT RECALL]"))
        assertTrue(block.length <= 420)

        val crossBlock = com.example.core.memory.TotalRecallMemoryManager.formatCrossContextBlock(
            entries = entries,
            activeVisualSummary = "Android Studio showing Kotlin coroutine code",
            pendingVisualSource = "CAMERA",
            maxChars = 480
        )
        assertTrue(crossBlock.contains("[LIVE SENSORY]"))
        assertTrue(crossBlock.contains("[LAST VISUAL]"))
        assertTrue(crossBlock.length <= 480)
    }

    @Test
    fun `voice cortex resolves deterministic locale without flip-flopping`() {
        val thLocale = com.example.core.voice.VoiceCortexCoordinator.resolvePreferredLocale("th-TH")
        assertEquals("th", thLocale.language)

        val gbLocale = com.example.core.voice.VoiceCortexCoordinator.resolvePreferredLocale("en-GB")
        assertEquals("en", gbLocale.language)
        assertEquals("GB", gbLocale.country)
    }

    @Test
    fun `youtube music launcher builds native, search, and playlist URIs`() {
        assertEquals(
            "vnd.youtube.music://",
            com.example.core.media.YouTubeMusicLauncher.buildTargetUriString("", isPlaylist = false)
        )
        assertEquals(
            "https://music.youtube.com/search?q=Nujabes",
            com.example.core.media.YouTubeMusicLauncher.buildTargetUriString("Nujabes", isPlaylist = false)
        )
        assertEquals(
            "https://music.youtube.com/search?q=Coding+playlist",
            com.example.core.media.YouTubeMusicLauncher.buildTargetUriString("Coding", isPlaylist = true)
        )
    }

    @Test
    fun `amms formats large litertlm and bin file sizes cleanly`() {
        assertEquals("0 B", com.example.core.ai.AmmsModelManager.formatBytes(0L))
        assertEquals("512 KB", com.example.core.ai.AmmsModelManager.formatBytes(512L * 1024L))
        assertEquals("512.0 MB", com.example.core.ai.AmmsModelManager.formatBytes(512L * 1024L * 1024L))
        val qwenApproxBytes = (2.71 * 1024 * 1024 * 1024).toLong()
        assertEquals("2.71 GB", com.example.core.ai.AmmsModelManager.formatBytes(qwenApproxBytes))
    }

    @Test(timeout = 30_000)
    fun `protocol engine matches natural thai and english protocol commands and round-trips steps`() {
        val protocols = listOf(
            com.example.data.local.ProtocolEntity(
                id = "morning_briefing",
                name = "Morning Briefing",
                aliases = "morning,สรุปเช้า,เช็กยามเช้า",
                stepsJson = com.example.core.protocol.ProtocolJsonCodec.encodeSteps(
                    listOf(
                        com.example.core.protocol.ProtocolStep(type = com.example.core.protocol.ProtocolActionType.TELEMETRY),
                        com.example.core.protocol.ProtocolStep(type = com.example.core.protocol.ProtocolActionType.SPEAK_SUMMARY)
                    )
                )
            )
        )
        assertEquals(
            "morning_briefing",
            com.example.core.protocol.ProtocolEngine.matchProtocol(protocols, "ATHENS, เริ่มโปรโตคอล สรุปเช้า")?.id
        )
        assertEquals(
            "morning_briefing",
            com.example.core.protocol.ProtocolEngine.matchProtocol(protocols, "Morning Briefing")?.id
        )
        val decoded = com.example.core.protocol.ProtocolJsonCodec.decodeSteps(protocols.first().stepsJson)
        assertEquals(2, decoded.size)
        assertEquals(com.example.core.protocol.ProtocolActionType.TELEMETRY, decoded[0].type)
    }

    @Test(timeout = 30_000)
    fun `http webhook bridge resolves relative paths and parses json headers safely`() {
        assertEquals(
            "http://192.168.1.10:8123/api/services/light/turn_on",
            com.example.core.bridge.HttpWebhookBridge.resolveTargetUrl(
                rawUrl = "api/services/light/turn_on",
                defaultBaseUrl = "http://192.168.1.10:8123/"
            )
        )
        assertEquals(
            "https://example.com/hook",
            com.example.core.bridge.HttpWebhookBridge.resolveTargetUrl(
                rawUrl = "https://example.com/hook",
                defaultBaseUrl = "http://192.168.1.10:8123"
            )
        )
        val headers = com.example.core.bridge.HttpWebhookBridge.parseHeadersJson("""{"X-Key":"abc","Accept":"application/json"}""")
        assertEquals("abc", headers["X-Key"])
        assertEquals("application/json", headers["Accept"])
        assertTrue(com.example.core.bridge.HttpWebhookBridge.parseHeadersJson("invalid-json").isEmpty())
    }
}
