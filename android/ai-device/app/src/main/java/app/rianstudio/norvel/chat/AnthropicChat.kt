package app.rianstudio.norvel.chat

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.flow.Flow
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response
import okio.BufferedSource

internal const val ANTHROPIC_API_VERSION = "2023-06-01"
private const val ANTHROPIC_MESSAGES_ENDPOINT = "https://api.anthropic.com/v1/messages"
private const val DEFAULT_ANTHROPIC_MODEL = "claude-sonnet-4-5"
private const val MAX_OUTPUT_TOKENS = 4_096
private const val MAX_ERROR_BODY_BYTES = 4_096L

internal class AnthropicChat(
    private val calls: Call.Factory = sharedModelHttp,
    private val modelId: String = DEFAULT_ANTHROPIC_MODEL,
) : TextModel {
    init {
        require(validModelId(modelId))
    }

    override fun stream(key: String, messages: List<ModelMessage>): Flow<ModelEvent> =
        streamSseEvents(calls, request(key, messages), ::anthropicStatusIssue, ::readEvents)

    private fun request(key: String, messages: List<ModelMessage>): Request {
        val systemParts = mutableListOf<String>()
        val conversationGroups = mutableListOf<Pair<String, MutableList<JsonObject>>>()
        for (message in messages) {
            when (message.role) {
                "system" -> systemParts += message.content
                "user", "assistant" -> {
                    val last = conversationGroups.lastOrNull()
                    val group = if (last != null && last.first == message.role) {
                        last.second
                    } else {
                        mutableListOf<JsonObject>().also { conversationGroups += message.role to it }
                    }
                    group += JsonObject().apply {
                        addProperty("type", "text")
                        addProperty("text", message.content)
                    }
                    for (image in message.images) {
                        group += JsonObject().apply {
                            addProperty("type", "image")
                            add("source", JsonObject().apply {
                                addProperty("type", "base64")
                                addProperty("media_type", image.mimeType)
                                addProperty("data", image.base64Data)
                            })
                        }
                    }
                }
                else -> throw IllegalArgumentException("Unsupported message role: ${message.role}")
            }
        }
        val payload = JsonObject().apply {
            addProperty("model", modelId)
            addProperty("max_tokens", MAX_OUTPUT_TOKENS)
            addProperty("stream", true)
            val systemText = systemParts.joinToString("\n\n")
            if (systemText.isNotEmpty()) {
                addProperty("system", systemText)
            }
            add("messages", JsonArray().apply {
                for ((role, contentBlocks) in conversationGroups) {
                    add(JsonObject().apply {
                        addProperty("role", role)
                        add("content", JsonArray().apply {
                            for (block in contentBlocks) add(block)
                        })
                    })
                }
            })
        }
        return Request.Builder().url(ANTHROPIC_MESSAGES_ENDPOINT)
            .header("x-api-key", key)
            .header("anthropic-version", ANTHROPIC_API_VERSION)
            .header("Accept", "text/event-stream")
            .post(singleUseJsonBody(payload))
            .build()
    }
}

internal fun anthropicStatusIssue(response: Response): ChatIssue {
    return when (response.code) {
        401, 403 -> ChatIssue.AUTHENTICATION
        402 -> ChatIssue.BALANCE
        429 -> ChatIssue.RATE_LIMIT
        529 -> ChatIssue.INSUFFICIENT_RESOURCES
        408, 504 -> ChatIssue.TIMEOUT
        400 -> {
            val bodyText = runCatching {
                val source = response.body.source()
                source.request(MAX_ERROR_BODY_BYTES)
                val count = minOf(source.buffer.size, MAX_ERROR_BODY_BYTES)
                if (count > 0L) source.readUtf8(count) else null
            }.getOrNull()
            val message = bodyText?.let { runCatching { parseJsonObject(it) }.getOrNull() }
                ?.get("error")?.takeIf { it.isJsonObject }?.asJsonObject
                ?.optionalString("message")?.lowercase()
            if (message != null && (message.contains("credit balance") || message.contains("insufficient balance"))) {
                ChatIssue.BALANCE
            } else {
                ChatIssue.PROVIDER
            }
        }
        else -> ChatIssue.PROVIDER
    }
}

private fun readEvents(source: BufferedSource, emit: (ModelEvent) -> Boolean) {
    var replyBytes = 0
    var stopReason: String? = null
    var inputTokens: Int? = null
    var cachedInputTokens: Int? = null
    var outputTokens: Int? = null
    var finishedStream = false

    readSseEvents(source) { payload ->
        val chunk = parseJsonObject(payload)
        when (chunk.optionalString("type")) {
            "message_start" -> {
                val msg = chunk.get("message")?.takeIf { it.isJsonObject }?.asJsonObject
                val usage = msg?.get("usage")?.takeIf { it.isJsonObject }?.asJsonObject
                val baseInput = usage?.optionalNonNegativeInt("input_tokens")
                val cacheRead = usage?.optionalNonNegativeInt("cache_read_input_tokens")
                val cacheCreated = usage?.optionalNonNegativeInt("cache_creation_input_tokens")
                if (baseInput != null) {
                    val totalInput = baseInput.toLong() + (cacheRead ?: 0) + (cacheCreated ?: 0)
                    if (totalInput <= Int.MAX_VALUE) {
                        inputTokens = totalInput.toInt()
                        if (cacheRead != null && cacheRead <= totalInput) {
                            cachedInputTokens = cacheRead
                        }
                    }
                }
            }
            "content_block_delta" -> {
                if (stopReason != null) throw ChatFailure(ChatIssue.INVALID_RESPONSE)
                val delta = chunk.get("delta")?.takeIf { it.isJsonObject }?.asJsonObject
                    ?: throw ChatFailure(ChatIssue.INVALID_RESPONSE)
                if (delta.optionalString("type") == "text_delta") {
                    val text = delta.optionalString("text").orEmpty()
                    if (text.isNotEmpty()) {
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
                    }
                }
            }
            "message_delta" -> {
                val delta = chunk.get("delta")?.takeIf { it.isJsonObject }?.asJsonObject
                    ?: throw ChatFailure(ChatIssue.INVALID_RESPONSE)
                val reason = delta.optionalString("stop_reason")
                if (reason != null) {
                    if (reason == "refusal") throw ChatFailure(ChatIssue.FILTERED)
                    stopReason = reason
                }
                val usage = chunk.get("usage")?.takeIf { it.isJsonObject }?.asJsonObject
                usage?.optionalNonNegativeInt("output_tokens")?.let { outputTokens = it }
            }
            "message_stop" -> {
                val usage = if (inputTokens != null && outputTokens != null) {
                    ModelUsage(inputTokens!!, outputTokens!!, cachedInputTokens)
                } else {
                    null
                }
                when (stopReason) {
                    "end_turn", "stop_sequence" -> {
                        if (replyBytes == 0) throw ChatFailure(ChatIssue.INVALID_RESPONSE)
                        emit(ModelEvent.Finish(usage = usage))
                    }
                    "max_tokens" -> emit(ModelEvent.Finish(limited = true, usage = usage))
                    null -> throw ChatFailure(ChatIssue.INVALID_RESPONSE)
                    else -> throw ChatFailure(ChatIssue.PROVIDER)
                }
                finishedStream = true
                return@readSseEvents false
            }
            "error" -> {
                val err = chunk.get("error")?.takeIf { it.isJsonObject }?.asJsonObject
                val issue = when (err?.optionalString("type")) {
                    "authentication_error", "permission_error" -> ChatIssue.AUTHENTICATION
                    "rate_limit_error" -> ChatIssue.RATE_LIMIT
                    "overloaded_error" -> ChatIssue.INSUFFICIENT_RESOURCES
                    else -> ChatIssue.PROVIDER
                }
                throw ChatFailure(issue)
            }
            "ping", "content_block_start", "content_block_stop" -> Unit
            null -> throw ChatFailure(ChatIssue.INVALID_RESPONSE)
            else -> Unit
        }
        true
    }
    if (!finishedStream) throw ChatFailure(ChatIssue.INVALID_RESPONSE)
}
