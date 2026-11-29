package com.example.core.media

data class TrackInfo(
    val title: String,
    val artist: String,
    val thumbnailUrl: String?,
    val videoId: String,
    val canonicalUrl: String
)

data class PlaylistInfo(
    val playlistId: String,
    val title: String,
    val owner: String?,
    val itemCount: Int?
)

enum class MediaPlaybackStatus { NONE, PLAYING, PAUSED, BUFFERING, STOPPED, UNKNOWN }

data class PlaybackState(
    val status: MediaPlaybackStatus = MediaPlaybackStatus.NONE,
    val currentTrack: TrackInfo? = null,
    val positionMs: Long? = null,
    val durationMs: Long? = null
)

enum class MediaCommand {
    SEARCH, PLAY, PAUSE, RESUME, NEXT, PREVIOUS, GET_CURRENT_TRACK, OPEN_PLAYLIST
}

sealed interface MediaPipelineResult {
    data class Success(val message: String, val track: TrackInfo? = null) : MediaPipelineResult
    data class Failure(val reason: String) : MediaPipelineResult
}
