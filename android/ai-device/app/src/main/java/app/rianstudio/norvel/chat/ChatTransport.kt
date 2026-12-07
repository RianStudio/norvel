package app.rianstudio.norvel.chat

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.IOException
import java.io.InterruptedIOException
import java.io.StringReader
import java.time.DateTimeException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.BufferedSource
import okio.ByteString.Companion.encodeUtf8

internal const val MAX_EVENT_BYTES = 65_536
internal val JSON_MEDIA_TYPE = "application/json".toMediaType()

internal val sharedModelHttp: OkHttpClient = OkHttpClient.Builder()
    .followRedirects(false)
    .followSslRedirects(false)
    .retryOnConnectionFailure(false)
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .callTimeout(90, TimeUnit.SECONDS)
    .build()

internal fun singleUseJsonBody(payload: JsonObject): RequestBody {
    val body = payload.toString().toRequestBody(JSON_MEDIA_TYPE)
    // A repeated POST could generate another billable response.
    return object : RequestBody() {
        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun isOneShot() = true
        override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
    }
}

internal fun networkIssue(error: IOException) =
    if (error is InterruptedIOException) ChatIssue.TIMEOUT else ChatIssue.NETWORK

internal fun baseStatusIssue(status: Int): ChatIssue = when (status) {
    401, 403 -> ChatIssue.AUTHENTICATION
    402 -> ChatIssue.BALANCE
    429 -> ChatIssue.RATE_LIMIT
    408, 504 -> ChatIssue.TIMEOUT
    else -> ChatIssue.PROVIDER
}

internal fun streamSseEvents(
    calls: Call.Factory,
    request: Request,
    mapError: (Response) -> ChatIssue,
    read: (BufferedSource, (ModelEvent) -> Boolean) -> Unit,
): Flow<ModelEvent> = callbackFlow {
    val call = calls.newCall(request)
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            close(ChatFailure(networkIssue(e)))
        }

        override fun onResponse(call: Call, response: Response) {
            try {
                response.use {
                    if (!it.isSuccessful) throw ChatFailure(mapError(it), retryAfterSeconds(it))
                    val body = it.body
                    val type = body.contentType()
                    if (type?.type != "text" || type.subtype != "event-stream") {
                        throw ChatFailure(ChatIssue.INVALID_RESPONSE)
                    }
                    read(body.source()) { event -> trySendBlocking(event).isSuccess }
                }
                close()
            } catch (failure: ChatFailure) {
                close(failure)
            } catch (error: IOException) {
                close(ChatFailure(networkIssue(error)))
            }
        }
    })
    awaitClose { call.cancel() }
}

private val delaySeconds = Regex("[0-9]+(?:\\.[0-9]+)?")

internal fun retryAfterSeconds(response: Response): Int? {
    if (response.code != 429 && response.code != 503) return null
    val value = response.headers.values("Retry-After").singleOrNull()?.trim() ?: return null
    if (value.length !in 1..64) return null
    val seconds = if (delaySeconds.matches(value)) {
        value.toDoubleOrNull() ?: return null
    } else {
        try {
            val date = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
            (date.toInstant().toEpochMilli() - response.receivedResponseAtMillis) / 1000.0
        } catch (_: DateTimeException) {
            return null
        } catch (_: ArithmeticException) {
            return null
        }
    }
    return ceil(seconds).takeIf { it in 1.0..Int.MAX_VALUE.toDouble() }?.toInt()
}

private val utf8Bom = "\uFEFF".encodeUtf8()
private val lineEndings = "\r\n".encodeUtf8()

internal class EventLines(private val source: BufferedSource) {
    private var afterCarriageReturn = false

    init {
        if (source.rangeEquals(0, utf8Bom)) source.skip(utf8Bom.size.toLong())
    }

    fun next(): String = nextOrNull() ?: throw ChatFailure(ChatIssue.INVALID_RESPONSE)

    fun nextOrNull(): String? {
        // A bare CR ends the line immediately, even when the peer keeps the stream open.
        if (afterCarriageReturn && source.request(1) && source.buffer[0] == '\n'.code.toByte()) {
            source.skip(1)
        }
        afterCarriageReturn = false
        if (!source.request(1)) return null
        var checked = 0L
        while (checked <= MAX_EVENT_BYTES && source.request(checked + 1)) {
            val end = source.buffer.indexOfElement(lineEndings, checked)
            if (end in 0L..MAX_EVENT_BYTES.toLong()) {
                val line = source.readUtf8(end)
                afterCarriageReturn = source.readByte() == '\r'.code.toByte()
                return line
            }
            checked = source.buffer.size
        }
        throw ChatFailure(ChatIssue.INVALID_RESPONSE)
    }
}

internal fun readSseEvents(source: BufferedSource, onEvent: (String) -> Boolean) {
    val lines = EventLines(source)
    val data = StringBuilder()
    var eventBytes = 0
    while (true) {
        val line = lines.nextOrNull() ?: break
        if (line.startsWith("data:")) {
            val value = line.substring(5).removePrefix(" ")
            eventBytes += utf8Size(value) + 1
            if (eventBytes > MAX_EVENT_BYTES) throw ChatFailure(ChatIssue.INVALID_RESPONSE)
            if (data.isNotEmpty()) data.append('\n')
            data.append(value)
        } else if (line.isEmpty() && data.isNotEmpty()) {
            val payload = data.toString()
            data.clear()
            eventBytes = 0
            if (!onEvent(payload)) return
        } else if (line.isEmpty()) {
            eventBytes = 0
        }
    }
    if (data.isNotEmpty()) throw ChatFailure(ChatIssue.INVALID_RESPONSE)
}

internal fun parseJsonObject(payload: String): JsonObject = try {
    JsonReader(StringReader(payload)).use { reader ->
        reader.strictness = Strictness.STRICT
        val element = JsonParser.parseReader(reader)
        if (!element.isJsonObject || reader.peek() != JsonToken.END_DOCUMENT) {
            throw ChatFailure(ChatIssue.INVALID_RESPONSE)
        }
        element.asJsonObject
    }
} catch (_: com.google.gson.JsonParseException) {
    throw ChatFailure(ChatIssue.INVALID_RESPONSE)
} catch (_: IOException) {
    throw ChatFailure(ChatIssue.INVALID_RESPONSE)
}

internal fun JsonObject.optionalString(name: String): String? {
    val element = get(name) ?: return null
    if (element.isJsonNull) return null
    return element.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        ?: throw ChatFailure(ChatIssue.INVALID_RESPONSE)
}

internal fun JsonObject.optionalBoolean(name: String): Boolean? {
    val element = get(name) ?: return null
    if (element.isJsonNull) return null
    return element.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
        ?: throw ChatFailure(ChatIssue.INVALID_RESPONSE)
}

internal fun JsonObject.optionalNonNegativeInt(name: String): Int? {
    val value = get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber } ?: return null
    return value.asString.toIntOrNull()?.takeIf { it >= 0 }
}
