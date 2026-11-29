package com.example.core.media

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.media.session.PlaybackState as AndroidPlaybackState
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import kotlinx.coroutines.flow.StateFlow

class MediaPipelineManager(
    context: Context,
    private val dataSource: YouTubeDataSource,
    private val launcher: YouTubeMusicLauncher,
    private val auditLogDao: AuditLogDao
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var speechFocusRequest: AudioFocusRequest? = null
    val playback: StateFlow<PlaybackState> = MediaSessionMonitorService.playback

    suspend fun search(query: String): Result<List<TrackInfo>> =
        audit("youtube_search", query) { dataSource.searchTracks(query) }

    suspend fun playlist(playlistId: String): Result<PlaylistInfo> =
        audit("youtube_playlist_metadata", playlistId) { dataSource.getPlaylist(playlistId) }

    suspend fun searchPlaylists(query: String): Result<List<PlaylistInfo>> =
        audit("youtube_playlist_search", query) { dataSource.searchPlaylists(query) }

    suspend fun openSearch(query: String): Boolean {
        val opened = launcher.openSearch(query)
        record("media_open_search", query, opened)
        return opened
    }

    suspend fun play(track: TrackInfo): Boolean {
        val opened = launcher.openTrack(track)
        record("media_open_track", track.videoId, opened)
        return opened
    }

    suspend fun openPlaylist(playlistId: String): Boolean {
        val opened = launcher.openPlaylist(playlistId)
        record("media_open_playlist", playlistId, opened)
        return opened
    }

    suspend fun pause(): Boolean = transport("media_pause", AndroidPlaybackState.ACTION_PAUSE)
    suspend fun resume(): Boolean = transport("media_resume", AndroidPlaybackState.ACTION_PLAY)
    suspend fun next(): Boolean = transport("media_next", AndroidPlaybackState.ACTION_SKIP_TO_NEXT)
    suspend fun previous(): Boolean = transport("media_previous", AndroidPlaybackState.ACTION_SKIP_TO_PREVIOUS)

    fun requestSpeechMayDuckFocus(): Boolean {
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attributes)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener { }
                .build()
            speechFocusRequest = request
            audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                null,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
            ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
    }

    fun abandonSpeechFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            speechFocusRequest?.let(audioManager::abandonAudioFocusRequest)
            speechFocusRequest = null
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(null)
        }
    }

    private suspend fun transport(action: String, command: Long): Boolean {
        val success = MediaSessionMonitorService.sendTransportAction(command)
        record(action, "", success)
        return success
    }

    private suspend fun <T> audit(
        action: String,
        input: String,
        block: suspend () -> Result<T>
    ): Result<T> {
        val started = System.nanoTime()
        val result = runCatching { block().getOrThrow() }
        record(action, input, result.isSuccess, (System.nanoTime() - started) / 1_000_000L)
        return result
    }

    private suspend fun record(action: String, input: String, success: Boolean, duration: Long = 0L) {
        runCatching {
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "MEDIA",
                    actionName = action,
                    inputPayload = input.take(500),
                    outputPayload = if (success) "success" else "failure",
                    success = success,
                    durationMs = duration.coerceAtLeast(0L)
                )
            )
        }
    }
}
