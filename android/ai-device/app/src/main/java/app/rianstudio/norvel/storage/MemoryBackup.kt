package app.rianstudio.norvel.storage

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal const val MAX_BACKUP_RECORDS = 2_000
internal const val MAX_BACKUP_BYTES = 9 * 1024 * 1024
internal const val MAX_COMPANION_SUMMARY_BYTES = 4_096
internal const val MAX_COMPANION_QUESTION_BYTES = 2_048
internal const val MAX_COMPANION_ANSWER_BYTES = 8_192
internal const val MAX_COMPANION_TURNS = 32
internal const val RECOVERY_CODE_LENGTH = 43
private const val VERSION_V1 = 1
private const val VERSION_V2 = 2
private const val VERSION = 3
private const val KEY_BYTES = 32
private const val NONCE_BYTES = 12
private const val TAG_BYTES = 16
private const val SNAPSHOT_HEADER_BYTES = 12
private const val UUID_BYTES = 36
private val magic = "SAMBAK".toByteArray(Charsets.US_ASCII)
private val headerSize = magic.size + 1 + NONCE_BYTES
private val secureRandom = SecureRandom()
private val base64 = Base64.getUrlEncoder().withoutPadding()

internal enum class BackupIssue { INVALID_KEY, INVALID_FILE, VERSION, AUTHENTICATION, LIMIT, FILE_ACCESS, STORAGE }
internal class BackupFailure(val issue: BackupIssue) : Exception(issue.name)
internal data class BackupSnapshot(
    val createdAt: Long,
    val records: List<Memory>,
    val companion: CompanionBackup? = null,
)
internal class PreparedBackup(val encrypted: ByteArray, val recoveryCode: String)
internal data class BackupReport(
    val createdAt: Long,
    val recordCount: Int,
    val hasCompanion: Boolean = false,
    val companionRevision: Long? = null,
    val companionRecentCount: Int = 0,
)

internal object MemoryBackup {
    fun prepare(snapshot: BackupSnapshot): PreparedBackup {
        if (snapshot.records.size > MAX_BACKUP_RECORDS ||
            (snapshot.companion?.turns?.size ?: 0) > MAX_COMPANION_TURNS
        ) throw BackupFailure(BackupIssue.LIMIT)
        val plaintext = encode(snapshot)
        val key = ByteArray(KEY_BYTES).also(secureRandom::nextBytes)
        try {
            val nonce = ByteArray(NONCE_BYTES).also(secureRandom::nextBytes)
            val header = magic + byteArrayOf(VERSION.toByte()) + nonce
            val ciphertext = cipher(Cipher.ENCRYPT_MODE, key, header).doFinal(plaintext)
            if (header.size + ciphertext.size > MAX_BACKUP_BYTES) throw BackupFailure(BackupIssue.LIMIT)
            return PreparedBackup(header + ciphertext, base64.encodeToString(key))
        } catch (_: GeneralSecurityException) {
            throw BackupFailure(BackupIssue.STORAGE)
        } finally {
            key.fill(0)
            plaintext.fill(0)
        }
    }

    fun restore(encrypted: ByteArray, recoveryCode: String): BackupSnapshot {
        if (encrypted.size > MAX_BACKUP_BYTES) throw BackupFailure(BackupIssue.LIMIT)
        if (encrypted.size < headerSize + TAG_BYTES + SNAPSHOT_HEADER_BYTES ||
            !encrypted.copyOfRange(0, magic.size).contentEquals(magic)
        ) throw BackupFailure(BackupIssue.INVALID_FILE)
        val version = encrypted[magic.size].toInt() and 0xFF
        if (version != VERSION_V1 && version != VERSION_V2 && version != VERSION) throw BackupFailure(BackupIssue.VERSION)
        val key = decodeKey(recoveryCode)
        val plaintext = try {
            val header = encrypted.copyOfRange(0, headerSize)
            cipher(Cipher.DECRYPT_MODE, key, header).doFinal(encrypted, headerSize, encrypted.size - headerSize)
        } catch (_: AEADBadTagException) {
            throw BackupFailure(BackupIssue.AUTHENTICATION)
        } catch (_: GeneralSecurityException) {
            throw BackupFailure(BackupIssue.INVALID_FILE)
        } finally {
            key.fill(0)
        }
        try {
            return decode(plaintext, version)
        } finally {
            plaintext.fill(0)
        }
    }

    private fun cipher(mode: Int, key: ByteArray, header: ByteArray): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            val nonce = header.copyOfRange(magic.size + 1, header.size)
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BYTES * 8, nonce))
            updateAAD(header)
        }

    private fun decodeKey(code: String): ByteArray {
        val value = code.trim()
        if (value.length != RECOVERY_CODE_LENGTH) throw BackupFailure(BackupIssue.INVALID_KEY)
        val key = try {
            Base64.getUrlDecoder().decode(value)
        } catch (_: IllegalArgumentException) {
            throw BackupFailure(BackupIssue.INVALID_KEY)
        }
        if (key.size != KEY_BYTES || base64.encodeToString(key) != value) {
            key.fill(0)
            throw BackupFailure(BackupIssue.INVALID_KEY)
        }
        return key
    }

    private fun encode(snapshot: BackupSnapshot): ByteArray {
        val bytes = SnapshotBuffer()
        try {
            DataOutputStream(bytes).use { output ->
                output.writeLong(snapshot.createdAt)
                output.writeInt(snapshot.records.size)
                val ids = HashSet<String>()
                for (record in snapshot.records) {
                    validate(record, ids)
                    output.writeText(record.memoryId, UUID_BYTES)
                    output.writeText(record.sourceKind, 6)
                    output.writeText(record.sourceId, UUID_BYTES)
                    output.writeLong(record.createdAt)
                    output.writeLong(record.updatedAt)
                    output.writeInt(record.revision)
                    output.writeText(record.content, MAX_MEMORY_BYTES)
                }
                val companion = snapshot.companion
                if (companion == null) {
                    output.writeByte(0)
                } else {
                    encodeCompanion(output, companion)
                }
            }
            return bytes.toByteArray()
        } finally {
            bytes.clear()
        }
    }

    private fun encodeCompanion(output: DataOutputStream, companion: CompanionBackup) {
        if (companion.revision < 0) throw BackupFailure(BackupIssue.INVALID_FILE)
        if (companion.turns.size > MAX_COMPANION_TURNS) throw BackupFailure(BackupIssue.LIMIT)
        output.writeByte(1)
        output.writeLong(companion.revision)
        output.writeText(companion.summary, MAX_COMPANION_SUMMARY_BYTES, minSize = 0)
        output.writeInt(companion.turns.size)
        val turnIds = HashSet<String>()
        for (turn in companion.turns) {
            validateTurn(turn, turnIds)
            output.writeText(turn.id, UUID_BYTES)
            output.writeText(turn.question, MAX_COMPANION_QUESTION_BYTES)
            output.writeText(turn.answer, MAX_COMPANION_ANSWER_BYTES)
            output.writeLong(turn.at ?: -1L)
        }
    }

    private fun decode(plaintext: ByteArray, version: Int): BackupSnapshot = try {
        DataInputStream(ByteArrayInputStream(plaintext)).use { input ->
            val createdAt = input.readLong()
            val count = input.readInt()
            if (count !in 0..MAX_BACKUP_RECORDS) throw BackupFailure(BackupIssue.INVALID_FILE)
            val ids = HashSet<String>()
            val records = List(count) {
                val id = input.readText(UUID_BYTES)
                val source = input.readText(6)
                val sourceId = input.readText(UUID_BYTES)
                val created = input.readLong()
                val updated = input.readLong()
                val revision = input.readInt()
                val content = input.readText(MAX_MEMORY_BYTES)
                Memory(id, content, source, sourceId, created, updated, revision).also { validate(it, ids) }
            }
            val companion = if (version == VERSION_V1) null else when (input.readByte().toInt()) {
                0 -> null
                1 -> decodeCompanion(input, version)
                else -> throw BackupFailure(BackupIssue.INVALID_FILE)
            }
            if (input.read() != -1) throw BackupFailure(BackupIssue.INVALID_FILE)
            BackupSnapshot(createdAt, records, companion)
        }
    } catch (_: IOException) {
        throw BackupFailure(BackupIssue.INVALID_FILE)
    }

    private fun decodeCompanion(input: DataInputStream, version: Int): CompanionBackup {
        val revision = input.readLong()
        if (revision < 0) throw BackupFailure(BackupIssue.INVALID_FILE)
        val summary = input.readText(MAX_COMPANION_SUMMARY_BYTES, minSize = 0)
        val turnCount = input.readInt()
        if (turnCount !in 0..MAX_COMPANION_TURNS) throw BackupFailure(BackupIssue.INVALID_FILE)
        val turnIds = HashSet<String>()
        val turns = List(turnCount) {
            val id = input.readText(UUID_BYTES)
            val question = input.readText(MAX_COMPANION_QUESTION_BYTES)
            val answer = input.readText(MAX_COMPANION_ANSWER_BYTES)
            val at = if (version >= VERSION) {
                val rawAt = input.readLong()
                if (rawAt < -1L) throw BackupFailure(BackupIssue.INVALID_FILE)
                if (rawAt == -1L) null else rawAt
            } else {
                null
            }
            CompanionTurn(id, question, answer, at).also { validateTurn(it, turnIds) }
        }
        return CompanionBackup(revision, summary, turns)
    }

    private fun validate(record: Memory, ids: MutableSet<String>) {
        if (!isCanonicalId(record.memoryId) || !ids.add(record.memoryId) || !isCanonicalId(record.sourceId) ||
            (record.sourceKind != "device" && record.sourceKind != "client") || record.revision < 1 ||
            record.updatedAt < record.createdAt || record.content.isBlank()
        ) throw BackupFailure(BackupIssue.INVALID_FILE)
    }

    private fun validateTurn(turn: CompanionTurn, ids: MutableSet<String>) {
        if (!isCanonicalId(turn.id) || !ids.add(turn.id) || turn.question.isBlank() || turn.answer.isBlank() ||
            (turn.at != null && turn.at < 0L)
        ) {
            throw BackupFailure(BackupIssue.INVALID_FILE)
        }
    }

    private fun isCanonicalId(value: String): Boolean = try {
        value.length == UUID_BYTES && UUID.fromString(value).toString() == value
    } catch (_: IllegalArgumentException) {
        false
    }

    private fun DataOutputStream.writeText(value: String, maxSize: Int, minSize: Int = 1) {
        if (value.length > maxSize || !Charsets.UTF_8.newEncoder().canEncode(value)) {
            throw BackupFailure(BackupIssue.INVALID_FILE)
        }
        val bytes = value.toByteArray(Charsets.UTF_8)
        try {
            if (bytes.size !in minSize..maxSize) throw BackupFailure(BackupIssue.INVALID_FILE)
            writeInt(bytes.size)
            if (bytes.isNotEmpty()) write(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    private fun DataInputStream.readText(maxSize: Int, minSize: Int = 1): String {
        val size = readInt()
        if (size !in minSize..maxSize) throw BackupFailure(BackupIssue.INVALID_FILE)
        if (size == 0) return ""
        val bytes = ByteArray(size)
        try {
            readFully(bytes)
            return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        } finally {
            bytes.fill(0)
        }
    }
}

private class SnapshotBuffer : ByteArrayOutputStream() {
    fun clear() = buf.fill(0)
}

internal fun readBackupBytes(input: InputStream, checkCancelled: () -> Unit): ByteArray {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        checkCancelled()
        val size = input.read(buffer)
        if (size < 0) return bytes.toByteArray()
        if (size == 0) throw BackupFailure(BackupIssue.FILE_ACCESS)
        if (bytes.size() + size > MAX_BACKUP_BYTES) throw BackupFailure(BackupIssue.LIMIT)
        bytes.write(buffer, 0, size)
    }
}
