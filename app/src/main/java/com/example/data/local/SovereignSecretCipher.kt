package com.example.data.local

import android.content.Context
import android.util.Base64
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts sensitive DataStore values with an AES-256-GCM key protected by Android Keystore.
 * Legacy plaintext values remain readable and are encrypted on the next write.
 *
 * Robolectric has no persistent Android Keystore. Its test-only fallback is an ephemeral,
 * process-local AES key; it never writes a plaintext or software key to disk.
 */
internal class SovereignSecretCipher(context: Context) {
    private val alias = "athens_sovereign_secrets_${context.packageName}"

    fun encrypt(plainText: String): String {
        if (plainText.isEmpty()) return ""
        if (plainText.startsWith(PREFIX)) return plainText
        val cipher = Cipher.getInstance(TRANSFORMATION)
        try {
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        } catch (failure: GeneralSecurityException) {
            Log.w(TAG, "Existing Android Keystore key is invalid; rotating the secret key once", failure)
            val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
            keyStore.deleteEntry(alias)
            val replacementKey = generateAndroidKey()
            cipher.init(Cipher.ENCRYPT_MODE, replacementKey)
        }
        val encrypted = cipher.doFinal(plainText.toByteArray(StandardCharsets.UTF_8))
        return PREFIX + Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(encrypted, Base64.NO_WRAP)
    }

    fun decrypt(storedValue: String): String {
        if (storedValue.isEmpty() || !storedValue.startsWith(PREFIX)) return storedValue
        return try {
            val payload = storedValue.removePrefix(PREFIX).split(':', limit = 2)
            require(payload.size == 2) { "Invalid encrypted secret payload" }
            val iv = Base64.decode(payload[0], Base64.NO_WRAP)
            val ciphertext = Base64.decode(payload[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_LENGTH_BITS, iv))
            String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8)
        } catch (failure: GeneralSecurityException) {
            Log.w(TAG, "Unable to decrypt stored secret; returning an empty value", failure)
            ""
        } catch (failure: IllegalArgumentException) {
            Log.w(TAG, "Stored secret payload is malformed; returning an empty value", failure)
            ""
        }
    }

    private fun secretKey(): SecretKey {
        return try {
            val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
            (keyStore.getKey(alias, null) as? SecretKey) ?: generateAndroidKey()
        } catch (error: GeneralSecurityException) {
            if (!isRobolectricRuntime()) throw error
            robolectricKeys.computeIfAbsent(alias) {
                KeyGenerator.getInstance("AES").apply { init(KEY_SIZE_BITS) }.generateKey()
            }
        } catch (error: Throwable) {
            if (!isRobolectricRuntime()) {
                throw IllegalStateException("Android Keystore is unavailable; refusing plaintext secret storage", error)
            }
            robolectricKeys.computeIfAbsent(alias) {
                KeyGenerator.getInstance("AES").apply { init(KEY_SIZE_BITS) }.generateKey()
            }
        }
    }

    private fun generateAndroidKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_SIZE_BITS)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun isRobolectricRuntime(): Boolean =
        runCatching { Class.forName("org.robolectric.Robolectric") }.isSuccess

    private companion object {
        const val TAG = "SovereignSecretCipher"
        const val PREFIX = "enc:v1:"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val KEY_SIZE_BITS = 256
        const val TAG_LENGTH_BITS = 128
        val robolectricKeys = ConcurrentHashMap<String, SecretKey>()
    }
}
