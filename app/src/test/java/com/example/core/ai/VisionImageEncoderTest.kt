package com.example.core.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VisionImageEncoderTest {
    @Test
    fun encodeBitmapDownscalesLongestSideAndProducesJpegBase64() {
        val bitmap = Bitmap.createBitmap(1600, 900, Bitmap.Config.ARGB_8888)
        try {
            val encoded = VisionImageEncoder.encodeBitmap(bitmap)
            val bytes = Base64.decode(encoded.base64Data, Base64.NO_WRAP)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            assertEquals("image/jpeg", encoded.mimeType)
            assertEquals(78, VisionImageEncoder.JPEG_QUALITY)
            assertTrue(maxOf(bounds.outWidth, bounds.outHeight) <= 1024)
            assertTrue(bytes.isNotEmpty())
            assertTrue(bytes.size <= 1_500_000)
            assertEquals(bytes.size, encoded.byteCount)
        } finally {
            bitmap.recycle()
        }
    }
}
