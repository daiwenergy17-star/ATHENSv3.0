package com.example.core.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Bitmap.CompressFormat
import android.graphics.ImageFormat
import android.os.Looper
import androidx.camera.core.ImageInfo
import androidx.activity.ComponentActivity
import androidx.camera.core.ImageProxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.core.app.ApplicationProvider
import com.example.AthensApplication
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayOutputStream
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CameraXCaptureActivityTest {

    private val executor = Executors.newSingleThreadExecutor()
    private val testDispatcher: ExecutorCoroutineDispatcher = executor.asCoroutineDispatcher()
    private val testScope = CoroutineScope(SupervisorJob() + testDispatcher)
    private val activityControllers = mutableListOf<ActivityController<ComponentActivity>>()

    @After
    fun tearDown() {
        try {
            activityControllers.asReversed().forEach { controller ->
                runCatching { controller.pause() }
                runCatching { controller.stop() }
                runCatching { controller.destroy() }
            }

            val app = ApplicationProvider.getApplicationContext<Context>() as? AthensApplication
            if (app != null) {
                runBlocking {
                    withTimeout(5_000L) { app.shutdownForTests() }
                }
            }

            runBlocking {
                withTimeout(5_000L) {
                    testScope.coroutineContext[Job]?.cancelAndJoin()
                }
            }
        } finally {
            try {
                // This class never overrides Dispatchers.Main; lifecycleScope uses Robolectric's Main Looper.
                testDispatcher.close()
            } finally {
                executor.shutdownNow()
                try {
                    assertTrue(
                        "CameraX test executor must terminate during teardown",
                        executor.awaitTermination(5, TimeUnit.SECONDS)
                    )
                } finally {
                    ShadowLooper.idleMainLooper()
                }
            }
        }
    }

    @Test
    fun decodeAndRotateCameraXImage_runsBitmapDecodeOnIoDispatcher() = runBlocking {
        val mainThread = Looper.getMainLooper().thread
        val imageData = CameraXImageData(createJpegBytes(), 0)
        val result = CompletableDeferred<CameraXDecodedBitmap?>()

        testScope.launch {
            result.complete(decodeAndRotateCameraXImage(imageData))
        }
        val decoded = withTimeout(5_000L) { result.await() }

        assertNotNull("JPEG should decode successfully", decoded)
        assertNotSame("Bitmap decode must not run on the Android main thread", mainThread, decoded!!.decodeThread)
        assertEquals(4, decoded.bitmap.width)
        assertEquals(2, decoded.bitmap.height)
        decoded.bitmap.recycle()
    }

    @Test
    fun decodeAndRotateCameraXImage_rotatesBy90_180_and270Degrees() = runBlocking {
        val source = createJpegBytes()
        val (rotated90, rotated180, rotated270) = withTimeout(5_000L) {
            Triple(
                decodeAndRotateCameraXImage(CameraXImageData(source, 90)),
                decodeAndRotateCameraXImage(CameraXImageData(source, 180)),
                decodeAndRotateCameraXImage(CameraXImageData(source, 270))
            )
        }

        assertNotNull(rotated90)
        assertNotNull(rotated180)
        assertNotNull(rotated270)
        assertEquals(2, rotated90!!.bitmap.width)
        assertEquals(4, rotated90.bitmap.height)
        assertEquals(4, rotated180!!.bitmap.width)
        assertEquals(2, rotated180.bitmap.height)
        assertEquals(2, rotated270!!.bitmap.width)
        assertEquals(4, rotated270.bitmap.height)

        rotated90.bitmap.recycle()
        rotated180.bitmap.recycle()
        rotated270.bitmap.recycle()
    }

    @Test
    fun extractCameraXImageData_closesImageProxyAfterSuccessfulCopy() {
        val (image, closed) = fakeImageProxy(createJpegBytes(), rotationDegrees = 90)

        val imageData = extractCameraXImageData(image)

        assertNotNull(imageData)
        assertEquals(90, imageData!!.rotationDegrees)
        assertTrue("ImageProxy must close after bytes are copied", closed.get())
        assertTrue(imageData.compressedBytes.isNotEmpty())
    }

    @Test
    fun extractCameraXImageData_closesImageProxyWhenBufferAccessThrows() {
        val (image, closed) = fakeImageProxy(createJpegBytes(), throwWhenReadingPlanes = true)
        var thrown = false

        try {
            extractCameraXImageData(image)
        } catch (_: IllegalStateException) {
            thrown = true
        }

        assertTrue("The injected buffer failure should be observed", thrown)
        assertTrue("ImageProxy must close even when extraction throws", closed.get())
    }

    @Test
    fun extractCameraXImageData_closesImageProxyBeforeCancelledLifecycleJobCanStart() {
        val (image, closed) = fakeImageProxy(createJpegBytes())
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        activityControllers += controller
        controller.destroy()

        var delivered = false
        val job = processCameraXCapturedImage(
            activity = controller.get(),
            image = image,
            onSuccess = { delivered = true },
            onError = {}
        )

        assertTrue("ImageProxy is released before lifecycle-bound work is scheduled", closed.get())
        assertTrue("A destroyed Activity must not start new capture processing", job?.isCancelled == true)
        assertFalse(delivered)
    }

    @Test
    fun launchCameraXBitmapProcessing_activityDestroyedDuringDecode_doesNotDeliverResult() = runBlocking {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        activityControllers += controller
        val decodeStarted = CompletableDeferred<Unit>()
        var delivered = false
        val job = launchCameraXBitmapProcessing(
            activity = controller.get(),
            imageData = CameraXImageData(createJpegBytes(), 0),
            decoder = {
                decodeStarted.complete(Unit)
                awaitCancellation()
            },
            onSuccess = { delivered = true },
            onError = {}
        )

        ShadowLooper.idleMainLooper()
        withTimeout(5_000L) { decodeStarted.await() }
        controller.destroy()
        ShadowLooper.idleMainLooper()
        withTimeout(5_000L) { job.join() }

        assertTrue("Activity destruction must cancel lifecycle-bound decode work", job.isCancelled)
        assertFalse("No callback may be delivered after Activity destruction", delivered)
    }

    private fun createJpegBytes(): ByteArray {
        val bitmap = Bitmap.createBitmap(4, 2, Bitmap.Config.ARGB_8888)
        return try {
            ByteArrayOutputStream().use { output ->
                bitmap.compress(CompressFormat.JPEG, 100, output)
                output.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun fakeImageProxy(
        bytes: ByteArray,
        rotationDegrees: Int = 0,
        throwWhenReadingPlanes: Boolean = false
    ): Pair<ImageProxy, AtomicBoolean> {
        val closed = AtomicBoolean(false)
        val plane = Proxy.newProxyInstance(
            ImageProxy.PlaneProxy::class.java.classLoader,
            arrayOf(ImageProxy.PlaneProxy::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "getBuffer" -> ByteBuffer.wrap(bytes)
                "getRowStride", "getPixelStride" -> 1
                else -> null
            }
        } as ImageProxy.PlaneProxy
        val imageInfo = Proxy.newProxyInstance(
            ImageInfo::class.java.classLoader,
            arrayOf(ImageInfo::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "getRotationDegrees" -> rotationDegrees
                "getTimestamp" -> 1L
                else -> null
            }
        } as ImageInfo
        val image = Proxy.newProxyInstance(
            ImageProxy::class.java.classLoader,
            arrayOf(ImageProxy::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "getPlanes" -> {
                    if (throwWhenReadingPlanes) throw IllegalStateException("Injected ImageProxy plane failure")
                    arrayOf(plane)
                }
                "getImageInfo" -> imageInfo
                "getFormat" -> ImageFormat.JPEG
                "getWidth" -> 4
                "getHeight" -> 2
                "close" -> {
                    closed.set(true)
                    null
                }
                else -> null
            }
        } as ImageProxy
        return image to closed
    }
}
