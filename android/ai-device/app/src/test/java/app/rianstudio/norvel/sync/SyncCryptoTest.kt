package app.rianstudio.norvel.sync

import java.security.GeneralSecurityException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncCryptoTest {
    private val fastTestParams = Argon2Params(memoryKb = 2048, iterations = 1, parallelism = 1)

    @Test
    fun deriveKeyKeyCheckAndRecordRoundTrip() {
        val salt = SyncCrypto.generateSalt(16)
        val key1 = SyncCrypto.deriveVaultKey("correct-horse-battery", salt, fastTestParams)
        val key2 = SyncCrypto.deriveVaultKey("correct-horse-battery", salt, fastTestParams)
        assertEquals(32, key1.size)
        assertArrayEquals(key1, key2)

        val check = SyncCrypto.createKeyCheck(key1)
        assertTrue(SyncCrypto.verifyKeyCheck(key1, check))

        val wrongKey = SyncCrypto.deriveVaultKey("wrong-passphrase-123", salt, fastTestParams)
        assertFalse(SyncCrypto.verifyKeyCheck(wrongKey, check))

        val plaintext = """{"summary":"Sunday evening walk"}""".toByteArray(Charsets.UTF_8)
        val sealed = SyncCrypto.encryptRecord(key1, "episode", "ep-1", deleted = false, plaintext = plaintext)
        val opened = SyncCrypto.decryptRecord(key2, "episode", "ep-1", deleted = false, blob = sealed)
        assertArrayEquals(plaintext, opened)
    }

    @Test
    fun rejectsTamperedAadOrCiphertext() {
        val salt = ByteArray(16) { 0x42 }
        val key = SyncCrypto.deriveVaultKey("my-secret-passphrase", salt, fastTestParams)
        val plaintext = "sensitive private diary".toByteArray(Charsets.UTF_8)
        val sealed = SyncCrypto.encryptRecord(key, "memory", "m-1", deleted = false, plaintext = plaintext)

        // Swapped entityId fails AEAD authentication
        assertThrows(GeneralSecurityException::class.java) {
            SyncCrypto.decryptRecord(key, "memory", "m-2", deleted = false, blob = sealed)
        }
        // Swapped deleted flag fails AEAD authentication
        assertThrows(GeneralSecurityException::class.java) {
            SyncCrypto.decryptRecord(key, "memory", "m-1", deleted = true, blob = sealed)
        }
        // Flipped bit in ciphertext fails AEAD authentication
        val corrupted = sealed.ciphertext.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() }
        assertThrows(GeneralSecurityException::class.java) {
            SyncCrypto.decryptRecord(key, "memory", "m-1", deleted = false, blob = EncryptedBlob(corrupted, sealed.nonce))
        }
    }

    @Test
    fun stateSerializationPreservesTrackingMaps() {
        val state = LocalSyncState(
            origin = "https://accounts.example.org/",
            username = "alice",
            vaultKey = ByteArray(32) { it.toByte() },
            lastSyncedVersion = 12L,
            lastSyncedAtMs = 999_000L,
            entityVersions = mapOf("persona_profile:default" to 5L, "episode:e1" to 12L),
            entityHashes = mapOf("persona_profile:default" to "hashA"),
        )
        val decoded = SyncKeyStore.decode(SyncKeyStore.encode(state))!!
        assertEquals(state.origin, decoded.origin)
        assertEquals(state.username, decoded.username)
        assertArrayEquals(state.vaultKey, decoded.vaultKey)
        assertEquals(state.lastSyncedVersion, decoded.lastSyncedVersion)
        assertEquals(state.entityVersions, decoded.entityVersions)
        assertEquals(state.entityHashes, decoded.entityHashes)
    }
}
