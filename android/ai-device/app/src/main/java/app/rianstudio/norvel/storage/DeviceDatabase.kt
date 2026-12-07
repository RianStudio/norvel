package app.rianstudio.norvel.storage

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.RoomRawQuery
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import net.zetetic.database.Logger
import net.zetetic.database.sqlcipher.SQLiteConnection as CipherConnection
import net.zetetic.database.sqlcipher.SQLiteDatabaseHook
import net.zetetic.database.sqlcipher.driver.SQLCipherDriver
import java.io.File

@Entity(tableName = "device_identity")
internal data class DeviceIdentity(
    @ColumnInfo(name = "device_id") val deviceId: String,
    @ColumnInfo(name = "public_key_id") val publicKeyId: String,
    @ColumnInfo(name = "display_name") val displayName: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @PrimaryKey val slot: Int = 0,
)

@Entity(tableName = "memories", indices = [Index("created_at", "memory_id")])
internal data class Memory(
    @PrimaryKey @ColumnInfo(name = "memory_id") val memoryId: String,
    val content: String,
    @ColumnInfo(name = "source_kind") val sourceKind: String,
    @ColumnInfo(name = "source_id") val sourceId: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    val revision: Int,
)

@Entity(tableName = "request_receipts", primaryKeys = ["client_id", "request_id"], indices = [Index("expires_at")])
internal data class RequestReceipt(
    @ColumnInfo(name = "client_id") val clientId: String,
    @ColumnInfo(name = "request_id") val requestId: String,
    val operation: String,
    @ColumnInfo(name = "issued_at") val issuedAt: Long,
    @ColumnInfo(name = "expires_at") val expiresAt: Long,
    @ColumnInfo(name = "payload_digest") val payloadDigest: String? = null,
    @ColumnInfo(name = "memory_id") val memoryId: String? = null,
    val revision: Int? = null,
    @ColumnInfo(name = "committed_at") val committedAt: Long? = null,
)

@Dao
internal interface IdentityDao {
    @Query("SELECT * FROM device_identity WHERE slot = 0")
    suspend fun get(): DeviceIdentity?

    @Insert
    suspend fun insert(identity: DeviceIdentity)
}

@Dao
internal interface MemoryDao {
    @RawQuery
    suspend fun taskSources(query: RoomRawQuery): List<TaskSourceHit>

    @Query("SELECT EXISTS(SELECT 1 FROM memories)")
    suspend fun hasAny(): Boolean

    @Query("SELECT * FROM memories ORDER BY rowid DESC LIMIT 1")
    suspend fun latest(): Memory?

    @Query("SELECT * FROM memories WHERE memory_id = :id")
    suspend fun get(id: String): Memory?

    @Query("SELECT EXISTS(SELECT 1 FROM memories WHERE memory_id = :id)")
    suspend fun exists(id: String): Boolean

    @Query("""SELECT * FROM memories
        WHERE (:query IS NULL OR instr(lower(content), lower(:query)) > 0)
        ORDER BY created_at DESC, memory_id DESC LIMIT :limit""")
    suspend fun firstPage(limit: Int, query: String?): List<Memory>

    @Query("""SELECT * FROM memories
        WHERE (created_at, memory_id) < (:createdAt, :id)
          AND (:query IS NULL OR instr(lower(content), lower(:query)) > 0)
        ORDER BY created_at DESC, memory_id DESC LIMIT :limit""")
    suspend fun nextPage(createdAt: Long, id: String, limit: Int, query: String?): List<Memory>

    @Query("""SELECT * FROM memories WHERE (created_at, memory_id) >= (:createdAt, :id)
        AND (:query IS NULL OR instr(lower(content), lower(:query)) > 0)
        ORDER BY created_at DESC, memory_id DESC""")
    suspend fun through(createdAt: Long, id: String, query: String?): List<Memory>

    @Query("DELETE FROM memories WHERE memory_id = :id")
    suspend fun delete(id: String): Int

    @Insert
    suspend fun insert(memory: Memory)

    @Insert
    suspend fun insertAll(memories: List<Memory>)

    @Update
    suspend fun update(memory: Memory): Int
}

@Dao
internal interface ReceiptDao {
    @Query("SELECT * FROM request_receipts WHERE client_id = :clientId AND request_id = :requestId")
    suspend fun get(clientId: String, requestId: String): RequestReceipt?

    @Query("DELETE FROM request_receipts WHERE expires_at <= :now")
    suspend fun removeExpired(now: Long)

    @Query("SELECT COUNT(*) FROM request_receipts")
    suspend fun count(): Int

    @Insert
    suspend fun insert(receipt: RequestReceipt)

    @Update
    suspend fun update(receipt: RequestReceipt): Int
}

internal const val DEVICE_SCHEMA_VERSION = 13

@Database(
    entities = [
        CompanionMemory::class,
        PersonaProfile::class,
        EpisodeMemory::class,
        DeviceIdentity::class,
        Memory::class,
        RequestReceipt::class,
        DraftTask::class,
        DraftTaskSource::class,
        TaskDraft::class,
        TaskReminder::class,
        CalendarHandoff::class,
        MailHandoff::class,
    ],
    version = DEVICE_SCHEMA_VERSION,
    exportSchema = true,
)
internal abstract class DeviceDatabase : RoomDatabase() {
    abstract fun companionMemory(): CompanionMemoryDao
    abstract fun personaProfile(): PersonaProfileDao
    abstract fun episodes(): EpisodeMemoryDao
    abstract fun mailHandoffs(): MailHandoffDao
    abstract fun calendarHandoffs(): CalendarHandoffDao
    abstract fun identity(): IdentityDao
    abstract fun memories(): MemoryDao
    abstract fun reminders(): ReminderDao
    abstract fun tasks(): DraftTaskDao
    abstract fun receipts(): ReceiptDao
}

internal val migration1To2 = object : Migration(1, 2) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("""CREATE TABLE request_receipts (
            client_id TEXT NOT NULL, request_id TEXT NOT NULL, operation TEXT NOT NULL,
            issued_at INTEGER NOT NULL, expires_at INTEGER NOT NULL, payload_digest TEXT,
            memory_id TEXT, revision INTEGER, committed_at INTEGER,
            PRIMARY KEY (client_id, request_id))""")
        connection.execSQL("CREATE INDEX index_request_receipts_expires_at ON request_receipts (expires_at)")
        connection.execSQL("CREATE INDEX index_memories_created_at_memory_id ON memories (created_at, memory_id)")
    }
}

internal val migration2To3 = object : Migration(2, 3) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("""CREATE TABLE draft_tasks (
            task_id TEXT NOT NULL PRIMARY KEY, instruction TEXT NOT NULL, created_at INTEGER NOT NULL,
            cancelled_at INTEGER)""")
        connection.execSQL("CREATE INDEX index_draft_tasks_created_at_task_id ON draft_tasks (created_at, task_id)")
        connection.execSQL("""CREATE TABLE draft_task_sources (
            task_id TEXT NOT NULL, memory_id TEXT NOT NULL, revision INTEGER NOT NULL,
            PRIMARY KEY (task_id, memory_id), FOREIGN KEY (task_id) REFERENCES draft_tasks (task_id) ON DELETE CASCADE)""")
    }
}

internal val migration3To4 = object : Migration(3, 4) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE draft_tasks ADD COLUMN owner_origin TEXT")
        connection.execSQL("ALTER TABLE draft_tasks ADD COLUMN owner_registration TEXT")
        connection.execSQL("ALTER TABLE draft_tasks ADD COLUMN assigned_at INTEGER")
    }
}

internal val migration4To5 = object : Migration(4, 5) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE draft_tasks ADD COLUMN revised_instruction TEXT")
        connection.execSQL("ALTER TABLE draft_tasks ADD COLUMN instruction_revision INTEGER NOT NULL DEFAULT 1")
    }
}

internal val migration5To6 = object : Migration(5, 6) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("""CREATE TABLE task_drafts (
            task_id TEXT NOT NULL PRIMARY KEY, draft_id TEXT NOT NULL, content TEXT NOT NULL, created_at INTEGER NOT NULL,
            FOREIGN KEY(task_id) REFERENCES draft_tasks(task_id) ON DELETE CASCADE)""")
    }
}

internal val migration6To7 = object : Migration(6, 7) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE task_drafts ADD COLUMN saved_memory_id TEXT")
    }
}

internal val migration7To8 = object : Migration(7, 8) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("""CREATE TABLE task_reminders (
            task_id TEXT NOT NULL PRIMARY KEY, token TEXT NOT NULL, due_at INTEGER NOT NULL, closed_at INTEGER,
            FOREIGN KEY(task_id) REFERENCES draft_tasks(task_id) ON DELETE CASCADE)""")
        connection.execSQL("CREATE INDEX index_task_reminders_closed_at_due_at ON task_reminders(closed_at, due_at)")
    }
}

internal val migration8To9 = object : Migration(8, 9) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE task_reminders ADD COLUMN notified_at INTEGER")
    }
}

internal val migration9To10 = object : Migration(9, 10) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("""CREATE TABLE calendar_handoffs (
            id TEXT NOT NULL PRIMARY KEY, task_id TEXT NOT NULL, component TEXT NOT NULL, signer TEXT NOT NULL,
            title TEXT NOT NULL, start INTEGER NOT NULL, end INTEGER NOT NULL, approved_at INTEGER NOT NULL,
            outcome TEXT NOT NULL, FOREIGN KEY(task_id) REFERENCES draft_tasks(task_id) ON DELETE CASCADE)""")
        connection.execSQL("CREATE INDEX index_calendar_handoffs_task_id_approved_at ON calendar_handoffs(task_id, approved_at)")
    }
}

internal val migration10To11 = object : Migration(10, 11) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("""CREATE TABLE mail_handoffs (
            id TEXT NOT NULL PRIMARY KEY, task_id TEXT NOT NULL, draft_id TEXT NOT NULL,
            address TEXT NOT NULL, subject TEXT NOT NULL, body_digest TEXT NOT NULL, component TEXT NOT NULL,
            signer TEXT NOT NULL, approved_at INTEGER NOT NULL, outcome TEXT NOT NULL,
            FOREIGN KEY(task_id) REFERENCES draft_tasks(task_id) ON DELETE CASCADE)""")
        connection.execSQL("CREATE INDEX index_mail_handoffs_task_id ON mail_handoffs(task_id)")
    }
}

internal val migration11To12 = object : Migration(11, 12) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("""CREATE TABLE companion_memory (
            slot INTEGER NOT NULL PRIMARY KEY CHECK(slot=1), origin TEXT NOT NULL, registration TEXT NOT NULL,
            revision INTEGER NOT NULL, summary TEXT NOT NULL, recent TEXT NOT NULL)""")
    }
}

internal val migration12To13 = object : Migration(12, 13) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL(
            """CREATE TABLE persona_profile (
                slot INTEGER NOT NULL PRIMARY KEY CHECK(slot=1),
                core_trait TEXT NOT NULL,
                rapport TEXT NOT NULL,
                style_anchors_json TEXT NOT NULL,
                revision INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )""",
        )
        connection.execSQL(
            """CREATE TABLE episodes (
                episode_id TEXT NOT NULL PRIMARY KEY,
                summary TEXT NOT NULL,
                emotion TEXT NOT NULL,
                topics TEXT NOT NULL,
                importance INTEGER NOT NULL,
                event_at INTEGER NOT NULL,
                created_at INTEGER NOT NULL,
                valid_from INTEGER NOT NULL,
                superseded_at INTEGER,
                superseded_by TEXT,
                status TEXT NOT NULL,
                revision INTEGER NOT NULL
            )""",
        )
        connection.execSQL("CREATE INDEX index_episodes_status_event_at ON episodes (status, event_at)")
        connection.execSQL("CREATE INDEX index_episodes_created_at_episode_id ON episodes (created_at, episode_id)")
    }
}

internal fun openDeviceDatabase(context: Context, file: File, key: ByteArray): DeviceDatabase =
    Room.databaseBuilder(context, DeviceDatabase::class.java, file.absolutePath)
        .setDriver(encryptedDriver(key))
        .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
        .addMigrations(migration1To2, migration2To3, migration3To4, migration4To5, migration5To6, migration6To7, migration7To8, migration8To9, migration9To10, migration10To11, migration11To12, migration12To13)
        .build()

internal fun openRehearsalDatabase(context: Context, key: ByteArray): DeviceDatabase =
    Room.inMemoryDatabaseBuilder(context, DeviceDatabase::class.java)
        .setDriver(encryptedDriver(key))
        .build()

private val memoryTemporaries = object : SQLiteDatabaseHook {
    override fun preKey(connection: CipherConnection) = Unit

    override fun postKey(connection: CipherConnection) {
        connection.execute("PRAGMA temp_store=MEMORY", null, null)
    }
}

internal fun encryptedDriver(key: ByteArray): SQLCipherDriver {
    require(key.size == 32)
    System.loadLibrary("sqlcipher")
    Logger.setTarget(null)
    // Zetetic's default corruption handler may delete the files.
    return SQLCipherDriver(key, memoryTemporaries) { _, cause -> throw cause }
}
