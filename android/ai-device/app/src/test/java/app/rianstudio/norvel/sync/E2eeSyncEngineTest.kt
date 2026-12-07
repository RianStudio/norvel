package app.rianstudio.norvel.sync

import com.google.gson.JsonObject
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import app.rianstudio.norvel.core.account.RemoteSyncRecord
import app.rianstudio.norvel.core.account.SyncAppliedResult
import app.rianstudio.norvel.core.account.SyncConflictResult
import app.rianstudio.norvel.core.account.SyncPullResponse
import app.rianstudio.norvel.core.account.SyncPushRequestItem
import app.rianstudio.norvel.core.account.SyncPushResponse
import app.rianstudio.norvel.core.account.SyncVaultStatus
import app.rianstudio.norvel.storage.AccountTaskOwner
import app.rianstudio.norvel.storage.CompanionMemory
import app.rianstudio.norvel.storage.EPISODE_STATUS_ACTIVE
import app.rianstudio.norvel.storage.EpisodeMemory
import app.rianstudio.norvel.storage.LocalSyncSnapshot
import app.rianstudio.norvel.storage.Memory
import app.rianstudio.norvel.storage.PersonaProfile

private class FakeServerVault : SyncTransport {
    var vault: SyncVaultStatus = SyncVaultStatus(initialized = false)
    var latestVersion = 0L
    val records = linkedMapOf<Pair<String, String>, RemoteSyncRecord>()

    override fun vaultStatus(): SyncVaultStatus = vault

    override fun initVault(
        kdfAlg: String,
        kdfSaltB64: String,
        kdfParamsJson: String,
        keyCheckB64: String,
        keyCheckNonceB64: String,
    ): SyncVaultStatus {
        check(!vault.initialized)
        vault = SyncVaultStatus(
            initialized = true,
            kdfAlg = kdfAlg,
            kdfSaltB64 = kdfSaltB64,
            kdfParamsJson = kdfParamsJson,
            keyCheckB64 = keyCheckB64,
            keyCheckNonceB64 = keyCheckNonceB64,
            latestVersion = 0L,
            updatedAtMs = 1L,
        )
        return vault
    }

    override fun pull(sinceVersion: Long, limit: Int): SyncPullResponse {
        val matching = records.values
            .filter { it.version > sinceVersion }
            .sortedBy { it.version }
        val page = matching.take(limit)
        return SyncPullResponse(latestVersion, matching.size > limit, page)
    }

    override fun push(sourceDeviceId: String, items: List<SyncPushRequestItem>): SyncPushResponse {
        val applied = mutableListOf<SyncAppliedResult>()
        val conflicts = mutableListOf<SyncConflictResult>()
        for (item in items) {
            val key = item.entityType to item.entityId
            val existing = records[key]
            val currentVer = existing?.version ?: 0L
            if (currentVer != item.baseVersion && existing != null) {
                conflicts.add(SyncConflictResult(item.entityType, item.entityId, currentVer, existing))
                continue
            }
            latestVersion += 1L
            val rec = RemoteSyncRecord(
                entityType = item.entityType,
                entityId = item.entityId,
                version = latestVersion,
                deleted = item.deleted,
                ciphertextB64 = item.ciphertextB64,
                nonceB64 = item.nonceB64,
                sourceDeviceId = sourceDeviceId,
                updatedAtMs = 100L + latestVersion,
            )
            records[key] = rec
            applied.add(SyncAppliedResult(item.entityType, item.entityId, latestVersion))
        }
        vault = vault.copy(latestVersion = latestVersion)
        return SyncPushResponse(latestVersion, applied, conflicts)
    }
}

private class InMemorySyncStore(
    var persona: PersonaProfile? = null,
    var companion: CompanionMemory? = null,
    val episodes: MutableMap<String, EpisodeMemory> = linkedMapOf(),
    val memories: MutableMap<String, Memory> = linkedMapOf(),
) : SyncLocalStore {
    override suspend fun exportSnapshot(): LocalSyncSnapshot = LocalSyncSnapshot(
        persona = persona,
        companion = companion,
        episodes = episodes.values.toList(),
        memories = memories.values.toList(),
    )

    override suspend fun applyRemote(
        entityType: String,
        entityId: String,
        deleted: Boolean,
        payload: JsonObject?,
        activeOwner: AccountTaskOwner?,
    ): Boolean {
        if (deleted) {
            when (entityType) {
                "episode" -> return episodes.remove(entityId) != null
                "memory" -> return memories.remove(entityId) != null
            }
            return false
        }
        val p = payload ?: return false
        when (entityType) {
            "persona_profile" -> {
                val remoteRev = p.get("revision").asLong
                if ((persona?.revision ?: -1L) < remoteRev) {
                    persona = PersonaProfile(
                        slot = 1,
                        coreTrait = p.get("core_trait").asString,
                        rapport = p.get("rapport").asString,
                        styleAnchorsJson = p.get("style_anchors_json").asString,
                        revision = remoteRev,
                        updatedAt = p.get("updated_at").asLong,
                    )
                    return true
                }
            }

            "companion_memory" -> {
                val remoteRev = p.get("revision").asLong
                if ((companion?.revision ?: -1L) < remoteRev) {
                    companion = CompanionMemory(
                        origin = activeOwner?.origin ?: "origin",
                        registration = activeOwner?.registration ?: "reg",
                        revision = remoteRev,
                        summary = p.get("summary").asString,
                        recent = p.get("recent").asString,
                    )
                    return true
                }
            }

            "episode" -> {
                val remoteRev = p.get("revision").asInt
                if ((episodes[entityId]?.revision ?: 0) < remoteRev || episodes[entityId] == null) {
                    episodes[entityId] = EpisodeMemory(
                        episodeId = entityId,
                        summary = p.get("summary").asString,
                        emotion = p.get("emotion").asString,
                        topics = p.get("topics").asString,
                        importance = p.get("importance").asInt,
                        eventAt = p.get("event_at").asLong,
                        createdAt = p.get("created_at").asLong,
                        validFrom = p.get("valid_from").asLong,
                        status = p.get("status").asString,
                        revision = remoteRev,
                    )
                    return true
                }
            }

            "memory" -> {
                val remoteRev = p.get("revision").asInt
                if ((memories[entityId]?.revision ?: 0) < remoteRev || memories[entityId] == null) {
                    memories[entityId] = Memory(
                        memoryId = entityId,
                        content = p.get("content").asString,
                        sourceKind = p.get("source_kind").asString,
                        sourceId = p.get("source_id").asString,
                        createdAt = p.get("created_at").asLong,
                        updatedAt = p.get("updated_at").asLong,
                        revision = remoteRev,
                    )
                    return true
                }
            }
        }
        return false
    }
}

private class InMemoryPersistence : SyncStatePersistence {
    private var stored: LocalSyncState? = null
    override fun load(origin: String, username: String): LocalSyncState? =
        stored?.takeIf { it.origin == origin && it.username == username }?.let {
            it.copy(vaultKey = it.vaultKey.copyOf())
        }

    override fun save(state: LocalSyncState) {
        stored = state.copy(vaultKey = state.vaultKey.copyOf())
    }

    override fun clear() {
        stored?.wipeKey()
        stored = null
    }
}

class E2eeSyncEngineTest {
    private val fastKdf = Argon2Params(memoryKb = 2048, iterations = 1, parallelism = 1)

    @Test
    fun syncsPersonaEpisodesMemoriesZeroKnowledgeAcrossTwoDevices() = runBlocking {
        val server = FakeServerVault()
        val storeA = InMemorySyncStore(
            persona = PersonaProfile(1, "Calm and direct Norvel", "Enjoys chatting after dinner", "[]", revision = 3L, updatedAt = 50L),
            companion = CompanionMemory("https://acct", "device-A", revision = 5L, summary = "## About You\nLives in Hangzhou", recent = "[]"),
            episodes = mutableMapOf(
                "ep-secret-1" to EpisodeMemory(
                    episodeId = "ep-secret-1",
                    summary = "User decided to switch to a job closer to West Lake next month",
                    emotion = "Anticipation",
                    topics = "work,Hangzhou",
                    importance = 5,
                    eventAt = 1000L,
                    createdAt = 1000L,
                    validFrom = 1000L,
                    status = EPISODE_STATUS_ACTIVE,
                    revision = 1,
                ),
            ),
            memories = mutableMapOf(
                "11111111-1111-4111-8111-111111111111" to Memory(
                    memoryId = "11111111-1111-4111-8111-111111111111",
                    content = "Top secret memo body ABC",
                    sourceKind = "device",
                    sourceId = "device-A",
                    createdAt = 2000L,
                    updatedAt = 2000L,
                    revision = 1,
                ),
            ),
        )
        val persistA = InMemoryPersistence()
        val engineA = E2eeSyncEngine(
            origin = "https://acct",
            username = "alice",
            sourceDeviceId = "device-A",
            transport = server,
            localStore = storeA,
            persistence = persistA,
            activeOwner = AccountTaskOwner("https://acct", "device-A"),
            kdfParams = fastKdf,
        )

        val pushSummary = engineA.setupAndSync("correct-passphrase-123")
        assertEquals(4, pushSummary.pushedCount)
        assertEquals(4L, pushSummary.latestVersion)

        // Verify zero plaintext leaks into server ciphertext records
        for (rec in server.records.values) {
            val rawCipherBytes = Base64.getDecoder().decode(rec.ciphertextB64).toString(Charsets.UTF_8)
            assertFalse(rawCipherBytes.contains("Hangzhou"))
            assertFalse(rawCipherBytes.contains("Top secret"))
            assertFalse(rawCipherBytes.contains("West Lake"))
        }

        // Device B unlocks with wrong passphrase -> rejected without modifying storeB
        val storeB = InMemorySyncStore()
        val persistB = InMemoryPersistence()
        val engineB = E2eeSyncEngine(
            origin = "https://acct",
            username = "alice",
            sourceDeviceId = "device-B",
            transport = server,
            localStore = storeB,
            persistence = persistB,
            activeOwner = AccountTaskOwner("https://acct", "device-B"),
            kdfParams = fastKdf,
        )

        val wrongPass = runCatching { engineB.unlockAndSync("wrong-passphrase-999") }
        assertTrue(wrongPass.isFailure)
        assertEquals(SyncIssue.WRONG_PASSPHRASE, (wrongPass.exceptionOrNull() as SyncFailure).issue)
        assertTrue(storeB.memories.isEmpty())

        // Device B unlocks with correct passphrase -> restores all 4 entities cleanly
        val pullSummary = engineB.unlockAndSync("correct-passphrase-123")
        assertEquals(4, pullSummary.pulledCount)
        assertEquals(0, pullSummary.pushedCount)
        assertEquals("Calm and direct Norvel", storeB.persona?.coreTrait)
        assertEquals("## About You\nLives in Hangzhou", storeB.companion?.summary)
        // Companion registration stays bound to Device B, NOT Device A
        assertEquals("device-B", storeB.companion?.registration)
        assertEquals("Top secret memo body ABC", storeB.memories["11111111-1111-4111-8111-111111111111"]?.content)
        assertEquals("Anticipation", storeB.episodes["ep-secret-1"]?.emotion)

        // Idempotent second sync pushes 0 dirty items
        val secondSync = engineB.syncNow()
        assertEquals(0, secondSync.pushedCount)
        assertEquals(0, secondSync.pulledCount)

        // Deleting an episode on Device A propagates tombstone to Device B
        storeA.episodes.remove("ep-secret-1")
        val delPush = engineA.syncNow()
        assertEquals(1, delPush.pushedCount)
        val delPull = engineB.syncNow()
        assertEquals(1, delPull.pulledCount)
        assertTrue(storeB.episodes.isEmpty())
    }
}
