package com.example.data.local

import androidx.test.core.app.ApplicationProvider
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SovereignSecretCipherTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun secretsAreEncryptedAndCanBeReadBackAcrossAllPreferenceFields() = runBlocking {
        val cipher = SovereignSecretCipher(context)
        val raw = "ghp_super_secret_value"
        val encrypted = cipher.encrypt(raw)
        assertTrue(encrypted.startsWith("enc:v1:"))
        assertNotEquals(raw, encrypted)
        assertEquals(raw, cipher.decrypt(encrypted))

        val preferences = SovereignPreferences(context)
        try {
            preferences.setCustomGeminiApiKey("gemini-secret")
            preferences.setGitHubEvolutionConfig("github-secret", "daiwenergy17-star/ATHENSv3.0")
            preferences.setWebhookBridgeConfig("https://example.test/hook", "webhook-secret")
            preferences.setSshBridgeConfig(
                host = "example.test",
                port = 8022,
                username = "athens",
                password = "ssh-password-secret",
                privateKey = "ssh-private-key-secret"
            )

            val settings = preferences.currentSettings()
            assertEquals("gemini-secret", settings.customGeminiApiKey)
            assertEquals("github-secret", settings.githubPat)
            assertEquals("webhook-secret", settings.defaultWebhookToken)
            assertEquals("ssh-password-secret", settings.defaultSshPassword)
            assertEquals("ssh-private-key-secret", settings.defaultSshPrivateKey)
        } finally {
            preferences.setCustomGeminiApiKey("")
            preferences.setGitHubEvolutionConfig("", "")
            preferences.setWebhookBridgeConfig("", "")
            preferences.setSshBridgeConfig("", 8022, "", "", "")
        }
    }

    @Test
    fun corruptedEncryptedPreferenceDoesNotCrashCurrentSettings() = runBlocking {
        val preferences = SovereignPreferences(context)
        withTimeout(5_000L) {
            context.sovereignDataStore.edit { values ->
                values[stringPreferencesKey("custom_gemini_api_key")] = "enc:v1:corrupted..."
            }
            assertEquals("", preferences.currentSettings().customGeminiApiKey)
            preferences.setCustomGeminiApiKey("")
        }
    }

    @Test
    fun corruptedCiphertextReturnsEmptyAndLegacyPlaintextRemainsReadable() {
        val cipher = SovereignSecretCipher(context)
        assertEquals("", cipher.decrypt("enc:v1:corrupted..."))
        assertEquals("legacy-github-pat", cipher.decrypt("legacy-github-pat"))
        assertEquals("", cipher.decrypt(""))
    }

    @Test
    fun legacyPlaintextValuesRemainReadable() {
        val cipher = SovereignSecretCipher(context)
        assertEquals("legacy-github-pat", cipher.decrypt("legacy-github-pat"))
        assertEquals("", cipher.decrypt(""))
    }
}
