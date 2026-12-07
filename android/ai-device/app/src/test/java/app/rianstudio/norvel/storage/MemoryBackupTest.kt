package app.rianstudio.norvel.storage

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class MemoryBackupTest {
    private val record = Memory(
        UUID.randomUUID().toString(), "Synthetic memory hello 🔑", "client", UUID.randomUUID().toString(),
        100, 200, 2,
    )
    private val snapshot = BackupSnapshot(300, listOf(record))
    private val companion = CompanionBackup(
        revision = 14L,
        summary = "Summary: \"Friday\" cancelled, moved\\to Monday.\nBring water bottle 🔑",
        turns = listOf(
            CompanionTurn(UUID.randomUUID().toString(), "Bring water\tbottle?", "Sure, \"remember\"\\to bring it.", at = 1_764_050_400_000L),
            CompanionTurn(UUID.randomUUID().toString(), "Which day finally?", "Next Monday. /rest"),
        ),
    )

    @Test
    fun distinctKeysAuthenticateIndependentExports() {
        val first = MemoryBackup.prepare(snapshot)
        val second = MemoryBackup.prepare(snapshot)
        assertEquals(3.toByte(), first.encrypted[6])
        assertNotEquals(first.recoveryCode, second.recoveryCode)
        assertFalse(first.encrypted.contentEquals(second.encrypted))
        assertFalse(first.encrypted.decodeToString().contains(record.content))
        assertFalse(first.encrypted.decodeToString().contains(first.recoveryCode))
        val restored = MemoryBackup.restore(first.encrypted, "  ${first.recoveryCode}  ")
        assertEquals(snapshot.createdAt, restored.createdAt)
        assertEquals(snapshot.records, restored.records)
        assertNull(restored.companion)
        reject(BackupIssue.AUTHENTICATION) { MemoryBackup.restore(first.encrypted, second.recoveryCode) }
        reject(BackupIssue.INVALID_KEY) { MemoryBackup.restore(first.encrypted, "bad key") }
    }

    @Test
    fun v2RoundTripsCompanionDialogueWithSpecialTextAndEmptySummary() {
        val full = snapshot.copy(companion = companion)
        val archive = MemoryBackup.prepare(full)
        val rawText = archive.encrypted.decodeToString()
        assertFalse(rawText.contains("moved"))
        assertFalse(rawText.contains("water"))
        assertFalse(rawText.contains("Next Monday"))
        assertFalse(rawText.contains(archive.recoveryCode))
        assertEquals(full, MemoryBackup.restore(archive.encrypted, archive.recoveryCode))

        val emptyCompanion = BackupSnapshot(400, emptyList(), CompanionBackup(0L, "", emptyList()))
        val emptyArchive = MemoryBackup.prepare(emptyCompanion)
        assertEquals(emptyCompanion, MemoryBackup.restore(emptyArchive.encrypted, emptyArchive.recoveryCode))
    }

    @Test
    fun restoresLegacyV1ArchiveWithoutCompanion() {
        val v1Payload = ByteArrayOutputStream().apply {
            DataOutputStream(this).use { out ->
                out.writeLong(snapshot.createdAt)
                out.writeInt(1)
                fun DataOutputStream.putText(value: String) {
                    val bytes = value.toByteArray(Charsets.UTF_8)
                    writeInt(bytes.size)
                    write(bytes)
                }
                out.putText(record.memoryId)
                out.putText(record.sourceKind)
                out.putText(record.sourceId)
                out.writeLong(record.createdAt)
                out.writeLong(record.updatedAt)
                out.writeInt(record.revision)
                out.putText(record.content)
            }
        }.toByteArray()
        val (encrypted, code) = encryptArchive(version = 1, plaintext = v1Payload)
        val restored = MemoryBackup.restore(encrypted, code)
        assertEquals(snapshot.createdAt, restored.createdAt)
        assertEquals(snapshot.records, restored.records)
        assertNull(restored.companion)
    }

    @Test
    fun restoresLegacyV2ArchiveWithCompanionWithoutTimestamps() {
        val v2TurnId = UUID.randomUUID().toString()
        val v2Payload = ByteArrayOutputStream().apply {
            DataOutputStream(this).use { out ->
                fun DataOutputStream.putText(value: String) {
                    val bytes = value.toByteArray(Charsets.UTF_8)
                    writeInt(bytes.size)
                    if (bytes.isNotEmpty()) write(bytes)
                }
                out.writeLong(snapshot.createdAt)
                out.writeInt(0)
                out.writeByte(1)
                out.writeLong(9L)
                out.putText("Legacy V2 summary.")
                out.writeInt(1)
                out.putText(v2TurnId)
                out.putText("Good morning")
                out.putText("Morning, I am here.")
            }
        }.toByteArray()
        val (encrypted, code) = encryptArchive(version = 2, plaintext = v2Payload)
        val restored = MemoryBackup.restore(encrypted, code)
        assertEquals(
            CompanionBackup(9L, "Legacy V2 summary.", listOf(CompanionTurn(v2TurnId, "Good morning", "Morning, I am here.", at = null))),
            restored.companion,
        )
    }

    @Test
    fun versionTamperingAndIncompleteFilesAreRejected() {
        val backup = MemoryBackup.prepare(snapshot.copy(companion = companion))
        val downgradedVersion = backup.encrypted.copyOf().also { it[6] = 1 }
        reject(BackupIssue.AUTHENTICATION) { MemoryBackup.restore(downgradedVersion, backup.recoveryCode) }
        val changedVersion = backup.encrypted.copyOf().also { it[6] = 42 }
        reject(BackupIssue.VERSION) { MemoryBackup.restore(changedVersion, backup.recoveryCode) }
        for (index in listOf(7, backup.encrypted.lastIndex)) {
            val corrupt = backup.encrypted.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() }
            reject(BackupIssue.AUTHENTICATION) { MemoryBackup.restore(corrupt, backup.recoveryCode) }
        }
        reject(BackupIssue.AUTHENTICATION) {
            MemoryBackup.restore(backup.encrypted.copyOf(backup.encrypted.size - 1), backup.recoveryCode)
        }
        reject(BackupIssue.AUTHENTICATION) { MemoryBackup.restore(backup.encrypted + 0.toByte(), backup.recoveryCode) }
        reject(BackupIssue.INVALID_FILE) { MemoryBackup.restore(backup.encrypted.copyOf(8), backup.recoveryCode) }
    }

    @Test
    fun resourceLimitsAndValidationFailBeforeRehearsal() {
        val empty = MemoryBackup.prepare(BackupSnapshot(100, emptyList()))
        assertEquals(emptyList<Memory>(), MemoryBackup.restore(empty.encrypted, empty.recoveryCode).records)
        reject(BackupIssue.LIMIT) { MemoryBackup.prepare(BackupSnapshot(10, List(MAX_BACKUP_RECORDS + 1) { record })) }
        reject(BackupIssue.LIMIT) { readBackupBytes(ByteArrayInputStream(ByteArray(MAX_BACKUP_BYTES + 1))) {} }
        reject(BackupIssue.INVALID_FILE) { MemoryBackup.prepare(BackupSnapshot(11, listOf(record, record))) }
        reject(BackupIssue.INVALID_FILE) {
            MemoryBackup.prepare(BackupSnapshot(12, listOf(record.copy(content = "\u6d4b".repeat(1366)))))
        }
        reject(BackupIssue.INVALID_FILE) { MemoryBackup.prepare(BackupSnapshot(13, listOf(record.copy(sourceKind = "model")))) }

        val turn = companion.turns.first()
        reject(BackupIssue.INVALID_FILE) {
            MemoryBackup.prepare(snapshot.copy(companion = companion.copy(revision = -1L)))
        }
        reject(BackupIssue.INVALID_FILE) {
            MemoryBackup.prepare(snapshot.copy(companion = companion.copy(turns = listOf(turn, turn))))
        }
        reject(BackupIssue.INVALID_FILE) {
            MemoryBackup.prepare(snapshot.copy(companion = companion.copy(turns = listOf(turn.copy(id = "not-a-uuid")))))
        }
        reject(BackupIssue.INVALID_FILE) {
            MemoryBackup.prepare(snapshot.copy(companion = companion.copy(turns = listOf(turn.copy(question = "  \n ")))))
        }
        reject(BackupIssue.INVALID_FILE) {
            MemoryBackup.prepare(snapshot.copy(companion = companion.copy(turns = listOf(turn.copy(answer = "   ")))))
        }
        reject(BackupIssue.INVALID_FILE) {
            MemoryBackup.prepare(snapshot.copy(companion = companion.copy(summary = "\u6d4b".repeat(1366))))
        }
        reject(BackupIssue.INVALID_FILE) {
            MemoryBackup.prepare(snapshot.copy(companion = companion.copy(turns = listOf(turn.copy(question = "a".repeat(MAX_COMPANION_QUESTION_BYTES + 1))))))
        }
        reject(BackupIssue.INVALID_FILE) {
            MemoryBackup.prepare(snapshot.copy(companion = companion.copy(turns = listOf(turn.copy(answer = "b".repeat(MAX_COMPANION_ANSWER_BYTES + 1))))))
        }
        reject(BackupIssue.LIMIT) {
            val tooMany = List(MAX_COMPANION_TURNS + 1) { turn.copy(id = UUID.randomUUID().toString()) }
            MemoryBackup.prepare(snapshot.copy(companion = companion.copy(turns = tooMany)))
        }

        val badFlagPayload = ByteArrayOutputStream().apply {
            DataOutputStream(this).use { out ->
                out.writeLong(100L)
                out.writeInt(0)
                out.writeByte(2)
            }
        }.toByteArray()
        val (badFlagArchive, badFlagKey) = encryptArchive(version = 2, plaintext = badFlagPayload)
        reject(BackupIssue.INVALID_FILE) { MemoryBackup.restore(badFlagArchive, badFlagKey) }

        val trailingPayload = ByteArrayOutputStream().apply {
            DataOutputStream(this).use { out ->
                out.writeLong(100L)
                out.writeInt(0)
                out.writeByte(0)
                out.writeByte(99)
            }
        }.toByteArray()
        val (trailingArchive, trailingKey) = encryptArchive(version = 2, plaintext = trailingPayload)
        reject(BackupIssue.INVALID_FILE) { MemoryBackup.restore(trailingArchive, trailingKey) }

        val badTurnCountPayload = ByteArrayOutputStream().apply {
            DataOutputStream(this).use { out ->
                out.writeLong(100L)
                out.writeInt(0)
                out.writeByte(1)
                out.writeLong(0L)
                out.writeInt(0)
                out.writeInt(MAX_COMPANION_TURNS + 1)
            }
        }.toByteArray()
        val (badCountArchive, badCountKey) = encryptArchive(version = 2, plaintext = badTurnCountPayload)
        reject(BackupIssue.INVALID_FILE) { MemoryBackup.restore(badCountArchive, badCountKey) }
    }

    @Test
    fun companionRecentCodecRoundTripsAndRejectsMalformedJson() {
        assertEquals(emptyList<CompanionTurn>(), parseCompanionTurns("[]"))
        assertEquals(emptyList<CompanionTurn>(), parseCompanionTurns("  [ \n\t ] "))
        assertEquals("[]", encodeCompanionTurns(emptyList()))

        val complex = listOf(
            CompanionTurn(
                UUID.randomUUID().toString(),
                "Question: \"quotes\", \\backslash/\b\u000C\n\r\t\u0001 and Unicode \u4e2d\u6587",
                "Answer: emoji 🔑 👨‍👩‍👧",
                at = 1_764_050_400_123L,
            ),
            CompanionTurn(UUID.randomUUID().toString(), "Second sentence", "Got it."),
        )
        val encoded = encodeCompanionTurns(complex)
        assertEquals(complex, parseCompanionTurns(encoded))

        val escapedAndReordered = """[{"answer":"\/\u7b54\u4e2d\uD83D\uDD11","at":42,"id":"1","question":"\u95ee"}]"""
        assertEquals(
            listOf(CompanionTurn("1", "\u95ee", "/\u7b54\u4e2d🔑", at = 42L)),
            parseCompanionTurns(escapedAndReordered),
        )

        val malformed = listOf(
            "",
            "{}",
            "[{}]",
            """[{"id":"1","question":"q"}]""",
            """[{"id":"1","question":"q","answer":"a","extra":"x"}]""",
            """[{"id":"1","id":"2","question":"q","answer":"a"}]""",
            """[{"id":1,"question":"q","answer":"a"}]""",
            """[{"id":"1","question":"q","answer":"a","at":-1}]""",
            """[{"id":"1","question":"q","answer":"a","at":"100"}]""",
            """[{"id":"1","question":"q","answer":"a","at":1.5}]""",
            """[{"id":"1","question":"q","answer":"a","at":01}]""",
            """[{"id":"1","question":"q","answer":"a","at":1,"at":2}]""",
            """[{"id":"1","question":"q","answer":"a","at":999999999999999999999}]""",
            """[{"id":"1","question":"q","answer":"a"},]""",
            """[] tail""",
            """[{"id":"1","question":"\x","answer":"a"}]""",
            "[{\"id\":\"1\",\"question\":\"\n\",\"answer\":\"a\"}]",
            """[{"id":"1","question":"\uD800","answer":"a"}]""",
            """[{"id":"1","question":"unterminated""",
        )
        for (input in malformed) {
            assertThrows("Expected failure for: $input", IllegalArgumentException::class.java) {
                parseCompanionTurns(input)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            encodeCompanionTurns(listOf(CompanionTurn("1", "q", "a", at = -1L)))
        }
    }

    private fun encryptArchive(version: Int, plaintext: ByteArray): Pair<ByteArray, String> {
        val random = SecureRandom()
        val key = ByteArray(32).also(random::nextBytes)
        val nonce = ByteArray(12).also(random::nextBytes)
        val header = "SAMBAK".toByteArray(Charsets.US_ASCII) + byteArrayOf(version.toByte()) + nonce
        val ciphertext = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(header)
            doFinal(plaintext)
        }
        return (header + ciphertext) to Base64.getUrlEncoder().withoutPadding().encodeToString(key)
    }

    private fun reject(issue: BackupIssue, action: () -> Unit) {
        assertEquals(issue, assertThrows(BackupFailure::class.java, action).issue)
    }
}
