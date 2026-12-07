package app.rianstudio.norvel.chat

import kotlinx.coroutines.flow.Flow
import okhttp3.Call

private const val DEEPSEEK_ENDPOINT = "https://api.deepseek.com/chat/completions"
private const val DEFAULT_DEEPSEEK_MODEL = "deepseek-flash"

internal class DeepSeekChat(
    calls: Call.Factory = sharedModelHttp,
    modelId: String = DEFAULT_DEEPSEEK_MODEL,
) : TextModel {
    private val delegate = OpenAICompatibleChat(
        endpoint = DEEPSEEK_ENDPOINT,
        modelId = modelId,
        maxTokens = if (modelId == DEFAULT_DEEPSEEK_MODEL) 1_024 else 4_096,
        useMaxCompletionTokens = false,
        disableThinking = (modelId == DEFAULT_DEEPSEEK_MODEL),
        includeStreamUsage = false,
        calls = calls,
    )

    override fun stream(key: String, messages: List<ModelMessage>): Flow<ModelEvent> =
        delegate.stream(key, messages)
}
