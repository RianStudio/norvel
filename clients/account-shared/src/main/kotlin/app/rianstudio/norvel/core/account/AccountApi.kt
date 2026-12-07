package app.rianstudio.norvel.core.account

import java.io.IOException
import java.util.UUID
import java.time.Instant
import java.text.DateFormat
import java.util.Date
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.Strictness
import java.util.concurrent.TimeUnit

internal data class DeviceRegistration(val origin: String, val id: UUID, val installation: UUID, val username: String)

internal data class AccountServiceConfig(
    val signupEnabled: Boolean = false,
    val inviteRequired: Boolean = false,
    val aiGatewayEnabled: Boolean = false,
)

internal fun parseServiceConfig(response: JsonObject): AccountServiceConfig {
    val signup = response.getAsJsonPrimitive("signup_enabled")
        ?.takeIf { it.isBoolean }
        ?.asBoolean
        ?: false
    val invite = response.getAsJsonPrimitive("invite_required")
        ?.takeIf { it.isBoolean }
        ?.asBoolean
        ?: false
    val aiGateway = response.getAsJsonPrimitive("ai_gateway_enabled")
        ?.takeIf { it.isBoolean }
        ?.asBoolean
        ?: false
    return AccountServiceConfig(
        signupEnabled = signup,
        inviteRequired = invite,
        aiGatewayEnabled = aiGateway,
    )
}

internal data class ManagedModelOption(
    val id: String,
    val provider: String,
    val model: String,
    val label: String,
    val supportsImages: Boolean,
)

internal data class AiQuotaStatus(
    val tier: String,
    val dailyRequestLimit: Int,
    val dailyRequestsUsed: Long,
    val monthlyTokenLimit: Long,
    val monthlyTokensUsed: Long,
)

internal data class ManagedAiCatalog(
    val enabled: Boolean,
    val defaultModelId: String?,
    val models: List<ManagedModelOption>,
    val quota: AiQuotaStatus?,
)

internal data class SyncVaultStatus(
    val initialized: Boolean,
    val kdfAlg: String? = null,
    val kdfSaltB64: String? = null,
    val kdfParamsJson: String? = null,
    val keyCheckB64: String? = null,
    val keyCheckNonceB64: String? = null,
    val latestVersion: Long = 0L,
    val updatedAtMs: Long = 0L,
)

internal data class RemoteSyncRecord(
    val entityType: String,
    val entityId: String,
    val version: Long,
    val deleted: Boolean,
    val ciphertextB64: String,
    val nonceB64: String,
    val sourceDeviceId: String,
    val updatedAtMs: Long,
)

internal data class SyncPushRequestItem(
    val entityType: String,
    val entityId: String,
    val baseVersion: Long,
    val deleted: Boolean,
    val ciphertextB64: String,
    val nonceB64: String,
)

internal data class SyncAppliedResult(
    val entityType: String,
    val entityId: String,
    val version: Long,
)

internal data class SyncConflictResult(
    val entityType: String,
    val entityId: String,
    val serverVersion: Long,
    val serverRecord: RemoteSyncRecord,
)

internal data class SyncPullResponse(
    val latestVersion: Long,
    val hasMore: Boolean,
    val records: List<RemoteSyncRecord>,
)

internal data class SyncPushResponse(
    val latestVersion: Long,
    val applied: List<SyncAppliedResult>,
    val conflicts: List<SyncConflictResult>,
)

internal fun parseSyncVaultStatus(obj: JsonObject): SyncVaultStatus {
    val initialized = obj.optionalBoolean("initialized") ?: false
    if (!initialized) return SyncVaultStatus(initialized = false)
    return SyncVaultStatus(
        initialized = true,
        kdfAlg = obj.optionalString("kdf_alg"),
        kdfSaltB64 = obj.optionalString("kdf_salt_b64"),
        kdfParamsJson = obj.optionalString("kdf_params_json"),
        keyCheckB64 = obj.optionalString("key_check_b64"),
        keyCheckNonceB64 = obj.optionalString("key_check_nonce_b64"),
        latestVersion = obj.optionalLong("latest_version") ?: 0L,
        updatedAtMs = obj.optionalLong("updated_at_ms") ?: 0L,
    )
}

internal fun parseRemoteSyncRecord(obj: JsonObject): RemoteSyncRecord = RemoteSyncRecord(
    entityType = obj.string("entity_type"),
    entityId = obj.string("entity_id"),
    version = obj.optionalLong("version") ?: 0L,
    deleted = obj.optionalBoolean("deleted") ?: false,
    ciphertextB64 = obj.optionalString("ciphertext_b64").orEmpty(),
    nonceB64 = obj.optionalString("nonce_b64").orEmpty(),
    sourceDeviceId = obj.optionalString("source_device_id").orEmpty(),
    updatedAtMs = obj.optionalLong("updated_at_ms") ?: 0L,
)

internal fun parseSyncPullResponse(obj: JsonObject): SyncPullResponse {
    val latestVersion = obj.optionalLong("latest_version") ?: 0L
    val hasMore = obj.optionalBoolean("has_more") ?: false
    val records = buildList {
        obj.getAsJsonArray("records")?.forEach { el ->
            if (el.isJsonObject) add(parseRemoteSyncRecord(el.asJsonObject))
        }
    }
    return SyncPullResponse(latestVersion, hasMore, records)
}

internal fun parseSyncPushResponse(obj: JsonObject): SyncPushResponse {
    val latestVersion = obj.optionalLong("latest_version") ?: 0L
    val applied = buildList {
        obj.getAsJsonArray("applied")?.forEach { el ->
            if (!el.isJsonObject) return@forEach
            val row = el.asJsonObject
            add(
                SyncAppliedResult(
                    entityType = row.string("entity_type"),
                    entityId = row.string("entity_id"),
                    version = row.optionalLong("version") ?: 0L,
                ),
            )
        }
    }
    val conflicts = buildList {
        obj.getAsJsonArray("conflicts")?.forEach { el ->
            if (!el.isJsonObject) return@forEach
            val row = el.asJsonObject
            add(
                SyncConflictResult(
                    entityType = row.string("entity_type"),
                    entityId = row.string("entity_id"),
                    serverVersion = row.optionalLong("server_version") ?: 0L,
                    serverRecord = parseRemoteSyncRecord(row.getAsJsonObject("server_record")),
                ),
            )
        }
    }
    return SyncPushResponse(latestVersion, applied, conflicts)
}

private fun JsonObject.optionalBoolean(key: String): Boolean? =
    getAsJsonPrimitive(key)?.takeIf { it.isBoolean }?.asBoolean

private fun JsonObject.optionalString(key: String): String? =
    getAsJsonPrimitive(key)?.takeIf { it.isString }?.asString

private fun JsonObject.optionalLong(key: String): Long? =
    getAsJsonPrimitive(key)?.takeIf { it.isNumber }?.asLong

internal fun parseAiQuotaStatus(obj: JsonObject): AiQuotaStatus = AiQuotaStatus(
    tier = obj.optionalString("tier") ?: "free",
    dailyRequestLimit = (obj.optionalLong("daily_request_limit") ?: 0L).toInt().coerceAtLeast(0),
    dailyRequestsUsed = (obj.optionalLong("daily_requests_used") ?: 0L).coerceAtLeast(0L),
    monthlyTokenLimit = (obj.optionalLong("monthly_token_limit") ?: 0L).coerceAtLeast(0L),
    monthlyTokensUsed = (obj.optionalLong("monthly_tokens_used") ?: 0L).coerceAtLeast(0L),
)

internal fun parseManagedAiCatalog(response: JsonObject): ManagedAiCatalog {
    val enabled = response.optionalBoolean("enabled") ?: false
    val defaultModelId = response.optionalString("default_model")?.takeIf { it.isNotBlank() }
    val models = buildList {
        response.getAsJsonArray("models")?.forEach { el ->
            if (!el.isJsonObject) return@forEach
            val obj = el.asJsonObject
            val id = obj.optionalString("id")?.takeIf { it.isNotBlank() } ?: return@forEach
            add(
                ManagedModelOption(
                    id = id,
                    provider = obj.optionalString("provider").orEmpty(),
                    model = obj.optionalString("model").orEmpty(),
                    label = obj.optionalString("label")?.takeIf { it.isNotBlank() } ?: id,
                    supportsImages = obj.optionalBoolean("supports_images") ?: false,
                ),
            )
        }
    }
    val quota = response.get("quota")?.takeIf { it.isJsonObject }?.asJsonObject?.let(::parseAiQuotaStatus)
    return ManagedAiCatalog(
        enabled = enabled,
        defaultModelId = defaultModelId,
        models = models,
        quota = quota,
    )
}

internal open class AccountFailure(val status: Int, val errorCode: String? = null) : IOException()
internal class AccountDeviceBusy : AccountFailure(409)

internal data class RegisteredDevice(val id: UUID, val name: String)

internal data class AccountDevice(val id: UUID, val name: String, val online: Boolean) {
    companion object {
        fun read(value: JsonObject): AccountDevice {
            val online = value.getAsJsonPrimitive("online")
            require(online.isBoolean)
            return AccountDevice(UUID.fromString(value.string("id")), value.string("name"), online.asBoolean)
        }
    }
}

private fun JsonObject.string(key: String): String {
    val field = getAsJsonPrimitive(key)
    require(field.isString)
    return field.asString
}

internal sealed interface DeviceConfirmation {
    data object Pending : DeviceConfirmation
    data object Expired : DeviceConfirmation
    data class Confirmed(val at: Instant) : DeviceConfirmation

    fun description(): String = when (this) {
        Pending -> "Waiting for device response."
        Expired -> "Device did not respond within 45 seconds."
        is Confirmed -> "Device responded · confirmed " + DateFormat.getDateTimeInstance().format(Date.from(at))
    }
}

internal data class DeviceDetail(
    val device: AccountDevice,
    val lastSeen: Instant?,
    val canRequestConfirmation: Boolean,
    val confirmation: DeviceConfirmation?,
    val canWake: Boolean = false,
)

internal sealed interface RemoteWakeOutcome {
    data object AlreadyOnline : RemoteWakeOutcome
    data object WakeSent : RemoteWakeOutcome
    data object Unavailable : RemoteWakeOutcome
    data object Unconfigured : RemoteWakeOutcome
    data class RateLimited(val retryAfterSeconds: Int?) : RemoteWakeOutcome
}

internal data class MemoryAccess(val id: UUID, val deviceId: UUID, val deviceKey: String, val clientKey: String) {
    companion object {
        fun read(value: JsonObject): MemoryAccess {
            require(value.getAsJsonArray("scopes").map { it.asString }.toSet() ==
                setOf("memory:read", "memory:write", "memory:delete"))
            return MemoryAccess(UUID.fromString(value.string("id")), UUID.fromString(value.string("device_id")),
                value.string("device_key"), value.string("client_key"))
        }
    }
}

internal data class ExchangePacket(val bytes: ByteArray, val sequence: Int?, val acceptsProgress: Boolean)

internal data class MemoryDelivery(val accessId: UUID, val exchangeId: UUID) {
    fun path(device: Boolean): String =
        (if (device) "device/" else "") + "memory-access/$accessId/exchange/$exchangeId"
}

/** Opaque, process-local login. Cookies must never be logged or written to a Bundle. */
internal class RetainedLogin(val origin: String, val username: String, val cookies: List<Cookie>, val previousKey: String)

private val strictAccountGson = GsonBuilder().setStrictness(Strictness.STRICT).create()

/** One transport per foreground session. */
internal class AccountApi(address: String) {
    private val json = strictAccountGson
    private val origin = address.toHttpUrl().also {
        require(it.isHttps && it.username.isEmpty() && it.password.isEmpty() &&
            it.encodedPath == "/" && it.query == null && it.fragment == null)
    }
    val serviceOrigin: String get() = origin.toString()
    private val cookies = mutableMapOf<String, Cookie>()
    @Volatile private var closed = false
    @Volatile private var csrf = ""
    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(8, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            // OkHttp registers the call with its dispatcher before entering this interceptor.
            if (closed) throw IOException("Account session closed")
            chain.proceed(chain.request())
        }
        .cookieJar(object : CookieJar {
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                synchronized(this@AccountApi.cookies) {
                    if (closed) return
                    for (cookie in cookies) this@AccountApi.cookies[cookie.name] = cookie
                }
            }
            override fun loadForRequest(url: HttpUrl): List<Cookie> =
                synchronized(cookies) { cookies.values.filter { it.expiresAt > System.currentTimeMillis() && it.matches(url) } }
        }).build()
    // Shares this login's dispatcher and cookies. Only replay-safe requests use this client.
    private val replaySafeHttp = http.newBuilder().retryOnConnectionFailure(true).build()
    // Streaming AI Gateway requests can run up to 90s while reusing the same authenticated CookieJar.
    private val aiStreamHttp = http.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .build()

    fun serviceConfig(): AccountServiceConfig {
        val response = request("session")
        rememberCsrf(response)
        return parseServiceConfig(response)
    }

    fun login(name: String, password: String) {
        rememberCsrf(request("session"))
        rememberCsrf(request("login", mapOf("username" to name, "password" to password)))
    }

    fun signUp(name: String, password: String, inviteCode: String = "") {
        rememberCsrf(request("session"))
        rememberCsrf(
            request(
                "register",
                mapOf("username" to name, "password" to password, "invite_code" to inviteCode),
            ),
        )
    }

    fun changePassword(currentPassword: String, newPassword: String) {
        rememberCsrf(
            request(
                "password",
                mapOf("current_password" to currentPassword, "new_password" to newPassword),
            ),
        )
    }

    fun retain(username: String, previousKey: String) = synchronized(cookies) {
        RetainedLogin(serviceOrigin, username, cookies.values.toList(), previousKey)
    }

    fun verifyLogin(login: RetainedLogin) {
        require(serviceOrigin == login.origin)
        synchronized(cookies) { login.cookies.forEach { cookies[it.name] = it } }
        val result = request("session")
        if (result.get("username")?.takeUnless { it.isJsonNull }?.asString != login.username) throw AccountFailure(401)
        rememberCsrf(result)
    }

    fun retireClientKey(previous: String) {
        request("foreground/retire-client-key", mapOf("key" to previous), replaySafe = true)
    }

    fun renewDeviceKey(key: String) {
        val path = "device/foreground-key"
        val previous = request(path).string("key")
        try {
            request(path, mapOf("previous" to previous, "key" to key), replaySafe = true)
        } catch (failure: AccountFailure) {
            if (failure.status != 409) throw failure
            throw IOException("Foreground key changed during renewal", failure)
        }
    }

    private fun rememberCsrf(response: JsonObject) = synchronized(cookies) {
        if (closed) throw IOException("Account session closed")
        csrf = response.string("csrf")
    }

    fun register(id: String, name: String): RegisteredDevice {
        // Reading or recovering the device identity may outlast the login connection's keep-alive.
        http.connectionPool.evictAll()
        val device = request("devices", mapOf("installation" to id, "name" to name))
        return RegisteredDevice(UUID.fromString(device.string("id")), device.string("name"))
    }

    fun activeRegistration(): DeviceRegistration {
        val value = request("device/registration")
        return DeviceRegistration(serviceOrigin, UUID.fromString(value.string("id")),
            UUID.fromString(value.string("installation")), value.string("username"))
    }

    fun rename(name: String): String = request("device-name", mapOf("name" to name)).string("name")

    fun renewPresence(): UUID? {
        val response = request("presence", emptyMap())
        if (response.has("confirmation_id")) {
            val id = UUID.fromString(response.string("confirmation_id"))
            request("presence/confirm", mapOf("confirmation_id" to id.toString()))
        }
        return response.get("review_challenge")?.let { UUID.fromString(it.asString) }
    }

    fun subscribeToReviews(device: UUID, digest: String) {
        request("devices/$device/review-listeners", mapOf("digest" to digest))
    }

    fun revokeReviewListeners(device: UUID) {
        request("devices/$device/review-listeners/revoke", emptyMap())
    }

    fun confirmReview(challenge: UUID, signal: String) {
        request("device/review-notice", mapOf("challenge" to challenge.toString(), "signal" to signal))
    }

    fun devices(): List<AccountDevice> {
        return request("devices").getAsJsonArray("devices").map { AccountDevice.read(it.asJsonObject) }
    }

    fun detail(id: UUID): DeviceDetail = readDetail(id, request("devices/$id"))

    fun registerPushToken(provider: String, token: String) {
        request("device/push-token", mapOf("provider" to provider, "token" to token), replaySafe = true)
    }

    fun clearPushToken() = registerPushToken("", "")

    fun wakeDevice(id: UUID): RemoteWakeOutcome {
        val builder = postHeaders(builder("devices/$id/wake"))
            .post("{}".toRequestBody("application/json".toMediaType()))
        http.newCall(builder.build()).execute().use { response ->
            val source = response.body.source()
            val bodyJson = if (!source.request(4_097L)) {
                runCatching { json.fromJson(source.readUtf8(), JsonObject::class.java) }.getOrNull()
            } else {
                null
            }
            return when (response.code) {
                200 -> RemoteWakeOutcome.AlreadyOnline
                202 -> RemoteWakeOutcome.WakeSent
                409 -> RemoteWakeOutcome.Unavailable
                503 -> RemoteWakeOutcome.Unconfigured
                429 -> {
                    val retry = bodyJson?.get("retry_after_seconds")
                        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                        ?.asInt?.takeIf { it > 0 }
                    RemoteWakeOutcome.RateLimited(retry)
                }
                else -> throw AccountFailure(response.code)
            }
        }
    }

    fun requestConfirmation(id: UUID): DeviceDetail =
        readDetail(id, request("devices/$id/confirm", emptyMap()))

    private fun readDetail(id: UUID, response: JsonObject): DeviceDetail {
        val device = AccountDevice.read(response)
        require(device.id == id)
        val allowed = response.getAsJsonPrimitive("can_request_confirmation")?.let {
            require(it.isBoolean)
            it.asBoolean
        } ?: false
        val canWake = response.getAsJsonPrimitive("can_wake")
            ?.takeIf { it.isBoolean }
            ?.asBoolean
            ?: false
        val confirmation = response.getAsJsonObject("confirmation")?.let {
            when (it.string("state")) {
                "pending" -> DeviceConfirmation.Pending
                "expired" -> DeviceConfirmation.Expired
                "confirmed" -> DeviceConfirmation.Confirmed(Instant.parse(it.string("confirmed_at")))
                else -> throw IOException("Unknown confirmation state")
            }
        }
        val lastSeen = response["last_seen"]?.takeUnless { it.isJsonNull }?.let { Instant.parse(it.asString) }
        return DeviceDetail(device, lastSeen, allowed, confirmation, canWake)
    }

    fun bindMemoryDevice(key: String): Boolean {
        val capabilities = request("device/memory-key", mapOf("key" to key), replaySafe = true)
        return capabilities.get("realtime_inbox")?.asBoolean == true
    }

    fun openInboxSocket(listener: okhttp3.WebSocketListener): okhttp3.WebSocket =
        http.newWebSocket(Request.Builder().url(origin.newBuilder()
            .addPathSegments("v1/realtime/inbox").build()).build(), listener)

    fun openReplySocket(delivery: MemoryDelivery, listener: okhttp3.WebSocketListener): okhttp3.WebSocket =
        http.newWebSocket(Request.Builder().url(origin.newBuilder().addPathSegments("v1/realtime/reply").build())
            .header("X-Norvel-Access", delivery.accessId.toString())
            .header("X-Norvel-Exchange", delivery.exchangeId.toString()).build(), listener)

    fun openMemory(deviceId: UUID, publicKey: String): MemoryAccess {
        val opened = request("devices/$deviceId/memory-access", emptyMap(), replaySafe = true)
        val id = UUID.fromString(opened.string("id"))
        require(UUID.fromString(opened.string("device_id")) == deviceId)
        return MemoryAccess.read(request("memory-access/$id/key", mapOf("key" to publicKey), replaySafe = true)).also {
            require(it.id == id && it.deviceId == deviceId && it.clientKey == publicKey)
        }
    }

    fun currentMemory(id: UUID): MemoryAccess = MemoryAccess.read(request("memory-access/$id")).also {
        require(it.id == id)
    }

    fun verifyMemory(id: UUID): MemoryAccess = MemoryAccess.read(request("device/memory-access/$id")).also {
        require(it.id == id)
    }

    fun nextMemory(): MemoryDelivery? {
        val pending = request("device/memory-inbox")
        if (pending.size() == 0) return null
        return MemoryDelivery(UUID.fromString(pending.string("access_id")), UUID.fromString(pending.string("exchange_id")))
    }

    fun sendPacket(delivery: MemoryDelivery, device: Boolean, packet: ByteArray, stream: Boolean = false): Boolean {
        val builder = builder(delivery.path(device))
        if (stream) builder.header("X-Norvel-Stream", "1").header("X-Norvel-Reply-Wake", "1")
        postHeaders(builder).post(packet.toRequestBody("application/octet-stream".toMediaType()))
        replaySafeHttp.newCall(builder.build()).execute().use {
            if (!device && it.code == 409 && it.body.contentType()?.subtype == "json") {
                val source = it.body.source()
                if (!source.request(257)) {
                    val error = runCatching { json.fromJson(source.readUtf8(), JsonObject::class.java).string("error") }
                    if (error.getOrNull() == "DEVICE_BUSY") throw AccountDeviceBusy()
                }
            }
            if (it.code != (if (device) 200 else 202)) throw AccountFailure(it.code)
            return stream && it.header("X-Norvel-Reply-Wake") == "1"
        }
    }

    fun sendProgress(delivery: MemoryDelivery, sequence: Int, packet: ByteArray) {
        val builder = postHeaders(builder(delivery.path(true) + "/progress"))
            .header("X-Norvel-Sequence", sequence.toString())
            .post(packet.toRequestBody("application/octet-stream".toMediaType()))
        replaySafeHttp.newCall(builder.build()).execute().use { if (it.code != 200) throw AccountFailure(it.code) }
    }

    fun receivePacket(delivery: MemoryDelivery, device: Boolean, after: Int? = null): ExchangePacket? {
        val builder = builder(delivery.path(device))
        after?.let { builder.header("X-Norvel-Sequence", it.toString()) }
        replaySafeHttp.newCall(builder.build()).execute().use { response ->
            if (!device && response.code == 202) return null
            if (response.code != 200) throw AccountFailure(response.code)
            val sequence = response.header("X-Norvel-Sequence")?.let {
                it.toIntOrNull()?.takeIf { n -> after != null && n in (after + 1)..256 }
                    ?: throw IOException("Invalid stream sequence")
            }
            val limit = when { sequence != null -> 8192 + 48; device -> 512 * 1024 + 48; else -> 512 * 1024 }
            val source = response.body.source()
            if (response.body.contentType()?.toString() != "application/octet-stream" || source.request(limit + 1L)) {
                throw IOException("Invalid memory envelope")
            }
            return ExchangePacket(source.readByteArray(), sequence, response.header("X-Norvel-Stream") == "1")
        }
    }

    fun logout() {
        request("logout", emptyMap(), replaySafe = true)
    }

    fun deleteDevice(deviceId: UUID) {
        request("devices/$deviceId", emptyMap(), method = "DELETE")
    }

    fun deleteAccount(password: String) {
        request("", mapOf("password" to password), method = "DELETE")
    }

    fun managedAiCatalog(): ManagedAiCatalog = parseManagedAiCatalog(requestAbsolute("v1/ai/models"))

    fun aiQuota(): AiQuotaStatus =
        parseAiQuotaStatus(requestAbsolute("v1/ai/quota").getAsJsonObject("quota"))

    fun managedAiChatUrl(): HttpUrl = origin.newBuilder().addPathSegments("v1/ai/chat/completions").build()

    fun managedAiCallFactory(): okhttp3.Call.Factory = okhttp3.Call.Factory { original ->
        val signed = postHeaders(original.newBuilder()).build()
        aiStreamHttp.newCall(signed)
    }

    fun syncVaultStatus(): SyncVaultStatus =
        parseSyncVaultStatus(requestAbsolute("v1/sync/vault"))

    fun initSyncVault(
        kdfAlg: String,
        kdfSaltB64: String,
        kdfParamsJson: String,
        keyCheckB64: String,
        keyCheckNonceB64: String,
    ): SyncVaultStatus {
        val body = JsonObject().apply {
            addProperty("kdf_alg", kdfAlg)
            addProperty("kdf_salt_b64", kdfSaltB64)
            addProperty("kdf_params_json", kdfParamsJson)
            addProperty("key_check_b64", keyCheckB64)
            addProperty("key_check_nonce_b64", keyCheckNonceB64)
        }
        return parseSyncVaultStatus(executeJsonBody(absoluteBuilder("v1/sync/vault/init"), body, replaySafe = false, method = "POST"))
    }

    fun pullSync(sinceVersion: Long, limit: Int = 100): SyncPullResponse {
        val url = origin.newBuilder()
            .addPathSegments("v1/sync/pull")
            .addQueryParameter("since_version", sinceVersion.coerceAtLeast(0L).toString())
            .addQueryParameter("limit", limit.coerceIn(1, 200).toString())
            .build()
        return parseSyncPullResponse(executeJsonBody(Request.Builder().url(url), null, replaySafe = true, method = "GET"))
    }

    fun pushSync(sourceDeviceId: String, items: List<SyncPushRequestItem>): SyncPushResponse {
        val array = JsonArray()
        for (item in items) {
            array.add(
                JsonObject().apply {
                    addProperty("entity_type", item.entityType)
                    addProperty("entity_id", item.entityId)
                    addProperty("base_version", item.baseVersion)
                    addProperty("deleted", item.deleted)
                    addProperty("ciphertext_b64", item.ciphertextB64)
                    addProperty("nonce_b64", item.nonceB64)
                },
            )
        }
        val body = JsonObject().apply {
            addProperty("source_device_id", sourceDeviceId)
            add("items", array)
        }
        return parseSyncPushResponse(executeJsonBody(absoluteBuilder("v1/sync/push"), body, replaySafe = false, method = "POST"))
    }

    fun evictIdleConnections() {
        if (!closed) {
            runCatching { http.connectionPool.evictAll() }
        }
    }

    fun close() {
        synchronized(cookies) {
            if (closed) return
            closed = true
            cookies.clear()
            csrf = ""
        }
        Thread(
            {
                http.dispatcher.cancelAll()
                http.connectionPool.evictAll()
                http.dispatcher.executorService.shutdown()
            },
            "norvel-account-close",
        ).apply {
            isDaemon = true
            start()
        }
    }

    private fun builder(path: String): Request.Builder {
        val full = if (path.isEmpty()) "v1/account" else "v1/account/$path"
        return Request.Builder().url(origin.newBuilder().addPathSegments(full).build())
    }

    private fun absoluteBuilder(path: String): Request.Builder =
        Request.Builder().url(origin.newBuilder().addPathSegments(path).build())

    private fun postHeaders(builder: Request.Builder) =
        builder.header("Origin", origin.toString().removeSuffix("/")).header("X-CSRFToken", csrf)

    private fun requestAbsolute(
        fullPath: String,
        payload: Map<String, String>? = null,
        replaySafe: Boolean = payload == null,
        method: String = if (payload != null) "POST" else "GET",
    ): JsonObject = executeJson(absoluteBuilder(fullPath), payload, replaySafe, method)

    private fun request(
        path: String,
        payload: Map<String, String>? = null,
        replaySafe: Boolean = payload == null,
        method: String = if (payload != null) "POST" else "GET",
    ): JsonObject = executeJson(builder(path), payload, replaySafe, method)

    private fun executeJson(
        builder: Request.Builder,
        payload: Map<String, String>? = null,
        replaySafe: Boolean = payload == null,
        method: String = if (payload != null) "POST" else "GET",
    ): JsonObject {
        if (payload != null || method != "GET") {
            val bodyBytes = json.toJson(payload ?: emptyMap<String, String>())
                .toRequestBody("application/json".toMediaType())
            postHeaders(builder).method(method, bodyBytes)
        }
        return performJsonCall(builder, replaySafe, maxResponseBytes = 256 * 1024L)
    }

    private fun executeJsonBody(
        builder: Request.Builder,
        bodyJson: JsonObject? = null,
        replaySafe: Boolean = bodyJson == null,
        method: String = if (bodyJson != null) "POST" else "GET",
        maxResponseBytes: Long = 2 * 1024 * 1024L,
    ): JsonObject {
        if (bodyJson != null || method != "GET") {
            val bodyBytes = (bodyJson ?: JsonObject()).toString()
                .toRequestBody("application/json".toMediaType())
            postHeaders(builder).method(method, bodyBytes)
        }
        return performJsonCall(builder, replaySafe, maxResponseBytes)
    }

    private fun performJsonCall(
        builder: Request.Builder,
        replaySafe: Boolean,
        maxResponseBytes: Long,
    ): JsonObject {
        val client = if (replaySafe) replaySafeHttp else http
        client.newCall(builder.build()).execute().use { response ->
            val source = response.body.source()
            if (!response.isSuccessful) {
                val errorCode = if (!source.request(4_097L)) {
                    runCatching {
                        json.fromJson(source.readUtf8(), JsonObject::class.java)
                            ?.getAsJsonPrimitive("error")
                            ?.takeIf { it.isString }
                            ?.asString
                    }.getOrNull()
                } else {
                    null
                }
                throw AccountFailure(response.code, errorCode)
            }
            if (source.request(maxResponseBytes + 1)) throw IOException("Response too large")
            return json.fromJson(source.readUtf8(), JsonObject::class.java)
        }
    }
}
