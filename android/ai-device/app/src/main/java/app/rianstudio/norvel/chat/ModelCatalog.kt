package app.rianstudio.norvel.chat

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response

internal const val MAX_VERIFIED_MODELS = 200
private const val MAX_MODEL_LIST_BYTES = 4 * 1024 * 1024L

internal data class RemoteModelOption(
    val id: String,
    val displayName: String? = null,
    val supportsImages: Boolean = false,
)

private val NON_CHAT_SUBSTRINGS = listOf(
    "embedding",
    "embed",
    "whisper",
    "tts",
    "dall-e",
    "gpt-image",
    "imagen",
    "veo",
    "moderation",
    "realtime",
    "transcribe",
    "audio",
    "rerank",
    "cogview",
    "cogvideo",
    "wanx",
    "paraformer",
    "cosyvoice",
    "sambert",
    "sora",
    "aqa",
    "davinci",
    "babbage",
    "text-bison",
    "chat-bison",
)

private val OPENROUTER_PREFERRED_PREFIXES = listOf(
    "openai/",
    "anthropic/",
    "google/",
    "deepseek/",
    "x-ai/",
    "qwen/",
    "moonshotai/",
    "z-ai/",
)

internal suspend fun verifyProviderKeyAndFetchModels(
    provider: ModelProvider,
    apiKey: String,
    calls: Call.Factory = sharedModelHttp,
): List<RemoteModelOption> {
    val cleanKey = apiKey.trim()
    if (!validKey(cleanKey)) throw ChatFailure(ChatIssue.AUTHENTICATION)

    if (provider.verifyUrl != null) {
        val verifyReq = buildVerifyRequest(provider, provider.verifyUrl, cleanKey)
        executeBoundedGet(calls, verifyReq) { response -> mapProviderHttpError(provider, response) }
    }

    val modelsReq = buildModelsRequest(provider, provider.modelsUrl, cleanKey)
    val body = executeBoundedGet(calls, modelsReq) { response -> mapProviderHttpError(provider, response) }
    val json = parseJsonObject(body)
    val raw = when (provider.protocol) {
        ProviderProtocol.OPENAI_COMPATIBLE -> parseOpenAiCompatibleModels(provider, json)
        ProviderProtocol.GEMINI -> parseGeminiModels(provider, json)
        ProviderProtocol.ANTHROPIC -> parseAnthropicModels(json)
    }
    if (raw.isEmpty()) throw ChatFailure(ChatIssue.INVALID_RESPONSE)

    val deduplicated = raw.distinctBy { it.id }
    val chatModels = deduplicated.filterChatCandidates().ifEmpty { deduplicated }
    return prioritizeModels(provider, chatModels).take(MAX_VERIFIED_MODELS)
}

private fun buildVerifyRequest(provider: ModelProvider, url: String, apiKey: String): Request {
    val builder = Request.Builder().url(url).header("Accept", "application/json").get()
    return applyProviderAuthHeaders(builder, provider, apiKey).build()
}

private fun buildModelsRequest(provider: ModelProvider, url: String, apiKey: String): Request {
    val builder = Request.Builder().url(url).header("Accept", "application/json").get()
    return applyProviderAuthHeaders(builder, provider, apiKey).build()
}

private fun applyProviderAuthHeaders(builder: Request.Builder, provider: ModelProvider, apiKey: String): Request.Builder {
    return when (provider.protocol) {
        ProviderProtocol.OPENAI_COMPATIBLE -> builder.header("Authorization", "Bearer $apiKey")
        ProviderProtocol.GEMINI -> builder.header("x-goog-api-key", apiKey)
        ProviderProtocol.ANTHROPIC -> builder
            .header("x-api-key", apiKey)
            .header("anthropic-version", ANTHROPIC_API_VERSION)
    }
}

private fun mapProviderHttpError(provider: ModelProvider, response: Response): ChatIssue {
    return when (provider.protocol) {
        ProviderProtocol.GEMINI -> geminiStatusIssue(response)
        ProviderProtocol.ANTHROPIC -> anthropicStatusIssue(response)
        ProviderProtocol.OPENAI_COMPATIBLE -> openAiCompatibleStatusIssue(response)
    }
}

private suspend fun executeBoundedGet(
    calls: Call.Factory,
    request: Request,
    mapError: (Response) -> ChatIssue,
): String = suspendCancellableCoroutine { cont ->
    val call = calls.newCall(request)
    cont.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(ChatFailure(networkIssue(e)))
        }

        override fun onResponse(call: Call, response: Response) {
            try {
                response.use { res ->
                    if (!res.isSuccessful) {
                        throw ChatFailure(mapError(res), retryAfterSeconds(res))
                    }
                    val source = res.body.source()
                    var loaded = 0L
                    while (true) {
                        val nextRead = source.request(loaded + 8_192L)
                        val available = source.buffer.size
                        if (available > MAX_MODEL_LIST_BYTES) {
                            throw ChatFailure(ChatIssue.INVALID_RESPONSE)
                        }
                        if (!nextRead) break
                        loaded = available
                    }
                    val text = source.readUtf8()
                    if (cont.isActive) cont.resume(text)
                }
            } catch (failure: ChatFailure) {
                if (cont.isActive) cont.resumeWithException(failure)
            } catch (error: IOException) {
                if (cont.isActive) cont.resumeWithException(ChatFailure(networkIssue(error)))
            }
        }
    })
}

private fun parseOpenAiCompatibleModels(provider: ModelProvider, json: JsonObject): List<RemoteModelOption> {
    val data = json.get("data")?.takeIf { it.isJsonArray }?.asJsonArray
        ?: throw ChatFailure(ChatIssue.INVALID_RESPONSE)
    val result = mutableListOf<RemoteModelOption>()
    for (entry in data) {
        val obj = entry.takeIf { it.isJsonObject }?.asJsonObject ?: continue
        val id = obj.optionalString("id")?.trim() ?: continue
        if (!validModelId(id)) continue
        val name = (obj.optionalString("name") ?: obj.optionalString("display_name"))?.trim()?.takeIf { it.isNotEmpty() }
        val inputModalities = obj.get("input_modalities")?.takeIf { it.isJsonArray }?.asJsonArray
            ?: obj.get("architecture")?.takeIf { it.isJsonObject }?.asJsonObject
                ?.get("input_modalities")?.takeIf { it.isJsonArray }?.asJsonArray
        val hasImageModality = inputModalities?.any {
            it.isJsonPrimitive && it.asJsonPrimitive.isString && it.asString.equals("image", ignoreCase = true)
        }
        val supportsImages = hasImageModality ?: provider.supportsImagesFor(id)
        result += RemoteModelOption(id = id, displayName = name, supportsImages = supportsImages)
    }
    return result
}

private fun parseGeminiModels(provider: ModelProvider, json: JsonObject): List<RemoteModelOption> {
    val models = json.get("models")?.takeIf { it.isJsonArray }?.asJsonArray
        ?: throw ChatFailure(ChatIssue.INVALID_RESPONSE)
    val result = mutableListOf<RemoteModelOption>()
    for (entry in models) {
        val obj = entry.takeIf { it.isJsonObject }?.asJsonObject ?: continue
        val methods = obj.get("supportedGenerationMethods")?.takeIf { it.isJsonArray }?.asJsonArray
        val supportsGenerateContent = methods?.any {
            it.isJsonPrimitive && it.asJsonPrimitive.isString && it.asString == "generateContent"
        } ?: false
        if (!supportsGenerateContent) continue
        val rawName = obj.optionalString("name")?.trim() ?: continue
        val id = rawName.removePrefix("models/")
        if (!validModelId(id)) continue
        val display = obj.optionalString("displayName")?.trim()?.takeIf { it.isNotEmpty() }
        result += RemoteModelOption(
            id = id,
            displayName = display,
            supportsImages = provider.supportsImagesFor(id),
        )
    }
    return result
}

private fun parseAnthropicModels(json: JsonObject): List<RemoteModelOption> {
    val data = json.get("data")?.takeIf { it.isJsonArray }?.asJsonArray
        ?: throw ChatFailure(ChatIssue.INVALID_RESPONSE)
    val result = mutableListOf<RemoteModelOption>()
    for (entry in data) {
        val obj = entry.takeIf { it.isJsonObject }?.asJsonObject ?: continue
        val id = obj.optionalString("id")?.trim() ?: continue
        if (!validModelId(id)) continue
        val display = obj.optionalString("display_name")?.trim()?.takeIf { it.isNotEmpty() }
        val capabilities = obj.get("capabilities")?.takeIf { it.isJsonObject }?.asJsonObject
        val visionFlag = capabilities?.optionalBoolean("vision")
        result += RemoteModelOption(
            id = id,
            displayName = display,
            supportsImages = visionFlag ?: true,
        )
    }
    return result
}

private fun List<RemoteModelOption>.filterChatCandidates(): List<RemoteModelOption> = filter { option ->
    val lower = option.id.lowercase()
    NON_CHAT_SUBSTRINGS.none { lower.contains(it) }
}

private fun prioritizeModels(provider: ModelProvider, models: List<RemoteModelOption>): List<RemoteModelOption> {
    return models.sortedWith(
        compareBy<RemoteModelOption>(
            { if (it.id == provider.defaultModelId) 0 else 1 },
            { option ->
                if (provider == ModelProvider.OPENROUTER) {
                    val idx = OPENROUTER_PREFERRED_PREFIXES.indexOfFirst { option.id.startsWith(it) }
                    if (idx >= 0) idx else OPENROUTER_PREFERRED_PREFIXES.size
                } else {
                    0
                }
            },
            { it.id },
        ),
    )
}
