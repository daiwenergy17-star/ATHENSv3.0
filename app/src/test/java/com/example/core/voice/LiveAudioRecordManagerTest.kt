package com.example.core.voice

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class LiveAudioRecordManagerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun repeatedZeroByteReadsRemainCancellableAndAlwaysReleaseRecorder() = kotlinx.coroutines.runBlocking {
        val readCount = AtomicInteger(0)
        val cleanupCalled = AtomicBoolean(false)
        val collection = scope.launch {
            LiveAudioRecordManager().readChunks(
                chunkSizeBytes = 3_200,
                startRecording = {},
                readChunk = {
                    readCount.incrementAndGet()
                    0
                },
                cleanup = { cleanupCalled.set(true) }
            ).collect { }
        }
        try {
            withTimeout(5_000L) {
                while (readCount.get() < 2) delay(1L)
            }
            collection.cancelAndJoin()
            assertTrue(readCount.get() >= 2)
            assertTrue("AudioRecord cleanup must run after cancellation", cleanupCalled.get())
        } finally {
            collection.cancelAndJoin()
        }
    }
}
