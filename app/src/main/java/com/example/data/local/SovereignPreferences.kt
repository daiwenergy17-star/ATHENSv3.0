package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.BuildConfig
import com.example.core.ai.CloudProviderPreset
import com.example.core.ai.CloudRoutingPriority
import com.example.core.ai.normalizeCloudBaseUrl
import com.example.core.ai.normalizeCloudModelId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException

private fun providerApiKeyPreference(provider: CloudProviderPreset) =
    stringPreferencesKey("cloud_api_key_${provider.name.lowercase()}")

private fun providerModelCachePreference(provider: CloudProviderPreset) =
    stringPreferencesKey("cloud_model_cache_${provider.name.lowercase()}")

internal val Context.sovereignDataStore: DataStore<Preferences> by preferencesDataStore(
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
    val liveModelId: String = DEFAULT_LIVE_MODEL,
    val customGeminiApiKey: String = "",
    val preferredBackend: String = "AUTO",
    val sovereignOverrideEnabled: Boolean = true,
    val automaticToolCalling: Boolean = true,
    val witLevel: BritishWitLevel = BritishWitLevel.DRY_SARCASM,
    val voiceAutoSpeak: Boolean = true,
    val handsFreeBargeIn: Boolean = false,
    val voiceLanguageTag: String = "th-TH",
    val ttsSpeechRate: Float = 1.05f,
    val ttsPitch: Float = 0.95f,
    val floatingHudEnabled: Boolean = false,
    val proactiveAlertsEnabled: Boolean = true,
    val defaultWebhookBaseUrl: String = "",
    val defaultWebhookToken: String = "",
    val defaultSshHost: String = "",
    val defaultSshPort: Int = 8022,
    val defaultSshUsername: String = "",
    val defaultSshPassword: String = "",
    val defaultSshPrivateKey: String = "",
    val remoteCamerasJson: String = "",
    val githubPat: String = "",
    val githubRepo: String = DEFAULT_GITHUB_REPO,
    val cloudRoutingPriority: CloudRoutingPriority = CloudRoutingPriority.GEMINI_FIRST,
    val activeProvider: CloudProviderPreset = CloudProviderPreset.NVIDIA_NIM,
    val secondaryFailoverProvider: CloudProviderPreset? = null,
    val customCloudBaseUrl: String = "",
    val primaryModel: String = "",
    val fastFallbackModel: String = "",
    val providerApiKeyAvailability: Map<String, Boolean> = emptyMap(),
    val providerModelCache: Map<String, List<String>> = emptyMap()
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

    val hasBridgeSshDefaults: Boolean
        get() = defaultSshHost.isNotBlank() && defaultSshUsername.isNotBlank()

    companion object {
        const val DEFAULT_GEMINI_MODEL = "gemini-2.5-flash"
        const val DEFAULT_LIVE_MODEL = "models/gemini-2.0-flash-live-001"
        const val DEFAULT_GITHUB_REPO = "daiwenergy17-star/ATHENSv3.0"

        fun normalizeGeminiModelId(raw: String): String =
            raw.trim().removePrefix("models/").let { if (it.isBlank() || it.startsWith("gemini-3.")) DEFAULT_GEMINI_MODEL else it }

        fun normalizeLiveModelId(raw: String): String {
            val clean = raw.trim()
            if (clean.isBlank()) return DEFAULT_LIVE_MODEL
            return if (clean.startsWith("models/")) clean else "models/$clean"
        }

        fun normalizeGitHubRepo(raw: String): String =
            raw.trim()
                .removePrefix("https://github.com/")
                .removePrefix("http://github.com/")
                .removeSuffix(".git")
                .trim('/')
                .ifBlank { DEFAULT_GITHUB_REPO }
    }
}

class SovereignPreferences(private val context: Context) {

    private val secretCipher by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SovereignSecretCipher(context.applicationContext)
    }

    private object Keys {
        val ROUTING_POLICY = stringPreferencesKey("routing_policy")
        val GEMINI_MODEL_ID = stringPreferencesKey("gemini_model_id")
        val LIVE_MODEL_ID = stringPreferencesKey("live_model_id")
        val CUSTOM_GEMINI_KEY = stringPreferencesKey("custom_gemini_api_key")
        val PREFERRED_BACKEND = stringPreferencesKey("preferred_backend")
        val SOVEREIGN_OVERRIDE = booleanPreferencesKey("sovereign_override_enabled")
        val AUTOMATIC_TOOL_CALLING = booleanPreferencesKey("automatic_tool_calling")
        val WIT_LEVEL = stringPreferencesKey("british_wit_level")
        val VOICE_AUTO_SPEAK = booleanPreferencesKey("voice_auto_speak")
        val HANDS_FREE_BARGE_IN = booleanPreferencesKey("hands_free_barge_in")
        val VOICE_LANGUAGE_TAG = stringPreferencesKey("voice_language_tag")
        val FLOATING_HUD_ENABLED = booleanPreferencesKey("floating_hud_enabled")
        val PROACTIVE_ALERTS_ENABLED = booleanPreferencesKey("proactive_alerts_enabled")
        val DEFAULT_WEBHOOK_BASE_URL = stringPreferencesKey("default_webhook_base_url")
        val DEFAULT_WEBHOOK_TOKEN = stringPreferencesKey("default_webhook_token")
        val DEFAULT_SSH_HOST = stringPreferencesKey("default_ssh_host")
        val DEFAULT_SSH_PORT = intPreferencesKey("default_ssh_port")
        val DEFAULT_SSH_USERNAME = stringPreferencesKey("default_ssh_username")
        val DEFAULT_SSH_PASSWORD = stringPreferencesKey("default_ssh_password")
        val DEFAULT_SSH_PRIVATE_KEY = stringPreferencesKey("default_ssh_private_key")
        val REMOTE_CAMERAS_JSON = stringPreferencesKey("remote_cameras_json")
        val GITHUB_PAT = stringPreferencesKey("github_pat")
        val GITHUB_REPO = stringPreferencesKey("github_repo")
        val CLOUD_ROUTING_PRIORITY = stringPreferencesKey("cloud_routing_priority")
        val ACTIVE_PROVIDER = stringPreferencesKey("active_cloud_provider")
        val SECONDARY_FAILOVER_PROVIDER = stringPreferencesKey("secondary_failover_provider")
        val CUSTOM_CLOUD_BASE_URL = stringPreferencesKey("custom_cloud_base_url")
        val PRIMARY_CLOUD_MODEL = stringPreferencesKey("primary_cloud_model")
        val FAST_FALLBACK_MODEL = stringPreferencesKey("fast_fallback_model")
    }

    val settingsFlow: Flow<SovereignSettings> = context.sovereignDataStore.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .map { prefs ->
        SovereignSettings(
            routingPolicy = prefs[Keys.ROUTING_POLICY]?.let { raw ->
                RoutingPolicy.entries.firstOrNull { it.name == raw }
            } ?: RoutingPolicy.AUTO,
            geminiModelId = prefs[Keys.GEMINI_MODEL_ID]?.let { SovereignSettings.normalizeGeminiModelId(it) }
                ?: SovereignSettings.DEFAULT_GEMINI_MODEL,
            liveModelId = prefs[Keys.LIVE_MODEL_ID]?.let { SovereignSettings.normalizeLiveModelId(it) }
                ?: SovereignSettings.DEFAULT_LIVE_MODEL,
            customGeminiApiKey = secretCipher.decrypt(prefs[Keys.CUSTOM_GEMINI_KEY] ?: ""),
            preferredBackend = prefs[Keys.PREFERRED_BACKEND] ?: "AUTO",
            sovereignOverrideEnabled = prefs[Keys.SOVEREIGN_OVERRIDE] ?: true,
            automaticToolCalling = prefs[Keys.AUTOMATIC_TOOL_CALLING] ?: true,
            witLevel = prefs[Keys.WIT_LEVEL]?.let { raw ->
                BritishWitLevel.entries.firstOrNull { it.name == raw }
            } ?: BritishWitLevel.DRY_SARCASM,
            voiceAutoSpeak = prefs[Keys.VOICE_AUTO_SPEAK] ?: true,
            handsFreeBargeIn = prefs[Keys.HANDS_FREE_BARGE_IN] ?: false,
            voiceLanguageTag = prefs[Keys.VOICE_LANGUAGE_TAG] ?: "th-TH",
            floatingHudEnabled = prefs[Keys.FLOATING_HUD_ENABLED] ?: false,
            proactiveAlertsEnabled = prefs[Keys.PROACTIVE_ALERTS_ENABLED] ?: true,
            defaultWebhookBaseUrl = prefs[Keys.DEFAULT_WEBHOOK_BASE_URL] ?: "",
            defaultWebhookToken = secretCipher.decrypt(prefs[Keys.DEFAULT_WEBHOOK_TOKEN] ?: ""),
            defaultSshHost = prefs[Keys.DEFAULT_SSH_HOST] ?: "",
            defaultSshPort = prefs[Keys.DEFAULT_SSH_PORT] ?: 8022,
            defaultSshUsername = prefs[Keys.DEFAULT_SSH_USERNAME] ?: "",
            defaultSshPassword = secretCipher.decrypt(prefs[Keys.DEFAULT_SSH_PASSWORD] ?: ""),
            defaultSshPrivateKey = secretCipher.decrypt(prefs[Keys.DEFAULT_SSH_PRIVATE_KEY] ?: ""),
            remoteCamerasJson = prefs[Keys.REMOTE_CAMERAS_JSON] ?: "",
            githubPat = secretCipher.decrypt(prefs[Keys.GITHUB_PAT] ?: ""),
            githubRepo = prefs[Keys.GITHUB_REPO]?.let { SovereignSettings.normalizeGitHubRepo(it) }
                ?: SovereignSettings.DEFAULT_GITHUB_REPO,
            cloudRoutingPriority = prefs[Keys.CLOUD_ROUTING_PRIORITY]?.let { raw ->
                CloudRoutingPriority.entries.firstOrNull { it.name == raw }
            } ?: CloudRoutingPriority.GEMINI_FIRST,
            activeProvider = prefs[Keys.ACTIVE_PROVIDER]?.let { raw ->
                CloudProviderPreset.entries.firstOrNull { it.name == raw }
            } ?: CloudProviderPreset.NVIDIA_NIM,
            secondaryFailoverProvider = prefs[Keys.SECONDARY_FAILOVER_PROVIDER]?.let { raw ->
                CloudProviderPreset.entries.firstOrNull { it.name == raw }
            },
            customCloudBaseUrl = normalizeCloudBaseUrl(prefs[Keys.CUSTOM_CLOUD_BASE_URL] ?: ""),
            primaryModel = normalizeCloudModelId(prefs[Keys.PRIMARY_CLOUD_MODEL] ?: ""),
            fastFallbackModel = normalizeCloudModelId(prefs[Keys.FAST_FALLBACK_MODEL] ?: ""),
            providerApiKeyAvailability = CloudProviderPreset.entries.associate { provider ->
                provider.name to secretCipher.decrypt(prefs[providerApiKeyPreference(provider)] ?: "").isNotBlank()
            },
            providerModelCache = CloudProviderPreset.entries.associate { provider ->
                val models = runCatching {
                    kotlinx.serialization.json.Json.parseToJsonElement(
                        prefs[providerModelCachePreference(provider)] ?: "[]"
                    ).jsonArray.mapNotNull { item ->
                        item.jsonPrimitive.contentOrNull?.let(::normalizeCloudModelId)
                            ?.takeIf(String::isNotBlank)
                    }
                }.getOrDefault(emptyList())
                provider.name to models
            }
        )
    }

    suspend fun currentSettings(): SovereignSettings = settingsFlow.first()

    suspend fun setRoutingPolicy(policy: RoutingPolicy) {
        context.sovereignDataStore.edit { it[Keys.ROUTING_POLICY] = policy.name }
    }

    suspend fun setGeminiModelId(modelId: String) {
        context.sovereignDataStore.edit {
            it[Keys.GEMINI_MODEL_ID] = SovereignSettings.normalizeGeminiModelId(modelId)
        }
    }

    suspend fun setLiveModelId(modelId: String) {
        context.sovereignDataStore.edit {
            it[Keys.LIVE_MODEL_ID] = SovereignSettings.normalizeLiveModelId(modelId)
        }
    }

    suspend fun setCustomGeminiApiKey(apiKey: String) {
        context.sovereignDataStore.edit { it[Keys.CUSTOM_GEMINI_KEY] = secretCipher.encrypt(apiKey.trim()) }
    }

    suspend fun setPreferredBackend(backend: String) {
        context.sovereignDataStore.edit { it[Keys.PREFERRED_BACKEND] = backend.uppercase().takeIf { value -> value in setOf("AUTO", "CPU", "GPU") } ?: "AUTO" }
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

    suspend fun setProactiveAlertsEnabled(enabled: Boolean) {
        context.sovereignDataStore.edit { it[Keys.PROACTIVE_ALERTS_ENABLED] = enabled }
    }

    suspend fun setSovereignOverrideEnabled(enabled: Boolean) {
        context.sovereignDataStore.edit {
            it[Keys.SOVEREIGN_OVERRIDE] = enabled
            it[Keys.AUTOMATIC_TOOL_CALLING] = enabled
        }
    }

    suspend fun setWebhookBridgeConfig(baseUrl: String, bearerToken: String) {
        context.sovereignDataStore.edit {
            it[Keys.DEFAULT_WEBHOOK_BASE_URL] = baseUrl.trim().trimEnd('/')
            it[Keys.DEFAULT_WEBHOOK_TOKEN] = secretCipher.encrypt(bearerToken.trim())
        }
    }

    suspend fun setSshBridgeConfig(
        host: String,
        port: Int,
        username: String,
        password: String,
        privateKey: String = ""
    ) {
        context.sovereignDataStore.edit {
            it[Keys.DEFAULT_SSH_HOST] = host.trim()
            it[Keys.DEFAULT_SSH_PORT] = port.coerceIn(1, 65535)
            it[Keys.DEFAULT_SSH_USERNAME] = username.trim()
            it[Keys.DEFAULT_SSH_PASSWORD] = secretCipher.encrypt(password)
            it[Keys.DEFAULT_SSH_PRIVATE_KEY] = secretCipher.encrypt(privateKey.trim())
        }
    }

    suspend fun setRemoteCamerasJson(json: String) {
        context.sovereignDataStore.edit {
            it[Keys.REMOTE_CAMERAS_JSON] = json
        }
    }

    suspend fun setCloudProviderApiKey(provider: CloudProviderPreset, apiKey: String) {
        context.sovereignDataStore.edit {
            it[providerApiKeyPreference(provider)] = secretCipher.encrypt(apiKey.trim())
        }
    }

    suspend fun getCloudProviderApiKey(provider: CloudProviderPreset): String =
        secretCipher.decrypt(
            context.sovereignDataStore.data.first()[providerApiKeyPreference(provider)] ?: ""
        )

    suspend fun setCloudRoutingPriority(priority: CloudRoutingPriority) {
        context.sovereignDataStore.edit { it[Keys.CLOUD_ROUTING_PRIORITY] = priority.name }
    }

    suspend fun setActiveProvider(provider: CloudProviderPreset) {
        context.sovereignDataStore.edit { it[Keys.ACTIVE_PROVIDER] = provider.name }
    }

    suspend fun setSecondaryFailoverProvider(provider: CloudProviderPreset?) {
        context.sovereignDataStore.edit {
            if (provider == null) it.remove(Keys.SECONDARY_FAILOVER_PROVIDER)
            else it[Keys.SECONDARY_FAILOVER_PROVIDER] = provider.name
        }
    }

    suspend fun setCustomCloudBaseUrl(baseUrl: String) {
        context.sovereignDataStore.edit {
            it[Keys.CUSTOM_CLOUD_BASE_URL] = normalizeCloudBaseUrl(baseUrl)
        }
    }

    suspend fun setPrimaryModel(modelId: String) {
        context.sovereignDataStore.edit {
            it[Keys.PRIMARY_CLOUD_MODEL] = normalizeCloudModelId(modelId)
        }
    }

    suspend fun setFastFallbackModel(modelId: String) {
        context.sovereignDataStore.edit {
            it[Keys.FAST_FALLBACK_MODEL] = normalizeCloudModelId(modelId)
        }
    }

    suspend fun setProviderModelCache(provider: CloudProviderPreset, modelIds: List<String>) {
        val normalized = modelIds.map(::normalizeCloudModelId).filter(String::isNotBlank).distinct()
        context.sovereignDataStore.edit {
            it[providerModelCachePreference(provider)] = kotlinx.serialization.json.JsonArray(
                normalized.map { model -> kotlinx.serialization.json.JsonPrimitive(model) }
            ).toString()
        }
    }

    suspend fun setGitHubEvolutionConfig(pat: String, repo: String) {
        context.sovereignDataStore.edit {
            it[Keys.GITHUB_PAT] = secretCipher.encrypt(pat.trim())
            it[Keys.GITHUB_REPO] = SovereignSettings.normalizeGitHubRepo(repo)
        }
    }
}
