package app.rianstudio.norvel.chat

import okhttp3.Call

internal enum class ProviderProtocol {
    OPENAI_COMPATIBLE,
    GEMINI,
    ANTHROPIC,
}

private val MODEL_ID_PATTERN = Regex("^[A-Za-z0-9._:/+-]+$")

internal fun validModelId(id: String): Boolean {
    val trimmed = id.trim()
    if (trimmed != id || trimmed.length !in 1..128) return false
    if (trimmed.contains("..") || trimmed.startsWith('/') || trimmed.endsWith('/')) return false
    return MODEL_ID_PATTERN.matches(trimmed)
}

internal enum class ModelProvider(
    val label: String,
    val keyLabel: String,
    val defaultModelId: String,
    val protocol: ProviderProtocol,
    val chatUrl: String,
    val modelsUrl: String,
    val verifyUrl: String? = null,
    val useMaxCompletionTokens: Boolean = false,
) {
    DEEPSEEK(
        label = "DeepSeek",
        keyLabel = "DeepSeek API Key",
        defaultModelId = "deepseek-flash",
        protocol = ProviderProtocol.OPENAI_COMPATIBLE,
        chatUrl = "https://api.deepseek.com/chat/completions",
        modelsUrl = "https://api.deepseek.com/models",
    ),
    GOOGLE_AI_STUDIO(
        label = "Google AI Studio",
        keyLabel = "Google AI Studio API Key",
        defaultModelId = GEMINI_MODEL,
        protocol = ProviderProtocol.GEMINI,
        chatUrl = "https://generativelanguage.googleapis.com/v1beta/models",
        modelsUrl = "https://generativelanguage.googleapis.com/v1beta/models?pageSize=100",
    ),
    OPENAI(
        label = "OpenAI",
        keyLabel = "OpenAI API Key",
        defaultModelId = "gpt-4o-mini",
        protocol = ProviderProtocol.OPENAI_COMPATIBLE,
        chatUrl = "https://api.openai.com/v1/chat/completions",
        modelsUrl = "https://api.openai.com/v1/models",
        useMaxCompletionTokens = true,
    ),
    ANTHROPIC(
        label = "Anthropic",
        keyLabel = "Anthropic API Key",
        defaultModelId = "claude-sonnet-4-5",
        protocol = ProviderProtocol.ANTHROPIC,
        chatUrl = "https://api.anthropic.com/v1/messages",
        modelsUrl = "https://api.anthropic.com/v1/models?limit=100",
    ),
    XAI(
        label = "xAI (Grok)",
        keyLabel = "xAI API Key",
        defaultModelId = "grok-4",
        protocol = ProviderProtocol.OPENAI_COMPATIBLE,
        chatUrl = "https://api.x.ai/v1/chat/completions",
        modelsUrl = "https://api.x.ai/v1/models",
    ),
    QWEN(
        label = "Qwen",
        keyLabel = "Qwen API Key",
        defaultModelId = "qwen-plus",
        protocol = ProviderProtocol.OPENAI_COMPATIBLE,
        chatUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
        modelsUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1/models",
    ),
    MOONSHOT(
        label = "Moonshot (Kimi)",
        keyLabel = "Moonshot API Key",
        defaultModelId = "moonshot-v1-8k",
        protocol = ProviderProtocol.OPENAI_COMPATIBLE,
        chatUrl = "https://api.moonshot.cn/v1/chat/completions",
        modelsUrl = "https://api.moonshot.cn/v1/models",
    ),
    ZHIPU(
        label = "Zhipu (GLM)",
        keyLabel = "Zhipu API Key",
        defaultModelId = "glm-4-flash",
        protocol = ProviderProtocol.OPENAI_COMPATIBLE,
        chatUrl = "https://open.bigmodel.cn/api/paas/v4/chat/completions",
        modelsUrl = "https://open.bigmodel.cn/api/paas/v4/models",
    ),
    OPENROUTER(
        label = "OpenRouter",
        keyLabel = "OpenRouter API Key",
        defaultModelId = "openai/gpt-4o-mini",
        protocol = ProviderProtocol.OPENAI_COMPATIBLE,
        chatUrl = "https://openrouter.ai/api/v1/chat/completions",
        modelsUrl = "https://openrouter.ai/api/v1/models",
        verifyUrl = "https://openrouter.ai/api/v1/auth/key",
    );

    val modelId: String get() = defaultModelId
    val displayName: String get() = displayNameFor(defaultModelId)
    val supportsImages: Boolean get() = supportsImagesFor(defaultModelId)

    fun displayNameFor(modelId: String): String {
        val clean = modelId.trim().ifEmpty { defaultModelId }
        return "$label ($clean)".take(128)
    }

    fun supportsImagesFor(modelId: String): Boolean {
        val id = modelId.lowercase()
        return when (this) {
            GOOGLE_AI_STUDIO, ANTHROPIC -> true
            DEEPSEEK -> false
            OPENAI -> id.startsWith("gpt-4o") || id.startsWith("gpt-4.1") ||
                id.startsWith("gpt-4.5") || id.startsWith("gpt-5") ||
                id.startsWith("chatgpt-4o") || id.startsWith("o1") ||
                id.startsWith("o3") || id.startsWith("o4")
            XAI -> id.contains("vision") || id.startsWith("grok-4")
            QWEN -> id.contains("vl") || id.contains("omni")
            MOONSHOT -> id.contains("vision") || id.contains("vl") || id.contains("kimi-k2.5")
            ZHIPU -> id.contains("4v") || id.contains("4.5v") || id.contains("4.6v") ||
                id.contains("vision") || id.contains("vl")
            OPENROUTER -> id.contains("vision") || id.contains("vl") ||
                id.contains("gemini") || id.contains("claude") ||
                id.contains("gpt-4o") || id.contains("gpt-4.1") ||
                id.contains("gpt-5") || id.contains("grok-4")
        }
    }

    fun createModel(modelId: String = defaultModelId, calls: Call.Factory = sharedModelHttp): TextModel {
        val chosen = modelId.trim().ifEmpty { defaultModelId }
        require(validModelId(chosen))
        return when (this) {
            DEEPSEEK -> DeepSeekChat(calls = calls, modelId = chosen)
            GOOGLE_AI_STUDIO -> GeminiChat(calls = calls, modelId = chosen)
            ANTHROPIC -> AnthropicChat(calls = calls, modelId = chosen)
            OPENAI, XAI, QWEN, MOONSHOT, ZHIPU, OPENROUTER -> OpenAICompatibleChat(
                endpoint = chatUrl,
                modelId = chosen,
                maxTokens = 4_096,
                useMaxCompletionTokens = useMaxCompletionTokens,
                disableThinking = false,
                includeStreamUsage = true,
                calls = calls,
            )
        }
    }
}
