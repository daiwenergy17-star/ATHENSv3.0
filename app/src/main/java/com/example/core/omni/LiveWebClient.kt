package com.example.core.omni

import com.example.core.network.AthensBoundedDns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** SSRF guard: only public http/https URLs are allowed for live web fetches. */
object LiveWebPolicy {
    fun isAllowedPublicUrl(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return false
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false
        val host = (uri.host ?: return false).lowercase().trim('[', ']')
        if (host.isEmpty()) return false
        if (host == "localhost" || host.endsWith(".local")) return false
        if (host.contains(':')) {
            if (host == "::1" || host == "0:0:0:0:0:0:0:1" ||
                host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe80")
            ) return false
        }
        val octets = host.split(".")
        if (octets.size == 4) {
            val nums = octets.map { it.toIntOrNull() ?: -1 }
            if (nums.all { it in 0..255 }) {
                val a = nums[0]
                val b = nums[1]
                if (a == 127 || a == 10 || a == 0) return false
                if (a == 169 && b == 254) return false
                if (a == 192 && b == 168) return false
                if (a == 172 && b in 16..31) return false
            }
        }
        return true
    }
}

internal fun extractVisibleTextFromHtml(html: String): String {
    var text = html
    text = Regex("(?is)<script[^>]*>.*?</script>").replace(text, " ")
    text = Regex("(?is)<style[^>]*>.*?</style>").replace(text, " ")
    text = Regex("(?s)<!--.*?-->").replace(text, " ")
    text = Regex("(?i)<[^>]+>").replace(text, " ")
    text = text
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
    return text.replace(Regex("\\s+"), " ").trim()
}

object LiveWebClient {
    private const val USER_AGENT = "Mozilla/5.0 (Linux; Android) ATHENS"

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(AthensBoundedDns)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    suspend fun searchWebLive(query: String, limit: Int = 5): String = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext """{"success":false,"error":"query is required"}"""
        val safeLimit = limit.coerceIn(1, 10)
        val ddg = runCatching { searchDuckDuckGoLite(q, safeLimit) }.getOrDefault(emptyList())
        val results = if (ddg.isNotEmpty()) ddg else runCatching { searchWikipedia(q, safeLimit) }.getOrDefault(emptyList())
        buildJsonObject {
            put("success", results.isNotEmpty())
            put("query", q)
            put("engine", if (ddg.isNotEmpty()) "duckduckgo-lite" else "wikipedia")
            putJsonArray("results") {
                results.forEach { (title, url, snippet) ->
                    add(buildJsonObject {
                        put("title", title)
                        put("url", url)
                        put("snippet", snippet)
                    })
                }
            }
            if (results.isEmpty()) put("error", "No live results found")
        }.toString()
    }

    suspend fun fetchWebpageText(url: String, maxChars: Int = 4000): String = withContext(Dispatchers.IO) {
        val clean = url.trim()
        if (!LiveWebPolicy.isAllowedPublicUrl(clean)) {
            return@withContext """{"success":false,"error":"Blocked URL: only public http/https allowed"}"""
        }
        val cap = maxChars.coerceIn(200, 20_000)
        runCatching {
            val text = extractVisibleTextFromHtml(fetchHtml(clean))
            buildJsonObject {
                put("success", true)
                put("url", clean)
                put("content", text.take(cap))
                put("truncated", text.length > cap)
            }.toString()
        }.getOrElse { err ->
            buildJsonObject {
                put("success", false)
                put("url", clean)
                put("error", err.localizedMessage ?: "fetch failed")
            }.toString()
        }
    }

    private fun fetchHtml(url: String): String {
        val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).get().build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code}")
            return response.peekBody(400_000L).string()
        }
    }

    private fun searchDuckDuckGoLite(query: String, limit: Int): List<Triple<String, String, String>> {
        val url = "https://lite.duckduckgo.com/lite/?q=" + URLEncoder.encode(query, "UTF-8")
        val html = fetchHtml(url)
        val linkRegex = Regex("(?is)<a[^>]+href=\"(https?://[^\"]+)\"[^>]*>(.*?)</a>")
        val snippetRegex = Regex("(?is)class=['\"]result-snippet['\"][^>]*>(.*?)</td>")
        val snippets = snippetRegex.findAll(html).map { extractVisibleTextFromHtml(it.groupValues[1]) }.toList()
        val seen = mutableSetOf<String>()
        val results = mutableListOf<Triple<String, String, String>>()
        for (match in linkRegex.findAll(html)) {
            val link = match.groupValues[1]
            if (link.contains("duckduckgo.com/y.js") || link.contains("duckduckgo.com/?q")) continue
            if (!seen.add(link)) continue
            val title = extractVisibleTextFromHtml(match.groupValues[2]).take(160).ifBlank { link }
            val snippet = snippets.getOrElse(results.size) { "" }.take(240)
            results += Triple(title, link, snippet)
            if (results.size >= limit) break
        }
        return results
    }

    private fun searchWikipedia(query: String, limit: Int): List<Triple<String, String, String>> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        for (host in listOf("th.wikipedia.org", "en.wikipedia.org")) {
            val url = "https://$host/w/api.php?action=opensearch&search=$encoded&limit=$limit&format=json"
            val payload = runCatching { fetchHtml(url) }.getOrNull() ?: continue
            val arr = runCatching { Json.parseToJsonElement(payload).jsonArray }.getOrNull() ?: continue
            if (arr.size < 4) continue
            val titles = runCatching { arr[1].jsonArray.map { it.jsonPrimitive.content } }.getOrDefault(emptyList())
            val urls = runCatching { arr[3].jsonArray.map { it.jsonPrimitive.content } }.getOrDefault(emptyList())
            val results = titles.indices.map { i ->
                Triple(titles[i].take(160), urls.getOrElse(i) { "" }, titles[i].take(240))
            }
            if (results.isNotEmpty()) return results.take(limit)
        }
        return emptyList()
    }
}
