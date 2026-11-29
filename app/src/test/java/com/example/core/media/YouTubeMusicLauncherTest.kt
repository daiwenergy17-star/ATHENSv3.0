package com.example.core.media

import org.junit.Assert.assertFalse
import org.junit.Test

class YouTubeMusicLauncherTest {
    @Test
    fun rejectsMalformedVideoIds() {
        assertFalse(YouTubeMusicLauncher.isValidVideoId("not-a-video-id"))
        assertFalse(YouTubeMusicLauncher.isValidVideoId("short"))
        assertFalse(YouTubeMusicLauncher.isValidVideoId("invalid/id!!"))
    }

    @Test
    fun rejectsMalformedPlaylistIds() {
        assertFalse(YouTubeMusicLauncher.isValidPlaylistId("bad"))
        assertFalse(YouTubeMusicLauncher.isValidPlaylistId("contains spaces"))
        assertFalse(YouTubeMusicLauncher.isValidPlaylistId("invalid/id"))
    }

    @Test
    fun acceptsWellFormedYouTubeIds() {
        org.junit.Assert.assertTrue(
            YouTubeMusicLauncher.isValidVideoId("dQw4w9WgXcQ")
        )
        org.junit.Assert.assertTrue(
            YouTubeMusicLauncher.isValidPlaylistId("PL1234567890")
        )
    }
}
