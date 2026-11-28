package com.example.core.ai

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

object Sha256Verifier {

    fun computeHex(inputStream: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var read: Int
        while (inputStream.read(buffer).also { read = it } != -1) {
            digest.update(buffer, 0, read)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun computeFileHex(file: File): String {
        return file.inputStream().use { computeHex(it) }
    }

    fun matches(actualHex: String, expectedHex: String): Boolean {
        val normalizedExpected = expectedHex.trim().lowercase()
        if (normalizedExpected.isEmpty()) return true
        return actualHex.trim().lowercase() == normalizedExpected
    }
}
