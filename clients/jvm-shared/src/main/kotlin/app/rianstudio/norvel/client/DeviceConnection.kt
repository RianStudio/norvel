package app.rianstudio.norvel.client

import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.URI
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal val shortSecret = Regex("[A-Za-z0-9_-]{43}")
private val octet = Regex("0|[1-9][0-9]{0,2}")
private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
private const val PORT = 18443
internal const val PAGE_SIZE = 10
internal const val MAX_MEMORY_BYTES = 4_096
private const val MAX_REQUEST_BYTES = 16 * 1_024
private const val MAX_PAGE_RESPONSE = 256 * 1024
private const val REQUEST_TIMEOUT_MS = 8_000L

internal fun deviceOrigin(input: String): URI? {
    val address = input.trim().replace('：', ':').replace('／', '/')
    val uri = runCatching { URI(address) }.getOrNull() ?: return null
    if (!uri.scheme.equals("https", ignoreCase = true) || uri.port != PORT || uri.rawUserInfo != null || uri.rawQuery != null ||
        uri.rawFragment != null || uri.rawPath !in listOf("", "/")
    ) return null
    val host = uri.host ?: return null
    val pieces = host.split('.')
    if (pieces.size != 4 || pieces.any { !octet.matches(it) || it.toInt() > 255 }) return null
    val (first, second) = pieces.map(String::toInt)
    if (first != 10 && !(first == 172 && second in 16..31) && !(first == 192 && second == 168)) return null
    return URI("https://$host:$PORT")
}

internal class TrustedLeaf private constructor(private val certificate: X509Certificate) {
    val fingerprint: String = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
        .joinToString(":") { "%02X".format(it) }

    fun sslContext(origin: URI): SSLContext {
        certificate.checkValidity()
        if (certificate.subjectAlternativeNames.orEmpty().none { it == listOf(7, origin.host) }) {
            throw CertificateException("IP SAN mismatch")
        }
        return pinnedContext()
    }

    fun pinnedContext(): SSLContext {
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry("device", certificate)
        }
        val delegate = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).run {
            init(store)
            trustManagers.filterIsInstance<X509TrustManager>().single()
        }
        val trusted = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = delegate.acceptedIssuers
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
                delegate.checkClientTrusted(chain, authType)

            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                val peer = chain.firstOrNull() ?: throw CertificateException("Missing peer certificate")
                if (!MessageDigest.isEqual(certificate.encoded, peer.encoded)) {
                    throw CertificateException("Unexpected device certificate")
                }
                peer.checkValidity()
                delegate.checkServerTrusted(chain, authType)
            }
        }
        return SSLContext.getInstance("TLS").apply { init(null, arrayOf(trusted), null) }
    }

    companion object {
        fun read(input: InputStream): TrustedLeaf {
            val encoded = input.readBounded(16_384)
            val candidates = CertificateFactory.getInstance("X.509")
                .generateCertificates(ByteArrayInputStream(encoded))
            val leaf = candidates.singleOrNull() as? X509Certificate ?: throw CertificateException("One leaf required")
            leaf.checkValidity()
            if (leaf.basicConstraints >= 0) throw CertificateException("CA certificate is outside this pairing flow")
            return TrustedLeaf(leaf)
        }
    }
}

internal class ProtocolFailure(val code: String, val retryAfterSeconds: Int? = null) : Exception(code)
internal class Candidate(val deviceId: String, val clientId: String, val verification: String, val claim: String)
internal class Grant(val token: String, val scopes: Set<String>)
internal class MemoryRecord(
    val id: String,
    val content: String,
    val source: String,
    val sourceId: String,
    val createdAt: Long,
    val updatedAt: Long,
    val revision: Int,
)
internal class MemoryPage(
    val records: List<MemoryRecord>,
    val next: String?,
    val supportsSearch: Boolean = false,
    val supportsSourceSearch: Boolean = false,
)
internal data class TaskSourceCandidateRow(val id: String, val revision: Int, val excerpt: String, val related: Boolean)
internal data class TaskSourcePage(val items: List<TaskSourceCandidateRow>, val nextOffset: Int?)
internal sealed class MemoryMutation(val operation: String, val scope: String) {
    class Create(val content: String) : MemoryMutation("memory.create", "memory:write")
    class Delete(val id: String) : MemoryMutation("memory.delete", "memory:delete")

    fun payload() = JsonObject().apply {
        when (val mutation = this@MemoryMutation) {
            is Create -> addProperty("content", mutation.content)
            is Delete -> addProperty("memory_id", mutation.id)
        }
    }
}

internal class MutationReceipt(val id: String, val revision: Int, val deleted: Boolean)

internal fun validMemoryDraft(input: CharSequence): String? {
    val text = input.toString().trim()
    if (text.isEmpty() || text.length > MAX_MEMORY_BYTES || !Charsets.UTF_8.newEncoder().canEncode(text) ||
        text.encodeToByteArray().size > MAX_MEMORY_BYTES
    ) return null
    val mutation = MemoryMutation.Create(text)
    val sample = memoryRequestBody("00000000-0000-0000-0000-000000000000", mutation.operation, mutation.payload())
    return text.takeIf { sample.size <= MAX_REQUEST_BYTES }
}

internal data class WireReply(val status: Int, val body: ByteArray)

internal fun interface DeviceTransport {
    suspend fun post(path: String, authorization: String, body: ByteArray, limit: Int): WireReply
}

internal class DeviceConnection(private val transport: DeviceTransport) {
    constructor(origin: URI, leaf: TrustedLeaf) : this(UrlConnectionTransport(origin, leaf))

    suspend fun request(code: String): Candidate {
        val response = post("/api/v1/pairing/request", "Pairing", code)
        if (response.status != 201) invalid()
        return candidate(response.result)
    }

    suspend fun claim(candidate: Candidate): Grant? {
        val response = post("/api/v1/pairing/claim", "Claim", candidate.claim)
        return when (response.status) {
            202 -> {
                if (response.result.str("state") != "pending") invalid()
                null
            }
            200 -> grant(response.result)
            else -> invalid()
        }
    }

    suspend fun check(candidate: Candidate, grant: Grant) {
        val response = post("/api/v1/device/status", "Bearer", grant.token)
        validateStatus(response.status, response.result, candidate)
    }

    suspend fun list(grant: Grant, cursor: String?): MemoryPage {
        val page = memoryPage(callMemory(grant, "memory:read", "memory.list", JsonObject().apply {
            addProperty("limit", PAGE_SIZE)
            if (cursor != null) addProperty("cursor", cursor)
        }))
        if (cursor != null && page.next == cursor) invalid()
        return page
    }

    suspend fun get(grant: Grant, id: String): MemoryRecord {
        if (!uuid.matches(id)) invalid()
        val record = memoryRecord(callMemory(grant, "memory:read", "memory.get", JsonObject().apply {
            addProperty("memory_id", id)
        }))
        if (record.id != id) invalid()
        return record
    }

    suspend fun prepare(grant: Grant, mutation: MemoryMutation): String {
        val result = callMemory(grant, mutation.scope, "memory.prepare", JsonObject().apply {
            addProperty("operation", mutation.operation)
        })
        val id = result.str("mutation_request_id")
        if (!uuid.matches(id) || result.integer("expires_at") <= 0) invalid()
        return id
    }

    suspend fun mutate(grant: Grant, requestId: String, mutation: MemoryMutation): MutationReceipt {
        if (!uuid.matches(requestId)) invalid()
        return mutationReceipt(callMemory(grant, mutation.scope, mutation.operation, mutation.payload(), requestId), mutation)
    }

    private suspend fun callMemory(
        grant: Grant,
        scope: String,
        operation: String,
        payload: JsonObject,
        requestId: String = UUID.randomUUID().toString(),
    ): JsonObject {
        if (scope !in grant.scopes) throw ProtocolFailure("FORBIDDEN")
        val body = memoryRequestBody(requestId, operation, payload)
        if (body.size > MAX_REQUEST_BYTES) throw ProtocolFailure("PAYLOAD_TOO_LARGE")
        val response = post("/api/v1/memory", "Bearer", grant.token, body, requestId)
        if (response.status != 200) invalid()
        return response.result
    }

    private suspend fun post(
        path: String,
        kind: String,
        value: String,
        requestBody: ByteArray = byteArrayOf(),
        requestId: String? = null,
    ): Result {
        if (!shortSecret.matches(value)) invalid()
        val limit = if (requestId == null) 16_384 else MAX_PAGE_RESPONSE
        val response = withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
            transport.post(path, "$kind $value", requestBody, limit)
        } ?: throw SocketTimeoutException("Device response timed out")
        return withContext(Dispatchers.Default) {
            Result(response.status, envelope(response.status, response.body, requestId))
        }
    }

    private class Result(val status: Int, val result: JsonObject)
}

private class UrlConnectionTransport(private val origin: URI, leaf: TrustedLeaf) : DeviceTransport {
    private val socketFactory = leaf.sslContext(origin).socketFactory

    override suspend fun post(path: String, authorization: String, body: ByteArray, limit: Int): WireReply =
        suspendCancellableCoroutine { continuation ->
            val endpoint = origin.resolve(path).toURL()
            val connection = (endpoint.openConnection(Proxy.NO_PROXY) as HttpsURLConnection).apply {
                sslSocketFactory = socketFactory
                instanceFollowRedirects = false
                requestMethod = "POST"
                connectTimeout = 4_000
                readTimeout = 5_000
                useCaches = false
                doOutput = true
                setFixedLengthStreamingMode(body.size)
                setRequestProperty("Origin", origin.toASCIIString())
                setRequestProperty("Authorization", authorization)
                setRequestProperty("Accept", "application/json")
                if (body.isNotEmpty()) setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Connection", "close")
            }
            continuation.invokeOnCancellation {
                Dispatchers.IO.dispatch(EmptyCoroutineContext) { connection.disconnect() }
            }
            Dispatchers.IO.dispatch(EmptyCoroutineContext) {
                try {
                    if (!continuation.isActive) return@dispatch
                    connection.outputStream.use { it.write(body) }
                    val status = connection.responseCode
                    val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                    val bytes = stream?.use { it.readBounded(limit) } ?: invalid()
                    continuation.resume(WireReply(status, bytes))
                } catch (error: Exception) {
                    continuation.resumeWithException(error)
                } finally {
                    connection.disconnect()
                }
            }
        }
}

internal fun memoryRequestBody(id: String, operation: String, payload: JsonObject): ByteArray =
    JsonObject().apply {
        addProperty("protocol_version", 1)
        addProperty("request_id", id)
        addProperty("operation", operation)
        add("payload", payload)
    }.toString().encodeToByteArray()

internal fun candidate(result: JsonObject): Candidate {
    val deviceId = result.str("device_id")
    val clientId = result.str("client_id")
    val code = result.str("verification")
    val claim = result.str("claim")
    if (!uuid.matches(deviceId) || !uuid.matches(clientId) || !Regex("[0-9]{6}").matches(code) ||
        !shortSecret.matches(claim)
    ) invalid()
    return Candidate(deviceId, clientId, code, claim)
}

private val scopes = setOf("device:read", "memory:read", "memory:write", "memory:delete")

internal fun grant(result: JsonObject): Grant {
    val token = result.str("token")
    val values = result.get("scopes")?.takeIf { it.isJsonArray }?.asJsonArray ?: invalid()
    if (values.size() !in 1..scopes.size) invalid()
    val allowed = values.map { v ->
        v.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: invalid()
    }.toSet()
    if (!shortSecret.matches(token) || "device:read" !in allowed || !scopes.containsAll(allowed) ||
        values.size() != allowed.size
    ) invalid()
    return Grant(token, allowed)
}

internal fun validateStatus(status: Int, result: JsonObject, candidate: Candidate) {
    if (status != 200 || result.str("device_id") != candidate.deviceId || result.str("client_id") != candidate.clientId ||
        result.str("state") != "ready"
    ) invalid()
}

internal fun envelope(status: Int, bytes: ByteArray, requestId: String? = null): JsonObject {
    val root = try {
        JsonReader(StringReader(bytes.decodeToString(throwOnInvalidSequence = true))).use { reader ->
            reader.strictness = Strictness.STRICT
            val item = JsonParser.parseReader(reader)
            if (!item.isJsonObject || reader.peek() != JsonToken.END_DOCUMENT) invalid()
            item.asJsonObject
        }
    } catch (_: JsonParseException) {
        invalid()
    } catch (_: IOException) {
        invalid()
    }
    val version = root.get("protocol_version")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
    if (version?.asString != "1") invalid()
    val ok = root.get("ok")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean ?: invalid()
    if (ok != (status in 200..299)) invalid()
    if (requestId != null && (ok || root.has("request_id")) && root.str("request_id") != requestId) invalid()
    if (!ok) {
        val errorObj = root.objectAt("error")
        val error = errorObj.str("code")
        if (error.length > 32 || !Regex("[A-Z_]+").matches(error)) invalid()
        val retryAfter = errorObj.get("retry_after_seconds")?.let { element ->
            if (!element.isJsonPrimitive || !element.asJsonPrimitive.isNumber) invalid()
            val value = element.asString.toLongOrNull() ?: invalid()
            if (value !in 1L..86_400L) invalid()
            value.toInt()
        }
        throw ProtocolFailure(error, retryAfter)
    }
    return root.objectAt("result")
}

internal fun memoryPage(result: JsonObject): MemoryPage {
    val items = result.get("items")?.takeIf { it.isJsonArray }?.asJsonArray ?: invalid()
    if (items.size() > PAGE_SIZE) invalid()
    val records = items.map { memoryRecord(it.takeIf { row -> row.isJsonObject }?.asJsonObject ?: invalid()) }
    if (records.map { it.id }.toSet().size != records.size) invalid()
    val next = result.get("next_cursor") ?: invalid()
    val cursor = if (next.isJsonNull) null else result.str("next_cursor")
    if (cursor != null && (cursor.isBlank() || cursor.length > 1_024 || records.isEmpty())) invalid()
    val search = result.get("supports_search")
    val sourceSearch = result.get("supports_source_search")
    return MemoryPage(
        records,
        cursor,
        search?.isJsonPrimitive == true && search.asJsonPrimitive.isBoolean && search.asBoolean,
        sourceSearch?.isJsonPrimitive == true && sourceSearch.asJsonPrimitive.isBoolean && sourceSearch.asBoolean,
    )
}

internal fun taskSourcePage(result: JsonObject, expectedOffset: Int, maxLimit: Int): TaskSourcePage {
    val items = result.get("items")?.takeIf { it.isJsonArray }?.asJsonArray ?: invalid()
    if (items.size() > maxLimit) invalid()
    val rows = items.map { element ->
        val item = element.takeIf { it.isJsonObject }?.asJsonObject ?: invalid()
        val id = item.str("memory_id")
        val revision = item.integer("revision")
        val excerpt = item.str("excerpt")
        val related = item.get("related")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean ?: invalid()
        if (!uuid.matches(id) || revision !in 1..Int.MAX_VALUE ||
            excerpt.isBlank() || excerpt.length > MAX_MEMORY_BYTES || excerpt.encodeToByteArray().size > MAX_MEMORY_BYTES
        ) invalid()
        TaskSourceCandidateRow(id, revision.toInt(), excerpt, related)
    }
    if (rows.map { it.id }.toSet().size != rows.size) invalid()
    val nextElement = result.get("next_offset") ?: invalid()
    val nextOffset = if (nextElement.isJsonNull) null else result.integer("next_offset").also {
        if (it !in 0L..Int.MAX_VALUE.toLong()) invalid()
    }.toInt()
    if (nextOffset != null && (rows.size != maxLimit || nextOffset.toLong() != expectedOffset.toLong() + rows.size)) invalid()
    return TaskSourcePage(rows, nextOffset)
}

internal fun memoryRecord(item: JsonObject): MemoryRecord {
    val id = item.str("memory_id")
    val content = item.str("content")
    val source = item.str("source_kind")
    val sourceId = item.str("source_id")
    val created = item.integer("created_at")
    val updated = item.integer("updated_at")
    val revision = item.integer("revision")
    if (!uuid.matches(id) || !uuid.matches(sourceId) || source !in setOf("device", "client") ||
        content.isBlank() || content.length > MAX_MEMORY_BYTES || content.encodeToByteArray().size > MAX_MEMORY_BYTES ||
        created <= 0 || updated < created || revision !in 1..Int.MAX_VALUE
    ) invalid()
    return MemoryRecord(id, content, source, sourceId, created, updated, revision.toInt())
}

internal fun mutationReceipt(result: JsonObject, mutation: MemoryMutation): MutationReceipt {
    val id = result.str("memory_id")
    val revision = result.integer("revision")
    val state = result.str("state")
    if (!uuid.matches(id) || revision !in 1..Int.MAX_VALUE || result.integer("committed_at") <= 0 ||
        state !in setOf("present", "deleted") ||
        (mutation is MemoryMutation.Delete && (id != mutation.id || state != "deleted"))
    ) invalid()
    return MutationReceipt(id, revision.toInt(), state == "deleted")
}

internal fun JsonObject.integer(key: String): Long =
    get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asString?.toLongOrNull() ?: invalid()

internal fun JsonObject.str(key: String): String =
    get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: invalid()

private fun JsonObject.objectAt(key: String): JsonObject =
    get(key)?.takeIf { it.isJsonObject }?.asJsonObject ?: invalid()

private fun invalid(): Nothing = throw ProtocolFailure("INVALID_RESPONSE")

internal fun InputStream.readBounded(limit: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        val size = read(buffer)
        if (size < 0) return output.toByteArray()
        if (size == 0 || output.size() + size > limit) invalid()
        output.write(buffer, 0, size)
    }
}
