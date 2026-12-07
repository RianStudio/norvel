package app.rianstudio.norvel.client

import android.content.Context
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import com.google.gson.Strictness
import java.io.File
import java.util.UUID
import app.rianstudio.norvel.core.account.KeystoreAesGcm
import app.rianstudio.norvel.companion.Dialogue
import app.rianstudio.norvel.companion.dialogue

internal data class CachedTaskItem(
    val id: String,
    val instruction: String,
    val state: String,
    val revision: Int?,
    val summaryStatus: String?,
    val generating: Boolean,
)

internal data class CachedReviewItem(
    val id: String,
    val instruction: String,
    val due: Long,
)

internal data class CachedMemoryItem(
    val id: String,
    val content: String,
    val source: String,
    val sourceId: String,
    val createdAt: Long,
    val updatedAt: Long,
    val revision: Int,
) {
    fun toMemoryRecord(): MemoryRecord = MemoryRecord(
        id = id,
        content = content,
        source = source,
        sourceId = sourceId,
        createdAt = createdAt,
        updatedAt = updatedAt,
        revision = revision,
    )
}

internal data class CachedHostSnapshot(
    val dialogue: Dialogue? = null,
    val tasks: List<CachedTaskItem>? = null,
    val reviews: List<CachedReviewItem>? = null,
    val memories: List<CachedMemoryItem>? = null,
    val deviceStatus: HostDeviceStatus? = null,
    val updatedAt: Long = 0L,
) {
    val hasTaskSection: Boolean get() = tasks != null || reviews != null || memories != null
    val hasAnyContent: Boolean get() = dialogue != null || hasTaskSection || deviceStatus != null
}

private val cacheGson = GsonBuilder().setStrictness(Strictness.STRICT).create()

private data class StoredClientCache(
    val version: Int = 1,
    val origin: String,
    val username: String,
    val deviceId: String,
    val dialogueJson: String? = null,
    val tasks: List<CachedTaskItem>? = null,
    val reviews: List<CachedReviewItem>? = null,
    val memories: List<CachedMemoryItem>? = null,
    val deviceStatusJson: String? = null,
    val updatedAt: Long = 0L,
)

private fun normalizeOrigin(origin: String): String = origin.trim().trimEnd('/')

internal fun encodeClientCacheSnapshot(
    origin: String,
    username: String,
    deviceId: UUID,
    snapshot: CachedHostSnapshot,
): ByteArray {
    val payload = StoredClientCache(
        origin = normalizeOrigin(origin),
        username = username.trim(),
        deviceId = deviceId.toString(),
        dialogueJson = snapshot.dialogue?.let { cacheGson.toJson(it.toJson()) },
        tasks = snapshot.tasks,
        reviews = snapshot.reviews,
        memories = snapshot.memories,
        deviceStatusJson = snapshot.deviceStatus?.let { cacheGson.toJson(it.toJson()) },
        updatedAt = snapshot.updatedAt,
    )
    return cacheGson.toJson(payload).toByteArray(Charsets.UTF_8)
}

internal fun decodeClientCacheSnapshot(
    bytes: ByteArray,
    expectedOrigin: String,
    expectedUsername: String,
    expectedDeviceId: UUID,
): CachedHostSnapshot? {
    val normalizedOrigin = normalizeOrigin(expectedOrigin)
    val normalizedUser = expectedUsername.trim()
    if (normalizedOrigin.isEmpty() || normalizedUser.isEmpty()) return null
    val parsed = runCatching {
        cacheGson.fromJson(bytes.toString(Charsets.UTF_8), StoredClientCache::class.java)
    }.getOrNull() ?: return null
    if (parsed.version != 1) return null
    if (
        normalizeOrigin(parsed.origin) != normalizedOrigin ||
        parsed.username.trim() != normalizedUser ||
        parsed.deviceId != expectedDeviceId.toString()
    ) {
        return null
    }
    val dialogue = parsed.dialogueJson?.let { raw ->
        runCatching {
            JsonParser.parseString(raw).asJsonObject.dialogue()
        }.getOrNull()
    }
    val deviceStatus = parsed.deviceStatusJson?.let { raw ->
        runCatching {
            parseHostDeviceStatus(JsonParser.parseString(raw).asJsonObject)
        }.getOrNull()
    }
    return CachedHostSnapshot(
        dialogue = dialogue,
        tasks = parsed.tasks,
        reviews = parsed.reviews,
        memories = parsed.memories,
        deviceStatus = deviceStatus,
        updatedAt = parsed.updatedAt,
    )
}

internal object ClientCacheStore {
    private const val KEY_ALIAS = "app.rianstudio.norvel.client.cache.v1"
    private const val FILE_NAME = "norvel_client_cache.enc"

    private fun file(context: Context): File = File(context.noBackupFilesDir, FILE_NAME)

    @Synchronized
    fun load(
        context: Context,
        origin: String,
        username: String,
        deviceId: UUID,
    ): CachedHostSnapshot? {
        val plain = runCatching { KeystoreAesGcm.readEncrypted(file(context), KEY_ALIAS) }.getOrNull()
            ?: return null
        return try {
            decodeClientCacheSnapshot(plain, origin, username, deviceId)
        } finally {
            plain.fill(0)
        }
    }

    @Synchronized
    private fun update(
        context: Context,
        origin: String,
        username: String,
        deviceId: UUID,
        transform: (CachedHostSnapshot) -> CachedHostSnapshot,
    ): CachedHostSnapshot? {
        if (normalizeOrigin(origin).isEmpty() || username.isBlank()) return null
        val current = load(context, origin, username, deviceId) ?: CachedHostSnapshot()
        val updated = transform(current).copy(updatedAt = System.currentTimeMillis())
        val plain = encodeClientCacheSnapshot(origin, username, deviceId, updated)
        return try {
            runCatching { KeystoreAesGcm.writeEncrypted(file(context), KEY_ALIAS, plain) }
            updated
        } finally {
            plain.fill(0)
        }
    }

    fun saveDialogue(
        context: Context,
        origin: String,
        username: String,
        deviceId: UUID,
        dialogue: Dialogue,
    ): CachedHostSnapshot? = update(context, origin, username, deviceId) {
        it.copy(dialogue = dialogue)
    }

    fun saveTasks(
        context: Context,
        origin: String,
        username: String,
        deviceId: UUID,
        tasks: List<CachedTaskItem>,
    ): CachedHostSnapshot? = update(context, origin, username, deviceId) {
        it.copy(tasks = tasks)
    }

    fun saveReviews(
        context: Context,
        origin: String,
        username: String,
        deviceId: UUID,
        reviews: List<CachedReviewItem>,
    ): CachedHostSnapshot? = update(context, origin, username, deviceId) {
        it.copy(reviews = reviews)
    }

    fun saveMemories(
        context: Context,
        origin: String,
        username: String,
        deviceId: UUID,
        memories: List<CachedMemoryItem>,
    ): CachedHostSnapshot? = update(context, origin, username, deviceId) {
        it.copy(memories = memories)
    }

    fun saveDeviceStatus(
        context: Context,
        origin: String,
        username: String,
        deviceId: UUID,
        status: HostDeviceStatus,
    ): CachedHostSnapshot? = update(context, origin, username, deviceId) {
        it.copy(deviceStatus = status)
    }

    @Synchronized
    fun clearAll(context: Context) {
        KeystoreAesGcm.delete(file(context))
    }
}
