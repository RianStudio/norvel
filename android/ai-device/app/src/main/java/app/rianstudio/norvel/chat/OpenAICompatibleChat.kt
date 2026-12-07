package app.rianstudio.norvel.chat

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.flow.Flow
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response
import okio.BufferedSource

private const val DEFAULT_OPENAI_COMPAT_MAX_TOKENS = 4_096
private const val OPENAI_COMPAT_ERROR_BYTES = 4_096L

internal class OpenAICompatibleChat(
    private val endpoint: String,
    private val modelId: String,
    private val maxTokens: Int = DEFAULT_OPENAI_COMPAT_MAX_TOKENS,
    private val useMaxCompletionTokens: Boolean = false,
    private val disableThinking: Boolean = false,
    private val includeStreamUsage: Boolean = false,
    private val calls: Call.Factory = sharedModelHttp,
) : TextModel {
    init {
        require(validModelId(modelId))
        require(maxTokens > 0)
    }

    override fun stream(key: String, messages: List<ModelMessage>): Flow<ModelEvent> =
        streamSseEvents(calls, request(key, messages), ::openAiCompatibleStatusIssue, ::readOpenAiCompatibleEvents)

    private fun request(key: String, messages: List<ModelMessage>): Request {
        val payload = JsonObject().apply {
            addProperty("model", modelId)
            addProperty("stream", true)
            if (useMaxCompletionTokens) {
                addProperty("max_completion_tokens", maxTokens)
            } else {
                addProperty("max_tokens", maxTokens)
            }
            if (disableThinking) {
                add("thinking", JsonObject().apply { addProperty("type", "disabled") })
            }
            if (includeStreamUsage) {
                add("stream_options", JsonObject().apply { addProperty("include_usage", true) })
            }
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
        return Request.Builder().url(endpoint)
            .header("Authorization", "Bearer $key")
            .header("Accept", "text/event-stream")
            .post(singleUseJsonBody(payload))
            .build()
    }
}

internal fun openAiCompatibleStatusIssue(response: Response): ChatIssue {
    if (response.code == 400) {
        val errorBody = runCatching {
            val source = response.body.source()
            source.request(OPENAI_COMPAT_ERROR_BYTES)
            val count = minOf(source.buffer.size, OPENAI_COMPAT_ERROR_BYTES)
            if (count > 0L) source.readUtf8(count) else null
        }.getOrNull()
        val json = errorBody?.let { runCatching { parseJsonObject(it) }.getOrNull() }
        val err = json?.get("error")?.takeIf { it.isJsonObject }?.asJsonObject
        val code = err?.get("code")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.lowercase()
        val type = err?.get("type")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.lowercase()
        if (code == "invalid_api_key" || type == "authentication_error" || type == "invalid_api_key") {
            return ChatIssue.AUTHENTICATION
        }
    }
    return baseStatusIssue(response.code)
}

internal fun readOpenAiCompatibleEvents(source: BufferedSource, emit: (ModelEvent) -> Boolean) {
    var replyBytes = 0
    var finish: String? = null
    var usage: ModelUsage? = null
    var finishedStream = false
    readSseEvents(source) { payload ->
        if (payload == "[DONE]") {
            when (finish) {
                "stop" -> {
                    if (replyBytes == 0) throw ChatFailure(ChatIssue.INVALID_RESPONSE)
                    emit(ModelEvent.Finish(usage = usage))
                }
                "length" -> emit(ModelEvent.Finish(limited = true, usage = usage))
                null -> throw ChatFailure(ChatIssue.INVALID_RESPONSE)
                else -> throw ChatFailure(ChatIssue.PROVIDER)
            }
            finishedStream = true
            return@readSseEvents false
        }

        val chunk = parseJsonObject(payload)
        val choicesEl = chunk.get("choices")
        if (choicesEl == null || !choicesEl.isJsonArray) throw ChatFailure(ChatIssue.INVALID_RESPONSE)
        val choices = choicesEl.asJsonArray
        if (choices.isEmpty) {
            if (finish != null) chunk.reportedOpenAiUsage()?.let { usage = it }
            return@readSseEvents true
        }
        val choice = choices.singleOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            ?: throw ChatFailure(ChatIssue.INVALID_RESPONSE)
        if (finish != null) throw ChatFailure(ChatIssue.INVALID_RESPONSE)
        finish = choice.optionalString("finish_reason")
        when (finish) {
            "content_filter" -> throw ChatFailure(ChatIssue.FILTERED)
            "aborted" -> throw ChatFailure(ChatIssue.PROVIDER_INTERRUPTED)
            "insufficient_system_resource" -> throw ChatFailure(ChatIssue.INSUFFICIENT_RESOURCES)
        }
        if (finish != null) usage = chunk.reportedOpenAiUsage()
        val delta = choice.get("delta")?.takeIf { it.isJsonObject }?.asJsonObject
            ?: throw ChatFailure(ChatIssue.INVALID_RESPONSE)
        val text = delta.optionalString("content").orEmpty()
        if (text.isEmpty()) return@readSseEvents true
        replyBytes += utf8Size(text)
        if (replyBytes > MAX_REPLY_BYTES) {
            emit(ModelEvent.Finish(limited = true))
            finishedStream = true
            return@readSseEvents false
        }
        if (!emit(ModelEvent.Text(text))) {
            finishedStream = true
            return@readSseEvents false
        }
        true
    }
    if (!finishedStream) throw ChatFailure(ChatIssue.INVALID_RESPONSE)
}

private fun JsonObject.reportedOpenAiUsage(): ModelUsage? {
    val usage = get("usage")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
    val input = usage.optionalNonNegativeInt("prompt_tokens") ?: return null
    val output = usage.optionalNonNegativeInt("completion_tokens") ?: return null
    val total = usage.optionalNonNegativeInt("total_tokens") ?: return null
    if (input.toLong() + output != total.toLong()) {
        val outputDetails = usage.get("completion_tokens_details")?.takeIf { it.isJsonObject }?.asJsonObject
        val reasoning = outputDetails?.optionalNonNegativeInt("reasoning_tokens")
        val validWithReasoning = reasoning != null && input.toLong() + output + reasoning == total.toLong()
        if (!validWithReasoning) return null
    }
    val hit = usage.optionalNonNegativeInt("prompt_cache_hit_tokens")
    val miss = usage.optionalNonNegativeInt("prompt_cache_miss_tokens")
    val deepSeekCached = hit?.takeIf { miss != null && it.toLong() + miss == input.toLong() }
    val promptDetails = usage.get("prompt_tokens_details")?.takeIf { it.isJsonObject }?.asJsonObject
    val openAiCached = promptDetails?.optionalNonNegativeInt("cached_tokens")?.takeIf { it <= input }
    return ModelUsage(input, output, deepSeekCached ?: openAiCached)
}
