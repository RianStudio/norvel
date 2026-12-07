package app.rianstudio.norvel.sync

import android.content.Context
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import app.rianstudio.norvel.core.account.KeystoreAesGcm

internal const val KDF_ALG_ARGON2ID_V1 = "argon2id-v1"
internal const val MIN_SYNC_PASSPHRASE_CHARS = 8
private const val VAULT_KEY_BYTES = 32
private const val GCM_NONCE_BYTES = 12
private const val GCM_TAG_BITS = 128
private val KEY_CHECK_PLAINTEXT = "norvel-e2ee-vault-v1".toByteArray(Charsets.UTF_8)
private val KEY_CHECK_AAD = "norvel-sync-key-check-v1".toByteArray(Charsets.UTF_8)

internal data class Argon2Params(
    val memoryKb: Int = 32_768,
    val iterations: Int = 3,
    val parallelism: Int = 1,
) {
    fun toJsonString(): String = JsonObject().apply {
        addProperty("m", memoryKb)
        addProperty("t", iterations)
        addProperty("p", parallelism)
    }.toString()

    companion object {
        fun parse(rawJson: String): Argon2Params? {
            val obj = runCatching { JsonParser.parseString(rawJson).asJsonObject }.getOrNull() ?: return null
            val m = obj.getAsJsonPrimitive("m")?.takeIf { it.isNumber }?.asInt ?: return null
            val t = obj.getAsJsonPrimitive("t")?.takeIf { it.isNumber }?.asInt ?: return null
            val p = obj.getAsJsonPrimitive("p")?.takeIf { it.isNumber }?.asInt ?: return null
            if (m !in 1024..262_144 || t !in 1..16 || p !in 1..8) return null
            return Argon2Params(m, t, p)
        }
    }
}

internal data class EncryptedBlob(
    val ciphertext: ByteArray,
    val nonce: ByteArray,
)

internal object SyncCrypto {
    private val random = SecureRandom()

    fun generateSalt(bytes: Int = 16): ByteArray =
        ByteArray(bytes.coerceIn(16, 32)).also(random::nextBytes)

    fun deriveVaultKey(
        passphrase: String,
        salt: ByteArray,
        params: Argon2Params = Argon2Params(),
    ): ByteArray {
        require(passphrase.length >= MIN_SYNC_PASSPHRASE_CHARS) { "Passphrase too short" }
        require(salt.size in 16..32) { "Invalid KDF salt length" }
        val passBytes = passphrase.toByteArray(Charsets.UTF_8)
        val out = ByteArray(VAULT_KEY_BYTES)
        try {
            val argonParams = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withSalt(salt)
                .withMemoryAsKB(params.memoryKb)
                .withIterations(params.iterations)
                .withParallelism(params.parallelism)
                .build()
            val generator = Argon2BytesGenerator()
            generator.init(argonParams)
            generator.generateBytes(passBytes, out)
            return out
        } finally {
            passBytes.fill(0)
        }
    }

    fun createKeyCheck(vaultKey: ByteArray): EncryptedBlob =
        seal(vaultKey, KEY_CHECK_PLAINTEXT, KEY_CHECK_AAD)

    fun verifyKeyCheck(vaultKey: ByteArray, check: EncryptedBlob): Boolean {
        val decrypted = runCatching { open(vaultKey, check, KEY_CHECK_AAD) }.getOrNull() ?: return false
        return try {
            MessageDigest.isEqual(decrypted, KEY_CHECK_PLAINTEXT)
        } finally {
            decrypted.fill(0)
        }
    }

    fun recordAad(entityType: String, entityId: String, deleted: Boolean): ByteArray =
        "norvel-sync-v1|$entityType|$entityId|${if (deleted) 1 else 0}".toByteArray(Charsets.UTF_8)

    fun encryptRecord(
        vaultKey: ByteArray,
        entityType: String,
        entityId: String,
        deleted: Boolean,
        plaintext: ByteArray,
    ): EncryptedBlob = seal(vaultKey, plaintext, recordAad(entityType, entityId, deleted))

    fun decryptRecord(
        vaultKey: ByteArray,
        entityType: String,
        entityId: String,
        deleted: Boolean,
        blob: EncryptedBlob,
    ): ByteArray = open(vaultKey, blob, recordAad(entityType, entityId, deleted))

    private fun seal(key: ByteArray, plaintext: ByteArray, aad: ByteArray): EncryptedBlob {
        require(key.size == VAULT_KEY_BYTES)
        val nonce = ByteArray(GCM_NONCE_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
        cipher.updateAAD(aad)
        return EncryptedBlob(cipher.doFinal(plaintext), nonce)
    }

    private fun open(key: ByteArray, blob: EncryptedBlob, aad: ByteArray): ByteArray {
        if (key.size != VAULT_KEY_BYTES || blob.nonce.size != GCM_NONCE_BYTES) {
            throw GeneralSecurityException("Invalid key or nonce")
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, blob.nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(blob.ciphertext)
    }

    fun encodeB64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    fun decodeB64(text: String): ByteArray = Base64.getDecoder().decode(text.trim())

    fun sha256B64(bytes: ByteArray): String =
        encodeB64(MessageDigest.getInstance("SHA-256").digest(bytes))
}

internal data class LocalSyncState(
    val origin: String,
    val username: String,
    val vaultKey: ByteArray,
    val lastSyncedVersion: Long = 0L,
    val lastSyncedAtMs: Long = 0L,
    val entityVersions: Map<String, Long> = emptyMap(),
    val entityHashes: Map<String, String> = emptyMap(),
) {
    fun wipeKey() {
        vaultKey.fill(0)
    }

    companion object {
        fun entityKey(entityType: String, entityId: String): String = "$entityType:$entityId"
    }
}

internal object SyncKeyStore {
    private const val KEY_ALIAS = "norvel.sync.vault.v1"
    private const val FILE_NAME = "norvel_sync_vault.enc"

    private fun file(context: Context): File = File(context.noBackupFilesDir, FILE_NAME)

    @Synchronized
    fun load(context: Context, origin: String, username: String): LocalSyncState? {
        val plain = runCatching { KeystoreAesGcm.readEncrypted(file(context), KEY_ALIAS) }.getOrNull()
            ?: return null
        return try {
            decode(plain)?.takeIf { it.origin == origin && it.username == username }
        } finally {
            plain.fill(0)
        }
    }

    @Synchronized
    fun save(context: Context, state: LocalSyncState) {
        val plain = encode(state)
        try {
            KeystoreAesGcm.writeEncrypted(file(context), KEY_ALIAS, plain)
        } finally {
            plain.fill(0)
        }
    }

    @Synchronized
    fun clear(context: Context) {
        runCatching { KeystoreAesGcm.delete(file(context)) }
    }

    internal fun encode(state: LocalSyncState): ByteArray {
        val versionsObj = JsonObject().apply {
            state.entityVersions.forEach { (k, v) -> addProperty(k, v) }
        }
        val hashesObj = JsonObject().apply {
            state.entityHashes.forEach { (k, v) -> addProperty(k, v) }
        }
        val root = JsonObject().apply {
            addProperty("v", 1)
            addProperty("origin", state.origin)
            addProperty("username", state.username)
            addProperty("vault_key_b64", SyncCrypto.encodeB64(state.vaultKey))
            addProperty("last_synced_version", state.lastSyncedVersion)
            addProperty("last_synced_at_ms", state.lastSyncedAtMs)
            add("entity_versions", versionsObj)
            add("entity_hashes", hashesObj)
        }
        return root.toString().toByteArray(Charsets.UTF_8)
    }

    internal fun decode(bytes: ByteArray): LocalSyncState? = runCatching {
        val obj = JsonParser.parseString(bytes.toString(Charsets.UTF_8)).asJsonObject
        if (obj.getAsJsonPrimitive("v")?.asInt != 1) return null
        val origin = obj.getAsJsonPrimitive("origin")?.asString ?: return null
        val username = obj.getAsJsonPrimitive("username")?.asString ?: return null
        val key = SyncCrypto.decodeB64(obj.getAsJsonPrimitive("vault_key_b64")?.asString ?: return null)
        if (key.size != VAULT_KEY_BYTES) return null
        val lastVer = obj.getAsJsonPrimitive("last_synced_version")?.asLong ?: 0L
        val lastAt = obj.getAsJsonPrimitive("last_synced_at_ms")?.asLong ?: 0L
        val versions = buildMap {
            obj.getAsJsonObject("entity_versions")?.entrySet()?.forEach { (k, v) ->
                v.asJsonPrimitive.takeIf { it.isNumber }?.let { put(k, it.asLong) }
            }
        }
        val hashes = buildMap {
            obj.getAsJsonObject("entity_hashes")?.entrySet()?.forEach { (k, v) ->
                v.asJsonPrimitive.takeIf { it.isString }?.let { put(k, it.asString) }
            }
        }
        LocalSyncState(origin, username, key, lastVer, lastAt, versions, hashes)
    }.getOrNull()
}
