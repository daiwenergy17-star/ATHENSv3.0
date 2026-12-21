package com.example.core.voice

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class GeminiLiveWebSocketClientTest {

    @Test
    fun staleSocketCallbacksAfterReconnectDoNotDisconnectOrClearActiveSocket() = runTest {
        val factory = FakeSocketFactory()
        val playback = FakeAudioPlayback()
        val client = newClient(factory, playback, StandardTestDispatcher(testScheduler))
        try {
            client.connect()
            val old = factory.connections.single()
            old.second.onOpen(old.first, switchingProtocols(old.first))
            old.second.onMessage(old.first, """{"setupComplete":{}}""")
            assertTrue(client.state.value.isSetupComplete)

            client.disconnect()
            client.connect()
            val active = factory.connections.last()
            assertEquals(2, factory.connections.size)
            active.second.onOpen(active.first, switchingProtocols(active.first))
            active.second.onMessage(active.first, """{"setupComplete":{}}""")
            assertEquals(GeminiLiveConnectionStatus.Idle, client.state.value.status)
            assertTrue(client.state.value.isSetupComplete)

            val interruptsBeforeStaleCallbacks = playback.interruptCount
            old.second.onClosed(old.first, 1000, "late close")
            old.second.onFailure(old.first, IllegalStateException("late failure"), null)
            assertEquals(GeminiLiveConnectionStatus.Idle, client.state.value.status)
            assertTrue(client.state.value.isSetupComplete)
            assertEquals(interruptsBeforeStaleCallbacks, playback.interruptCount)
            assertTrue(client.sendAudioChunk(byteArrayOf(4, 5, 6)))
            assertTrue(active.first.sentMessages.last().contains("\"realtimeInput\""))
        } finally {
            client.release()
            advanceUntilIdle()
        }
    }

    @Test
    fun setupFrameIsSentOnOpenAndAudioWaitsForSetupComplete() = runTest {
        val factory = FakeSocketFactory()
        val playback = FakeAudioPlayback()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val client = newClient(factory, playback, dispatcher)

        try {
            client.connect()
            factory.open()

            assertEquals(1, factory.socket.sentMessages.size)
            val setup = factory.socket.sentMessages.single()
            assertTrue(setup.contains("\"setup\""))
            assertTrue(setup.contains("models/gemini-2.0-flash-live-001"))
            assertTrue(setup.contains("\"responseModalities\":[\"AUDIO\"]"))
            assertTrue(setup.contains("\"voiceName\":\"Fenrir\""))
            assertFalse(client.sendAudioChunk(byteArrayOf(1, 2, 3)))

            factory.listener.onMessage(factory.socket, """{"setupComplete":{}}""")

            assertTrue(client.state.value.isSetupComplete)
            assertEquals(GeminiLiveConnectionStatus.Idle, client.state.value.status)
            assertTrue(client.sendAudioChunk(byteArrayOf(1, 2, 3)))
            val audioFrame = factory.socket.sentMessages.last()
            assertTrue(audioFrame.contains("\"realtimeInput\""))
            assertTrue(audioFrame.contains("audio/pcm;rate=16000"))
        } finally {
            client.release()
            advanceUntilIdle()
        }
    }

    @Test
    fun serverAudioInlineDataIsDecodedAndForwardedToPlayback() = runTest {
        val factory = FakeSocketFactory()
        val playback = FakeAudioPlayback()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val client = newClient(factory, playback, dispatcher)
        try {
            client.connect()
            factory.open()
            factory.listener.onMessage(factory.socket, """{"setupComplete":{}}""")

            val pcm = byteArrayOf(0, 1, 2, 3, 4, 5)
            val encoded = Base64.getEncoder().encodeToString(pcm)
            val response = """
                {
                  "serverContent": {
                    "modelTurn": {
                      "parts": [
                        {
                          "inlineData": {
                            "mimeType": "audio/pcm;rate=24000",
                            "data": "$encoded"
                          }
                        }
                      ]
                    }
                  }
                }
            """.trimIndent()

            factory.listener.onMessage(factory.socket, response)

            advanceUntilIdle()

            assertTrue(pcm.contentEquals(playback.lastPcm))
            assertEquals(GeminiLiveConnectionStatus.Speaking, client.state.value.status)
        } finally {
            client.release()
            advanceUntilIdle()
        }
    }

    @Test
    fun interruptedServerContentFlushesPlaybackAndUpdatesState() = runTest {
        val factory = FakeSocketFactory()
        val playback = FakeAudioPlayback()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val client = newClient(factory, playback, dispatcher)
        try {
            client.connect()
            factory.open()
            factory.listener.onMessage(factory.socket, """{"setupComplete":{}}""")

            factory.listener.onMessage(
                factory.socket,
                """{"serverContent":{"interrupted":true}}"""
            )

            assertEquals(1, playback.interruptCount)
            assertEquals(GeminiLiveConnectionStatus.Interrupted, client.state.value.status)
        } finally {
            client.release()
            advanceUntilIdle()
        }
    }

    @Test
    fun setupFrameIncludesToolsDeclarationsAndCustomSystemInstruction() = runTest {
        val factory = FakeSocketFactory()
        val playback = FakeAudioPlayback()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val declarations = kotlinx.serialization.json.buildJsonArray {
            add(
                kotlinx.serialization.json.buildJsonObject {
                    put(
                        "functionDeclarations",
                        kotlinx.serialization.json.buildJsonArray {
                            add(
                                kotlinx.serialization.json.buildJsonObject {
                                    put("name", kotlinx.serialization.json.JsonPrimitive("get_device_telemetry"))
                                    put("description", kotlinx.serialization.json.JsonPrimitive("Read device telemetry"))
                                }
                            )
                        }
                    )
                }
            )
        }
        val client = newClient(
            factory = factory,
            playback = playback,
            dispatcher = dispatcher,
            model = "gemini-2.5-flash-native-audio-preview-12-2025",
            systemInstruction = "Custom memory block: Server IP 100.64.0.12",
            toolDeclarations = declarations
        )

        try {
            client.connect()
            factory.open()

            val setup = factory.socket.sentMessages.single()
            assertTrue(setup.contains("models/gemini-2.5-flash-native-audio-preview-12-2025"))
            assertTrue(setup.contains("Server IP 100.64.0.12"))
            assertTrue(setup.contains("\"tools\""))
            assertTrue(setup.contains("get_device_telemetry"))
        } finally {
            client.release()
            advanceUntilIdle()
        }
    }

    @Test
    fun toolCallBatchExecutesToolAndSendsMatchingToolResponse() = runTest {
        val factory = FakeSocketFactory()
        val playback = FakeAudioPlayback()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val invoked = mutableListOf<Pair<String, String>>()
        val client = newClient(
            factory = factory,
            playback = playback,
            dispatcher = dispatcher,
            onExecuteTool = { name, args ->
                invoked += name to args.toString()
                com.example.core.tools.ToolExecutionEvent(
                    toolName = name,
                    argumentsJson = args.toString(),
                    resultJson = """{"batteryPct":88,"charging":true}""",
                    success = true,
                    durationMs = 4L
                )
            }
        )

        try {
            client.connect()
            factory.open()
            factory.listener.onMessage(factory.socket, """{"setupComplete":{}}""")

            factory.listener.onMessage(
                factory.socket,
                """{"toolCall":{"functionCalls":[{"id":"call-42","name":"get_device_telemetry","args":{"verbose":true}}]}}"""
            )

            advanceUntilIdle()

            assertEquals(1, invoked.size)
            assertEquals("get_device_telemetry", invoked.first().first)
            val sentToolResponse = factory.socket.sentMessages.last()
            assertTrue(sentToolResponse.contains("\"toolResponse\""))
            assertTrue(sentToolResponse.contains("\"id\":\"call-42\""))
            assertTrue(sentToolResponse.contains("\"name\":\"get_device_telemetry\""))
            assertTrue(sentToolResponse.contains("\"batteryPct\":88"))
            assertEquals(null, client.state.value.activeToolName)
        } finally {
            client.release()
            advanceUntilIdle()
        }
    }

    @Test
    fun toolCallCancellationClearsActiveToolAndSuppressesDelayedResponse() = runTest {
        val factory = FakeSocketFactory()
        val playback = FakeAudioPlayback()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val client = newClient(
            factory = factory,
            playback = playback,
            dispatcher = dispatcher,
            onExecuteTool = { name, args ->
                gate.await()
                com.example.core.tools.ToolExecutionEvent(
                    toolName = name,
                    argumentsJson = args.toString(),
                    resultJson = """{"ok":true}""",
                    success = true,
                    durationMs = 1L
                )
            }
        )

        try {
            client.connect()
            factory.open()
            factory.listener.onMessage(factory.socket, """{"setupComplete":{}}""")
            val initialSentCount = factory.socket.sentMessages.size

            factory.listener.onMessage(
                factory.socket,
                """{"toolCall":{"functionCalls":[{"id":"call-cancel","name":"slow_tool","args":{}}]}}"""
            )
            dispatcher.scheduler.runCurrent()
            assertEquals("slow_tool", client.state.value.activeToolName)

            factory.listener.onMessage(
                factory.socket,
                """{"toolCallCancellation":{"ids":["call-cancel"]}}"""
            )
            assertEquals(null, client.state.value.activeToolName)
            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(initialSentCount, factory.socket.sentMessages.size)
        } finally {
            client.release()
            advanceUntilIdle()
        }
    }

    private fun newClient(
        factory: FakeSocketFactory,
        playback: FakeAudioPlayback,
        dispatcher: CoroutineDispatcher,
        model: String = GeminiLiveWebSocketClient.DEFAULT_MODEL,
        systemInstruction: String = GeminiLiveWebSocketClient.DEFAULT_SYSTEM_INSTRUCTION,
        toolDeclarations: kotlinx.serialization.json.JsonArray? = null,
        onExecuteTool: (suspend (String, kotlinx.serialization.json.JsonObject) -> com.example.core.tools.ToolExecutionEvent)? = null
    ) = GeminiLiveWebSocketClient(
        apiKey = "test-api-key",
        audioPlayback = playback,
        model = model,
        systemInstruction = systemInstruction,
        socketFactory = factory,
        coroutineDispatcher = dispatcher,
        toolDeclarations = toolDeclarations,
        onExecuteTool = onExecuteTool
    )

    private class FakeSocketFactory : GeminiLiveSocketFactory {
        val connections = mutableListOf<Pair<FakeWebSocket, WebSocketListener>>()
        val listener: WebSocketListener get() = connections.last().second
        val socket: FakeWebSocket get() = connections.last().first

        override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
            val socket = FakeWebSocket()
            socket.request = request
            connections += socket to listener
            return socket
        }

        fun open() {
            val (socket, listener) = connections.last()
            listener.onOpen(socket, switchingProtocols(socket))
        }
    }

    private companion object {
        fun switchingProtocols(socket: FakeWebSocket): Response =
            Response.Builder()
                .request(socket.request!!)
                .protocol(Protocol.HTTP_1_1)
                .code(101)
                .message("Switching Protocols")
                .build()
    }

    private class FakeWebSocket : WebSocket {
        var request: Request? = null
        val sentMessages = mutableListOf<String>()

        override fun request(): Request = requireNotNull(request)
        override fun queueSize(): Long = 0L
        override fun send(text: String): Boolean {
            sentMessages += text
            return true
        }
        override fun send(bytes: ByteString): Boolean = true
        override fun close(code: Int, reason: String?): Boolean = true
        override fun cancel() = Unit
    }

    private class FakeAudioPlayback : LiveAudioPlayback {
        @Volatile
        var lastPcm: ByteArray? = null
        @Volatile
        var interruptCount = 0

        override suspend fun play(pcm16Mono24k: ByteArray) {
            lastPcm = pcm16Mono24k
        }

        override fun interrupt() {
            interruptCount += 1
        }

        override fun release() = Unit
    }
}
