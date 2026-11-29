package com.example.core.media

import androidx.test.core.app.ApplicationProvider
import android.app.Application
import org.junit.Assert.assertFalse
import org.junit.Test

class YouTubeMusicLauncherTest {
    private val launcher = YouTubeMusicLauncher(
        ApplicationProvider.getApplicationContext<Application>()
    )

    @Test
    fun rejectsMalformedVideoIds() {
        val track = TrackInfo(
            title = "Invalid",
            artist = "Test",
            thumbnailUrl = null,
            videoId = "not-a-video-id",
            canonicalUrl = "https://example.com"
        )
        assertFalse(launcher.openTrack(track))
    }

    @Test
    fun rejectsMalformedPlaylistIds() {
        assertFalse(launcher.openPlaylist("bad"))
    }
}
