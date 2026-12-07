package app.rianstudio.norvel.storage

import android.content.Context
import android.content.pm.ApplicationInfo
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class DeviceStoreTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val directory = File(context.noBackupFilesDir, "p0-02-test-" + UUID.randomUUID())
    private val keyPrefix = directory.name
    private val keys = DeviceKeys(keyPrefix)
    private val store = newStore()
    private val journalFile = File(directory, "provisioning")

    @After
    fun cleanFixture() {
        keys.keystore.deleteEntry(keys.identityAlias)
        keys.keystore.deleteEntry(keys.wrappingAlias)
        assertTrue(directory.deleteRecursively())
    }

    @Test
    fun accountRegistrationUsesTheSameIdentityBeforeAndAfterSavingMemory() = runBlocking {
        val installation = store.installationId()
        assertEquals(installation, newStore().initialize().identity.deviceId)
        val saved = store.save(MARKER)
        assertEquals(installation, newStore().installationId())
        assertEquals(saved, newStore().initialize())
    }

    @Test
    fun registrationDoesNotAssignAnExistingMemoryToANewIdentity() = runBlocking {
        store.initialize()
        val saved = store.save(MARKER)
        withDatabaseKey { key ->
            encryptedDriver(key).open(store.databaseFile.path).use { db ->
                db.execSQL("DELETE FROM device_identity")
            }
            store.journal.seal(ProvisioningStage.PENDING, key, keys.wrappingKey(), keys.publicKeyId())
            assertFailure(StoreIssue.STORAGE_UNAVAILABLE) { newStore().installationId() }
            val database = openDeviceDatabase(context, store.databaseFile, key)
            try {
                assertNull(database.identity().get())
                assertEquals(saved.latest, database.memories().latest())
            } finally {
                database.close()
            }
        }
    }

    @Test
    fun explicitInitializationAndCommittedMemorySurviveReopen() = runBlocking {
        assertNull(store.read())
        assertFalse(directory.exists())
        val first = store.initialize()
        assertEquals(keys.publicKeyId(), first.identity.publicKeyId)
        assertNull(first.latest)
        assertEquals(first.identity, newStore().initialize().identity)

        val written = store.save("  $MARKER  ")
        val memory = checkNotNull(written.latest)
        assertEquals(MARKER, memory.content)
        assertEquals(first.identity.deviceId, memory.sourceId)
        assertEquals("device", memory.sourceKind)
        assertEquals(1, memory.revision)
        assertEquals(written, newStore().read())
        Unit
    }

    @Test
    fun resumesPreparingWithPartialKeysAndConcurrentInitialization() = runBlocking {
        assertTrue(directory.mkdirs())
        store.journal.begin()
        keys.prepare()
        keys.keystore.deleteEntry(keys.identityAlias)

        val results = coroutineScope {
            List(3) { async { newStore().initialize() } }.awaitAll()
        }
        assertEquals(1, results.map { it.identity.deviceId }.distinct().size)
        assertEquals(ProvisioningStage.READY, store.journal.read()?.stage)
        assertEquals(results.first(), store.read())
    }

    @Test
    fun resumesPendingBeforeAndAfterIdentityCommit() = runBlocking {
        assertTrue(directory.mkdirs())
        store.journal.begin()
        keys.prepare()
        val key = ByteArray(32).also(java.security.SecureRandom()::nextBytes)
        try {
            store.journal.seal(ProvisioningStage.PENDING, key, keys.wrappingKey(), keys.publicKeyId())
            assertNull(store.read())
            assertFalse(store.databaseFile.exists())
            val first = newStore().initialize()

            // Recreate the last durable state before the READY transition.
            store.journal.seal(ProvisioningStage.PENDING, key, keys.wrappingKey(), keys.publicKeyId())
            assertNull(newStore().read())
            assertEquals(first, newStore().initialize())
            assertEquals(first, newStore().read())
        } finally {
            key.fill(0)
        }
    }

    @Test
    fun missingEnvelopeOrDatabaseNeverCreatesAnEmptyReplacement() = runBlocking {
        store.initialize()
        val saved = store.save(MARKER)
        val originalEnvelope = journalFile.readBytes()
        val originalDatabase = store.databaseFile.readBytes()

        assertTrue(journalFile.delete())
        assertFailure(StoreIssue.STORAGE_UNAVAILABLE) { newStore().initialize() }
        assertFalse(journalFile.exists())
        assertArrayEquals(originalDatabase, store.databaseFile.readBytes())
        journalFile.writeBytes(originalEnvelope)

        val held = File(directory, "held.db")
        assertTrue(store.databaseFile.renameTo(held))
        assertFailure(StoreIssue.STORAGE_UNAVAILABLE) { newStore().initialize() }
        assertFalse(store.databaseFile.exists())
        assertArrayEquals(originalEnvelope, journalFile.readBytes())
        assertTrue(held.renameTo(store.databaseFile))
        assertEquals(saved, newStore().read())
    }

    @Test
    fun unavailableKeystoreKeyRefusesReadAndWriteWithoutRekeying() = runBlocking {
        store.initialize()
        store.save(MARKER)
        val originalEnvelope = journalFile.readBytes()
        val originalDatabase = store.databaseFile.readBytes()

        keys.keystore.deleteEntry(keys.wrappingAlias)
        assertFailure(StoreIssue.KEY_UNAVAILABLE) { newStore().read() }
        assertFailure(StoreIssue.KEY_UNAVAILABLE) { newStore().installationId() }
        assertFailure(StoreIssue.KEY_UNAVAILABLE) { newStore().save("p0-02-rejected") }
        assertFailure(StoreIssue.KEY_UNAVAILABLE) { newStore().initialize() }
        assertFalse(keys.keystore.containsAlias(keys.wrappingAlias))
        assertArrayEquals(originalDatabase, store.databaseFile.readBytes())
        assertArrayEquals(originalEnvelope, journalFile.readBytes())
    }

    @Test
    fun swappedIdentityKeyCannotReadTheExistingDevice() = runBlocking {
        store.initialize()
        store.save(MARKER)
        val originalDatabase = store.databaseFile.readBytes()
        keys.keystore.deleteEntry(keys.identityAlias)
        assertFailure(StoreIssue.KEY_UNAVAILABLE) { newStore().read() }
        keys.prepare()
        assertFailure(StoreIssue.KEY_UNAVAILABLE) { newStore().read() }
        assertArrayEquals(originalDatabase, store.databaseFile.readBytes())
    }

    @Test
    fun tamperedEnvelopeAndWrongSqlCipherKeyPreserveTheDatabase() = runBlocking {
        store.initialize()
        val saved = store.save(MARKER)
        val originalDatabase = store.databaseFile.readBytes()
        val originalEnvelope = journalFile.readBytes()

        journalFile.writeBytes(originalEnvelope.copyOf().apply { this[lastIndex] = (last().toInt() xor 1).toByte() })
        assertFailure(StoreIssue.KEY_UNAVAILABLE) { newStore().read() }

        journalFile.writeBytes(originalEnvelope)
        withDatabaseKey { key ->
            key[0] = (key[0].toInt() xor 1).toByte()
            store.journal.seal(ProvisioningStage.READY, key, keys.wrappingKey(), keys.publicKeyId())
        }
        assertFailure(StoreIssue.STORAGE_UNAVAILABLE) { newStore().read() }
        assertArrayEquals(originalDatabase, store.databaseFile.readBytes())

        journalFile.writeBytes(originalEnvelope)
        assertEquals(saved, newStore().read())
    }

    @Test
    fun writeFailureAndUnknownSchemaAreRejectedAndDataRemainsReadable() = runBlocking {
        store.initialize()
        val saved = store.save(MARKER)
        withDatabaseKey { key ->
            encryptedDriver(key).open(store.databaseFile.path).use { db ->
                db.execSQL(
                    "CREATE TRIGGER reject_writes BEFORE INSERT ON memories " +
                        "BEGIN SELECT RAISE(ABORT, 'fixture write failure'); END",
                )
            }
            assertFailure(StoreIssue.INVALID_TEXT) { store.save(" ") }
            assertFailure(StoreIssue.INVALID_TEXT) { store.save("\u6d4b".repeat(1400)) }
            assertFailure(StoreIssue.STORAGE_UNAVAILABLE) { store.save("p0-02-rejected") }
            assertEquals(saved, store.read())
            encryptedDriver(key).open(store.databaseFile.path).use { db ->
                db.execSQL("DROP TRIGGER reject_writes")
                db.execSQL("PRAGMA user_version=${DEVICE_SCHEMA_VERSION + 1}")
            }

            assertFailure(StoreIssue.STORAGE_UNAVAILABLE) { store.read() }
            val failingMigration = object : Migration(DEVICE_SCHEMA_VERSION + 1, DEVICE_SCHEMA_VERSION) {
                override fun migrate(connection: SQLiteConnection) {
                    connection.execSQL("DELETE FROM memories")
                    throw SQLiteException("fixture migration failure")
                }
            }
            val migration = Room.databaseBuilder(context, DeviceDatabase::class.java, store.databaseFile.path)
                .setDriver(encryptedDriver(key))
                .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                .addMigrations(failingMigration)
                .build()
            try {
                assertThrows(SQLiteException::class.java) { runBlocking { migration.identity().get() } }
            } finally {
                migration.close()
            }
            encryptedDriver(key).open(store.databaseFile.path).use { db ->
                db.prepare("PRAGMA user_version").use { assertTrue(it.step()); assertEquals(DEVICE_SCHEMA_VERSION + 1L, it.getLong(0)) }
                db.execSQL("PRAGMA user_version=$DEVICE_SCHEMA_VERSION")
            }
        }
        assertEquals(saved, newStore().read())
    }

    @Test
    fun diskArtifactsAndPackagedBackupPolicyKeepTheSamplePrivate() = runBlocking {
        store.initialize()
        store.save(MARKER)
        assertTrue(store.databaseFile.canonicalPath.startsWith(context.noBackupFilesDir.canonicalPath + "/"))
        assertEquals(0, context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)

        assertThrows(SQLiteException::class.java) {
            SQLiteDatabase.openDatabase(
                store.databaseFile.path, null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                { throw SQLiteException("Rejected non-SQLCipher database") },
            ).use { db ->
                db.rawQuery("SELECT count(*) FROM memories", null).use { it.moveToFirst() }
            }
        }

        withDatabaseKey { key ->
            val database = openDeviceDatabase(context, store.databaseFile, key)
            try {
                assertNotNull(database.identity().get())
                database.useWriterConnection { writer ->
                    writer.usePrepared("PRAGMA cipher_version") {
                        assertTrue(it.step())
                        assertTrue(it.getText(0).startsWith("4.20.0"))
                    }
                    writer.usePrepared("PRAGMA temp_store") {
                        assertTrue(it.step()); assertEquals(2L, it.getLong(0))
                    }
                    writer.usePrepared("PRAGMA journal_mode") {
                        assertTrue(it.step()); assertEquals("wal", it.getText(0))
                    }
                    writer.usePrepared("UPDATE memories SET revision = 2") { it.step() }
                    val wal = File(store.databaseFile.path + "-wal")
                    val shm = File(store.databaseFile.path + "-shm")
                    assertTrue(wal.length() > 32)
                    assertTrue(shm.length() > 0)
                    val markerBytes = MARKER.toByteArray(Charsets.UTF_8).toString(Charsets.ISO_8859_1)
                    for (artifact in listOf(store.databaseFile, wal, shm, journalFile)) {
                        val bytes = artifact.readBytes().toString(Charsets.ISO_8859_1)
                        assertFalse(bytes.contains(markerBytes))
                        assertFalse(bytes.startsWith("SQLite format 3\u0000"))
                    }
                }
            } finally {
                database.close()
            }
        }
    }

    private fun newStore() = DeviceStore(context, directory, keyPrefix)

    private suspend fun assertFailure(issue: StoreIssue, action: suspend () -> Any?) {
        try {
            action()
            throw AssertionError("Expected failure: $issue")
        } catch (failure: StoreFailure) {
            assertEquals(issue, failure.issue)
        }
    }

    private suspend fun withDatabaseKey(block: suspend (ByteArray) -> Unit) {
        val record = checkNotNull(store.journal.read())
        val key = store.journal.unwrap(record, keys.wrappingKey(), keys.publicKeyId())
        try {
            block(key)
        } finally {
            key.fill(0)
        }
    }

    companion object {
        private const val MARKER = "p0-02-synthetic-memory-coffee-8421"
    }
}
