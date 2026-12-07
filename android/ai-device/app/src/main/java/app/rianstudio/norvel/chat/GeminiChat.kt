package app.rianstudio.norvel.chat

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.flow.Flow
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response
import okio.BufferedSource

internal const val GEMINI_MODEL = "gemini-3.8-flash"
private const val GEMINI_MODELS_BASE = "https://generativelanguage.googleapis.com/v1beta/models"
private const val MAX_OUTPUT_TOKENS = 4_096
private const val MAX_ERROR_BODY_BYTES = 8_192L

private val AUTH_ERROR_REASONS = setOf("API_KEY_INVALID", "API_KEY_EXPIRED", "API_KEY_NOT_FOUND")
private val FILTERED_FINISH_REASONS = setOf(
    "SAFETY",
    "RECITATION",
    "LANGUAGE",
    "BLOCKLIST",
    "PROHIBITED_CONTENT",
    "SPII",
    "IMAGE_SAFETY",
    "IMAGE_PROHIBITED_CONTENT",
    "IMAGE_RECITATION",
)

internal class GeminiChat(
    private val calls: Call.Factory = sharedModelHttp,
    private val modelId: String = GEMINI_MODEL,
) : TextModel {
    init {
        require(validModelId(modelId))
    }

    override fun stream(key: String, messages: List<ModelMessage>): Flow<ModelEvent> =
        streamSseEvents(calls, request(key, messages), ::geminiStatusIssue, ::readEvents)

    private fun request(key: String, messages: List<ModelMessage>): Request {
        val systemParts = mutableListOf<String>()
        val conversationGroups = mutableListOf<Pair<String, MutableList<JsonObject>>>()
        for (message in messages) {
            when (message.role) {
                "system" -> systemParts += message.content
                "user", "assistant" -> {
                    val mappedRole = if (message.role == "user") "user" else "model"
                    val last = conversationGroups.lastOrNull()
                    val group = if (last != null && last.first == mappedRole) {
                        last.second
                    } else {
                        mutableListOf<JsonObject>().also { conversationGroups += mappedRole to it }
                    }
                    group += JsonObject().apply { addProperty("text", message.content) }
                    for (image in message.images) {
                        group += JsonObject().apply {
                            add("inlineData", JsonObject().apply {
                                addProperty("mimeType", image.mimeType)
                                addProperty("data", image.base64Data)
                            })
                        }
                    }
                }
                else -> throw IllegalArgumentException("Unsupported message role: ${message.role}")
            }
        }
        val payload = JsonObject().apply {
            val systemText = systemParts.joinToString("\n\n")
            if (systemText.isNotEmpty()) {
                add("systemInstruction", JsonObject().apply {
                    add("parts", JsonArray().apply {
                        add(JsonObject().apply { addProperty("text", systemText) })
                    })
                })
            }
            add("contents", JsonArray().apply {
                for ((role, parts) in conversationGroups) {
                    add(JsonObject().apply {
                        addProperty("role", role)
                        add("parts", JsonArray().apply {
                            for (part in parts) {
                                add(part)
                            }
                        })
                    })
                }
            })
            add("generationConfig", JsonObject().apply {
                addProperty("maxOutputTokens", MAX_OUTPUT_TOKENS)
                if (modelId.startsWith("gemini-3")) {
                    add("thinkingConfig", JsonObject().apply {
                        addProperty("thinkingLevel", "low")
                    })
                }
            })
        }
        val cleanModel = modelId.removePrefix("models/")
        return Request.Builder().url("$GEMINI_MODELS_BASE/$cleanModel:streamGenerateContent?alt=sse")
            .header("x-goog-api-key", key)
            .header("Accept", "text/event-stream")
            .post(singleUseJsonBody(payload))
            .build()
    }
}

internal fun geminiStatusIssue(response: Response): ChatIssue =
    if (response.code == 400 && isInvalidKeyResponse(response)) ChatIssue.AUTHENTICATION
    else baseStatusIssue(response.code)

private fun isInvalidKeyResponse(response: Response): Boolean {
    val bodyText = runCatching {
        val source = response.body.source()
        source.request(MAX_ERROR_BODY_BYTES)
        val count = minOf(source.buffer.size, MAX_ERROR_BODY_BYTES)
        if (count > 0L) source.readUtf8(count) else null
    }.getOrNull() ?: return false
    val json = runCatching { parseJsonObject(bodyText) }.getOrNull() ?: return false
    val error = json.get("error")?.takeIf { it.isJsonObject }?.asJsonObject ?: return false
    val status = error.get("status")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
    if (status == "UNAUTHENTICATED") return true
    val details = error.get("details")?.takeIf { it.isJsonArray }?.asJsonArray ?: return false
    return details.any { item ->
        val obj = item.takeIf { it.isJsonObject }?.asJsonObject ?: return@any false
        val reason = obj.get("reason")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        reason in AUTH_ERROR_REASONS
    }
}

private fun readEvents(source: BufferedSource, emit: (ModelEvent) -> Boolean) {
    var replyBytes = 0
    var finish: String? = null
    var usage: ModelUsage? = null
    var stoppedEarly = false

    readSseEvents(source) { payload ->
        val chunk = parseJsonObject(payload)
        val feedback = chunk.get("promptFeedback")?.takeIf { !it.isJsonNull }
        if (feedback != null) {
            val feedbackObj = feedback.takeIf { it.isJsonObject }?.asJsonObject
                ?: throw ChatFailure(ChatIssue.INVALID_RESPONSE)
            val blockReason = feedbackObj.optionalString("blockReason")
            if (blockReason != null && blockReason != "BLOCK_REASON_UNSPECIFIED") {
                throw ChatFailure(ChatIssue.FILTERED)
            }
        }

        chunk.reportedGeminiUsage()?.let { usage = it }

        val candidatesEl = chunk.get("candidates")
        if (candidatesEl == null || candidatesEl.isJsonNull) {
            if (chunk.get("usageMetadata")?.isJsonObject == true) return@readSseEvents true
            throw ChatFailure(ChatIssue.INVALID_RESPONSE)
        }
        if (!candidatesEl.isJsonArray) throw ChatFailure(ChatIssue.INVALID_RESPONSE)
        val candidate = candidatesEl.asJsonArray.singleOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            ?: throw ChatFailure(ChatIssue.INVALID_RESPONSE)
        if (finish != null) throw ChatFailure(ChatIssue.INVALID_RESPONSE)

        val reason = candidate.optionalString("finishReason")?.takeIf { it != "FINISH_REASON_UNSPECIFIED" }
        if (reason != null) {
            if (reason in FILTERED_FINISH_REASONS) throw ChatFailure(ChatIssue.FILTERED)
            if (reason != "STOP" && reason != "MAX_TOKENS") throw ChatFailure(ChatIssue.PROVIDER)
            finish = reason
        }

        val contentEl = candidate.get("content")?.takeIf { !it.isJsonNull } ?: return@readSseEvents true
        val contentObj = contentEl.takeIf { it.isJsonObject }?.asJsonObject
            ?: throw ChatFailure(ChatIssue.INVALID_RESPONSE)
        val partsEl = contentObj.get("parts")?.takeIf { !it.isJsonNull } ?: return@readSseEvents true
        if (!partsEl.isJsonArray) throw ChatFailure(ChatIssue.INVALID_RESPONSE)

        for (partEl in partsEl.asJsonArray) {
            val part = partEl.takeIf { it.isJsonObject }?.asJsonObject
                ?: throw ChatFailure(ChatIssue.INVALID_RESPONSE)
            if (part.optionalBoolean("thought") == true) continue
            val text = part.optionalString("text").orEmpty()
            if (text.isEmpty()) continue
            replyBytes += utf8Size(text)
            if (replyBytes > MAX_REPLY_BYTES) {
                emit(ModelEvent.Finish(limited = true))
                stoppedEarly = true
                return@readSseEvents false
            }
            if (!emit(ModelEvent.Text(text))) {
                stoppedEarly = true
                return@readSseEvents false
            }
        }
        true
    }

    if (stoppedEarly) return
    when (finish) {
        "STOP" -> {
            if (replyBytes == 0) throw ChatFailure(ChatIssue.INVALID_RESPONSE)
            emit(ModelEvent.Finish(usage = usage))
        }
        "MAX_TOKENS" -> emit(ModelEvent.Finish(limited = true, usage = usage))
        null -> throw ChatFailure(ChatIssue.INVALID_RESPONSE)
        else -> throw ChatFailure(ChatIssue.PROVIDER)
    }
}

private fun JsonObject.reportedGeminiUsage(): ModelUsage? {
    val usage = get("usageMetadata")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
    val input = usage.optionalNonNegativeInt("promptTokenCount") ?: return null
    val output = usage.optionalNonNegativeInt("candidatesTokenCount") ?: return null
    val total = usage.optionalNonNegativeInt("totalTokenCount") ?: return null
    val thoughtsEl = usage.get("thoughtsTokenCount")?.takeIf { !it.isJsonNull }
    val thoughts = if (thoughtsEl == null) null else usage.optionalNonNegativeInt("thoughtsTokenCount") ?: return null
    val validTotal = if (thoughts != null) {
        input.toLong() + output + thoughts == total.toLong()
    } else {
        total.toLong() >= input.toLong() + output
    }
    if (!validTotal) return null
    val cached = usage.optionalNonNegativeInt("cachedContentTokenCount")?.takeIf { it <= input }
    return ModelUsage(input, output, cached)
}
