package com.example.core.ai

import com.example.core.tools.ToolExecutionEvent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class CompactCloudToolsAndSilentChatTest {
    private val coreNames = listOf(
        "get_device_telemetry", "get_current_datetime", "search_total_recall_memory", "save_memory_note",
        "search_web_live", "fetch_webpage_text", "execute_system_shell", "run_closed_loop_swarm",
        "read_screen_ui", "type_text_on_screen", "termux_api_action", "delegate_to_opencode"
    )

    private fun declaration(name: String, description: String): JsonObject = buildJsonObject {
        put("name", name)
        put("description", description)
        putJsonObject("parameters") {
            put("type", "OBJECT")
            putJsonObject("properties") {}
        }
    }

    private fun declarations(count: Int): List<JsonObject> {
        val list = mutableListOf<JsonObject>()
        coreNames.forEach { list += declaration(it, "core tool description " + "x".repeat(120)) }
        var i = 0
        while (list.size < count) {
            list += declaration("extra_tool_$i", "extra tool " + "y".repeat(120))
            i++
        }
        return list
    }

    private fun toolCount(body: String): Int = runCatching {
        Json.parseToJsonElement(body).jsonObject["tools"]?.jsonArray?.size ?: 0
    }.getOrDefault(0)

    private fun chatRequest(baseUrl: String): CloudChatRequest = CloudChatRequest(
        provider = CloudProviderPreset.GROQ,
        model = "test-model",
        messages = listOf(CloudChatMessage("user", "เช็คแบตเครื่องหน่อย")),
        baseUrl = baseUrl,
        apiKey = "test-key"
    )

    private fun newClient(decls: List<JsonObject>): UniversalCloudRestClient = UniversalCloudRestClient(
        toolRegistry = null,
        okHttpClient = OkHttpClient(),
        toolExecutor = { _, _ -> ToolExecutionEvent("get_device_telemetry", "{}", "{}", true, 1L) },
        toolDeclarations = geminiFromDeclarations(decls)
    )

    @Test
    fun selectCompactCloudTools_limitsToTwelveTruncatesDescriptionsAndBoostsQueryTools() {
        val input = declarations(25)
        val originalDescription = input.first()["description"]!!.jsonPrimitive.content
        val compact = selectCompactCloudTools(input, "เปิดเว็บค้นหาข่าว")
        assertTrue("expected <= 12 tools, got ${compact.size}", compact.size <= 12)
        val names = compact.map { it["name"]!!.jsonPrimitive.content }
        assertTrue(names.contains("search_web_live"))
        assertTrue(names.contains("get_device_telemetry"))
        assertTrue(compact.all { it["description"]!!.jsonPrimitive.content.length <= 100 })
        assertTrue("input declarations must not be mutated", input.first()["description"]!!.jsonPrimitive.content == originalDescription)
        assertTrue(originalDescription.length > 100)
    }

    @Test
    fun selectCompactCloudTools_smallCatalogReturnedUnchanged() {
        val input = declarations(14)
        val out = selectCompactCloudTools(input, "anything")
        assertEquals(14, out.size)
        assertTrue(out.first()["description"]!!.jsonPrimitive.content.length > 100)
    }

    @Test
    fun selectCoreOnlyTools_keepsFiveCoreToolsInOrder() {
        val core = selectCoreOnlyTools(declarations(25), 5)
        assertEquals(5, core.size)
        val names = core.map { it["name"]!!.jsonPrimitive.content }
        assertEquals(
            listOf(
                "get_device_telemetry", "get_current_datetime", "search_total_recall_memory",
                "save_memory_note", "search_web_live"
            ),
            names
        )
    }

    @Test
    fun buildToolSummaryFallback_isNonBlankThaiSummary() {
        val summary = buildToolSummaryFallback(
            listOf(ToolExecutionEvent("get_device_telemetry", "{}", "{\"batteryPercent\":80}", true, 12L))
        )
        assertTrue(summary.isNotBlank())
        assertTrue(summary.contains("get_device_telemetry"))
        assertTrue(summary.contains("สรุปผลจากเครื่องมือ"))
    }

    @Test
    fun chatOpenAi_retries413WithFiveCoreToolsThenSucceeds() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(413).setBody("""{"error":{"message":"Request too large: 9537 tokens > 7000 tokens per minute"}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":[{"message":{"role":"assistant","content":"ok"}}]}"""))
        server.start()
        try {
            val response = runBlocking { newClient(declarations(25)).chat(chatRequest(server.url("/v1").toString())) }
            assertEquals("ok", response.text)
            assertEquals(2, server.requestCount)
            val firstBody = server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8()
            val secondBody = server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8()
            assertTrue("initial body should be compacted to <=12 tools", toolCount(firstBody) in 1..12)
            assertTrue("413 retry body should drop to <=5 tools", toolCount(secondBody) in 1..5)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun chatOpenAi_second413RetriesWithoutTools() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(413).setBody("""{"error":{"message":"Request too large"}}"""))
        server.enqueue(MockResponse().setResponseCode(413).setBody("""{"error":{"message":"Request too large"}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":[{"message":{"role":"assistant","content":"still ok"}}]}"""))
        server.start()
        try {
            val response = runBlocking { newClient(declarations(25)).chat(chatRequest(server.url("/v1").toString())) }
            assertEquals("still ok", response.text)
            assertEquals(3, server.requestCount)
            server.takeRequest(1, TimeUnit.SECONDS)
            server.takeRequest(1, TimeUnit.SECONDS)
            val thirdBody = server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8()
            val thirdJson = Json.parseToJsonElement(thirdBody).jsonObject
            assertFalse("third request must omit tools", thirdJson.containsKey("tools"))
        } finally {
            server.shutdown()
        }
    }
}
