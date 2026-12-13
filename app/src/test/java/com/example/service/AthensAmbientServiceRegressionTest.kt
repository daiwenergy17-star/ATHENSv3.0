package com.example.service

import android.app.Activity
import android.content.Intent
import com.example.core.voice.LiveAudioPlayback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AthensAmbientServiceRegressionTest {

    @Test
    fun cancelledPreviousLiveStartup_cannotResetNewStartupState() {
        val previousStartup = Job()
        val currentStartup = Job()
        var liveSessionRequested = true

        previousStartup.cancel()

        if (isCurrentLiveStartupJob(currentStartup, previousStartup)) {
            liveSessionRequested = false
        }

        assertFalse(previousStartup.isActive)
        assertTrue(currentStartup.isActive)
        assertTrue("A stale startup cleanup must not clear the newer request", liveSessionRequested)
        assertFalse(isCurrentLiveStartupJob(currentStartup, previousStartup))

        currentStartup.cancel()
    }

    @Test
    fun projectionGrant_invalidResultCode_doesNotRequestMediaProjectionForegroundType() {
        val requested = AtomicBoolean(false)
        val attached = AtomicBoolean(false)
        val reset = AtomicBoolean(false)

        val result = attachProjectionWithForegroundGuard(
            resultCode = Activity.RESULT_CANCELED,
            projectionData = Intent(),
            requestMediaProjectionForeground = { requested.set(true) },
            attachProjection = { _, _ -> attached.set(true); true },
            resetMediaProjectionForeground = { reset.set(true) }
        )

        assertFalse(result)
        assertFalse("Invalid consent must not request the MediaProjection FGS type", requested.get())
        assertFalse("Invalid consent must not attach a projection", attached.get())
        assertTrue("The requested FGS flag must be reset", reset.get())
    }

    @Test
    fun projectionGrant_nullProjectionData_doesNotRequestMediaProjectionForegroundType() {
        val requested = AtomicBoolean(false)
        val reset = AtomicBoolean(false)

        val result = attachProjectionWithForegroundGuard(
            resultCode = Activity.RESULT_OK,
            projectionData = null,
            requestMediaProjectionForeground = { requested.set(true) },
            attachProjection = { _, _ -> error("Attach must not be called without projection data") },
            resetMediaProjectionForeground = { reset.set(true) }
        )

        assertFalse(result)
        assertFalse("Null projection data must not request the MediaProjection FGS type", requested.get())
        assertTrue(reset.get())
    }

    @Test
    fun projectionGrant_foregroundPromotionFailure_resetsFlagAndRethrows() {
        val reset = AtomicBoolean(false)
        val expected = SecurityException("Foreground service promotion failed")

        val actual = try {
            attachProjectionWithForegroundGuard(
                resultCode = Activity.RESULT_OK,
                projectionData = Intent(),
                requestMediaProjectionForeground = { throw expected },
                attachProjection = { _, _ -> error("Attach must not run after promotion failure") },
                resetMediaProjectionForeground = { reset.set(true) }
            )
            null
        } catch (error: SecurityException) {
            error
        }

        assertSame(expected, actual)
        assertTrue("A failed FGS promotion must roll back the requested flag", reset.get())
    }

    @Test
    fun projectionGrant_validData_requestsForegroundBeforeAttach_andDowngradesOnFailure() {
        val order = mutableListOf<String>()
        val data = Intent()

        val result = attachProjectionWithForegroundGuard(
            resultCode = Activity.RESULT_OK,
            projectionData = data,
            requestMediaProjectionForeground = { order += "request" },
            attachProjection = { code, receivedData ->
                assertEquals(Activity.RESULT_OK, code)
                assertSame(data, receivedData)
                order += "attach"
                false
            },
            resetMediaProjectionForeground = { order += "reset" }
        )

        assertFalse(result)
        assertEquals(listOf("request", "attach", "reset"), order)
    }

    @Test
    fun livePlaybackOwnership_failureBeforeTransfer_releasesAndResetsSession() {
        val playback = RecordingPlayback()
        val liveSessionRequested = AtomicBoolean(true)
        val expected = IllegalStateException("client construction failed")

        val actual = try {
            withLiveAudioPlaybackOwnership(
                playback = playback,
                onTransferFailure = { liveSessionRequested.set(false) }
            ) { throw expected }
            null
        } catch (error: IllegalStateException) {
            error
        }

        assertSame(expected, actual)
        assertEquals(1, playback.releaseCount)
        assertFalse(liveSessionRequested.get())
    }

    @Test
    fun livePlaybackOwnership_cancellationBeforeTransfer_releasesAndRethrowsCancellation() {
        val playback = RecordingPlayback()
        val liveSessionRequested = AtomicBoolean(true)
        val expected = CancellationException("startup cancelled")

        val actual = try {
            withLiveAudioPlaybackOwnership(
                playback = playback,
                onTransferFailure = { liveSessionRequested.set(false) }
            ) { throw expected }
            null
        } catch (error: CancellationException) {
            error
        }

        assertSame("CancellationException must not be swallowed or replaced", expected, actual)
        assertEquals(1, playback.releaseCount)
        assertFalse(liveSessionRequested.get())
    }

    @Test
    fun livePlaybackOwnership_successfulTransfer_keepsPlaybackOwnedByClient() {
        val playback = RecordingPlayback()
        val liveSessionRequested = AtomicBoolean(true)
        val transferredClient = Any()

        val result = withLiveAudioPlaybackOwnership(
            playback = playback,
            onTransferFailure = { liveSessionRequested.set(false) }
        ) { transferredClient }

        assertSame(transferredClient, result)
        assertEquals(0, playback.releaseCount)
        assertTrue(liveSessionRequested.get())
    }

    private class RecordingPlayback : LiveAudioPlayback {
        var releaseCount: Int = 0
            private set

        override suspend fun play(pcm16Mono24k: ByteArray) = Unit
        override fun interrupt() = Unit
        override fun release() {
            releaseCount += 1
        }
    }
}
