package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.BuildConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.sovereignDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "athens_sovereign_prefs"
)

enum class RoutingPolicy(val displayLabel: String) {
    AUTO("AUTO (Hybrid)"),
    LOCAL_ONLY("LOCAL (LiteRT-LM)"),
    CLOUD_ONLY("CLOUD (Gemini)")
}

enum class BritishWitLevel(val displayLabel: String) {
    REFINED("Refined Gentleman"),
    DRY_SARCASM("Dry British Wit"),
    CONCISE("Tactical Concise")
}

data class SovereignSettings(
    val routingPolicy: RoutingPolicy = RoutingPolicy.AUTO,
    val geminiModelId: String = DEFAULT_GEMINI_MODEL,
    val customGeminiApiKey: String = "",
    val preferredBackend: String = "CPU",
    val sovereignOverrideEnabled: Boolean = true,
    val automaticToolCalling: Boolean = true,
    val witLevel: BritishWitLevel = BritishWitLevel.DRY_SARCASM,
    val voiceAutoSpeak: Boolean = true,
    val handsFreeBargeIn: Boolean = false,
    val voiceLanguageTag: String = "th-TH",
    val ttsSpeechRate: Float = 1.05f,
    val ttsPitch: Float = 0.95f,
    val floatingHudEnabled: Boolean = false
) {
    fun resolveEffectiveApiKey(): String {
        val custom = customGeminiApiKey.trim()
        if (custom.isNotEmpty()) return custom
        val buildKey = BuildConfig.GEMINI_API_KEY.trim()
        if (buildKey.isNotEmpty() && buildKey != "MY_GEMINI_API_KEY") return buildKey
        return ""
    }

    val hasValidGeminiKey: Boolean
        get() = resolveEffectiveApiKey().isNotBlank()

    companion object {
        const val DEFAULT_GEMINI_MODEL = "gemini-3.8-flash"
    }
}

class SovereignPreferences(private val context: Context) {

    private object Keys {
        val ROUTING_POLICY = stringPreferencesKey("routing_policy")
        val GEMINI_MODEL_ID = stringPreferencesKey("gemini_model_id")
        val CUSTOM_GEMINI_KEY = stringPreferencesKey("custom_gemini_api_key")
        val PREFERRED_BACKEND = stringPreferencesKey("preferred_backend")
        val SOVEREIGN_OVERRIDE = booleanPreferencesKey("sovereign_override_enabled")
        val AUTOMATIC_TOOL_CALLING = booleanPreferencesKey("automatic_tool_calling")
        val WIT_LEVEL = stringPreferencesKey("british_wit_level")
        val VOICE_AUTO_SPEAK = booleanPreferencesKey("voice_auto_speak")
        val HANDS_FREE_BARGE_IN = booleanPreferencesKey("hands_free_barge_in")
        val VOICE_LANGUAGE_TAG = stringPreferencesKey("voice_language_tag")
        val FLOATING_HUD_ENABLED = booleanPreferencesKey("floating_hud_enabled")
    }

    val settingsFlow: Flow<SovereignSettings> = context.sovereignDataStore.data.map { prefs ->
        val rawModel = prefs[Keys.GEMINI_MODEL_ID]?.trim()?.removePrefix("models/").orEmpty()
        val resolvedModel = when {
            rawModel.isBlank() -> SovereignSettings.DEFAULT_GEMINI_MODEL
            rawModel.startsWith("gemini-2.") || rawModel.startsWith("gemini-1.") ->
                SovereignSettings.DEFAULT_GEMINI_MODEL
            else -> rawModel
        }
        SovereignSettings(
            routingPolicy = prefs[Keys.ROUTING_POLICY]?.let { raw ->
                RoutingPolicy.entries.firstOrNull { it.name == raw }
            } ?: RoutingPolicy.AUTO,
            geminiModelId = resolvedModel,
            customGeminiApiKey = prefs[Keys.CUSTOM_GEMINI_KEY] ?: "",
            preferredBackend = prefs[Keys.PREFERRED_BACKEND] ?: "CPU",
            sovereignOverrideEnabled = prefs[Keys.SOVEREIGN_OVERRIDE] ?: true,
            automaticToolCalling = prefs[Keys.AUTOMATIC_TOOL_CALLING] ?: true,
            witLevel = prefs[Keys.WIT_LEVEL]?.let { raw ->
                BritishWitLevel.entries.firstOrNull { it.name == raw }
            } ?: BritishWitLevel.DRY_SARCASM,
            voiceAutoSpeak = prefs[Keys.VOICE_AUTO_SPEAK] ?: true,
            handsFreeBargeIn = prefs[Keys.HANDS_FREE_BARGE_IN] ?: false,
            voiceLanguageTag = prefs[Keys.VOICE_LANGUAGE_TAG] ?: "th-TH",
            floatingHudEnabled = prefs[Keys.FLOATING_HUD_ENABLED] ?: false
        )
    }

    suspend fun currentSettings(): SovereignSettings = settingsFlow.first()

    suspend fun setRoutingPolicy(policy: RoutingPolicy) {
        context.sovereignDataStore.edit { it[Keys.ROUTING_POLICY] = policy.name }
    }

    suspend fun setGeminiModelId(modelId: String) {
        val normalized = modelId.trim()
            .removePrefix("models/")
            .ifBlank { SovereignSettings.DEFAULT_GEMINI_MODEL }
        context.sovereignDataStore.edit { it[Keys.GEMINI_MODEL_ID] = normalized }
    }

    suspend fun setCustomGeminiApiKey(apiKey: String) {
        context.sovereignDataStore.edit { it[Keys.CUSTOM_GEMINI_KEY] = apiKey.trim() }
    }

    suspend fun setPreferredBackend(backend: String) {
        context.sovereignDataStore.edit { it[Keys.PREFERRED_BACKEND] = backend }
    }

    suspend fun setWitLevel(level: BritishWitLevel) {
        context.sovereignDataStore.edit { it[Keys.WIT_LEVEL] = level.name }
    }

    suspend fun setVoiceAutoSpeak(enabled: Boolean) {
        context.sovereignDataStore.edit { it[Keys.VOICE_AUTO_SPEAK] = enabled }
    }

    suspend fun setHandsFreeBargeIn(enabled: Boolean) {
        context.sovereignDataStore.edit { it[Keys.HANDS_FREE_BARGE_IN] = enabled }
    }

    suspend fun setVoiceLanguageTag(tag: String) {
        context.sovereignDataStore.edit { it[Keys.VOICE_LANGUAGE_TAG] = tag }
    }

    suspend fun setFloatingHudEnabled(enabled: Boolean) {
        context.sovereignDataStore.edit { it[Keys.FLOATING_HUD_ENABLED] = enabled }
    }
}
