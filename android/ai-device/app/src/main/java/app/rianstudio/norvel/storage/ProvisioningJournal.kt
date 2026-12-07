package app.rianstudio.norvel.storage

import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal const val JOURNAL_VERSION_V1: Byte = 1
internal const val JOURNAL_VERSION_V2: Byte = 2
private const val HEADER_BYTES = 2
private const val IV_BYTES = 12
private const val KEY_BYTES = 32
private const val TAG_BYTES = 16
internal const val JOURNAL_SEALED_BYTES = HEADER_BYTES + IV_BYTES + KEY_BYTES + TAG_BYTES

internal enum class ProvisioningStage(val code: Byte) {
    PREPARING(0),
    PENDING(1),
    READY(2),
}

internal interface JournalStorage {
    fun read(): ByteArray?
    fun write(bytes: ByteArray)
}

private class AtomicJournalStorage(path: File) : JournalStorage {
    private val file = AtomicFile(path)

    override fun read(): ByteArray? = try {
        file.openRead().use { input ->
            val bytes = ByteArray(JOURNAL_SEALED_BYTES + 1)
            var length = 0
            while (length < bytes.size) {
                val count = input.read(bytes, length, bytes.size - length)
                if (count == -1) break
                length += count
            }
            bytes.copyOf(length)
        }
    } catch (error: FileNotFoundException) {
        if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) throw error
        null
    }

    override fun write(bytes: ByteArray) {
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
        } catch (error: IOException) {
            file.failWrite(stream)
            throw error
        }
        file.finishWrite(stream)
        if (!bytes.contentEquals(read())) throw IOException("Provisioning write not committed")
    }
}

internal class ProvisioningJournal(
    path: File,
    private val storage: JournalStorage = AtomicJournalStorage(path),
) {
    class Record(val stage: ProvisioningStage, internal val encoded: ByteArray) {
        val version: Byte get() = encoded[0]
    }

    fun read(): Record? {
        val data = storage.read() ?: return null
        if (data.size < HEADER_BYTES || (data[0] != JOURNAL_VERSION_V1 && data[0] != JOURNAL_VERSION_V2)) {
            throw StoreFailure(StoreIssue.STORAGE_UNAVAILABLE)
        }
        val stage = ProvisioningStage.entries.firstOrNull { it.code == data[1] }
            ?: throw StoreFailure(StoreIssue.STORAGE_UNAVAILABLE)
        val size = if (stage == ProvisioningStage.PREPARING) HEADER_BYTES else JOURNAL_SEALED_BYTES
        if (data.size != size) throw StoreFailure(StoreIssue.STORAGE_UNAVAILABLE)
        return Record(stage, data)
    }

    fun begin() = storage.write(byteArrayOf(JOURNAL_VERSION_V2, ProvisioningStage.PREPARING.code))

    fun seal(
        stage: ProvisioningStage,
        key: ByteArray,
        wrappingKey: SecretKey,
        publicKeyId: String,
        version: Byte = JOURNAL_VERSION_V2,
    ) {
        require(stage != ProvisioningStage.PREPARING && key.size == KEY_BYTES)
        require(version == JOURNAL_VERSION_V1 || version == JOURNAL_VERSION_V2)
        val header = byteArrayOf(version, stage.code)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, wrappingKey)
        check(cipher.iv.size == IV_BYTES)
        cipher.updateAAD(header)
        cipher.updateAAD(publicKeyId.toByteArray(Charsets.US_ASCII))
        storage.write(header + cipher.iv + cipher.doFinal(key))
    }

    fun unwrap(record: Record, wrappingKey: SecretKey, publicKeyId: String): ByteArray {
        require(record.stage != ProvisioningStage.PREPARING)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE, wrappingKey,
            GCMParameterSpec(TAG_BYTES * 8, record.encoded, HEADER_BYTES, IV_BYTES),
        )
        cipher.updateAAD(record.encoded, 0, HEADER_BYTES)
        cipher.updateAAD(publicKeyId.toByteArray(Charsets.US_ASCII))
        return cipher.doFinal(record.encoded, HEADER_BYTES + IV_BYTES, KEY_BYTES + TAG_BYTES)
    }
}
