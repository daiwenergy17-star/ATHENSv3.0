package com.example.core.media

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class YouTubeDataSource(
    private val apiKeyStore: YouTubeApiKeyStore,
    private val connectionFactory: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }
) {
    suspend fun searchTracks(query: String, maxResults: Int = 10): Result<List<TrackInfo>> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(query.isNotBlank()) { "Search query cannot be blank" }
                val key = apiKeyStore.read()?.takeIf { it.isNotBlank() }
                    ?: error("YouTube Data API key is not configured")
                val url = URL(
                    "https://www.googleapis.com/youtube/v3/search?part=snippet&type=video" +
                        "&videoCategoryId=10&maxResults=${maxResults.coerceIn(1, 25)}" +
                        "&q=${URLEncoder.encode(query.trim(), "UTF-8")}&key=${URLEncoder.encode(key, "UTF-8")}"
                )
                val json = request(url)
                val items = json.optJSONArray("items")
                buildList {
                    if (items != null) for (i in 0 until items.length()) {
                        val item = items.optJSONObject(i) ?: continue
                        val id = item.optJSONObject("id")?.optString("videoId").orEmpty()
                        val snippet = item.optJSONObject("snippet") ?: continue
                        if (id.isBlank()) continue
                        val thumbnails = snippet.optJSONObject("thumbnails")
                        val thumbnail = thumbnails?.optJSONObject("high")?.optString("url")
                            ?: thumbnails?.optJSONObject("default")?.optString("url")
                        add(
                            TrackInfo(
                                title = snippet.optString("title", "Unknown title"),
                                artist = snippet.optString("channelTitle", "Unknown artist"),
                                thumbnailUrl = thumbnail,
                                videoId = id,
                                canonicalUrl = "https://music.youtube.com/watch?v=$id"
                            )
                        )
                    }
                }
            }
        }

    suspend fun searchPlaylists(query: String, maxResults: Int = 10): Result<List<PlaylistInfo>> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(query.isNotBlank()) { "Search query cannot be blank" }
                val key = apiKeyStore.read()?.takeIf { it.isNotBlank() }
                    ?: error("YouTube Data API key is not configured")
                val url = URL(
                    "https://www.googleapis.com/youtube/v3/search?part=snippet&type=playlist" +
                        "&maxResults=${maxResults.coerceIn(1, 25)}" +
                        "&q=${URLEncoder.encode(query.trim(), "UTF-8")}&key=${URLEncoder.encode(key, "UTF-8")}"
                )
                val items = request(url).optJSONArray("items")
                buildList {
                    if (items != null) for (i in 0 until items.length()) {
                        val item = items.optJSONObject(i) ?: continue
                        val id = item.optJSONObject("id")?.optString("playlistId").orEmpty()
                        val snippet = item.optJSONObject("snippet") ?: continue
                        if (id.isBlank()) continue
                        add(
                            PlaylistInfo(
                                playlistId = id,
                                title = snippet.optString("title", "Untitled playlist"),
                                owner = snippet.optString("channelTitle").takeIf { it.isNotBlank() },
                                itemCount = null
                            )
                        )
                    }
                }
            }
        }

    suspend fun getPlaylist(playlistId: String): Result<PlaylistInfo> = withContext(Dispatchers.IO) {
        runCatching {
            require(playlistId.matches(Regex("[A-Za-z0-9_-]{10,}"))) { "Invalid playlist ID" }
            val key = apiKeyStore.read()?.takeIf { it.isNotBlank() }
                ?: error("YouTube Data API key is not configured")
            val url = URL(
                "https://www.googleapis.com/youtube/v3/playlists?part=snippet,contentDetails" +
                    "&id=${URLEncoder.encode(playlistId, "UTF-8")}&key=${URLEncoder.encode(key, "UTF-8")}"
            )
            val items = request(url).optJSONArray("items")
            val item = items?.optJSONObject(0) ?: error("Playlist not found")
            val snippet = item.optJSONObject("snippet") ?: JSONObject()
            val details = item.optJSONObject("contentDetails") ?: JSONObject()
            PlaylistInfo(
                playlistId = playlistId,
                title = snippet.optString("title", "Untitled playlist"),
                owner = snippet.optString("channelTitle").takeIf { it.isNotBlank() },
                itemCount = details.optInt("itemCount").takeIf { details.has("itemCount") }
            )
        }
    }

    private fun request(url: URL): JSONObject {
        val connection = connectionFactory(url)
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.setRequestProperty("Accept", "application/json")
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                val message = runCatching {
                    JSONObject(body).optJSONObject("error")?.optString("message")
                }.getOrNull()
                error(message?.takeIf { it.isNotBlank() } ?: "YouTube API request failed (HTTP $status)")
            }
            return JSONObject(body)
        } finally {
            connection.disconnect()
        }
    }
}
