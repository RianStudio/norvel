package app.rianstudio.norvel.storage

import android.content.Context
import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.SecureRandom
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.rianstudio.norvel.sync.Argon2Params
import app.rianstudio.norvel.sync.LocalSyncState
import app.rianstudio.norvel.sync.SyncCrypto
import app.rianstudio.norvel.sync.SyncKeyStore

class DeviceDatabaseMigrationTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val directory = File(context.noBackupFilesDir, "m3-migration-test-" + UUID.randomUUID())
    private val keyPrefix = directory.name
    private val keys = DeviceKeys(keyPrefix)

    @After
    fun cleanUp() {
        keys.keystore.deleteEntry(keys.identityAlias)
        keys.keystore.deleteEntry(keys.wrappingAlias)
        SyncKeyStore.clear(context)
        directory.deleteRecursively()
    }

    @Test
    fun migratesSqlCipherV12ToV13PreservingExistingRowsAndSupportsPersonaEpisodes() = runBlocking {
        assertTrue(directory.mkdirs())
        val dbFile = File(directory, "legacy-v12.db")
        val dbKey = ByteArray(32).also(SecureRandom()::nextBytes)
        val memId = UUID.randomUUID().toString()
        val devId = UUID.randomUUID().toString()

        // Construct a real SQLCipher v12 database containing pre-M3 rows
        encryptedDriver(dbKey).open(dbFile.path).use { conn ->
            conn.execSQL(
                "CREATE TABLE device_identity (device_id TEXT NOT NULL, public_key_id TEXT NOT NULL, display_name TEXT NOT NULL, created_at INTEGER NOT NULL, slot INTEGER NOT NULL, PRIMARY KEY(slot))",
            )
            conn.execSQL(
                "CREATE TABLE memories (memory_id TEXT NOT NULL PRIMARY KEY, content TEXT NOT NULL, source_kind TEXT NOT NULL, source_id TEXT NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, revision INTEGER NOT NULL)",
            )
            conn.execSQL("CREATE INDEX index_memories_created_at_memory_id ON memories (created_at, memory_id)")
            conn.execSQL(
                "CREATE TABLE request_receipts (client_id TEXT NOT NULL, request_id TEXT NOT NULL, operation TEXT NOT NULL, issued_at INTEGER NOT NULL, expires_at INTEGER NOT NULL, payload_digest TEXT, memory_id TEXT, revision INTEGER, committed_at INTEGER, PRIMARY KEY (client_id, request_id))",
            )
            conn.execSQL("CREATE INDEX index_request_receipts_expires_at ON request_receipts (expires_at)")
            conn.execSQL(
                "CREATE TABLE draft_tasks (task_id TEXT NOT NULL PRIMARY KEY, instruction TEXT NOT NULL, created_at INTEGER NOT NULL, cancelled_at INTEGER, owner_origin TEXT, owner_registration TEXT, assigned_at INTEGER, revised_instruction TEXT, instruction_revision INTEGER NOT NULL DEFAULT 1)",
            )
            conn.execSQL("CREATE INDEX index_draft_tasks_created_at_task_id ON draft_tasks (created_at, task_id)")
            conn.execSQL(
                "CREATE TABLE draft_task_sources (task_id TEXT NOT NULL, memory_id TEXT NOT NULL, revision INTEGER NOT NULL, PRIMARY KEY (task_id, memory_id), FOREIGN KEY (task_id) REFERENCES draft_tasks (task_id) ON DELETE CASCADE)",
            )
            conn.execSQL(
                "CREATE TABLE task_drafts (task_id TEXT NOT NULL PRIMARY KEY, draft_id TEXT NOT NULL, content TEXT NOT NULL, created_at INTEGER NOT NULL, saved_memory_id TEXT, FOREIGN KEY(task_id) REFERENCES draft_tasks(task_id) ON DELETE CASCADE)",
            )
            conn.execSQL(
                "CREATE TABLE task_reminders (task_id TEXT NOT NULL PRIMARY KEY, token TEXT NOT NULL, due_at INTEGER NOT NULL, closed_at INTEGER, notified_at INTEGER, FOREIGN KEY(task_id) REFERENCES draft_tasks(task_id) ON DELETE CASCADE)",
            )
            conn.execSQL("CREATE INDEX index_task_reminders_closed_at_due_at ON task_reminders(closed_at, due_at)")
            conn.execSQL(
                "CREATE TABLE calendar_handoffs (id TEXT NOT NULL PRIMARY KEY, task_id TEXT NOT NULL, component TEXT NOT NULL, signer TEXT NOT NULL, title TEXT NOT NULL, start INTEGER NOT NULL, end INTEGER NOT NULL, approved_at INTEGER NOT NULL, outcome TEXT NOT NULL, FOREIGN KEY(task_id) REFERENCES draft_tasks(task_id) ON DELETE CASCADE)",
            )
            conn.execSQL("CREATE INDEX index_calendar_handoffs_task_id_approved_at ON calendar_handoffs(task_id, approved_at)")
            conn.execSQL(
                "CREATE TABLE mail_handoffs (id TEXT NOT NULL PRIMARY KEY, task_id TEXT NOT NULL, draft_id TEXT NOT NULL, address TEXT NOT NULL, subject TEXT NOT NULL, body_digest TEXT NOT NULL, component TEXT NOT NULL, signer TEXT NOT NULL, approved_at INTEGER NOT NULL, outcome TEXT NOT NULL, FOREIGN KEY(task_id) REFERENCES draft_tasks(task_id) ON DELETE CASCADE)",
            )
            conn.execSQL("CREATE INDEX index_mail_handoffs_task_id ON mail_handoffs(task_id)")
            conn.execSQL(
                "CREATE TABLE companion_memory (slot INTEGER NOT NULL PRIMARY KEY CHECK(slot=1), origin TEXT NOT NULL, registration TEXT NOT NULL, revision INTEGER NOT NULL, summary TEXT NOT NULL, recent TEXT NOT NULL)",
            )

            conn.prepare("INSERT INTO device_identity VALUES (?, 'pub1', 'Norvel', 1000, 0)").use {
                it.bindText(1, devId)
                it.step()
            }
            conn.prepare("INSERT INTO memories VALUES (?, 'Pre-migration preserved note', 'device', ?, 1000, 1000, 1)").use {
                it.bindText(1, memId)
                it.bindText(2, devId)
                it.step()
            }
            conn.prepare("INSERT INTO companion_memory VALUES (1, 'https://acct', ?, 7, '## About You\nOriginal summary', '[]')").use {
                it.bindText(1, devId)
                it.step()
            }
            conn.execSQL("PRAGMA user_version=12")
        }

        // Open with Room v13 -> triggers migration12To13 non-destructively
        val migratedDb = openDeviceDatabase(context, dbFile, dbKey)
        try {
            assertEquals("Pre-migration preserved note", migratedDb.memories().get(memId)?.content)
            assertEquals("## About You\nOriginal summary", migratedDb.companionMemory().read()?.summary)

            migratedDb.personaProfile().write(
                PersonaProfile(
                    slot = 1,
                    coreTrait = "Calm gentle Norvel",
                    rapport = "Weekend morning chats",
                    styleAnchorsJson = encodeStyleAnchors(listOf(StyleAnchor("Good morning", "Morning! Nice weather today."))),
                    revision = 1L,
                    updatedAt = 2000L,
                ),
            )
            assertEquals("Calm gentle Norvel", migratedDb.personaProfile().read()?.coreTrait)

            migratedDb.episodes().upsert(
                EpisodeMemory(
                    episodeId = "ep-migrated-1",
                    summary = "Friday evening 5km park run",
                    emotion = "Happy",
                    topics = "running,exercise",
                    importance = 4,
                    eventAt = 3000L,
                    createdAt = 3000L,
                    validFrom = 3000L,
                ),
            )
            assertEquals(1, migratedDb.episodes().listActive().size)
        } finally {
            migratedDb.close()
            dbKey.fill(0)
        }

        // Verify DeviceStore high-level persona, bi-temporal supersede, and Keystore SyncKeyStore on hardware
        val store = DeviceStore(context, directory, keyPrefix)
        store.initialize()
        val p1 = store.savePersonaProfile("Real-device persona core", "Candid and concise", listOf(StyleAnchor("hi", "Hello")))
        assertEquals(1L, p1.revision)
        val epOld = store.saveEpisode("Originally scheduled meeting for Monday", emotion = "Calm", topics = "meeting", importance = 3)
        val epNew = store.saveEpisode("Rescheduled meeting to Wednesday afternoon", emotion = "Calm", topics = "meeting", importance = 4, supersedesId = epOld.episodeId)
        val active = store.listActiveEpisodes()
        assertEquals(listOf(epNew.episodeId), active.map { it.episodeId })
        assertNotNull(store.listEpisodes(includeSuperseded = true).find { it.episodeId == epOld.episodeId && it.status == EPISODE_STATUS_SUPERSEDED })

        // Verify real Keystore-backed SyncKeyStore + Argon2id round-trip on Honor device
        val salt = SyncCrypto.generateSalt(16)
        val derived = SyncCrypto.deriveVaultKey("honor-real-passphrase", salt, Argon2Params(memoryKb = 4096, iterations = 1, parallelism = 1))
        SyncKeyStore.save(
            context,
            LocalSyncState(
                origin = "https://accounts.example.com/",
                username = "test-user",
                vaultKey = derived,
                lastSyncedVersion = 42L,
                lastSyncedAtMs = 5000L,
            ),
        )
        val loaded = checkNotNull(SyncKeyStore.load(context, "https://accounts.example.com/", "test-user"))
        assertEquals(42L, loaded.lastSyncedVersion)
        assertArrayEquals(derived, loaded.vaultKey)
        loaded.wipeKey()
        derived.fill(0)
        SyncKeyStore.clear(context)
        assertNull(SyncKeyStore.load(context, "https://accounts.example.com/", "test-user"))
    }
}
