package com.example.core.ai

import com.example.core.tools.ToolExecutionEvent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class UniversalCloudRestClientTest {
    private lateinit var server: MockWebServer
    private val baseUrl: String get() = server.url("/v1").toString().trimEnd('/')
    private val toolSchemas = Json.parseToJsonElement(
        """[{"functionDeclarations":[{"name":"demo_tool","description":"Test tool","parameters":{"type":"OBJECT","properties":{"value":{"type":"STRING"}}}}]}]"""
    ).jsonArray

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun openAiModelsAreFilteredAndAuthorizationKeyIsTrimmed() = runBlocking {
        server.enqueue(jsonResponse("""{"data":[{"id":"chat-model"},{"id":"text-embedding-3-large"},{"id":"whisper-large"},{"id":"vision-chat"}]}"""))
        val client = UniversalCloudRestClient()
        val models = client.fetchAvailableChatModels(
            CloudProviderPreset.CUSTOM_OPENAI,
            baseUrl,
            "  secret-key  "
        )
        assertEquals(listOf("chat-model", "vision-chat"), models)
        val request = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("GET", request.method)
        assertEquals("Bearer secret-key", request.getHeader("Authorization"))
        assertEquals("/v1/models", request.path)
    }

    @Test
    fun anthropicModelsUseMessagesAuthenticationHeaders() = runBlocking {
        server.enqueue(jsonResponse("""{"data":[{"id":"claude-chat"},{"id":"claude-embed"}]}"""))
        val models = UniversalCloudRestClient().fetchAvailableChatModels(
            CloudProviderPreset.ANTHROPIC,
            baseUrl,
            "anthropic-secret"
        )
        assertEquals(listOf("claude-chat"), models)
        val request = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("anthropic-secret", request.getHeader("x-api-key"))
        assertEquals("2023-06-01", request.getHeader("anthropic-version"))
    }

    @Test
    fun openAiToolCallsRunAcrossMultipleRoundsAndMalformedArgumentsAreSafe() = runBlocking {
        server.enqueue(jsonResponse(
            """{"choices":[{"message":{"role":"assistant","content":"","tool_calls":[{"id":"call-1","type":"function","function":{"name":"demo_tool","arguments":"{\"value\":\"one\"}"}}]}}]}"""
        ))
        server.enqueue(jsonResponse(
            """{"choices":[{"message":{"role":"assistant","content":"","tool_calls":[{"id":"call-2","type":"function","function":{"name":"demo_tool","arguments":"not-json"}}]}}]}"""
        ))
        server.enqueue(jsonResponse("""{"choices":[{"message":{"role":"assistant","content":"complete"}}]}"""))
        val seenArguments = mutableListOf<String>()
        val client = UniversalCloudRestClient(
            toolExecutor = { name, args ->
                assertEquals("demo_tool", name)
                seenArguments += args.toString()
                toolEvent(name, args.toString())
            },
            toolDeclarations = toolSchemas
        )
        val result = client.chat(
            CloudChatRequest(
                provider = CloudProviderPreset.CUSTOM_OPENAI,
                model = "  test-model ",
                baseUrl = baseUrl,
                messages = listOf(CloudChatMessage("user", "run tools"))
            )
        )
        assertEquals("complete", result.text)
        assertEquals(2, result.toolRounds)
        assertEquals(2, seenArguments.size)
        assertTrue(seenArguments[1] == "{}")
        val first = server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()
        val second = server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()
        val third = server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()
        assertTrue(first.contains("\"tools\""))
        assertTrue(second.contains("\"tool_call_id\":\"call-1\""))
        assertTrue(third.contains("\"tool_call_id\":\"call-2\""))
    }

    @Test
    fun anthropicToolUseIsPairedWithUserToolResultAndMaxTokensIsAlwaysPresent() = runBlocking {
        server.enqueue(jsonResponse(
            """{"content":[{"type":"text","text":"working"},{"type":"tool_use","id":"tool-1","name":"demo_tool","input":{"value":"x"}}]}"""
        ))
        server.enqueue(jsonResponse("""{"content":[{"type":"thinking","thinking":"private reasoning"},{"type":"text","text":"done"}]}"""))
        val client = UniversalCloudRestClient(
            toolExecutor = { name, args -> toolEvent(name, args.toString()) },
            toolDeclarations = toolSchemas
        )
        val result = client.chat(
            CloudChatRequest(
                provider = CloudProviderPreset.ANTHROPIC,
                model = "claude-test",
                baseUrl = baseUrl,
                apiKey = "anthropic-key",
                systemPrompt = "system instruction",
                messages = listOf(CloudChatMessage("user", "execute")),
                maxTokens = 2048
            )
        )
        assertEquals("done", result.text)
        assertEquals("private reasoning", result.reasoning)
        val first = Json.parseToJsonElement(server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject
        assertEquals(2048, first["max_tokens"]!!.jsonPrimitive.content.toInt())
        assertEquals("system instruction", first["system"]!!.jsonPrimitive.content)
        val second = Json.parseToJsonElement(server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject
        val messages = second["messages"]!!.jsonArray
        assertEquals("assistant", messages[1].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("user", messages[2].jsonObject["role"]!!.jsonPrimitive.content)
        assertTrue(messages[2].toString().contains("\"tool_result\""))
    }

    @Test
    fun openAiRetriesHttp400OnceWithoutTools() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"tools unsupported"}"""))
        server.enqueue(jsonResponse("""{"choices":[{"message":{"role":"assistant","content":"fallback response"}}]}"""))
        val client = UniversalCloudRestClient(
            toolExecutor = { name, args -> toolEvent(name, args.toString()) },
            toolDeclarations = toolSchemas
        )
        val result = client.chat(
            CloudChatRequest(
                provider = CloudProviderPreset.CUSTOM_OPENAI,
                model = "test-model",
                baseUrl = baseUrl,
                messages = listOf(CloudChatMessage("user", "hello"))
            )
        )
        assertEquals("fallback response", result.text)
        val withTools = server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()
        val withoutTools = server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()
        assertTrue(withTools.contains("\"tools\""))
        assertFalse(withoutTools.contains("\"tools\""))
    }

    @Test
    fun openAiVisionAndReasoningContentArePreservedWithoutThinkMarkup() = runBlocking {
        server.enqueue(jsonResponse(
            """{"choices":[{"message":{"role":"assistant","content":"<think>internal analysis</think>answer","reasoning_content":"step reasoning"}}]}"""
        ))
        val result = UniversalCloudRestClient().chat(
            CloudChatRequest(
                provider = CloudProviderPreset.CUSTOM_OPENAI,
                model = "vision-model",
                baseUrl = baseUrl,
                messages = listOf(
                    CloudChatMessage("user", "describe", listOf(CloudImageAttachment("aGVsbG8=", "image/png")))
                )
            )
        )
        assertEquals("answer", result.text)
        assertTrue(result.reasoning.contains("step reasoning"))
        assertTrue(result.reasoning.contains("internal analysis"))
        val request = server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()
        assertTrue(request.contains("data:image/png;base64,aGVsbG8="))
    }

    @Test
    fun anthropicVisionUsesBase64ImageSource() = runBlocking {
        server.enqueue(jsonResponse("""{"content":[{"type":"text","text":"seen"}]}"""))
        UniversalCloudRestClient().chat(
            CloudChatRequest(
                provider = CloudProviderPreset.ANTHROPIC,
                model = "claude-test",
                baseUrl = baseUrl,
                messages = listOf(CloudChatMessage("user", "inspect", listOf(CloudImageAttachment("aGVsbG8=", "image/jpeg"))))
            )
        )
        val request = server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()
        assertTrue(request.contains("\"type\":\"base64\""))
        assertTrue(request.contains("\"data\":\"aGVsbG8=\""))
    }

    @Test
    fun rateLimitFallsBackToFastModel() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":"rate limited"}"""))
        server.enqueue(jsonResponse("""{"choices":[{"message":{"role":"assistant","content":"fallback ok"}}]}"""))
        val result = UniversalCloudRestClient().chat(
            CloudChatRequest(
                provider = CloudProviderPreset.CUSTOM_OPENAI,
                model = "primary-model",
                fallbackModel = "fast-model",
                baseUrl = baseUrl,
                messages = listOf(CloudChatMessage("user", "hello"))
            )
        )
        assertEquals("fallback ok", result.text)
        assertTrue(server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8().contains("\"model\":\"primary-model\""))
        assertTrue(server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8().contains("\"model\":\"fast-model\""))
    }

    @Test
    fun gatewayTimeoutFallsBackToFastModel() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(504).setBody("""{"error":"gateway timeout"}"""))
        server.enqueue(jsonResponse("""{"choices":[{"message":{"role":"assistant","content":"recovered"}}]}"""))
        val result = UniversalCloudRestClient().chat(
            CloudChatRequest(
                provider = CloudProviderPreset.CUSTOM_OPENAI,
                model = "primary-model",
                fallbackModel = "fast-model",
                baseUrl = baseUrl,
                messages = listOf(CloudChatMessage("user", "hello"))
            )
        )
        assertEquals("recovered", result.text)
    }

    @Test
    fun goneStatusIsSurfacedForCrossProviderFailover() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(410).setBody("""{"error":"model retired"}"""))
        val error = runCatching {
            UniversalCloudRestClient().chat(
                CloudChatRequest(
                    provider = CloudProviderPreset.CUSTOM_OPENAI,
                    model = "retired-model",
                    baseUrl = baseUrl,
                    messages = listOf(CloudChatMessage("user", "hello"))
                )
            )
        }.exceptionOrNull()
        assertTrue(error is CloudHttpException)
        assertEquals(410, (error as CloudHttpException).statusCode)
    }

    @Test
    fun anthropicRetriesHttp400WithoutToolsAndKeepsRequiredMaxTokens() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"tool schema unsupported"}"""))
        server.enqueue(jsonResponse("""{"content":[{"type":"text","text":"retried"}]}"""))
        val client = UniversalCloudRestClient(
            toolExecutor = { name, args -> toolEvent(name, args.toString()) },
            toolDeclarations = toolSchemas
        )
        val result = client.chat(
            CloudChatRequest(
                provider = CloudProviderPreset.ANTHROPIC,
                model = "claude-test",
                baseUrl = baseUrl,
                messages = listOf(CloudChatMessage("user", "hello"))
            )
        )
        assertEquals("retried", result.text)
        val first = Json.parseToJsonElement(server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject
        val second = Json.parseToJsonElement(server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject
        assertTrue(first.containsKey("tools"))
        assertFalse(second.containsKey("tools"))
        assertTrue(second.containsKey("max_tokens"))
    }

    @Test
    fun serviceUnavailableFallsBackToFastModel() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":"unavailable"}"""))
        server.enqueue(jsonResponse("""{"choices":[{"message":{"role":"assistant","content":"service recovered"}}]}"""))
        val result = UniversalCloudRestClient().chat(
            CloudChatRequest(
                provider = CloudProviderPreset.CUSTOM_OPENAI,
                model = "primary-model",
                fallbackModel = "fast-model",
                baseUrl = baseUrl,
                messages = listOf(CloudChatMessage("user", "hello"))
            )
        )
        assertEquals("service recovered", result.text)
    }

    private fun jsonResponse(body: String) =
        MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body)

    private fun toolEvent(name: String, arguments: String) = ToolExecutionEvent(
        toolName = name,
        argumentsJson = arguments,
        resultJson = """{"success":true}""",
        success = true,
        durationMs = 1L
    )
}
