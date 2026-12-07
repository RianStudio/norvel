package app.rianstudio.norvel.storage

import app.rianstudio.norvel.reminders.ReminderNotifications
import android.app.KeyguardManager
import android.content.Context
import android.database.SQLException
import android.os.UserManager
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.ProviderException
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.SecretKey

internal const val MAX_MEMORY_BYTES = 4096
internal fun contentDigest(text: String): String =
    Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(text.toByteArray()))

internal const val MAX_MEMORY_PAGE = 50
internal const val MAX_MEMORY_SEARCH_BYTES = 256
internal const val EDITOR_APPROVAL_WINDOW = 2 * 60_000L
internal class EditorPreviewTime(
    private val wallMillis: Long = System.currentTimeMillis(),
    private val elapsedMillis: Long = android.os.SystemClock.elapsedRealtime(),
) {
    fun remaining(wallNow: Long = System.currentTimeMillis(), elapsedNow: Long = android.os.SystemClock.elapsedRealtime()): Long? {
        if (wallMillis !in 0..wallNow || elapsedMillis !in 0..elapsedNow) return null
        val age = maxOf(wallNow - wallMillis, elapsedNow - elapsedMillis)
        return (EDITOR_APPROVAL_WINDOW - age).takeIf { it >= 0 }
    }
}

internal const val RECEIPT_WINDOW_MS = 24 * 60 * 60 * 1_000L
private const val MAX_RECEIPTS = 4096
private const val REVIEWED_CREATE = "local.memory.create"
private const val REHEARSAL_ORIGIN = "rehearsal"
private const val REHEARSAL_REGISTRATION = "rehearsal"

internal enum class StoreIssue {
    LOCKED,
    KEY_UNAVAILABLE,
    STORAGE_UNAVAILABLE,
    INVALID_TEXT,
}

internal enum class MemoryIssue {
    NOT_FOUND,
    REQUEST_EXPIRED,
    CONFLICT,
    RECEIPT_LIMIT,
}

internal class StoreFailure(val issue: StoreIssue) : Exception(issue.name)
internal class MemoryFailure(val issue: MemoryIssue) : Exception(issue.name)

internal data class DeviceSnapshot(val identity: DeviceIdentity, val latest: Memory?)

internal data class LocalSyncSnapshot(
    val persona: PersonaProfile?,
    val companion: CompanionMemory?,
    val episodes: List<EpisodeMemory>,
    val memories: List<Memory>,
)

internal enum class MutationKind(val operation: String) {
    CREATE("memory.create"),
    DELETE("memory.delete"),
}

internal sealed class MemoryMutation(val kind: MutationKind) {
    class Create(val content: String) : MemoryMutation(MutationKind.CREATE)
    class Delete(val id: UUID) : MemoryMutation(MutationKind.DELETE)
}

internal data class MutationTicket(val requestId: String, val expiresAt: Long)
internal class MemoryReviewTicket(val id: UUID = UUID.randomUUID(), val issuedAt: Long = System.currentTimeMillis())
internal data class MutationResult(val memoryId: String, val revision: Int, val committedAt: Long, val deleted: Boolean)
internal data class MemoryCursor(val createdAt: Long, val id: UUID)
internal data class MemoryPage(val items: List<Memory>, val next: MemoryCursor?)

internal fun validMemorySearch(query: String): Boolean =
    query.length <= MAX_MEMORY_SEARCH_BYTES && '\u0000' !in query &&
        Charsets.UTF_8.newEncoder().canEncode(query) && query.toByteArray().size <= MAX_MEMORY_SEARCH_BYTES

internal class StandbySession internal constructor(
    private val rawKey: ByteArray,
    val publicKeyId: String,
) {
    @Volatile private var closed = false

    @Synchronized
    fun isActive(): Boolean = !closed

    @Synchronized
    fun requireActive(context: Context) {
        val user = context.getSystemService(UserManager::class.java)
        if (closed || !user.isUserUnlocked) throw StoreFailure(StoreIssue.LOCKED)
    }

    @Synchronized
    fun copyKey(): ByteArray {
        if (closed) throw StoreFailure(StoreIssue.LOCKED)
        return rawKey.copyOf()
    }

    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        rawKey.fill(0)
    }
}

internal fun requireDeviceUnlocked(context: Context) {
    val user = context.getSystemService(UserManager::class.java)
    val keyguard = context.getSystemService(KeyguardManager::class.java)
    if (!user.isUserUnlocked || keyguard.isDeviceLocked) throw StoreFailure(StoreIssue.LOCKED)
}

internal fun requireUserUnlocked(context: Context) {
    val user = context.getSystemService(UserManager::class.java)
    if (!user.isUserUnlocked) throw StoreFailure(StoreIssue.LOCKED)
}

internal class DeviceStore(
    context: Context,
    private val directory: File = File(context.noBackupFilesDir, "device-store"),
    private val keyPrefix: String = DEVICE_KEY_PREFIX,
    private val clock: () -> Long = System::currentTimeMillis,
    private val standbySession: StandbySession? = null,
) {
    private fun requireAccess(allowLockedStandby: Boolean = false) {
        val active = standbySession
        when {
            active != null -> active.requireActive(application)
            allowLockedStandby -> requireUserUnlocked(application)
            else -> requireDeviceUnlocked(application)
        }
    }

    suspend fun openStandbySession(allowLocked: Boolean = false): StandbySession =
        operation(allowLockedStandby = allowLocked) {
            if (!allowLocked) requireDeviceUnlocked(application)
            val record = readyRecord()
            if (allowLocked && record.version == JOURNAL_VERSION_V1) {
                // Legacy V1 keys require an unlocked screen once to unwrap and re-seal under V2.
                throw StoreFailure(StoreIssue.LOCKED)
            }
            val publicKeyId = keys.publicKeyId()
            val wrappingKey = wrappingKeyFor(record)
            val key = journal.unwrap(record, wrappingKey, publicKeyId)
            try {
                val database = openDeviceDatabase(application, databaseFile, key)
                try {
                    val identity = database.identity().get() ?: throw StoreFailure(StoreIssue.STORAGE_UNAVAILABLE)
                    requireMatchingKey(identity, publicKeyId)
                    migrateLegacyJournalIfNeeded(record, key, publicKeyId)
                    StandbySession(key.copyOf(), publicKeyId)
                } finally {
                    database.close()
                }
            } finally {
                key.fill(0)
            }
        }
    private val application = context.applicationContext
    private val isDeviceStore = directory == File(application.noBackupFilesDir, "device-store")
    internal val databaseFile = File(directory, "memory.db")
    internal val journal = ProvisioningJournal(File(directory, "provisioning"))
    private val keys by lazy { DeviceKeys(keyPrefix) }
    private val remoteChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val remoteMemoryChanges = remoteChanges.asSharedFlow()

    suspend fun read(): DeviceSnapshot? = operation {
        val record = inspect() ?: return@operation null
        when (record.stage) {
            ProvisioningStage.PREPARING -> null
            ProvisioningStage.PENDING -> {
                journal.unwrap(record, wrappingKeyFor(record), keys.publicKeyId()).fill(0)
                null
            }
            ProvisioningStage.READY -> withDatabase(record) { database, identity ->
                DeviceSnapshot(identity, database.memories().latest())
            }
        }
    }

    suspend fun installationId(): String = initialize(includeLatestMemory = false).identity.deviceId

    suspend fun initialize(): DeviceSnapshot = initialize(includeLatestMemory = true)

    private suspend fun initialize(includeLatestMemory: Boolean): DeviceSnapshot = operation {
        var record = inspect()
        if (record == null) {
            if (!directory.isDirectory && !directory.mkdirs()) {
                throw StoreFailure(StoreIssue.STORAGE_UNAVAILABLE)
            }
            journal.begin()
            record = journal.read() ?: throw StoreFailure(StoreIssue.STORAGE_UNAVAILABLE)
        }
        if (record.stage == ProvisioningStage.PREPARING) {
            keys.prepare()
            val key = ByteArray(32)
            try {
                SecureRandom().nextBytes(key)
                journal.seal(ProvisioningStage.PENDING, key, keys.wrappingKey(), keys.publicKeyId())
            } finally {
                key.fill(0)
            }
            record = journal.read() ?: throw StoreFailure(StoreIssue.STORAGE_UNAVAILABLE)
        }
        if (record.stage == ProvisioningStage.READY) {
            return@operation withDatabase(record) { database, identity ->
                DeviceSnapshot(identity, if (includeLatestMemory) database.memories().latest() else null)
            }
        }

        val publicKeyId = keys.publicKeyId()
        withUnwrappedDatabase(record, publicKeyId) { database, key, _ ->
            val found = database.identity().get()
            val identity = if (found == null) {
                if (database.memories().hasAny() || database.companionMemory().read() != null) throw StoreFailure(StoreIssue.STORAGE_UNAVAILABLE)
                val created = DeviceIdentity(UUID.randomUUID().toString(), publicKeyId, "Norvel", clock())
                database.durableWrite { database.identity().insert(created) }
                created
            } else {
                requireMatchingKey(found, publicKeyId)
                found
            }
            keys.prepareWrappingKey()
            journal.seal(ProvisioningStage.READY, key, keys.wrappingKey(), publicKeyId, JOURNAL_VERSION_V2)
            if (record.version == JOURNAL_VERSION_V1) keys.deleteLegacyWrappingKey()
            DeviceSnapshot(identity, null)
        }
    }

    suspend fun save(content: String): DeviceSnapshot = operation {
        val text = normalize(content)
        withDatabase(readyRecord()) { database, identity ->
            val memory = newMemory(text, "device", identity.deviceId, clock())
            database.durableWrite { database.memories().insert(memory) }
            refreshMemoryContents()
            DeviceSnapshot(identity, memory)
        }
    }

    suspend fun confirmMemory(review: MemoryReviewTicket, content: String): Memory = operation {
        val text = normalize(content)
        val digest = contentDigest(text)
        withDatabase(readyRecord()) { database, identity ->
            database.durableWrite {
                val receipts = database.receipts()
                val memories = database.memories()
                val requestId = review.id.toString()
                val now = clock()
                val expiresAt = review.issuedAt + RECEIPT_WINDOW_MS
                if (now < review.issuedAt || now >= expiresAt) throw MemoryFailure(MemoryIssue.REQUEST_EXPIRED)
                val previous = receipts.get(identity.deviceId, requestId)
                if (previous != null) {
                    if (previous.operation != REVIEWED_CREATE || previous.payloadDigest != digest) {
                        throw MemoryFailure(MemoryIssue.CONFLICT)
                    }
                    return@durableWrite memories.get(checkNotNull(previous.memoryId))
                        ?: throw MemoryFailure(MemoryIssue.NOT_FOUND)
                }
                receipts.removeExpired(now)
                if (receipts.count() >= MAX_RECEIPTS) throw MemoryFailure(MemoryIssue.RECEIPT_LIMIT)
                val memory = newMemory(text, "device", identity.deviceId, now)
                memories.insert(memory)
                receipts.insert(RequestReceipt(
                    identity.deviceId, requestId, REVIEWED_CREATE, review.issuedAt, expiresAt,
                    digest, memory.memoryId, memory.revision, now,
                ))
                memory
            }.also { refreshMemoryContents() }
        }
    }

    suspend fun correctMemory(id: String, expectedRevision: Int, content: String): Memory = operation {
        val text = normalize(content)
        withDatabase(readyRecord()) { database, _ ->
            database.durableWrite {
                val memories = database.memories()
                val existing = memories.get(id) ?: throw MemoryFailure(MemoryIssue.NOT_FOUND)
                if (existing.revision != expectedRevision) {
                    if (existing.revision.toLong() == expectedRevision.toLong() + 1 && existing.content == text) {
                        return@durableWrite existing
                    }
                    throw MemoryFailure(MemoryIssue.CONFLICT)
                }
                if (existing.content == text) return@durableWrite existing
                if (existing.revision == Int.MAX_VALUE) throw MemoryFailure(MemoryIssue.CONFLICT)
                val corrected = existing.copy(
                    content = text,
                    updatedAt = maxOf(existing.updatedAt, clock()),
                    revision = existing.revision + 1,
                )
                check(memories.update(corrected) == 1)
                database.tasks().discardDraftsUsing(id)
                corrected
            }.also { refreshMemoryContents(affectsTasks = true) }
        }
    }

    suspend fun prepareMutation(client: UUID, kind: MutationKind, authorize: () -> Unit): MutationTicket = operation {
        authorize()
        withDatabase(readyRecord()) { database, _ ->
            database.durableWrite {
                authorize()
                val receipts = database.receipts()
                val now = clock()
                receipts.removeExpired(now)
                if (receipts.count() >= MAX_RECEIPTS) throw MemoryFailure(MemoryIssue.RECEIPT_LIMIT)
                val ticket = MutationTicket(UUID.randomUUID().toString(), now + RECEIPT_WINDOW_MS)
                receipts.insert(RequestReceipt(client.toString(), ticket.requestId, kind.operation, now, ticket.expiresAt))
                authorize()
                ticket
            }
        }
    }

    suspend fun mutateMemory(
        client: UUID,
        requestId: UUID,
        mutation: MemoryMutation,
        authorize: () -> Unit,
    ): MutationResult {
        var changed = false
        try {
            return applyMutation(client, requestId, mutation, authorize) { changed = true }
        } finally {
            if (changed) {
                remoteChanges.tryEmit(Unit)
                refreshMemoryContents(affectsTasks = mutation is MemoryMutation.Delete)
            }
        }
    }

    private suspend fun applyMutation(
        client: UUID,
        requestId: UUID,
        mutation: MemoryMutation,
        authorize: () -> Unit,
        markChanged: () -> Unit,
    ): MutationResult = operation {
        authorize()
        val payload = when (mutation) {
            is MemoryMutation.Create -> normalize(mutation.content)
            is MemoryMutation.Delete -> mutation.id.toString()
        }
        val digest = contentDigest(payload)
        withDatabase(readyRecord()) { database, _ ->
            database.durableWrite {
                authorize()
                val now = clock()
                val receipts = database.receipts()
                val memories = database.memories()
                val receipt = receipts.get(client.toString(), requestId.toString()) ?: return@durableWrite null
                if (now < receipt.issuedAt) return@durableWrite null
                if (now >= receipt.expiresAt) {
                    receipts.removeExpired(now)
                    authorize()
                    return@durableWrite null
                }
                if (receipt.operation != mutation.kind.operation ||
                    (receipt.payloadDigest != null && receipt.payloadDigest != digest)
                ) throw MemoryFailure(MemoryIssue.CONFLICT)

                if (receipt.payloadDigest != null) {
                    val id = checkNotNull(receipt.memoryId)
                    return@durableWrite MutationResult(
                        id, checkNotNull(receipt.revision), checkNotNull(receipt.committedAt), !memories.exists(id),
                    )
                }
                // Re-read any displayed snapshot even if a response is lost at commit time.
                markChanged()
                val memory = when (mutation) {
                    is MemoryMutation.Create -> newMemory(payload, "client", client.toString(), now).also { memories.insert(it) }
                    is MemoryMutation.Delete -> {
                        val existing = memories.get(payload) ?: throw MemoryFailure(MemoryIssue.NOT_FOUND)
                        check(memories.delete(payload) == 1)
                        database.tasks().discardDraftsUsing(payload)
                        existing
                    }
                }
                val deleted = mutation is MemoryMutation.Delete
                val revision = memory.revision + if (deleted) 1 else 0
                check(receipts.update(receipt.copy(
                    payloadDigest = digest, memoryId = memory.memoryId, revision = revision, committedAt = now,
                )) == 1)
                authorize()
                MutationResult(memory.memoryId, revision, now, deleted)
            }
        } ?: throw MemoryFailure(MemoryIssue.REQUEST_EXPIRED)
    }

    suspend fun getMemory(id: UUID, authorize: () -> Unit): Memory = operation {
        authorize()
        withDatabase(readyRecord()) { database, _ ->
            authorize()
            val record = database.memories().get(id.toString())
            authorize()
            record ?: throw MemoryFailure(MemoryIssue.NOT_FOUND)
        }
    }

    suspend fun listMemories(cursor: MemoryCursor?, limit: Int, authorize: () -> Unit, query: String = ""): MemoryPage = operation {
        require(limit in 1..MAX_MEMORY_PAGE)
        authorize()
        if (!validMemorySearch(query)) throw StoreFailure(StoreIssue.INVALID_TEXT)
        withDatabase(readyRecord()) { database, _ ->
            authorize()
            val page = database.memories().page(cursor, limit, query.trim().ifEmpty { null })
            authorize()
            page
        }
    }

    suspend fun localMemoryExists(id: String): Boolean = operation {
        withDatabase(readyRecord()) { database, _ ->
            database.memories().exists(id).also { requireDeviceUnlocked(application) }
        }
    }

    suspend fun listLocalMemories(
        cursor: MemoryCursor?, limit: Int, query: String = "", includeEarlier: Boolean = false,
    ): MemoryPage = operation {
        require(limit in 1..MAX_MEMORY_PAGE)
        val search = query.trim()
        if (!validMemorySearch(search)) throw StoreFailure(StoreIssue.INVALID_TEXT)
        withDatabase(readyRecord()) { database, _ ->
            val dao = database.memories()
            val filter = search.ifEmpty { null }
            val page = dao.page(cursor, limit, filter)
            val result = if (includeEarlier && cursor != null) {
                page.copy(items = dao.through(cursor.createdAt, cursor.id.toString(), filter) + page.items)
            } else page
            requireDeviceUnlocked(application)
            result
        }
    }

    suspend fun localTaskSources(query: String, offset: Int, limit: Int): List<TaskSourceCandidate> = operation {
        require(offset >= 0 && limit > 0)
        val search = query.trim()
        if (!validMemorySearch(search)) throw StoreFailure(StoreIssue.INVALID_TEXT)
        withDatabase(readyRecord()) { database, _ ->
            val lookup = TaskSourceSearch(search)
            val rows = database.memories().taskSources(lookup.page(offset, limit)).map(lookup::candidate)
            requireDeviceUnlocked(application)
            rows
        }
    }

    suspend fun accountTaskSources(
        query: String,
        offset: Int,
        limit: Int,
        authorize: () -> Unit,
    ): List<TaskSourceCandidate> = operation {
        require(offset >= 0 && limit in 1..MAX_MEMORY_PAGE + 1)
        authorize()
        val search = query.trim()
        if (!validMemorySearch(search)) throw StoreFailure(StoreIssue.INVALID_TEXT)
        withDatabase(readyRecord()) { database, _ ->
            authorize()
            val lookup = TaskSourceSearch(search)
            val rows = database.memories().taskSources(lookup.page(offset, limit)).map(lookup::candidate)
            authorize()
            requireAccess()
            rows
        }
    }

    suspend fun createLocalTask(id: UUID, instruction: String, sources: List<SelectedVersion>): DraftTask =
        createTask(id, instruction, sources, null) {}

    suspend fun createAccountTask(
        owner: AccountTaskOwner, id: UUID, instruction: String, sources: List<SelectedVersion>, verify: () -> Unit,
    ): DraftTask = createTask(id, instruction, sources, owner, verify)

    private suspend fun createTask(
        id: UUID, instruction: String, sources: List<SelectedVersion>, owner: AccountTaskOwner?, verify: () -> Unit,
    ): DraftTask = operation {
        verify()
        val text = normalize(instruction)
        val taskId = id.toString()
        val sorted = sources.sortedBy { it.memoryId }
        require(sorted.size in 1..MAX_TASK_SOURCES && sorted.distinctBy { it.memoryId }.size == sorted.size)
        withDatabase(readyRecord()) { database, _ ->
            database.durableWrite {
                val tasks = database.tasks()
                val previous = tasks.get(taskId)
                if (previous != null) {
                    if (owner != null && (previous.ownerOrigin != owner.origin || previous.ownerRegistration != owner.registration)) {
                        throw MemoryFailure(MemoryIssue.NOT_FOUND)
                    }
                    if (previous.instruction != text || tasks.sources(taskId).map { SelectedVersion(it.memoryId, it.revision) } != sorted) {
                        throw MemoryFailure(MemoryIssue.CONFLICT)
                    }
                    verify()
                    requireAccess()
                    return@durableWrite previous
                }
                for (source in sorted) {
                    val revision = tasks.currentRevision(source.memoryId) ?: throw MemoryFailure(MemoryIssue.NOT_FOUND)
                    if (source.revision != revision) throw MemoryFailure(MemoryIssue.CONFLICT)
                }
                val now = clock()
                val task = DraftTask(taskId, text, now, ownerOrigin = owner?.origin,
                    ownerRegistration = owner?.registration, assignedAt = owner?.let { now })
                tasks.insert(task)
                tasks.insertSources(sorted.map { DraftTaskSource(taskId, it.memoryId, it.revision) })
                verify()
                requireAccess()
                task
            }.also { refreshTaskContents() }
        }
    }

    suspend fun localTaskSummaries(
        after: MemoryCursor?, limit: Int, query: String = "", includeEarlier: Boolean = false,
    ): LocalTaskSummaryPage = operation {
        require(limit in 1..MAX_MEMORY_PAGE)
        if (!validMemorySearch(query)) throw StoreFailure(StoreIssue.INVALID_TEXT)
        withDatabase(readyRecord()) { database, _ ->
            val dao = database.tasks()
            val filter = query.ifEmpty { null }
            val earlier = if (includeEarlier && after != null) dao.through(after.createdAt, after.id.toString(), filter) else emptyList()
            val page = dao.page(after?.createdAt, after?.id?.toString(), limit, filter)
            requireDeviceUnlocked(application)
            LocalTaskSummaryPage(earlier, page)
        }
    }

    suspend fun localTaskDetail(id: String): TaskDetail = localTaskSnapshot(id).detail

    suspend fun localTaskSnapshot(id: String): TaskSnapshot = operation {
        withDatabase(readyRecord()) { database, _ ->
            val tasks = database.tasks()
            val task = tasks.get(id) ?: throw MemoryFailure(MemoryIssue.NOT_FOUND)
            database.taskSnapshot(task).also { requireDeviceUnlocked(application) }
        }
    }

    private suspend fun DeviceDatabase.companionFor(owner: AccountTaskOwner): CompanionMemory {
        val state = companionMemory().read() ?: return CompanionMemory(owner.origin, owner.registration)
        if (state.origin != owner.origin || state.registration != owner.registration) throw MemoryFailure(MemoryIssue.NOT_FOUND)
        return state
    }

    suspend fun readCompanion(owner: AccountTaskOwner, verify: () -> Unit): CompanionMemory = operation {
        verify()
        withDatabase(readyRecord()) { db, _ -> db.companionFor(owner).also {
            requireAccess()
            verify()
        } }
    }

    suspend fun writeCompanion(owner: AccountTaskOwner, expected: Long, next: CompanionMemory, verify: () -> Unit) = operation {
        require(next.slot == 1 && next.origin == owner.origin && next.registration == owner.registration && next.revision == expected + 1)
        withDatabase(readyRecord()) { db, _ -> db.durableWrite {
            if (db.companionFor(owner).revision != expected) throw MemoryFailure(MemoryIssue.CONFLICT)
            db.companionMemory().write(next)
            verify()
            requireAccess()
        } }
    }

    suspend fun readPersonaProfile(): PersonaProfile = operation {
        withDatabase(readyRecord()) { db, _ ->
            db.personaProfile().read() ?: defaultPersonaProfile(clock())
        }
    }

    suspend fun savePersonaProfile(
        coreTrait: String,
        rapport: String,
        anchors: List<StyleAnchor>,
    ): PersonaProfile = operation {
        val cleanCore = coreTrait.trim()
        val cleanRapport = rapport.trim()
        if (cleanCore.isEmpty() ||
            !Charsets.UTF_8.newEncoder().canEncode(cleanCore) ||
            cleanCore.toByteArray(Charsets.UTF_8).size > MAX_PERSONA_CORE_BYTES ||
            !Charsets.UTF_8.newEncoder().canEncode(cleanRapport) ||
            cleanRapport.toByteArray(Charsets.UTF_8).size > MAX_PERSONA_RAPPORT_BYTES
        ) {
            throw StoreFailure(StoreIssue.INVALID_TEXT)
        }
        val anchorsJson = encodeStyleAnchors(anchors)
        withDatabase(readyRecord()) { db, _ ->
            db.durableWrite {
                val existing = db.personaProfile().read()
                val next = PersonaProfile(
                    slot = 1,
                    coreTrait = cleanCore,
                    rapport = cleanRapport,
                    styleAnchorsJson = anchorsJson,
                    revision = (existing?.revision ?: 0L) + 1L,
                    updatedAt = maxOf(existing?.updatedAt ?: 0L, clock()),
                )
                db.personaProfile().write(next)
                next
            }
        }
    }

    suspend fun listActiveEpisodes(limit: Int = MAX_EPISODES_SCAN): List<EpisodeMemory> = operation {
        require(limit in 1..MAX_EPISODES_SCAN)
        withDatabase(readyRecord()) { db, _ ->
            db.episodes().listActive(limit)
        }
    }

    suspend fun listEpisodes(includeSuperseded: Boolean = true, limit: Int = MAX_EPISODES_SCAN): List<EpisodeMemory> = operation {
        require(limit in 1..MAX_EPISODES_SCAN)
        withDatabase(readyRecord()) { db, _ ->
            if (includeSuperseded) db.episodes().listAll(limit) else db.episodes().listActive(limit)
        }
    }

    suspend fun saveEpisode(
        summary: String,
        emotion: String = "",
        topics: String = "",
        importance: Int = 3,
        eventAt: Long = clock(),
        supersedesId: String? = null,
    ): EpisodeMemory = operation {
        val cleanSummary = summary.trim()
        val cleanEmotion = emotion.trim()
        val cleanTopics = topics.trim()
        if (cleanSummary.isEmpty() ||
            !Charsets.UTF_8.newEncoder().canEncode(cleanSummary) ||
            cleanSummary.toByteArray(Charsets.UTF_8).size > MAX_EPISODE_SUMMARY_BYTES ||
            cleanEmotion.toByteArray(Charsets.UTF_8).size > MAX_EPISODE_EMOTION_BYTES ||
            cleanTopics.toByteArray(Charsets.UTF_8).size > MAX_EPISODE_TOPICS_BYTES
        ) {
            throw StoreFailure(StoreIssue.INVALID_TEXT)
        }
        val clampedImportance = importance.coerceIn(1, 5)
        withDatabase(readyRecord()) { db, _ ->
            db.durableWrite {
                val now = clock()
                val ep = EpisodeMemory(
                    episodeId = UUID.randomUUID().toString(),
                    summary = cleanSummary,
                    emotion = cleanEmotion,
                    topics = cleanTopics,
                    importance = clampedImportance,
                    eventAt = eventAt.coerceAtLeast(0L),
                    createdAt = now,
                    validFrom = now,
                    status = EPISODE_STATUS_ACTIVE,
                    revision = 1,
                )
                db.episodes().upsert(ep)
                val targetId = supersedesId?.trim()?.takeIf { it.isNotEmpty() }
                if (targetId != null && targetId != ep.episodeId) {
                    db.episodes().markSuperseded(targetId, now, ep.episodeId)
                }
                ep
            }
        }
    }

    suspend fun supersedeEpisode(episodeId: String, replacedById: String? = null): Boolean = operation {
        withDatabase(readyRecord()) { db, _ ->
            db.durableWrite {
                db.episodes().markSuperseded(episodeId, clock(), replacedById) > 0
            }
        }
    }

    suspend fun deleteEpisode(episodeId: String): Boolean = operation {
        withDatabase(readyRecord()) { db, _ ->
            db.durableWrite {
                db.episodes().delete(episodeId) > 0
            }
        }
    }

    suspend fun exportSyncEntities(): LocalSyncSnapshot = operation {
        withDatabase(readyRecord()) { db, _ ->
            LocalSyncSnapshot(
                persona = db.personaProfile().read(),
                companion = db.companionMemory().read(),
                episodes = db.episodes().listAll(MAX_EPISODES_SCAN),
                memories = db.memories().firstPage(MAX_BACKUP_RECORDS, null),
            )
        }
    }

    suspend fun applyRemoteSyncEntity(
        entityType: String,
        entityId: String,
        deleted: Boolean,
        payload: JsonObject?,
        activeOwner: AccountTaskOwner? = null,
    ): Boolean = operation {
        var applied = false
        var memoryChanged = false
        withDatabase(readyRecord()) { db, _ ->
            db.durableWrite {
                when (entityType) {
                    "persona_profile" -> {
                        if (deleted || payload == null) return@durableWrite
                        val core = payload.getAsJsonPrimitive("core_trait")?.takeIf { it.isString }?.asString?.trim().orEmpty()
                        if (core.isEmpty() || core.toByteArray(Charsets.UTF_8).size > MAX_PERSONA_CORE_BYTES) return@durableWrite
                        val rapport = payload.getAsJsonPrimitive("rapport")?.takeIf { it.isString }?.asString?.trim().orEmpty()
                        if (rapport.toByteArray(Charsets.UTF_8).size > MAX_PERSONA_RAPPORT_BYTES) return@durableWrite
                        val anchorsJson = payload.getAsJsonPrimitive("style_anchors_json")?.takeIf { it.isString }?.asString ?: "[]"
                        val rev = payload.getAsJsonPrimitive("revision")?.takeIf { it.isNumber }?.asLong ?: 0L
                        val updatedAt = payload.getAsJsonPrimitive("updated_at")?.takeIf { it.isNumber }?.asLong ?: 0L
                        val local = db.personaProfile().read()
                        if (local == null || rev > local.revision || (rev == local.revision && updatedAt > local.updatedAt)) {
                            db.personaProfile().write(
                                PersonaProfile(
                                    slot = 1,
                                    coreTrait = core,
                                    rapport = rapport,
                                    styleAnchorsJson = encodeStyleAnchors(parseStyleAnchors(anchorsJson)),
                                    revision = rev,
                                    updatedAt = updatedAt,
                                ),
                            )
                            applied = true
                        }
                    }

                    "companion_memory" -> {
                        if (deleted || payload == null) return@durableWrite
                        val rev = payload.getAsJsonPrimitive("revision")?.takeIf { it.isNumber }?.asLong ?: 0L
                        val summary = payload.getAsJsonPrimitive("summary")?.takeIf { it.isString }?.asString.orEmpty()
                        val recent = payload.getAsJsonPrimitive("recent")?.takeIf { it.isString }?.asString ?: "[]"
                        if (summary.toByteArray(Charsets.UTF_8).size > 8192) return@durableWrite
                        val local = db.companionMemory().read()
                        val targetOrigin = local?.origin
                            ?: activeOwner?.origin
                            ?: payload.getAsJsonPrimitive("origin")?.takeIf { it.isString }?.asString
                            ?: return@durableWrite
                        val targetReg = local?.registration
                            ?: activeOwner?.registration
                            ?: payload.getAsJsonPrimitive("registration")?.takeIf { it.isString }?.asString
                            ?: return@durableWrite
                        if (local == null || rev > local.revision) {
                            db.companionMemory().write(
                                CompanionMemory(
                                    origin = targetOrigin,
                                    registration = targetReg,
                                    revision = rev,
                                    summary = summary,
                                    recent = recent,
                                    slot = 1,
                                ),
                            )
                            applied = true
                        }
                    }

                    "episode" -> {
                        if (deleted) {
                            if (db.episodes().delete(entityId) > 0) applied = true
                            return@durableWrite
                        }
                        if (payload == null) return@durableWrite
                        val summary = payload.getAsJsonPrimitive("summary")?.takeIf { it.isString }?.asString?.trim().orEmpty()
                        if (summary.isEmpty() || summary.toByteArray(Charsets.UTF_8).size > MAX_EPISODE_SUMMARY_BYTES) return@durableWrite
                        val emotion = payload.getAsJsonPrimitive("emotion")?.takeIf { it.isString }?.asString?.trim().orEmpty()
                        val topics = payload.getAsJsonPrimitive("topics")?.takeIf { it.isString }?.asString?.trim().orEmpty()
                        val importance = (payload.getAsJsonPrimitive("importance")?.takeIf { it.isNumber }?.asInt ?: 3).coerceIn(1, 5)
                        val eventAt = payload.getAsJsonPrimitive("event_at")?.takeIf { it.isNumber }?.asLong ?: 0L
                        val createdAt = payload.getAsJsonPrimitive("created_at")?.takeIf { it.isNumber }?.asLong ?: eventAt
                        val validFrom = payload.getAsJsonPrimitive("valid_from")?.takeIf { it.isNumber }?.asLong ?: createdAt
                        val supersededAt = payload.getAsJsonPrimitive("superseded_at")?.takeIf { it.isNumber }?.asLong
                        val supersededBy = payload.getAsJsonPrimitive("superseded_by")?.takeIf { it.isString }?.asString
                        val status = payload.getAsJsonPrimitive("status")?.takeIf { it.isString }?.asString
                            ?.takeIf { it == EPISODE_STATUS_ACTIVE || it == EPISODE_STATUS_SUPERSEDED }
                            ?: EPISODE_STATUS_ACTIVE
                        val rev = payload.getAsJsonPrimitive("revision")?.takeIf { it.isNumber }?.asInt ?: 1
                        val local = db.episodes().get(entityId)
                        val remoteSuperseded = supersededAt ?: 0L
                        val localSuperseded = local?.supersededAt ?: 0L
                        if (local == null || rev > local.revision || (rev == local.revision && remoteSuperseded > localSuperseded)) {
                            db.episodes().upsert(
                                EpisodeMemory(
                                    episodeId = entityId,
                                    summary = summary,
                                    emotion = emotion.take(MAX_EPISODE_EMOTION_BYTES),
                                    topics = topics.take(MAX_EPISODE_TOPICS_BYTES),
                                    importance = importance,
                                    eventAt = eventAt,
                                    createdAt = createdAt,
                                    validFrom = validFrom,
                                    supersededAt = supersededAt,
                                    supersededBy = supersededBy,
                                    status = status,
                                    revision = rev,
                                ),
                            )
                            applied = true
                        }
                    }

                    "memory" -> {
                        if (deleted) {
                            if (db.memories().delete(entityId) > 0) {
                                applied = true
                                memoryChanged = true
                            }
                            return@durableWrite
                        }
                        if (payload == null) return@durableWrite
                        if (runCatching { UUID.fromString(entityId).toString() == entityId }.getOrDefault(false).not()) {
                            return@durableWrite
                        }
                        val content = payload.getAsJsonPrimitive("content")?.takeIf { it.isString }?.asString?.trim().orEmpty()
                        if (content.isEmpty() || content.toByteArray(Charsets.UTF_8).size > MAX_MEMORY_BYTES) return@durableWrite
                        val sourceKind = payload.getAsJsonPrimitive("source_kind")?.takeIf { it.isString }?.asString ?: "device"
                        val sourceId = payload.getAsJsonPrimitive("source_id")?.takeIf { it.isString }?.asString ?: "sync"
                        val createdAt = payload.getAsJsonPrimitive("created_at")?.takeIf { it.isNumber }?.asLong ?: clock()
                        val updatedAt = payload.getAsJsonPrimitive("updated_at")?.takeIf { it.isNumber }?.asLong ?: createdAt
                        val rev = payload.getAsJsonPrimitive("revision")?.takeIf { it.isNumber }?.asInt ?: 1
                        val local = db.memories().get(entityId)
                        if (local == null) {
                            db.memories().insert(Memory(entityId, content, sourceKind, sourceId, createdAt, updatedAt, rev))
                            applied = true
                            memoryChanged = true
                        } else if (rev > local.revision || (rev == local.revision && updatedAt > local.updatedAt)) {
                            check(db.memories().update(Memory(entityId, content, sourceKind, sourceId, createdAt, updatedAt, rev)) == 1)
                            db.tasks().discardDraftsUsing(entityId)
                            applied = true
                            memoryChanged = true
                        }
                    }
                }
            }
        }
        if (memoryChanged) refreshMemoryContents(affectsTasks = true)
        applied
    }

    suspend fun accountTasks(owner: AccountTaskOwner, cursor: MemoryCursor?, limit: Int, query: String = "", verify: () -> Unit) = operation {
        require(limit in 1..11)
        verify()
        withDatabase(readyRecord()) { database, _ ->
            if (!validMemorySearch(query)) throw StoreFailure(StoreIssue.INVALID_TEXT)
            val rows = database.tasks().assigned(owner.origin, owner.registration, cursor?.createdAt, cursor?.id?.toString(), limit, query.ifEmpty { null })
            requireAccess()
            verify()
            rows
        }
    }

    suspend fun generationChoices(owner: AccountTaskOwner, cursor: MemoryCursor?, limit: Int, query: String = "", verify: () -> Unit) = operation {
        require(limit in 1..11)
        if (!validMemorySearch(query)) throw StoreFailure(StoreIssue.INVALID_TEXT)
        verify()
        withDatabase(readyRecord()) { database, _ ->
            val rows = database.tasks().generationChoices(owner.origin, owner.registration, cursor?.createdAt, cursor?.id?.toString(), limit, query.ifEmpty { null })
            requireAccess()
            verify()
            rows
        }
    }

    suspend fun accountTask(owner: AccountTaskOwner, id: UUID, verify: () -> Unit): TaskDetail =
        accountTaskSnapshot(owner, id, verify).detail

    suspend fun accountTaskSnapshot(owner: AccountTaskOwner, id: UUID, verify: () -> Unit): TaskSnapshot = operation {
        verify()
        withDatabase(readyRecord()) { database, _ ->
            val tasks = database.tasks()
            val task = tasks.assignedTask(owner.origin, owner.registration, id.toString())
                ?: throw MemoryFailure(MemoryIssue.NOT_FOUND)
            val snapshot = database.taskSnapshot(task)
            requireAccess()
            verify()
            snapshot
        }
    }

    private suspend fun DeviceDatabase.taskSnapshot(task: DraftTask): TaskSnapshot {
        val dao = tasks()
        val draft = dao.draft(task.taskId)
        val savedMemoryDeleted = draft?.savedMemoryId?.let { dao.currentRevision(it) == null } == true
        return TaskSnapshot(TaskDetail(task, dao.sources(task.taskId), draft), reminders().get(task.taskId), savedMemoryDeleted)
    }

    suspend fun storeGeneratedDraft(
        owner: AccountTaskOwner, preview: TaskDetail, content: String, verify: () -> Unit,
    ): TaskDraft = operation {
        val text = normalize(content)
        verify()
        withDatabase(readyRecord()) { database, _ ->
            database.durableWrite {
                val tasks = database.tasks()
                val id = preview.task.taskId
                val task = tasks.assignedTask(owner.origin, owner.registration, id) ?: throw MemoryFailure(MemoryIssue.NOT_FOUND)
                val sources = tasks.sources(id)
                if (task.cancelledAt != null || sources.isEmpty() || sources.any { it.content == null } ||
                    TaskDetail(task, sources, tasks.draft(id)) != preview) throw MemoryFailure(MemoryIssue.CONFLICT)
                val draft = TaskDraft(id, UUID.randomUUID().toString(), text, clock())
                tasks.discardDraft(id)
                tasks.insertDraft(draft)
                verify()
                requireAccess()
                draft
            }.also { refreshTaskContents() }
        }
    }

    suspend fun saveAccountDraft(
        owner: AccountTaskOwner, taskId: UUID, draftId: UUID, reviewed: String, client: UUID, verify: () -> Unit,
    ): MutationResult = saveReviewedDraft(owner, taskId, draftId, reviewed, client, verify)

    suspend fun saveLocalDraft(taskId: UUID, draftId: UUID, reviewed: String, verify: () -> Unit): MutationResult =
        saveReviewedDraft(null, taskId, draftId, reviewed, null, verify)

    private suspend fun saveReviewedDraft(
        owner: AccountTaskOwner?, taskId: UUID, draftId: UUID, reviewed: String, client: UUID?, verify: () -> Unit,
    ): MutationResult = operation {
        verify()
        val text = normalize(reviewed)
        val digest = contentDigest("$taskId\n$text")
        val draftKey = draftId.toString()
        withDatabase(readyRecord()) { database, identity ->
            database.durableWrite {
                val tasks = database.tasks()
                val task = (if (owner == null) tasks.get(taskId.toString())
                    else tasks.assignedTask(owner.origin, owner.registration, taskId.toString()))
                    ?: throw MemoryFailure(MemoryIssue.NOT_FOUND)
                val receiptOwner = task.ownerRegistration ?: identity.deviceId
                val receipts = database.receipts()
                val memories = database.memories()
                val now = clock()
                val previous = receipts.get(receiptOwner, draftKey)
                val committed = if (previous != null) {
                    if (previous.operation != "task.save" || previous.payloadDigest != digest) throw MemoryFailure(MemoryIssue.CONFLICT)
                    if (now !in previous.issuedAt until previous.expiresAt) throw MemoryFailure(MemoryIssue.REQUEST_EXPIRED)
                    val memory = checkNotNull(previous.memoryId)
                    MutationResult(memory, checkNotNull(previous.revision), checkNotNull(previous.committedAt), !memories.exists(memory))
                } else {
                    val draft = tasks.draft(task.taskId)
                    if (task.cancelledAt != null || draft?.draftId != draftKey) throw MemoryFailure(MemoryIssue.CONFLICT)
                    if (draft.savedMemoryId != null) throw MemoryFailure(MemoryIssue.REQUEST_EXPIRED)
                    if (tasks.sources(task.taskId).any { it.content == null }) throw MemoryFailure(MemoryIssue.CONFLICT)
                    receipts.removeExpired(now)
                    if (receipts.count() >= MAX_RECEIPTS) throw MemoryFailure(MemoryIssue.RECEIPT_LIMIT)
                    val memory = if (client == null) newMemory(text, "device", identity.deviceId, now)
                        else newMemory(text, "client", client.toString(), now)
                    memories.insert(memory)
                    receipts.insert(RequestReceipt(receiptOwner, draftKey, "task.save", now, now + RECEIPT_WINDOW_MS,
                        digest, memory.memoryId, memory.revision, now))
                    check(tasks.markSaved(task.taskId, draftKey, memory.memoryId) == 1)
                    MutationResult(memory.memoryId, memory.revision, now, false)
                }
                verify()
                requireAccess()
                committed
            }.also {
                remoteChanges.tryEmit(Unit)
                refreshMemoryContents(affectsTasks = true)
            }
        }
    }

    suspend fun stopAccountGeneration(owner: AccountTaskOwner, id: UUID, verify: () -> Unit, stop: (TaskDetail) -> Boolean): Boolean = operation {
        verify()
        withDatabase(readyRecord()) { db, _ ->
            val tasks = db.tasks()
            val task = tasks.assignedTask(owner.origin, owner.registration, id.toString())
                ?: throw MemoryFailure(MemoryIssue.NOT_FOUND)
            val current = TaskDetail(task, tasks.sources(task.taskId), tasks.draft(task.taskId))
            verify()
            requireAccess()
            stop(current)
        }
    }

    suspend fun changeAccountTask(
        owner: AccountTaskOwner, id: UUID, expected: Int, change: TaskChange, verify: () -> Unit,
    ): DraftTask = changeTask(owner, id, expected, change, verify)

    suspend fun changeLocalTask(id: UUID, expected: Int, change: TaskChange, verify: () -> Unit): DraftTask =
        changeTask(null, id, expected, change, verify)

    private suspend fun changeTask(
        owner: AccountTaskOwner?, id: UUID, expected: Int, change: TaskChange, verify: () -> Unit,
    ): DraftTask = operation {
        require(expected > 0)
        verify()
        withDatabase(readyRecord()) { database, _ ->
            database.durableWrite {
                val tasks = database.tasks()
                val task = (if (owner == null) tasks.get(id.toString())
                    else tasks.assignedTask(owner.origin, owner.registration, id.toString()))
                    ?: throw MemoryFailure(MemoryIssue.NOT_FOUND)
                when (change) {
                    TaskChange.Cancel -> {
                        if (task.instructionRevision != expected) throw MemoryFailure(MemoryIssue.CONFLICT)
                        tasks.cancel(task.taskId, maxOf(clock(), task.createdAt))
                        tasks.discardDraft(task.taskId)
                        database.reminders().close(task.taskId, clock())
                    }
                    is TaskChange.Revise -> {
                        val text = normalize(change.instruction)
                        if (task.cancelledAt != null) throw MemoryFailure(MemoryIssue.CONFLICT)
                        if (task.instructionRevision != expected) {
                            if (task.instructionRevision.toLong() != expected.toLong() + 1 || text != task.currentInstruction) {
                                throw MemoryFailure(MemoryIssue.CONFLICT)
                            }
                        } else if (text != task.currentInstruction) {
                            if (expected == Int.MAX_VALUE) throw MemoryFailure(MemoryIssue.CONFLICT)
                            check(tasks.revise(task.taskId, text, expected) == 1)
                            tasks.discardDraft(task.taskId)
                        }
                    }
                }
                val updated = checkNotNull(tasks.get(task.taskId))
                verify()
                requireAccess()
                updated
            }
        }.also {
            refreshTaskContents()
            refreshReminders(reschedule = change == TaskChange.Cancel)
        }
    }

    suspend fun unassignedLocalTasks(after: DraftTask?, limit: Int): List<DraftTask> = operation {
        require(limit in 1..MAX_MEMORY_PAGE)
        withDatabase(readyRecord()) { database, _ ->
            database.tasks().unassigned(after?.createdAt, after?.taskId, limit).also { requireDeviceUnlocked(application) }
        }
    }

    suspend fun assignLocalTask(
        reviewed: DraftTask, origin: String, registration: UUID, installation: UUID, verify: () -> Unit,
    ): DraftTask = operation {
        withDatabase(readyRecord()) { database, identity ->
            if (identity.deviceId != installation.toString()) throw MemoryFailure(MemoryIssue.CONFLICT)
            val owner = registration.toString()
            database.durableWrite {
                val tasks = database.tasks()
                val id = reviewed.taskId
                val task = tasks.get(id) ?: throw MemoryFailure(MemoryIssue.NOT_FOUND)
                if (task.instructionRevision != reviewed.instructionRevision || task.cancelledAt != reviewed.cancelledAt)
                    throw MemoryFailure(MemoryIssue.CONFLICT)
                if (task.ownerRegistration == null) {
                    check(tasks.assign(id, origin, owner, maxOf(clock(), task.createdAt)) == 1)
                } else if (task.ownerRegistration != owner || task.ownerOrigin != origin) {
                    throw MemoryFailure(MemoryIssue.CONFLICT)
                }
                val result = checkNotNull(tasks.get(id))
                verify()
                requireDeviceUnlocked(application)
                result
            }
        }
    }

    suspend fun taskReminder(id: String): TaskReminder? = operation {
        withDatabase(readyRecord()) { db, _ -> db.reminders().get(id).also { requireDeviceUnlocked(application) } }
    }

    private fun refreshMemoryContents(affectsTasks: Boolean = false) {
        if (isDeviceStore) memoryContentRevision.update { it + 1 }
        if (affectsTasks) refreshTaskContents()
    }

    private fun refreshTaskContents() {
        if (isDeviceStore) taskContentRevision.update { it + 1 }
    }

    private fun refreshReminders(reschedule: Boolean = true) {
        if (isDeviceStore) {
            reminderRevision.update { it + 1 }
            if (reschedule) ReminderNotifications(application).requestRefresh()
        }
    }

    suspend fun nextReminder(): ReminderSummary? = activeReminders(null, 1).firstOrNull()

    suspend fun activeReminders(after: ReminderCursor?, limit: Int): List<ReminderSummary> = operation {
        require(limit in 1..MAX_MEMORY_PAGE)
        withDatabase(readyRecord()) { db, _ ->
            db.reminders().page(after?.dueAt, after?.taskId, limit).also { requireDeviceUnlocked(application) }
        }
    }

    suspend fun latestDueReviewToken(owner: AccountTaskOwner, now: Long): String? = operation {
        withDatabase(readyRecord()) { db, _ ->
            db.reminders().latestDueToken(owner.origin, owner.registration, now).also { requireAccess() }
        }
    }

    suspend fun accountDueReviewCount(owner: AccountTaskOwner, now: Long, verify: () -> Unit): Int = operation {
        verify()
        withDatabase(readyRecord()) { db, _ ->
            val count = db.reminders().countDue(owner.origin, owner.registration, now)
            requireAccess()
            verify()
            count
        }
    }

    suspend fun accountActiveReminders(
        owner: AccountTaskOwner, after: ReminderCursor?, limit: Int, verify: () -> Unit,
    ): List<ReminderSummary> = operation {
        require(limit in 1..11)
        verify()
        withDatabase(readyRecord()) { db, _ ->
            val rows = db.reminders().accountPage(owner.origin, owner.registration, after?.dueAt, after?.taskId, limit)
            requireAccess()
            verify()
            rows
        }
    }

    suspend fun setReminder(task: DraftTask, expected: TaskReminder?, token: UUID, dueAt: Long): TaskReminder = operation {
        withDatabase(readyRecord()) { db, _ ->
            db.durableWrite {
                val live = db.tasks().get(task.taskId) ?: throw MemoryFailure(MemoryIssue.NOT_FOUND)
                if (live != task || live.cancelledAt != null) throw MemoryFailure(MemoryIssue.CONFLICT)
                db.putReminder(task.taskId, expected?.version, token, dueAt).also { requireDeviceUnlocked(application) }
            }
        }.also { refreshReminders() }
    }

    suspend fun lastMailHandoff(taskId: String): MailHandoff? = operation {
        withDatabase(readyRecord()) { db, _ -> db.mailHandoffs().latest(taskId).also { requireDeviceUnlocked(application) } }
    }

    suspend fun mailHistory(taskId: String, before: Long?, limit: Int): List<MailHistoryRow> = operation {
        require(limit in 1..MAX_MEMORY_PAGE && (before == null || before > 0))
        withDatabase(readyRecord()) { db, _ ->
            db.mailHandoffs().page(taskId, before, limit).also { requireDeviceUnlocked(application) }
        }
    }

    suspend fun openMailDraft(
        id: UUID, preview: TaskDetail, address: String, component: String, signer: String, previewAt: EditorPreviewTime,
        body: String = preview.draft?.content.orEmpty(),
        openEditor: (String, String) -> Boolean,
    ): MailHandoff = operation {
        require(validMailRecipient(address))
        val draft = preview.draft ?: throw MemoryFailure(MemoryIssue.CONFLICT)
        require(validMailBody(body))
        withDatabase(readyRecord()) { db, _ ->
            val dao = db.mailHandoffs()
            val tasks = db.tasks()
            val task = preview.task
            val receipt = db.durableWrite {
                val now = clock()
                if (previewAt.remaining(now) == null || dao.get(id.toString()) != null ||
                    task.cancelledAt != null || tasks.get(task.taskId) != task || tasks.draft(task.taskId) != draft ||
                    preview.sources.isEmpty() || preview.sources.any { it.content == null } || tasks.sources(task.taskId) != preview.sources)
                    throw MemoryFailure(MemoryIssue.CONFLICT)
                requireDeviceUnlocked(application)
                MailHandoff(id.toString(), task.taskId, draft.draftId, address, MAIL_SUBJECT, contentDigest(body),
                    component, signer, now).also { dao.add(it) }
            }
            val outcome = withContext(Dispatchers.Main.immediate) {
                requireDeviceUnlocked(application)
                val dispatchAt = clock()
                when {
                    previewAt.remaining(dispatchAt) == null -> "preview_expired"
                    openEditor(receipt.address, body) -> "opened"
                    else -> "unavailable"
                }
            }
            db.durableWrite { check(dao.finish(receipt.id, outcome) == 1) }
            receipt.copy(outcome = outcome)
        }
    }

    suspend fun lastCalendarHandoff(taskId: String): CalendarHandoff? = operation {
        withDatabase(readyRecord()) { db, _ -> db.calendarHandoffs().latest(taskId).also { requireDeviceUnlocked(application) } }
    }

    suspend fun calendarHistory(taskId: String, before: Long?, limit: Int): List<CalendarHistoryRow> = operation {
        require(limit in 1..MAX_MEMORY_PAGE && (before == null || before > 0))
        withDatabase(readyRecord()) { db, _ ->
            db.calendarHandoffs().page(taskId, before, limit).also { requireDeviceUnlocked(application) }
        }
    }

    suspend fun openCalendarReview(
        id: UUID, task: DraftTask, reminder: TaskReminder, component: String, signer: String, previewAt: EditorPreviewTime,
        openEditor: () -> Boolean,
    ): CalendarHandoff = operation {
        withDatabase(readyRecord()) { db, _ ->
            val dao = db.calendarHandoffs()
            val row = db.durableWrite {
                val now = clock()
                val live = db.reminders().get(task.taskId)
                if (db.tasks().get(task.taskId) != task || task.cancelledAt != null || live == null ||
                    live.taskId != reminder.taskId || live.token != reminder.token || live.closedAt != null || live.dueAt != reminder.dueAt ||
                    live.dueAt <= now || live.dueAt > Long.MAX_VALUE - REVIEW_EVENT_DURATION ||
                    previewAt.remaining(now) == null || dao.get(id.toString()) != null)
                    throw MemoryFailure(MemoryIssue.CONFLICT)
                requireDeviceUnlocked(application)
                CalendarHandoff(id.toString(), task.taskId, component, signer, REVIEW_EVENT_TITLE,
                    live.dueAt, live.dueAt + REVIEW_EVENT_DURATION, now).also { dao.add(it) }
            }
            val outcome = withContext(Dispatchers.Main.immediate) {
                requireDeviceUnlocked(application)
                val dispatchAt = clock()
                when {
                    previewAt.remaining(dispatchAt) == null -> "preview_expired"
                    dispatchAt >= row.start -> "reminder_due"
                    openEditor() -> "opened"
                    else -> "unavailable"
                }
            }
            db.durableWrite { check(dao.finish(row.id, outcome) == 1) }
            row.copy(outcome = outcome)
        }
    }

    suspend fun closeReminder(reminder: TaskReminder) = operation {
        withDatabase(readyRecord()) { db, _ ->
            db.durableWrite {
                db.finishReminder(reminder.taskId, reminder.token)
                requireDeviceUnlocked(application)
            }
        }.also { refreshReminders() }
    }

    private suspend fun DeviceDatabase.putReminder(
        id: String, expected: ReminderVersion?, token: UUID, dueAt: Long,
    ): TaskReminder {
        val dao = reminders()
        val previous = dao.get(id)
        val request = TaskReminder(id, token.toString(), dueAt, null)
        if (previous?.token == request.token) {
            if (previous.dueAt != dueAt) throw MemoryFailure(MemoryIssue.CONFLICT)
            return previous
        }
        if (previous?.version != expected || dueAt <= clock()) throw MemoryFailure(MemoryIssue.CONFLICT)
        dao.put(request)
        return request
    }

    private suspend fun DeviceDatabase.finishReminder(id: String, token: String): TaskReminder {
        val dao = reminders()
        val current = dao.get(id) ?: throw MemoryFailure(MemoryIssue.NOT_FOUND)
        if (current.token != token) throw MemoryFailure(MemoryIssue.CONFLICT)
        if (current.closedAt != null) return current
        val closedAt = clock()
        dao.close(id, closedAt)
        return current.copy(closedAt = closedAt)
    }

    suspend fun changeAccountReminder(
        owner: AccountTaskOwner, id: UUID, revision: Int, token: UUID, dueAt: Long?,
        previous: ReminderVersion?, verify: () -> Unit,
    ): TaskReminder = operation {
        verify()
        withDatabase(readyRecord()) { db, _ ->
            db.durableWrite {
                val task = db.tasks().assignedTask(owner.origin, owner.registration, id.toString())
                    ?: throw MemoryFailure(MemoryIssue.NOT_FOUND)
                if (task.instructionRevision != revision) throw MemoryFailure(MemoryIssue.CONFLICT)
                val result = if (dueAt == null) db.finishReminder(task.taskId, token.toString()) else {
                    if (task.cancelledAt != null) throw MemoryFailure(MemoryIssue.CONFLICT)
                    db.putReminder(task.taskId, previous, token, dueAt)
                }
                verify()
                requireAccess()
                result
            }
        }.also { refreshReminders() }
    }

    suspend fun dispatchDueReminder(allowedAt: (Long, Long) -> Long, deliver: (Long) -> Unit): NoticePlan = operation {
        withDatabase(readyRecord()) { db, _ ->
            val now = clock()
            val dao = db.reminders()
            val claimed = db.durableWrite {
                val next = dao.nextNotice()
                if (next == null || allowedAt(next.dueAt, now) > now) return@durableWrite false
                requireDeviceUnlocked(application)
                dao.markNotified(next.taskId, next.token, now) == 1
            }
            if (claimed) {
                requireDeviceUnlocked(application)
                deliver(now)
            }
            NoticePlan(dao.nextNotice()?.dueAt, dao.hasActiveNotice())
        }
    }

    suspend fun snapshotForBackup(): BackupSnapshot = operation {
        withDatabase(readyRecord()) { database, _ ->
            val records = database.memories().firstPage(MAX_BACKUP_RECORDS + 1, null)
            if (records.size > MAX_BACKUP_RECORDS) throw BackupFailure(BackupIssue.LIMIT)
            val companion = database.companionMemory().read()?.let { row ->
                val turns = try {
                    parseCompanionTurns(row.recent)
                } catch (_: IllegalArgumentException) {
                    throw BackupFailure(BackupIssue.STORAGE)
                }
                if (turns.size > MAX_COMPANION_TURNS) throw BackupFailure(BackupIssue.LIMIT)
                CompanionBackup(row.revision, row.summary, turns)
            }
            requireDeviceUnlocked(application)
            BackupSnapshot(clock(), records, companion)
        }
    }

    suspend fun rehearseBackup(snapshot: BackupSnapshot): BackupReport = operation {
        if (snapshot.records.size > MAX_BACKUP_RECORDS ||
            (snapshot.companion?.turns?.size ?: 0) > MAX_COMPANION_TURNS
        ) throw BackupFailure(BackupIssue.LIMIT)
        val companionRow = snapshot.companion?.let { companion ->
            val encodedRecent = try {
                encodeCompanionTurns(companion.turns)
            } catch (_: IllegalArgumentException) {
                throw BackupFailure(BackupIssue.INVALID_FILE)
            }
            CompanionMemory(
                REHEARSAL_ORIGIN,
                REHEARSAL_REGISTRATION,
                companion.revision,
                companion.summary,
                encodedRecent,
            )
        }
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        try {
            val database = openRehearsalDatabase(application, key)
            try {
                val memories = database.memories()
                val companionDao = database.companionMemory()
                database.useWriterConnection { writer ->
                    writer.immediateTransaction {
                        memories.insertAll(snapshot.records)
                        if (companionRow != null) companionDao.write(companionRow)
                    }
                }
                val actual = memories.firstPage(MAX_BACKUP_RECORDS + 1, null)
                val expected = snapshot.records.sortedWith(compareByDescending<Memory> { it.createdAt }
                    .thenByDescending { it.memoryId })
                if (actual != expected) throw BackupFailure(BackupIssue.STORAGE)
                val actualCompanion = companionDao.read()
                val expectedCompanion = snapshot.companion
                if (expectedCompanion == null) {
                    if (actualCompanion != null) throw BackupFailure(BackupIssue.STORAGE)
                } else {
                    if (actualCompanion == null ||
                        actualCompanion.origin != REHEARSAL_ORIGIN ||
                        actualCompanion.registration != REHEARSAL_REGISTRATION ||
                        actualCompanion.revision != expectedCompanion.revision ||
                        actualCompanion.summary != expectedCompanion.summary
                    ) throw BackupFailure(BackupIssue.STORAGE)
                    val actualTurns = try {
                        parseCompanionTurns(actualCompanion.recent)
                    } catch (_: IllegalArgumentException) {
                        throw BackupFailure(BackupIssue.STORAGE)
                    }
                    if (actualTurns != expectedCompanion.turns) throw BackupFailure(BackupIssue.STORAGE)
                }
                requireDeviceUnlocked(application)
                BackupReport(
                    snapshot.createdAt,
                    actual.size,
                    expectedCompanion != null,
                    expectedCompanion?.revision,
                    expectedCompanion?.turns?.size ?: 0,
                )
            } finally {
                database.close()
            }
        } finally {
            key.fill(0)
        }
    }

    private suspend fun MemoryDao.page(cursor: MemoryCursor?, limit: Int, query: String? = null): MemoryPage {
        val rows = if (cursor == null) firstPage(limit + 1, query)
            else nextPage(cursor.createdAt, cursor.id.toString(), limit + 1, query)
        val items = rows.take(limit)
        val next = if (rows.size <= limit) null else items.last().let {
            MemoryCursor(it.createdAt, UUID.fromString(it.memoryId))
        }
        return MemoryPage(items, next)
    }

    private fun normalize(content: String): String {
        val text = content.trim()
        if (text.isEmpty() || !Charsets.UTF_8.newEncoder().canEncode(text) || text.toByteArray().size > MAX_MEMORY_BYTES) {
            throw StoreFailure(StoreIssue.INVALID_TEXT)
        }
        return text
    }

    private fun newMemory(content: String, source: String, sourceId: String, now: Long) =
        Memory(UUID.randomUUID().toString(), content, source, sourceId, now, now, 1)

    private fun readyRecord(): ProvisioningJournal.Record =
        inspect()?.takeIf { it.stage == ProvisioningStage.READY } ?: throw StoreFailure(StoreIssue.STORAGE_UNAVAILABLE)

    private fun inspect(): ProvisioningJournal.Record? {
        val record = journal.read()
        val hasDatabase = databaseFile.exists()
        val hasSidecar = listOf("-wal", "-shm", "-journal").any { File(databaseFile.path + it).exists() }
        when (record?.stage) {
            null -> if (hasDatabase || hasSidecar || keys.hasAnyKey()) {
                throw StoreFailure(StoreIssue.STORAGE_UNAVAILABLE)
            }
            ProvisioningStage.PREPARING -> if (hasDatabase || hasSidecar) {
                throw StoreFailure(StoreIssue.STORAGE_UNAVAILABLE)
            }
            ProvisioningStage.PENDING -> if (!hasDatabase && hasSidecar) {
                throw StoreFailure(StoreIssue.STORAGE_UNAVAILABLE)
            }
            ProvisioningStage.READY -> if (!databaseFile.isFile || databaseFile.length() == 0L) {
                throw StoreFailure(StoreIssue.STORAGE_UNAVAILABLE)
            }
        }
        return record
    }

    private suspend fun <T> withDatabase(
        record: ProvisioningJournal.Record,
        block: suspend (DeviceDatabase, DeviceIdentity) -> T,
    ): T {
        val active = standbySession
        if (active != null) {
            val key = active.copyKey()
            try {
                val database = openDeviceDatabase(application, databaseFile, key)
                try {
                    val identity = database.identity().get() ?: throw StoreFailure(StoreIssue.STORAGE_UNAVAILABLE)
                    requireMatchingKey(identity, active.publicKeyId)
                    return block(database, identity)
                } finally {
                    database.close()
                }
            } finally {
                key.fill(0)
            }
        }
        val publicKeyId = keys.publicKeyId()
        return withUnwrappedDatabase(record, publicKeyId) { database, key, _ ->
            val identity = database.identity().get() ?: throw StoreFailure(StoreIssue.STORAGE_UNAVAILABLE)
            requireMatchingKey(identity, publicKeyId)
            migrateLegacyJournalIfNeeded(record, key, publicKeyId)
            block(database, identity)
        }
    }

    private fun wrappingKeyFor(record: ProvisioningJournal.Record): SecretKey =
        if (record.version == JOURNAL_VERSION_V1) keys.legacyWrappingKey() else keys.wrappingKey()

    private fun migrateLegacyJournalIfNeeded(record: ProvisioningJournal.Record, key: ByteArray, publicKeyId: String) {
        if (record.version != JOURNAL_VERSION_V1) return
        keys.prepareWrappingKey()
        journal.seal(ProvisioningStage.READY, key, keys.wrappingKey(), publicKeyId, JOURNAL_VERSION_V2)
        keys.deleteLegacyWrappingKey()
    }

    private suspend fun <T> withUnwrappedDatabase(
        record: ProvisioningJournal.Record,
        publicKeyId: String,
        block: suspend (DeviceDatabase, ByteArray, SecretKey) -> T,
    ): T {
        val wrappingKey = wrappingKeyFor(record)
        val key = journal.unwrap(record, wrappingKey, publicKeyId)
        try {
            val database = openDeviceDatabase(application, databaseFile, key)
            try {
                return block(database, key, wrappingKey)
            } finally {
                database.close()
            }
        } finally {
            key.fill(0)
        }
    }

    private suspend fun <T> DeviceDatabase.durableWrite(block: suspend () -> T): T = useWriterConnection { writer ->
        writer.usePrepared("PRAGMA synchronous=FULL") { it.step() }
        writer.usePrepared("PRAGMA synchronous") { check(it.step() && it.getLong(0) == 2L) }
        writer.immediateTransaction { block() }
    }

    private fun requireMatchingKey(identity: DeviceIdentity, publicKeyId: String) {
        if (identity.publicKeyId != publicKeyId) throw StoreFailure(StoreIssue.KEY_UNAVAILABLE)
    }

    private suspend fun <T> operation(allowLockedStandby: Boolean = false, block: suspend () -> T): T = withContext(Dispatchers.IO) {
        operations.withLock {
            requireAccess(allowLockedStandby)
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (_: GeneralSecurityException) {
                throw StoreFailure(StoreIssue.KEY_UNAVAILABLE)
            } catch (_: ProviderException) {
                throw StoreFailure(StoreIssue.KEY_UNAVAILABLE)
            } catch (_: IOException) {
                throw StoreFailure(StoreIssue.STORAGE_UNAVAILABLE)
            } catch (_: SQLException) {
                throw StoreFailure(StoreIssue.STORAGE_UNAVAILABLE)
            } catch (_: androidx.sqlite.SQLiteException) {
                throw StoreFailure(StoreIssue.STORAGE_UNAVAILABLE)
            } catch (_: IllegalStateException) {
                // Room signals missing migrations and schema mismatches with this exception.
                throw StoreFailure(StoreIssue.STORAGE_UNAVAILABLE)
            }
        }
    }

    companion object {
        private val memoryContentRevision = MutableStateFlow(0L)
        val memoryContentChanges = memoryContentRevision.asStateFlow()
        private val taskContentRevision = MutableStateFlow(0L)
        val taskContentChanges = taskContentRevision.asStateFlow()
        private val reminderRevision = MutableStateFlow(0L)
        val reminderChanges = reminderRevision.asStateFlow()
        private val operations = Mutex()
    }
}
