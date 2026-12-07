package app.rianstudio.norvel.core.account

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.Strictness
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import okhttp3.Cookie

/**
 * Hardware-backed Android Keystore AES-256-GCM envelope storage for foreground secrets inside [Context.getNoBackupFilesDir].
 * Never falls back to plaintext if Keystore is unavailable or tampered.
 */
internal object KeystoreAesGcm {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    private fun getOrCreateKey(alias: String): SecretKey {
        val keystore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keystore.getKey(alias, null) as? SecretKey
        if (existing != null) return existing
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(spec)
            generateKey()
        }
    }

    fun writeEncrypted(file: File, alias: String, plaintext: ByteArray) {
        val dir = file.parentFile ?: return
        if (!dir.exists()) dir.mkdirs()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(alias))
        val iv = cipher.iv
        require(iv.size == IV_BYTES)
        val ciphertext = cipher.doFinal(plaintext)
        val envelope = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, envelope, 0, iv.size)
        System.arraycopy(ciphertext, 0, envelope, iv.size, ciphertext.size)
        val temp = File(dir, "${file.name}.${UUID.randomUUID()}.tmp")
        try {
            temp.writeBytes(envelope)
            if (file.exists()) file.delete()
            if (!temp.renameTo(file)) {
                file.writeBytes(envelope)
            }
        } finally {
            envelope.fill(0)
            if (temp.exists()) temp.delete()
        }
    }

    fun readEncrypted(file: File, alias: String): ByteArray? {
        if (!file.isFile) return null
        val envelope = file.readBytes()
        return try {
            if (envelope.size <= IV_BYTES + 16) return null
            val keystore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val key = keystore.getKey(alias, null) as? SecretKey ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, envelope, 0, IV_BYTES))
            cipher.doFinal(envelope, IV_BYTES, envelope.size - IV_BYTES)
        } finally {
            envelope.fill(0)
        }
    }

    fun delete(file: File) {
        runCatching {
            if (file.exists()) file.delete()
        }
    }
}

private val sessionGson: Gson = GsonBuilder().setStrictness(Strictness.STRICT).create()

private data class StoredCookie(
    val name: String,
    val value: String,
    val expiresAt: Long,
    val domain: String,
    val path: String,
    val secure: Boolean,
    val httpOnly: Boolean,
    val hostOnly: Boolean,
)

private data class StoredRetainedLogin(
    val version: Int = 1,
    val origin: String,
    val username: String,
    val previousKey: String,
    val cookies: List<StoredCookie>,
)

internal fun encodeRetainedLogin(login: RetainedLogin): ByteArray {
    val payload = StoredRetainedLogin(
        origin = login.origin,
        username = login.username,
        previousKey = login.previousKey,
        cookies = login.cookies.map { c ->
            StoredCookie(
                name = c.name,
                value = c.value,
                expiresAt = c.expiresAt,
                domain = c.domain,
                path = c.path,
                secure = c.secure,
                httpOnly = c.httpOnly,
                hostOnly = c.hostOnly,
            )
        },
    )
    return sessionGson.toJson(payload).toByteArray(Charsets.UTF_8)
}

internal fun decodeRetainedLogin(
    bytes: ByteArray,
    expectedOrigin: String,
    nowMillis: Long = System.currentTimeMillis(),
): RetainedLogin? {
    val normalizedExpected = expectedOrigin.trim().trimEnd('/')
    if (normalizedExpected.isEmpty()) return null
    val parsed = runCatching {
        sessionGson.fromJson(bytes.toString(Charsets.UTF_8), StoredRetainedLogin::class.java)
    }.getOrNull() ?: return null
    if (parsed.version != 1) return null
    if (
        parsed.origin.trim().trimEnd('/') != normalizedExpected ||
        parsed.username.isBlank() ||
        parsed.previousKey.isBlank()
    ) {
        return null
    }
    val validCookies = parsed.cookies.mapNotNull { c ->
        if (c.name.isBlank() || c.domain.isBlank() || c.path.isBlank() || c.expiresAt <= nowMillis) return@mapNotNull null
        runCatching {
            Cookie.Builder().apply {
                name(c.name)
                value(c.value)
                expiresAt(c.expiresAt)
                path(c.path)
                if (c.hostOnly) hostOnlyDomain(c.domain) else domain(c.domain)
                if (c.secure) secure()
                if (c.httpOnly) httpOnly()
            }.build()
        }.getOrNull()
    }
    if (validCookies.isEmpty()) return null
    return RetainedLogin(parsed.origin, parsed.username, validCookies, parsed.previousKey)
}

internal object AccountSessionStore {
    private const val KEY_ALIAS = "app.rianstudio.norvel.core.account.session.v1"
    private const val FILE_NAME = "norvel_account_session.enc"

    private fun file(context: Context): File = File(context.noBackupFilesDir, FILE_NAME)

    fun save(context: Context, login: RetainedLogin) {
        val plain = encodeRetainedLogin(login)
        try {
            runCatching { KeystoreAesGcm.writeEncrypted(file(context), KEY_ALIAS, plain) }
        } finally {
            plain.fill(0)
        }
    }

    fun load(context: Context, expectedOrigin: String): RetainedLogin? {
        if (expectedOrigin.isBlank()) return null
        val plain = runCatching { KeystoreAesGcm.readEncrypted(file(context), KEY_ALIAS) }.getOrNull() ?: return null
        return try {
            decodeRetainedLogin(plain, expectedOrigin).also { decoded ->
                if (decoded == null) KeystoreAesGcm.delete(file(context))
            }
        } finally {
            plain.fill(0)
        }
    }

    fun clear(context: Context) {
        KeystoreAesGcm.delete(file(context))
    }
}
