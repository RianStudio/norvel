package app.rianstudio.norvel.chat

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.flow.Flow
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.Request

private const val DEFAULT_MANAGED_MAX_TOKENS = 4_096

internal class ManagedGatewayChat(
    private val endpointUrl: HttpUrl,
    private val modelId: String,
    private val calls: Call.Factory,
    private val maxTokens: Int = DEFAULT_MANAGED_MAX_TOKENS,
) : TextModel {
    init {
        require(validModelId(modelId))
        require(maxTokens > 0)
    }

    override fun stream(key: String, messages: List<ModelMessage>): Flow<ModelEvent> =
        streamSseEvents(calls, request(messages), ::openAiCompatibleStatusIssue, ::readOpenAiCompatibleEvents)

    private fun request(messages: List<ModelMessage>): Request {
        val payload = JsonObject().apply {
            addProperty("model", modelId)
            addProperty("stream", true)
            addProperty("max_tokens", maxTokens)
            add("messages", JsonArray().apply {
                for (message in messages) {
                    add(JsonObject().apply {
                        addProperty("role", message.role)
                        if (message.images.isEmpty()) {
                            addProperty("content", message.content)
                        } else {
                            add("content", JsonArray().apply {
                                add(JsonObject().apply {
                                    addProperty("type", "text")
                                    addProperty("text", message.content)
                                })
                                for (image in message.images) {
                                    add(JsonObject().apply {
                                        addProperty("type", "image_url")
                                        add("image_url", JsonObject().apply {
                                            addProperty("url", "data:${image.mimeType};base64,${image.base64Data}")
                                        })
                                    })
                                }
                            })
                        }
                    })
                }
            })
        }
        return Request.Builder()
            .url(endpointUrl)
            .header("Accept", "text/event-stream")
            .post(singleUseJsonBody(payload))
            .build()
    }
}
