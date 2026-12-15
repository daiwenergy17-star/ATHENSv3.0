package com.example.core.ai

enum class WireProtocol { OPENAI_COMPATIBLE, ANTHROPIC_MESSAGES }

enum class CloudRoutingPriority { GEMINI_FIRST, UNIVERSAL_HUB_FIRST }

enum class CloudProviderPreset(
    val displayName: String,
    val defaultBaseUrl: String,
    val wireProtocol: WireProtocol,
    val requiresApiKey: Boolean = true
) {
    NVIDIA_NIM("NVIDIA NIM", "https://integrate.api.nvidia.com/v1", WireProtocol.OPENAI_COMPATIBLE),
    OPENROUTER("OpenRouter", "https://openrouter.ai/api/v1", WireProtocol.OPENAI_COMPATIBLE),
    OPENAI("OpenAI", "https://api.openai.com/v1", WireProtocol.OPENAI_COMPATIBLE),
    ANTHROPIC("Anthropic", "https://api.anthropic.com/v1", WireProtocol.ANTHROPIC_MESSAGES),
    DEEPSEEK("DeepSeek", "https://api.deepseek.com/v1", WireProtocol.OPENAI_COMPATIBLE),
    GROQ("Groq", "https://api.groq.com/openai/v1", WireProtocol.OPENAI_COMPATIBLE),
    XAI_GROK("xAI Grok", "https://api.x.ai/v1", WireProtocol.OPENAI_COMPATIBLE),
    MISTRAL("Mistral", "https://api.mistral.ai/v1", WireProtocol.OPENAI_COMPATIBLE),
    CEREBRAS("Cerebras", "https://api.cerebras.ai/v1", WireProtocol.OPENAI_COMPATIBLE),
    SAMBANOVA("SambaNova", "https://api.sambanova.ai/v1", WireProtocol.OPENAI_COMPATIBLE),
    GITHUB_MODELS("GitHub Models", "https://models.inference.ai.azure.com", WireProtocol.OPENAI_COMPATIBLE),
    CUSTOM_OPENAI("Custom OpenAI-compatible", "", WireProtocol.OPENAI_COMPATIBLE, requiresApiKey = false);

    val defaultModel: String
        get() = when (this) {
            NVIDIA_NIM -> "meta/llama-3.3-70b-instruct"
            OPENROUTER -> "openai/gpt-4o-mini"
            OPENAI -> "gpt-4o-mini"
            ANTHROPIC -> "claude-3-5-haiku-latest"
            DEEPSEEK -> "deepseek-chat"
            GROQ -> "llama-3.3-70b-versatile"
            XAI_GROK -> "grok-3-mini"
            MISTRAL -> "mistral-small-latest"
            CEREBRAS -> "llama-3.3-70b"
            SAMBANOVA -> "Meta-Llama-3.3-70B-Instruct"
            GITHUB_MODELS -> "gpt-4o-mini"
            CUSTOM_OPENAI -> ""
        }

    fun resolveBaseUrl(customBaseUrl: String = ""): String =
        normalizeCloudBaseUrl(if (this == CUSTOM_OPENAI) customBaseUrl else defaultBaseUrl)
}

fun normalizeCloudBaseUrl(raw: String): String = raw.trim().trimEnd('/')

fun normalizeCloudModelId(raw: String): String = raw.trim()
