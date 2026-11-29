package com.example.core.media

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.example.core.memory.TotalRecallMemoryManager
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import java.net.URLEncoder

data class MediaLaunchResult(
    val launched: Boolean,
    val query: String,
    val isPlaylist: Boolean,
    val target: String,
    val uri: String,
    val confirmationMessage: String
)

object YouTubeMusicLauncher {
    const val YOUTUBE_MUSIC_PACKAGE = "com.google.android.apps.youtube.music"

    fun buildTargetUriString(query: String, isPlaylist: Boolean): String {
        val cleanQuery = query.trim()
        return when {
            cleanQuery.isEmpty() && !isPlaylist -> "vnd.youtube.music://"
            cleanQuery.isEmpty() -> "https://music.youtube.com"
            isPlaylist -> {
                val playlistQuery = if (cleanQuery.contains("playlist", ignoreCase = true)) {
                    cleanQuery
                } else {
                    "$cleanQuery playlist"
                }
                "https://music.youtube.com/search?q=" + URLEncoder.encode(playlistQuery, "UTF-8")
            }
            else -> "https://music.youtube.com/search?q=" + URLEncoder.encode(cleanQuery, "UTF-8")
        }
    }

    fun buildIntent(
        query: String,
        isPlaylist: Boolean,
        preferNativePackage: Boolean = true
    ): Intent {
        val targetUri = Uri.parse(buildTargetUriString(query, isPlaylist))

        return Intent(Intent.ACTION_VIEW, targetUri).apply {
            if (preferNativePackage) {
                setPackage(YOUTUBE_MUSIC_PACKAGE)
            }
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
    }

    fun launch(context: Context, query: String, isPlaylist: Boolean): MediaLaunchResult {
        val cleanQuery = query.trim()
        val nativeIntent = buildIntent(cleanQuery, isPlaylist, preferNativePackage = true)
        val fallbackIntent = buildIntent(cleanQuery, isPlaylist, preferNativePackage = false)
        val pm = context.packageManager

        val (launchedIntent, resolvedTarget) = if (pm.resolveActivity(nativeIntent, 0) != null) {
            context.startActivity(nativeIntent)
            nativeIntent to YOUTUBE_MUSIC_PACKAGE
        } else {
            try {
                context.startActivity(fallbackIntent)
                fallbackIntent to "ACTION_VIEW_FALLBACK"
            } catch (_: ActivityNotFoundException) {
                val webIntent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse(
                        if (cleanQuery.isBlank()) "https://music.youtube.com"
                        else "https://music.youtube.com/search?q=" + URLEncoder.encode(cleanQuery, "UTF-8")
                    )
                ).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                context.startActivity(webIntent)
                webIntent to "HTTPS_WEB_FALLBACK"
            }
        }

        val confirmation = if (cleanQuery.isBlank()) {
            "เปิดแอป YouTube Music เรียบร้อยแล้วครับนายท่าน"
        } else {
            "ส่งคำสั่งเปิด YouTube Music สำหรับ '$cleanQuery' (${if (isPlaylist) "Playlist" else "Music"}) เรียบร้อยแล้วครับนายท่าน"
        }

        return MediaLaunchResult(
            launched = true,
            query = cleanQuery,
            isPlaylist = isPlaylist,
            target = resolvedTarget,
            uri = launchedIntent.dataString.orEmpty(),
            confirmationMessage = confirmation
        )
    }
}

class MediaPipelineManager(
    private val context: Context,
    private val auditLogDao: AuditLogDao,
    private val memoryManager: TotalRecallMemoryManager? = null
) {
    suspend fun playYouTubeMusic(query: String, isPlaylist: Boolean): MediaLaunchResult {
        val result = YouTubeMusicLauncher.launch(context, query, isPlaylist)
        runCatching {
            auditLogDao.insertLog(
                AuditLogEntity(
                    category = "TOOL",
                    actionName = "media_pipeline_youtube_music",
                    inputPayload = "query='${result.query}', playlist=${result.isPlaylist}",
                    outputPayload = "${result.target} -> ${result.uri}".take(240),
                    success = result.launched,
                    durationMs = 1L
                )
            )
            if (result.query.isNotBlank()) {
                memoryManager?.saveManualOrSystemMemory(
                    title = "YouTube Music Playback",
                    content = "เปิดเพลง '${result.query}' (${if (result.isPlaylist) "Playlist" else "Track/Search"}) บน YouTube Music",
                    sourceType = "SYSTEM",
                    sourceAppLabel = "YouTube Music",
                    tags = "media,music,youtube_music",
                    importance = 1
                )
            }
        }
        return result
    }
}
