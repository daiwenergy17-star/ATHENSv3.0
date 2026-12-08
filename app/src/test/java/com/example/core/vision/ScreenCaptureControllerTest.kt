package com.example.core.vision

import android.graphics.Bitmap
import java.nio.ByteBuffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ScreenCaptureControllerTest {

    private val bitmaps = mutableListOf<Bitmap>()

    @After
    fun tearDown() {
        bitmaps.forEach { bitmap ->
            if (!bitmap.isRecycled) bitmap.recycle()
        }
        bitmaps.clear()
    }

    @Test
    fun imageBufferToBitmap_rewindsNonZeroPositionAndClampsNegativeRowPadding() {
        val buffer = ByteBuffer.allocate(2 * 2 * 4)
        repeat(2 * 2 * 4) { index -> buffer.put(index.toByte()) }
        buffer.position(5)

        val bitmap = imageBufferToBitmap(
            buffer = buffer,
            imageWidth = 2,
            imageHeight = 2,
            rowStride = 4,
            pixelStride = 4
        )
        bitmaps += bitmap

        assertEquals(2, bitmap.width)
        assertEquals(2, bitmap.height)
        assertEquals("Pixel copy must begin at the rewound buffer origin", 16, buffer.position())
    }

    @Test
    fun imageBufferToBitmap_rejectsInsufficientBufferBeforePixelCopy() {
        val buffer = ByteBuffer.allocate(8)
        buffer.position(3)

        assertThrows(IllegalArgumentException::class.java) {
            imageBufferToBitmap(
                buffer = buffer,
                imageWidth = 2,
                imageHeight = 2,
                rowStride = 4,
                pixelStride = 4
            )
        }
    }
}
