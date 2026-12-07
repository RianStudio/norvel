package app.rianstudio.norvel.storage

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.spec.ECGenParameterSpec
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

internal const val DEVICE_KEY_PREFIX = "norvel.device.v1"

internal class DeviceKeys(prefix: String) {
    internal val legacyWrappingAlias = "$prefix.wrap"
    internal val wrappingAlias = "$prefix.wrap.v2"
    internal val identityAlias = "$prefix.identity"
    internal val keystore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun hasAnyKey(): Boolean =
        keystore.containsAlias(wrappingAlias) ||
            keystore.containsAlias(legacyWrappingAlias) ||
            keystore.containsAlias(identityAlias)

    fun prepare() {
        prepareWrappingKey()

        if (!keystore.containsAlias(identityAlias)) {
            val spec = KeyGenParameterSpec.Builder(
                identityAlias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY,
            )
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
                .apply { initialize(spec) }
                .generateKeyPair()
        }
    }

    fun prepareWrappingKey() {
        if (!keystore.containsAlias(wrappingAlias)) {
            val spec = KeyGenParameterSpec.Builder(
                wrappingAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                .apply { init(spec) }
                .generateKey()
        }
    }

    fun wrappingKey(): SecretKey = keystore.getKey(wrappingAlias, null) as? SecretKey
        ?: throw StoreFailure(StoreIssue.KEY_UNAVAILABLE)

    fun legacyWrappingKey(): SecretKey = keystore.getKey(legacyWrappingAlias, null) as? SecretKey
        ?: throw StoreFailure(StoreIssue.KEY_UNAVAILABLE)

    fun deleteLegacyWrappingKey() {
        runCatching {
            if (keystore.containsAlias(legacyWrappingAlias)) {
                keystore.deleteEntry(legacyWrappingAlias)
            }
        }
    }

    fun publicKeyId(): String {
        if (keystore.getKey(identityAlias, null) !is PrivateKey) {
            throw StoreFailure(StoreIssue.KEY_UNAVAILABLE)
        }
        val publicKey: PublicKey = keystore.getCertificate(identityAlias)?.publicKey
            ?: throw StoreFailure(StoreIssue.KEY_UNAVAILABLE)
        return MessageDigest.getInstance("SHA-256").digest(publicKey.encoded)
            .joinToString("") { "%02x".format(it) }
    }
}
