package com.example.core.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalEngineLifecycleTest {
    @Test
    fun unloadWaitsForAllActiveSessionsBeforeClosingEngine() {
        val tracker = ActiveEngineSessionTracker()
        assertTrue(tracker.acquire())
        assertTrue(tracker.acquire())
        val drained = tracker.drainSignalIfActive()
        assertNotNull(drained)

        tracker.requestUnload()
        assertFalse(tracker.acquire())
        assertFalse(tracker.release())
        assertTrue(tracker.hasActiveSessions)
        assertTrue(tracker.release())

        assertTrue(drained!!.isCompleted)
        assertFalse(tracker.hasActiveSessions)
        assertFalse(tracker.unloadPending)
    }

    @Test
    fun completedSessionWithoutUnloadDoesNotRequestEngineClose() {
        val tracker = ActiveEngineSessionTracker()
        assertTrue(tracker.acquire())
        val drained = tracker.drainSignalIfActive()

        assertFalse(tracker.release())
        assertTrue(drained!!.isCompleted)
        assertFalse(tracker.hasActiveSessions)
        assertFalse(tracker.unloadPending)
    }

    @Test
    fun autoBackendDoesNotReportFallbackWhenGpuLoadsFirst() {
        assertFalse(
            LocalInferenceEngine.didFallbackForBackend(
                requestedBackend = "AUTO",
                loadedBackend = "GPU",
                candidates = listOf("GPU", "CPU")
            )
        )
    }

    @Test
    fun autoOrGpuReportsFallbackOnlyWhenCpuLoadsAfterGpuAttempt() {
        assertTrue(
            LocalInferenceEngine.didFallbackForBackend(
                requestedBackend = "AUTO",
                loadedBackend = "CPU",
                candidates = listOf("GPU", "CPU")
            )
        )
        assertTrue(
            LocalInferenceEngine.didFallbackForBackend(
                requestedBackend = "GPU",
                loadedBackend = "CPU",
                candidates = listOf("GPU", "CPU")
            )
        )
        assertFalse(
            LocalInferenceEngine.didFallbackForBackend(
                requestedBackend = "CPU",
                loadedBackend = "CPU",
                candidates = listOf("CPU")
            )
        )
    }
}
