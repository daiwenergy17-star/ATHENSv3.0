package com.example.ui.components

import org.junit.Assert.assertTrue
import org.junit.Test

class TtsPronunciationTest {
    @Test
    fun stripForSpeech_readsTechTermsInThai() {
        val spoken = MarkdownSanitizer.stripForSpeech("viral tool swarm Shizuku")
        assertTrue(spoken.contains("ไวรัล"))
        assertTrue(spoken.contains("ทูล"))
        assertTrue(spoken.contains("สวอร์ม"))
        assertTrue(spoken.contains("ชิซูกุ"))
    }

    @Test
    fun stripForSpeech_keepsExistingMarkdownAndAthensBehavior() {
        val spoken = MarkdownSanitizer.stripForSpeech("**bold** ATHENS")
        assertTrue(spoken.contains("bold"))
        assertTrue(spoken.contains("เอเธนส์"))
        assertTrue(!spoken.contains("**"))
    }
}
