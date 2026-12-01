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

class GeminiLiveWebSocketClientTest {

    @Test
    fun setupFrameIsSentOnOpenAndAudioWaitsForSetupComplete() = runTest {
        val factory = FakeSocketFactory()
        val playback = FakeAudioPlayback()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val client = newClient(factory, playback, dispatcher)

        client.connect()
        factory.open()

        assertEquals(1, factory.socket.sentMessages.size)
        val setup = factory.socket.sentMessages.single()
        assertTrue(setup.contains("\"setup\""))
        assertTrue(setup.contains("models/gemini-3.8-live"))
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
    }

    @Test
    fun serverAudioInlineDataIsDecodedAndForwardedToPlayback() = runTest {
        val factory = FakeSocketFactory()
        val playback = FakeAudioPlayback()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val client = newClient(factory, playback, dispatcher)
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
    }

    @Test
    fun interruptedServerContentFlushesPlaybackAndUpdatesState() = runTest {
        val factory = FakeSocketFactory()
        val playback = FakeAudioPlayback()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val client = newClient(factory, playback, dispatcher)
        client.connect()
        factory.open()
        factory.listener.onMessage(factory.socket, """{"setupComplete":{}}""")

        factory.listener.onMessage(
            factory.socket,
            """{"serverContent":{"interrupted":true}}"""
        )

        assertEquals(1, playback.interruptCount)
        assertEquals(GeminiLiveConnectionStatus.Interrupted, client.state.value.status)
    }

    private fun newClient(
        factory: FakeSocketFactory,
        playback: FakeAudioPlayback,
        dispatcher: CoroutineDispatcher
    ) = GeminiLiveWebSocketClient(
        apiKey = "test-api-key",
        audioPlayback = playback,
        socketFactory = factory,
        coroutineDispatcher = dispatcher
    )

    private class FakeSocketFactory : GeminiLiveSocketFactory {
        lateinit var listener: WebSocketListener
        val socket = FakeWebSocket()

        override fun newWebSocket(
            request: Request,
            listener: WebSocketListener
        ): WebSocket {
            this.listener = listener
            socket.request = request
            return socket
        }

        fun open() {
            val response = Response.Builder()
                .request(socket.request!!)
                .protocol(Protocol.HTTP_1_1)
                .code(101)
                .message("Switching Protocols")
                .build()
            listener.onOpen(socket, response)
        }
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
