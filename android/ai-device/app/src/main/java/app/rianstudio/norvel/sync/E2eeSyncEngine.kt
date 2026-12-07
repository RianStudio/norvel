package app.rianstudio.norvel.sync

import android.content.Context
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import app.rianstudio.norvel.core.account.AccountApi
import app.rianstudio.norvel.core.account.RemoteSyncRecord
import app.rianstudio.norvel.core.account.SyncPullResponse
import app.rianstudio.norvel.core.account.SyncPushRequestItem
import app.rianstudio.norvel.core.account.SyncPushResponse
import app.rianstudio.norvel.core.account.SyncVaultStatus
import app.rianstudio.norvel.storage.AccountTaskOwner
import app.rianstudio.norvel.storage.CompanionMemory
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.storage.EpisodeMemory
import app.rianstudio.norvel.storage.LocalSyncSnapshot
import app.rianstudio.norvel.storage.Memory
import app.rianstudio.norvel.storage.PersonaProfile

internal enum class SyncIssue {
    PASSPHRASE_TOO_SHORT,
    WRONG_PASSPHRASE,
    VAULT_NOT_INITIALIZED,
    VAULT_LOCKED_ON_DEVICE,
    UNSUPPORTED_VAULT_FORMAT,
}

internal class SyncFailure(val issue: SyncIssue) : Exception(issue.name)

internal data class SyncRunSummary(
    val pulledCount: Int,
    val pushedCount: Int,
    val conflictCount: Int,
    val latestVersion: Long,
    val syncedAtMs: Long,
)

internal interface SyncTransport {
    fun vaultStatus(): SyncVaultStatus
    fun initVault(
        kdfAlg: String,
        kdfSaltB64: String,
        kdfParamsJson: String,
        keyCheckB64: String,
        keyCheckNonceB64: String,
    ): SyncVaultStatus

    fun pull(sinceVersion: Long, limit: Int = 100): SyncPullResponse
    fun push(sourceDeviceId: String, items: List<SyncPushRequestItem>): SyncPushResponse
}

internal interface SyncLocalStore {
    suspend fun exportSnapshot(): LocalSyncSnapshot
    suspend fun applyRemote(
        entityType: String,
        entityId: String,
        deleted: Boolean,
        payload: JsonObject?,
        activeOwner: AccountTaskOwner?,
    ): Boolean
}

internal interface SyncStatePersistence {
    fun load(origin: String, username: String): LocalSyncState?
    fun save(state: LocalSyncState)
    fun clear()
}

internal class AccountApiSyncTransport(private val api: AccountApi) : SyncTransport {
    override fun vaultStatus() = api.syncVaultStatus()
    override fun initVault(
        kdfAlg: String,
        kdfSaltB64: String,
        kdfParamsJson: String,
        keyCheckB64: String,
        keyCheckNonceB64: String,
    ) = api.initSyncVault(kdfAlg, kdfSaltB64, kdfParamsJson, keyCheckB64, keyCheckNonceB64)

    override fun pull(sinceVersion: Long, limit: Int) = api.pullSync(sinceVersion, limit)
    override fun push(sourceDeviceId: String, items: List<SyncPushRequestItem>) =
        api.pushSync(sourceDeviceId, items)
}

internal class DeviceStoreSyncAdapter(private val store: DeviceStore) : SyncLocalStore {
    override suspend fun exportSnapshot(): LocalSyncSnapshot = store.exportSyncEntities()
    override suspend fun applyRemote(
        entityType: String,
        entityId: String,
        deleted: Boolean,
        payload: JsonObject?,
        activeOwner: AccountTaskOwner?,
    ): Boolean = store.applyRemoteSyncEntity(entityType, entityId, deleted, payload, activeOwner)
}

internal class ContextSyncStatePersistence(private val context: Context) : SyncStatePersistence {
    override fun load(origin: String, username: String): LocalSyncState? =
        SyncKeyStore.load(context, origin, username)

    override fun save(state: LocalSyncState) = SyncKeyStore.save(context, state)
    override fun clear() = SyncKeyStore.clear(context)
}

internal class E2eeSyncEngine(
    private val origin: String,
    private val username: String,
    private val sourceDeviceId: String,
    private val transport: SyncTransport,
    private val localStore: SyncLocalStore,
    private val persistence: SyncStatePersistence,
    private val activeOwner: AccountTaskOwner? = null,
    private val kdfParams: Argon2Params = Argon2Params(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun loadLocalState(): LocalSyncState? = persistence.load(origin, username)

    suspend fun setupAndSync(passphrase: String): SyncRunSummary {
        if (passphrase.length < MIN_SYNC_PASSPHRASE_CHARS) {
            throw SyncFailure(SyncIssue.PASSPHRASE_TOO_SHORT)
        }
        val salt = SyncCrypto.generateSalt()
        val vaultKey = SyncCrypto.deriveVaultKey(passphrase, salt, kdfParams)
        val check = SyncCrypto.createKeyCheck(vaultKey)
        try {
            val status = transport.initVault(
                kdfAlg = KDF_ALG_ARGON2ID_V1,
                kdfSaltB64 = SyncCrypto.encodeB64(salt),
                kdfParamsJson = kdfParams.toJsonString(),
                keyCheckB64 = SyncCrypto.encodeB64(check.ciphertext),
                keyCheckNonceB64 = SyncCrypto.encodeB64(check.nonce),
            )
            persistence.save(
                LocalSyncState(
                    origin = origin,
                    username = username,
                    vaultKey = vaultKey,
                    lastSyncedVersion = status.latestVersion,
                    lastSyncedAtMs = 0L,
                ),
            )
        } finally {
            vaultKey.fill(0)
        }
        return syncNow()
    }

    suspend fun unlockAndSync(passphrase: String, status: SyncVaultStatus? = null): SyncRunSummary {
        if (passphrase.length < MIN_SYNC_PASSPHRASE_CHARS) {
            throw SyncFailure(SyncIssue.PASSPHRASE_TOO_SHORT)
        }
        val vault = status ?: transport.vaultStatus()
        if (!vault.initialized) throw SyncFailure(SyncIssue.VAULT_NOT_INITIALIZED)
        if (vault.kdfAlg != KDF_ALG_ARGON2ID_V1) throw SyncFailure(SyncIssue.UNSUPPORTED_VAULT_FORMAT)
        val salt = vault.kdfSaltB64?.let(SyncCrypto::decodeB64)
            ?: throw SyncFailure(SyncIssue.UNSUPPORTED_VAULT_FORMAT)
        val params = vault.kdfParamsJson?.let(Argon2Params::parse)
            ?: throw SyncFailure(SyncIssue.UNSUPPORTED_VAULT_FORMAT)
        val checkCipher = vault.keyCheckB64?.let(SyncCrypto::decodeB64)
            ?: throw SyncFailure(SyncIssue.UNSUPPORTED_VAULT_FORMAT)
        val checkNonce = vault.keyCheckNonceB64?.let(SyncCrypto::decodeB64)
            ?: throw SyncFailure(SyncIssue.UNSUPPORTED_VAULT_FORMAT)

        val vaultKey = SyncCrypto.deriveVaultKey(passphrase, salt, params)
        try {
            if (!SyncCrypto.verifyKeyCheck(vaultKey, EncryptedBlob(checkCipher, checkNonce))) {
                throw SyncFailure(SyncIssue.WRONG_PASSPHRASE)
            }
            persistence.save(
                LocalSyncState(
                    origin = origin,
                    username = username,
                    vaultKey = vaultKey,
                    lastSyncedVersion = 0L,
                    lastSyncedAtMs = 0L,
                ),
            )
        } finally {
            vaultKey.fill(0)
        }
        return syncNow()
    }

    suspend fun syncNow(): SyncRunSummary {
        val state = persistence.load(origin, username) ?: throw SyncFailure(SyncIssue.VAULT_LOCKED_ON_DEVICE)
        try {
            val versions = state.entityVersions.toMutableMap()
            val hashes = state.entityHashes.toMutableMap()
            var latestVersion = state.lastSyncedVersion
            var pulledCount = 0

            // Phase A: Pull incremental updates from server
            var hasMore = true
            var cursor = state.lastSyncedVersion
            while (hasMore) {
                val pulled = transport.pull(cursor, limit = 100)
                latestVersion = maxOf(latestVersion, pulled.latestVersion)
                for (rec in pulled.records) {
                    applyRemoteRecord(state.vaultKey, rec, versions, hashes)
                    pulledCount++
                    if (rec.version > cursor) cursor = rec.version
                }
                hasMore = pulled.hasMore && pulled.records.isNotEmpty()
                if (!hasMore) cursor = maxOf(cursor, pulled.latestVersion)
            }
            latestVersion = maxOf(latestVersion, cursor)

            // Phase B: Export local snapshot and compute dirty items / deletions
            val snapshot = localStore.exportSnapshot()
            val localEntries = serializeSnapshot(snapshot)
            val pending = buildList {
                for ((key, entry) in localEntries) {
                    val prevHash = hashes[key]
                    if (prevHash != entry.hashB64) {
                        add(
                            PendingPush(
                                mapKey = key,
                                entityType = entry.entityType,
                                entityId = entry.entityId,
                                deleted = false,
                                plaintext = entry.plaintext,
                                hashB64 = entry.hashB64,
                                baseVersion = versions[key] ?: 0L,
                            ),
                        )
                    }
                }
                // Deletions for previously synced episodes/memories absent from current snapshot
                for (trackedKey in versions.keys) {
                    if (!localEntries.containsKey(trackedKey) && hashes[trackedKey] != TOMBSTONE_HASH) {
                        val parts = trackedKey.split(":", limit = 2)
                        if (parts.size == 2 && (parts[0] == "episode" || parts[0] == "memory")) {
                            add(
                                PendingPush(
                                    mapKey = trackedKey,
                                    entityType = parts[0],
                                    entityId = parts[1],
                                    deleted = true,
                                    plaintext = "{}".toByteArray(Charsets.UTF_8),
                                    hashB64 = TOMBSTONE_HASH,
                                    baseVersion = versions[trackedKey] ?: 0L,
                                ),
                            )
                        }
                    }
                }
            }

            var pushedCount = 0
            var conflictCount = 0
            if (pending.isNotEmpty()) {
                val chunks = pending.chunked(50)
                for (chunk in chunks) {
                    val reqItems = chunk.map { item ->
                        val blob = SyncCrypto.encryptRecord(
                            state.vaultKey,
                            item.entityType,
                            item.entityId,
                            item.deleted,
                            item.plaintext,
                        )
                        SyncPushRequestItem(
                            entityType = item.entityType,
                            entityId = item.entityId,
                            baseVersion = item.baseVersion,
                            deleted = item.deleted,
                            ciphertextB64 = SyncCrypto.encodeB64(blob.ciphertext),
                            nonceB64 = SyncCrypto.encodeB64(blob.nonce),
                        )
                    }
                    val pushResp = transport.push(sourceDeviceId, reqItems)
                    latestVersion = maxOf(latestVersion, pushResp.latestVersion)
                    val byKey = chunk.associateBy { it.mapKey }
                    for (applied in pushResp.applied) {
                        val k = LocalSyncState.entityKey(applied.entityType, applied.entityId)
                        versions[k] = applied.version
                        byKey[k]?.let { hashes[k] = it.hashB64 }
                        pushedCount++
                    }
                    for (conflict in pushResp.conflicts) {
                        conflictCount++
                        applyRemoteRecord(state.vaultKey, conflict.serverRecord, versions, hashes)
                    }
                }
            }

            val syncedAt = clock()
            persistence.save(
                state.copy(
                    lastSyncedVersion = latestVersion,
                    lastSyncedAtMs = syncedAt,
                    entityVersions = versions,
                    entityHashes = hashes,
                ),
            )
            return SyncRunSummary(
                pulledCount = pulledCount,
                pushedCount = pushedCount,
                conflictCount = conflictCount,
                latestVersion = latestVersion,
                syncedAtMs = syncedAt,
            )
        } finally {
            state.wipeKey()
        }
    }

    private suspend fun applyRemoteRecord(
        vaultKey: ByteArray,
        rec: RemoteSyncRecord,
        versions: MutableMap<String, Long>,
        hashes: MutableMap<String, String>,
    ) {
        val blob = EncryptedBlob(
            ciphertext = SyncCrypto.decodeB64(rec.ciphertextB64),
            nonce = SyncCrypto.decodeB64(rec.nonceB64),
        )
        val plain = SyncCrypto.decryptRecord(vaultKey, rec.entityType, rec.entityId, rec.deleted, blob)
        val payloadObj = if (rec.deleted) null else {
            runCatching { JsonParser.parseString(plain.toString(Charsets.UTF_8)).asJsonObject }.getOrNull()
        }
        localStore.applyRemote(rec.entityType, rec.entityId, rec.deleted, payloadObj, activeOwner)
        val mapKey = LocalSyncState.entityKey(rec.entityType, rec.entityId)
        versions[mapKey] = rec.version
        hashes[mapKey] = if (rec.deleted) TOMBSTONE_HASH else SyncCrypto.sha256B64(plain)
    }

    private data class SerializedEntity(
        val entityType: String,
        val entityId: String,
        val plaintext: ByteArray,
        val hashB64: String,
    )

    private data class PendingPush(
        val mapKey: String,
        val entityType: String,
        val entityId: String,
        val deleted: Boolean,
        val plaintext: ByteArray,
        val hashB64: String,
        val baseVersion: Long,
    )

    private fun serializeSnapshot(snapshot: LocalSyncSnapshot): Map<String, SerializedEntity> = buildMap {
        snapshot.persona?.let { p ->
            val bytes = encodePersona(p)
            put(
                LocalSyncState.entityKey("persona_profile", "default"),
                SerializedEntity("persona_profile", "default", bytes, SyncCrypto.sha256B64(bytes)),
            )
        }
        snapshot.companion?.let { c ->
            val bytes = encodeCompanion(c)
            put(
                LocalSyncState.entityKey("companion_memory", "default"),
                SerializedEntity("companion_memory", "default", bytes, SyncCrypto.sha256B64(bytes)),
            )
        }
        snapshot.episodes.forEach { ep ->
            val bytes = encodeEpisode(ep)
            put(
                LocalSyncState.entityKey("episode", ep.episodeId),
                SerializedEntity("episode", ep.episodeId, bytes, SyncCrypto.sha256B64(bytes)),
            )
        }
        snapshot.memories.forEach { mem ->
            val bytes = encodeMemory(mem)
            put(
                LocalSyncState.entityKey("memory", mem.memoryId),
                SerializedEntity("memory", mem.memoryId, bytes, SyncCrypto.sha256B64(bytes)),
            )
        }
    }

    companion object {
        private const val TOMBSTONE_HASH = "TOMBSTONE"

        fun encodePersona(p: PersonaProfile): ByteArray = JsonObject().apply {
            addProperty("core_trait", p.coreTrait)
            addProperty("rapport", p.rapport)
            addProperty("style_anchors_json", p.styleAnchorsJson)
            addProperty("revision", p.revision)
            addProperty("updated_at", p.updatedAt)
        }.toString().toByteArray(Charsets.UTF_8)

        fun encodeCompanion(c: CompanionMemory): ByteArray = JsonObject().apply {
            addProperty("revision", c.revision)
            addProperty("summary", c.summary)
            addProperty("recent", c.recent)
        }.toString().toByteArray(Charsets.UTF_8)

        fun encodeEpisode(ep: EpisodeMemory): ByteArray = JsonObject().apply {
            addProperty("episode_id", ep.episodeId)
            addProperty("summary", ep.summary)
            addProperty("emotion", ep.emotion)
            addProperty("topics", ep.topics)
            addProperty("importance", ep.importance)
            addProperty("event_at", ep.eventAt)
            addProperty("created_at", ep.createdAt)
            addProperty("valid_from", ep.validFrom)
            ep.supersededAt?.let { addProperty("superseded_at", it) }
            ep.supersededBy?.let { addProperty("superseded_by", it) }
            addProperty("status", ep.status)
            addProperty("revision", ep.revision)
        }.toString().toByteArray(Charsets.UTF_8)

        fun encodeMemory(m: Memory): ByteArray = JsonObject().apply {
            addProperty("memory_id", m.memoryId)
            addProperty("content", m.content)
            addProperty("source_kind", m.sourceKind)
            addProperty("source_id", m.sourceId)
            addProperty("created_at", m.createdAt)
            addProperty("updated_at", m.updatedAt)
            addProperty("revision", m.revision)
        }.toString().toByteArray(Charsets.UTF_8)
    }
}
