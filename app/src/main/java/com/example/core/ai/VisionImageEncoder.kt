package com.example.core.ai

import android.graphics.Bitmap
import android.util.Base64
import java.io.ByteArrayOutputStream

data class EncodedVisionImage(val mimeType: String, val base64Data: String, val byteCount: Int)

object VisionImageEncoder {
    const val MAX_DIMENSION_PX = 1024
    const val JPEG_QUALITY = 78
    const val MIME_TYPE = "image/jpeg"
    private const val MAX_JPEG_BYTES = 1_500_000

    fun encodeBitmap(bitmap: Bitmap): EncodedVisionImage {
        require(!bitmap.isRecycled) { "ภาพถูกปล่อยหน่วยความจำไปแล้ว" }
        require(bitmap.width > 0 && bitmap.height > 0) { "ขนาดภาพไม่ถูกต้อง" }
        val scale = minOf(1f, MAX_DIMENSION_PX.toFloat() / maxOf(bitmap.width, bitmap.height))
        val width = (bitmap.width * scale).toInt().coerceAtLeast(1)
        val height = (bitmap.height * scale).toInt().coerceAtLeast(1)
        val scaled = if (width != bitmap.width || height != bitmap.height) {
            Bitmap.createScaledBitmap(bitmap, width, height, true)
        } else bitmap
        try {
            val output = ByteArrayOutputStream()
            check(scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)) {
                "ไม่สามารถบีบอัดภาพเป็น JPEG ได้"
            }
            val bytes = output.toByteArray()
            require(bytes.isNotEmpty()) { "ไฟล์ JPEG ว่างเปล่า" }
            require(bytes.size <= MAX_JPEG_BYTES) {
                "ภาพหลังบีบอัดยังมีขนาดใหญ่เกินกำหนด กรุณาถ่ายภาพใหม่"
            }
            return EncodedVisionImage(MIME_TYPE, Base64.encodeToString(bytes, Base64.NO_WRAP), bytes.size)
        } finally {
            if (scaled !== bitmap && !scaled.isRecycled) scaled.recycle()
        }
    }
}
