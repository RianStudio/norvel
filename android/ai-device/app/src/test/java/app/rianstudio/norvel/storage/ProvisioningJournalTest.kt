package app.rianstudio.norvel.storage

import java.io.File
import java.nio.file.Files
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ProvisioningJournalTest {
    private fun testKey(): SecretKey = KeyGenerator.getInstance("AES").run {
        init(256)
        generateKey()
    }

    private class FileJournalStorage(private val file: File) : JournalStorage {
        override fun read(): ByteArray? = if (file.isFile) file.readBytes() else null
        override fun write(bytes: ByteArray) {
            file.writeBytes(bytes)
        }
    }

    @Test
    fun supportsV1AndV2SealingAndRejectsTamperedOrMalformedRecords() {
        val dir = Files.createTempDirectory("journal-test").toFile()
        try {
            val file = File(dir, "provisioning")
            val journal = ProvisioningJournal(file, FileJournalStorage(file))
            assertNull(journal.read())

            journal.begin()
            val preparing = checkNotNull(journal.read())
            assertEquals(JOURNAL_VERSION_V2, preparing.version)
            assertEquals(ProvisioningStage.PREPARING, preparing.stage)

            val dbKey = ByteArray(32) { (it + 1).toByte() }
            val v1Key = testKey()
            val v2Key = testKey()
            val pubId = "pub-id-0123456789"

            // V1 seal -> read -> unwrap
            journal.seal(ProvisioningStage.READY, dbKey, v1Key, pubId, version = JOURNAL_VERSION_V1)
            val v1Record = checkNotNull(journal.read())
            assertEquals(JOURNAL_VERSION_V1, v1Record.version)
            assertEquals(ProvisioningStage.READY, v1Record.stage)
            assertArrayEquals(dbKey, journal.unwrap(v1Record, v1Key, pubId))

            // V1 -> V2 re-seal with new key -> old key rejected, new key unwraps same dbKey
            journal.seal(ProvisioningStage.READY, dbKey, v2Key, pubId, version = JOURNAL_VERSION_V2)
            val v2Record = checkNotNull(journal.read())
            assertEquals(JOURNAL_VERSION_V2, v2Record.version)
            assertEquals(ProvisioningStage.READY, v2Record.stage)
            assertArrayEquals(dbKey, journal.unwrap(v2Record, v2Key, pubId))
            assertThrows(java.security.GeneralSecurityException::class.java) {
                journal.unwrap(v2Record, v1Key, pubId)
            }
            assertThrows(java.security.GeneralSecurityException::class.java) {
                journal.unwrap(v2Record, v2Key, "wrong-pub-id")
            }

            // Tampering header version breaks GCM AAD check even if version byte is known (V1 vs V2).
            val tampered = v2Record.encoded.copyOf().apply { this[0] = JOURNAL_VERSION_V1 }
            file.writeBytes(tampered)
            val tamperedRead = checkNotNull(journal.read())
            assertThrows(java.security.GeneralSecurityException::class.java) {
                journal.unwrap(tamperedRead, v2Key, pubId)
            }

            // Unknown version rejected cleanly with STORAGE_UNAVAILABLE.
            file.writeBytes(byteArrayOf(3, ProvisioningStage.PREPARING.code))
            val err = assertThrows(StoreFailure::class.java) { journal.read() }
            assertEquals(StoreIssue.STORAGE_UNAVAILABLE, err.issue)
        } finally {
            dir.deleteRecursively()
        }
    }
}
