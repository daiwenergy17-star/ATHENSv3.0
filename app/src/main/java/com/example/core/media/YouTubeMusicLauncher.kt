package com.example.core.media

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri

class YouTubeMusicLauncher(private val context: Context) {
    fun openTrack(track: TrackInfo): Boolean {
        if (!isValidVideoId(track.videoId)) return false
        return openValidated("https://music.youtube.com/watch?v=${track.videoId}")
    }

    fun openPlaylist(playlistId: String): Boolean {
        if (!isValidPlaylistId(playlistId)) return false
        return openValidated("https://music.youtube.com/playlist?list=$playlistId")
    }

    fun openSearch(query: String): Boolean {
        if (query.isBlank()) return false
        val encoded = java.net.URLEncoder.encode(query.trim(), Charsets.UTF_8.name())
        return openValidated("https://music.youtube.com/search?q=$encoded")
    }

    private fun openValidated(raw: String): Boolean {
        val uri = Uri.parse(raw)
        if (uri.scheme != "https" || uri.host != "music.youtube.com") return false
        val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            val fallback = Intent(
                Intent.ACTION_VIEW,
                Uri.parse(raw.replace("music.youtube.com", "www.youtube.com"))
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(fallback) }.isSuccess
        } catch (_: SecurityException) {
            false
        }
    }

    companion object {
        private val VIDEO_ID_PATTERN = Regex("[A-Za-z0-9_-]{11}")
        private val PLAYLIST_ID_PATTERN = Regex("[A-Za-z0-9_-]{10,}")

        internal fun isValidVideoId(videoId: String): Boolean =
            VIDEO_ID_PATTERN.matches(videoId)

        internal fun isValidPlaylistId(playlistId: String): Boolean =
            PLAYLIST_ID_PATTERN.matches(playlistId)
    }
}
