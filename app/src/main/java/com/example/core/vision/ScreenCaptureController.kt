package com.example.core.vision

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.WindowManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer

class ScreenCaptureController(
    private val context: Context,
    private val sensoryCortexManager: SensoryCortexManager
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureWidth: Int = 720
    private var captureHeight: Int = 1280
    private var captureDensity: Int = 320

    val isActive: Boolean
        get() = mediaProjection != null

    fun attachProjection(resultCode: Int, data: Intent): Boolean {
        release()
        val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
            ?: return false

        val projection = runCatching { mgr.getMediaProjection(resultCode, data) }.getOrNull()
            ?: return false

        val (rawW, rawH, densityDpi) = resolveCaptureMetrics()
        // Downscale capture surface slightly for fast frame grabbing & low memory footprint
        val scale = if (maxOf(rawW, rawH) > 1280) 1280f / maxOf(rawW, rawH).toFloat() else 1f
        captureWidth = (rawW * scale).toInt().coerceAtLeast(360)
        captureHeight = (rawH * scale).toInt().coerceAtLeast(360)
        captureDensity = densityDpi

        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                Log.i(TAG, "MediaProjection stopped by system/user")
                release()
            }

            override fun onCapturedContentResize(width: Int, height: Int) {
                if (width > 0 && height > 0) {
                    val resizeScale = if (maxOf(width, height) > 1280) 1280f / maxOf(width, height).toFloat() else 1f
                    val newW = (width * resizeScale).toInt().coerceAtLeast(360)
                    val newH = (height * resizeScale).toInt().coerceAtLeast(360)
                    if (newW != captureWidth || newH != captureHeight) {
                        recreateVirtualDisplay(newW, newH)
                    }
                }
            }
        }, mainHandler)

        mediaProjection = projection
        val created = recreateVirtualDisplay(captureWidth, captureHeight)
        sensoryCortexManager.setScreenProjectionActive(created)
        return created
    }

    private fun recreateVirtualDisplay(width: Int, height: Int): Boolean {
        val projection = mediaProjection ?: return false
        runCatching { virtualDisplay?.release() }
        runCatching { imageReader?.close() }

        captureWidth = width
        captureHeight = height

        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        virtualDisplay = runCatching {
            projection.createVirtualDisplay(
                "ATHENS_ScreenCortex",
                width,
                height,
                captureDensity,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                mainHandler
            )
        }.onFailure { err ->
            Log.e(TAG, "Failed to create VirtualDisplay", err)
        }.getOrNull()

        return virtualDisplay != null
    }

    suspend fun captureSingleFrame(): Bitmap? = withContext(Dispatchers.IO) {
        val reader = imageReader ?: return@withContext null
        repeat(6) { attempt ->
            val image = runCatching { reader.acquireLatestImage() }.getOrNull()
            if (image != null) {
                return@withContext runCatching { imageToBitmap(image) }
                    .also { runCatching { image.close() } }
                    .getOrNull()
            }
            delay(80L + (attempt * 40L))
        }
        null
    }

    fun release() {
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
        sensoryCortexManager.setScreenProjectionActive(false)
    }

    private fun resolveCaptureMetrics(): Triple<Int, Int, Int> {
        val dm = context.resources.displayMetrics
        val density = dm.densityDpi.coerceAtLeast(160)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = runCatching {
                val wm = context.getSystemService(WindowManager::class.java)
                wm.maximumWindowMetrics.bounds
            }.getOrNull()
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                return Triple(bounds.width(), bounds.height(), density)
            }
        }
        return Triple(dm.widthPixels.coerceAtLeast(720), dm.heightPixels.coerceAtLeast(1280), density)
    }

    private fun imageToBitmap(image: Image): Bitmap {
        val plane = image.planes[0]
        return imageBufferToBitmap(
            buffer = plane.buffer,
            imageWidth = image.width,
            imageHeight = image.height,
            rowStride = plane.rowStride,
            pixelStride = plane.pixelStride
        )
    }

    companion object {
        private const val TAG = "ScreenCaptureController"
    }
}


internal fun imageBufferToBitmap(
    buffer: ByteBuffer,
    imageWidth: Int,
    imageHeight: Int,
    rowStride: Int,
    pixelStride: Int
): Bitmap {
    require(imageWidth > 0 && imageHeight > 0) { "Image dimensions must be positive." }
    require(pixelStride > 0) { "Pixel stride must be positive." }

    buffer.rewind()
    val rowPadding = rowStride - pixelStride * imageWidth
    val paddedColumns = (rowPadding / pixelStride).coerceAtLeast(0)
    val rawBitmap = Bitmap.createBitmap(
        imageWidth + paddedColumns,
        imageHeight,
        Bitmap.Config.ARGB_8888
    )
    var keepRawBitmap = false
    try {
        require(buffer.remaining() >= rawBitmap.byteCount) {
            "Image buffer is too small: " + buffer.remaining() + " bytes available, " + rawBitmap.byteCount + " required."
        }
        rawBitmap.copyPixelsFromBuffer(buffer)
        if (rawBitmap.width == imageWidth && rawBitmap.height == imageHeight) {
            keepRawBitmap = true
            return rawBitmap
        }
        return Bitmap.createBitmap(rawBitmap, 0, 0, imageWidth, imageHeight)
    } finally {
        if (!keepRawBitmap && !rawBitmap.isRecycled) rawBitmap.recycle()
    }
}
