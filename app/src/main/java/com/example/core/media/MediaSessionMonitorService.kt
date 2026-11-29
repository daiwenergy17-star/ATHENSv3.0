package com.example.core.media

import android.content.ComponentName
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState as AndroidPlaybackState
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class MediaSessionMonitorService : NotificationListenerService() {
    private val controllers = mutableMapOf<MediaController, MediaController.Callback>()

    override fun onListenerConnected() {
        super.onListenerConnected()
        refreshSessions()
    }

    override fun onListenerDisconnected() {
        clearControllers()
        activeController = null
        _sharedPlayback.value = PlaybackState()
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) = refreshSessions()
    override fun onNotificationRemoved(sbn: StatusBarNotification?) = refreshSessions()

    private fun refreshSessions() {
        val manager = getSystemService(MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return
        val active = runCatching {
            manager.getActiveSessions(ComponentName(this, MediaSessionMonitorService::class.java))
        }.getOrElse {
            activeController = null
            _sharedPlayback.value = PlaybackState()
            return
        }
        val activeSet = active.toSet()
        controllers.keys.filter { it !in activeSet }.forEach { controller ->
            controllers.remove(controller)?.let(controller::unregisterCallback)
        }
        active.forEach { controller ->
            if (!controllers.containsKey(controller)) {
                val callback = object : MediaController.Callback() {
                    override fun onPlaybackStateChanged(state: AndroidPlaybackState?) = publish(controller)
                    override fun onMetadataChanged(metadata: android.media.MediaMetadata?) = publish(controller)
                }
                controllers[controller] = callback
                controller.registerCallback(callback)
            }
        }
        publish(active.firstOrNull())
    }

    private fun publish(controller: MediaController?) {
        activeController = controller
        if (controller == null) {
            _sharedPlayback.value = PlaybackState()
            return
        }
        val metadata = controller.metadata
        val state = controller.playbackState
        val videoId = metadata?.getString("android.media.metadata.MEDIA_ID")
        val track = metadata?.let {
            TrackInfo(
                title = it.getString("android.media.metadata.TITLE").orEmpty(),
                artist = it.getString("android.media.metadata.ARTIST").orEmpty(),
                thumbnailUrl = null,
                videoId = videoId.orEmpty(),
                canonicalUrl = videoId?.takeIf { id -> id.matches(Regex("[A-Za-z0-9_-]{11}")) }
                    ?.let { id -> "https://music.youtube.com/watch?v=$id" }.orEmpty()
            )
        }
        val status = when (state?.state) {
            AndroidPlaybackState.STATE_PLAYING -> MediaPlaybackStatus.PLAYING
            AndroidPlaybackState.STATE_PAUSED -> MediaPlaybackStatus.PAUSED
            AndroidPlaybackState.STATE_BUFFERING -> MediaPlaybackStatus.BUFFERING
            AndroidPlaybackState.STATE_STOPPED -> MediaPlaybackStatus.STOPPED
            else -> MediaPlaybackStatus.UNKNOWN
        }
        val position = state?.position?.takeIf { it >= 0L }
        val duration = metadata?.getLong("android.media.metadata.DURATION")?.takeIf { it >= 0L }
        _sharedPlayback.value = PlaybackState(status, track, position, duration)
    }

    private fun clearControllers() {
        controllers.forEach { (controller, callback) -> controller.unregisterCallback(callback) }
        controllers.clear()
    }

    override fun onDestroy() {
        clearControllers()
        if (activeController?.sessionToken == null) activeController = null
        super.onDestroy()
    }

    companion object {
        private val _sharedPlayback = MutableStateFlow(PlaybackState())
        @Volatile private var activeController: MediaController? = null
        val playback: StateFlow<PlaybackState> = _sharedPlayback.asStateFlow()

        fun sendTransportAction(action: Long): Boolean {
            val controller = activeController ?: return false
            return runCatching {
                when (action) {
                    AndroidPlaybackState.ACTION_PLAY -> controller.transportControls.play()
                    AndroidPlaybackState.ACTION_PAUSE -> controller.transportControls.pause()
                    AndroidPlaybackState.ACTION_SKIP_TO_NEXT -> controller.transportControls.skipToNext()
                    AndroidPlaybackState.ACTION_SKIP_TO_PREVIOUS -> controller.transportControls.skipToPrevious()
                    else -> return false
                }
                true
            }.getOrDefault(false)
        }
    }
}
