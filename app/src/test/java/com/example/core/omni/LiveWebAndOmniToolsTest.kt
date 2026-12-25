package com.example.core.omni

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveWebAndOmniToolsTest {
    @Test
    fun liveWebPolicy_allowsOnlyPublicHttpUrls() {
        assertTrue(LiveWebPolicy.isAllowedPublicUrl("https://example.com"))
        assertTrue(LiveWebPolicy.isAllowedPublicUrl("http://example.com/path?q=1"))
        assertTrue(LiveWebPolicy.isAllowedPublicUrl("http://172.32.5.4"))
        assertFalse(LiveWebPolicy.isAllowedPublicUrl("ftp://example.com"))
        assertFalse(LiveWebPolicy.isAllowedPublicUrl("http://localhost:8080"))
        assertFalse(LiveWebPolicy.isAllowedPublicUrl("http://127.0.0.1"))
        assertFalse(LiveWebPolicy.isAllowedPublicUrl("http://192.168.1.5"))
        assertFalse(LiveWebPolicy.isAllowedPublicUrl("http://10.0.0.1"))
        assertFalse(LiveWebPolicy.isAllowedPublicUrl("http://172.16.5.4"))
        assertFalse(LiveWebPolicy.isAllowedPublicUrl("http://169.254.1.1"))
        assertFalse(LiveWebPolicy.isAllowedPublicUrl("https://[::1]/"))
        assertFalse(LiveWebPolicy.isAllowedPublicUrl(""))
    }

    @Test
    fun buildTermuxApiCommand_mapsAllowlistedActionsAndEscapesArgs() {
        assertEquals("termux-battery-status", buildTermuxApiCommand("battery", ""))
        assertEquals("termux-torch on", buildTermuxApiCommand("torch", "on"))
        assertEquals("termux-torch off", buildTermuxApiCommand("torch", "off"))
        assertEquals("termux-vibrate -d 300", buildTermuxApiCommand("vibrate", ""))
        assertEquals("termux-clipboard-get", buildTermuxApiCommand("clipboard_get", ""))
        assertEquals("termux-clipboard-set 'a'\\''b'", buildTermuxApiCommand("clipboard_set", "a'b"))
        assertEquals("termux-tts-speak 'สวัสดี'", buildTermuxApiCommand("tts_speak", "สวัสดี"))
        assertEquals("termux-notification --title 'ATHENS' --content 'hi'", buildTermuxApiCommand("notification", "hi"))
        assertNull(buildTermuxApiCommand("rm -rf /", ""))
    }

    @Test
    fun extractVisibleTextFromHtml_stripsScriptsStylesTagsAndDecodesEntities() {
        val html = "<html><script>evil()</script><style>.x{}</style><!-- c --><p>Hello &amp; world</p></html>"
        val text = extractVisibleTextFromHtml(html)
        assertTrue(text.contains("Hello & world"))
        assertFalse(text.contains("evil()"))
        assertFalse(text.contains(".x{}"))
        assertFalse(text.contains("<p>"))
    }
}
