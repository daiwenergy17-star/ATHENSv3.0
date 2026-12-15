package com.example.data.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.datastore.preferences.core.stringPreferencesKey
import com.example.core.ai.CloudProviderPreset
import com.example.core.ai.CloudRoutingPriority
import com.example.AthensApplication
import com.example.core.ai.UniversalToolSchemaAdapter
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SovereignMultiKeyVaultTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val preferences: SovereignPreferences
        get() = SovereignPreferences(context)

    @After
    fun tearDown() {
        try {
            runBlocking {
                try {
                    withTimeout(5_000) {
                        (ApplicationProvider.getApplicationContext<Context>() as? AthensApplication)
                            ?.shutdownForTests()
                    }
                } finally {
                    CloudProviderPreset.entries.forEach { preferences.setCloudProviderApiKey(it, "") }
                    CloudProviderPreset.entries.forEach { preferences.setProviderModelCache(it, emptyList()) }
                    preferences.setCustomGeminiApiKey("")
                    preferences.setCustomCloudBaseUrl("")
                    preferences.setPrimaryModel("")
                    preferences.setFastFallbackModel("")
                    preferences.setSecondaryFailoverProvider(null)
                }
            }
        } finally {
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun storesAndReadsMultipleProviderKeysIndependentlyAndTrimsValues() = runBlocking {
        preferences.setCloudProviderApiKey(CloudProviderPreset.NVIDIA_NIM, "  nim-secret  ")
        preferences.setCloudProviderApiKey(CloudProviderPreset.ANTHROPIC, "  claude-secret  ")
        preferences.setCloudProviderApiKey(CloudProviderPreset.OPENROUTER, " router-secret ")

        assertEquals("nim-secret", preferences.getCloudProviderApiKey(CloudProviderPreset.NVIDIA_NIM))
        assertEquals("claude-secret", preferences.getCloudProviderApiKey(CloudProviderPreset.ANTHROPIC))
        assertEquals("router-secret", preferences.getCloudProviderApiKey(CloudProviderPreset.OPENROUTER))

        val state = preferences.currentSettings()
        assertTrue(state.providerApiKeyAvailability[CloudProviderPreset.NVIDIA_NIM.name] == true)
        assertTrue(state.providerApiKeyAvailability[CloudProviderPreset.ANTHROPIC.name] == true)
        assertTrue(state.providerApiKeyAvailability[CloudProviderPreset.OPENROUTER.name] == true)
        assertFalse(state.providerApiKeyAvailability[CloudProviderPreset.GROQ.name] == true)
    }

    @Test
    fun providerKeysAreEncryptedAtRestAndNeverStoredAsPlaintext() = runBlocking {
        val secrets = listOf("nim-disk-secret-731", "anthropic-disk-secret-942")
        preferences.setCloudProviderApiKey(CloudProviderPreset.NVIDIA_NIM, secrets[0])
        preferences.setCloudProviderApiKey(CloudProviderPreset.ANTHROPIC, secrets[1])

        val diskText = context.filesDir.walkTopDown()
            .filter { it.isFile }
            .joinToString(separator = "\n") { file ->
                runCatching { String(file.readBytes(), StandardCharsets.ISO_8859_1) }.getOrDefault("")
            }

        secrets.forEach { secret ->
            assertFalse("Plaintext secret was found on disk", diskText.contains(secret))
        }
        val storedCiphertext = context.sovereignDataStore.data.first()[stringPreferencesKey("cloud_api_key_nvidia_nim")].orEmpty()
        assertTrue(storedCiphertext.startsWith("enc:v1:"))
        assertNotEquals(secrets[0], storedCiphertext)
        assertEquals(secrets[0], preferences.getCloudProviderApiKey(CloudProviderPreset.NVIDIA_NIM))
    }

    @Test
    fun legacySettingsRemainReadableAndNewFieldsHaveBackwardCompatibleDefaults() = runBlocking {
        preferences.setCustomGeminiApiKey("  legacy-gemini-key  ")
        val state = preferences.currentSettings()

        assertEquals("legacy-gemini-key", state.customGeminiApiKey)
        assertEquals(CloudProviderPreset.NVIDIA_NIM, state.activeProvider)
        assertEquals(CloudRoutingPriority.GEMINI_FIRST, state.cloudRoutingPriority)
        assertTrue(state.automaticToolCalling)
        assertTrue(SovereignSettings().providerApiKeyAvailability.isEmpty())
    }

    @Test
    fun modelIdsAndBaseUrlsAreTrimmedAndCachedPerProvider() = runBlocking {
        preferences.setCustomCloudBaseUrl("  https://local.example/v1///  ")
        preferences.setPrimaryModel("  model-primary  ")
        preferences.setFastFallbackModel("  model-fast  ")
        preferences.setProviderModelCache(
            CloudProviderPreset.NVIDIA_NIM,
            listOf(" model-a ", "", "model-b")
        )
        preferences.setProviderModelCache(CloudProviderPreset.GROQ, listOf(" groq-model "))

        val state = preferences.currentSettings()
        assertEquals("https://local.example/v1", state.customCloudBaseUrl)
        assertEquals("model-primary", state.primaryModel)
        assertEquals("model-fast", state.fastFallbackModel)
        assertEquals(listOf("model-a", "model-b"), state.providerModelCache[CloudProviderPreset.NVIDIA_NIM.name])
        assertEquals(listOf("groq-model"), state.providerModelCache[CloudProviderPreset.GROQ.name])
    }

    @Test
    fun geminiDeclarationsConvertToOpenAiAndAnthropicToolSchemas() {
        val declarations = buildJsonArray {
            add(buildJsonObject {
                putJsonArray("functionDeclarations") {
                    add(buildJsonObject {
                        put("name", "evaluate_math_or_unit")
                        put("description", "Evaluate a safe expression")
                        putJsonObject("parameters") {
                            put("type", "OBJECT")
                            putJsonObject("properties") {
                                putJsonObject("expression") {
                                    put("type", "STRING")
                                    put("description", "Expression")
                                }
                            }
                            putJsonArray("required") {
                                add(kotlinx.serialization.json.JsonPrimitive("expression"))
                            }
                        }
                    })
                }
            })
        }

        val openAi = UniversalToolSchemaAdapter.toOpenAiTools(declarations).single()
        val openAiFunction = openAi.jsonObject["function"]!!.jsonObject
        assertEquals("function", openAi.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("evaluate_math_or_unit", openAiFunction["name"]!!.jsonPrimitive.content)
        assertEquals("object", openAiFunction["parameters"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(
            "string",
            openAiFunction["parameters"]!!.jsonObject["properties"]!!
                .jsonObject["expression"]!!.jsonObject["type"]!!.jsonPrimitive.content
        )

        val anthropic = UniversalToolSchemaAdapter.toAnthropicTools(declarations).single().jsonObject
        assertEquals("evaluate_math_or_unit", anthropic["name"]!!.jsonPrimitive.content)
        assertEquals("object", anthropic["input_schema"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    }
}
