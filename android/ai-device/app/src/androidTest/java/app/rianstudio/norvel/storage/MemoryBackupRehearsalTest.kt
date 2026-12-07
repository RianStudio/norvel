package app.rianstudio.norvel.storage

import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.JsonParser
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.rianstudio.norvel.chat.CompanionDialogue
import app.rianstudio.norvel.chat.CompanionModel
import app.rianstudio.norvel.chat.ModelEvent
import app.rianstudio.norvel.chat.TextModel
import app.rianstudio.norvel.companion.exchanges

class MemoryBackupRehearsalTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixture = File(context.noBackupFilesDir, "p1-04-fixture-" + UUID.randomUUID())
    private val source = File(fixture, "source")
    private val target = File(fixture, "target")
    private val sourcePrefix = fixture.name + ".source"
    private val targetPrefix = fixture.name + ".target"

    @After
    fun clean() {
        for (prefix in listOf(sourcePrefix, targetPrefix)) {
            val keys = DeviceKeys(prefix)
            keys.keystore.deleteEntry(keys.identityAlias)
            keys.keystore.deleteEntry(keys.wrappingAlias)
        }
        if (fixture.exists()) assertTrue(fixture.deleteRecursively())
    }

    @Test
    fun restoresIntoIsolationWithoutTheOriginalKeyOrAnInitializedDevice() = runBlocking {
        val original = DeviceStore(context, source, sourcePrefix)
        val identity = original.initialize().identity
        val saved = checkNotNull(original.save("Synthetic record ABC").latest)
        val client = UUID.randomUUID()
        val ticket = original.prepareMutation(client, MutationKind.CREATE) {}
        val browser = original.mutateMemory(client, UUID.fromString(ticket.requestId), MemoryMutation.Create("Browser sample")) {}

        val ownerOrigin = "https://example.invalid/"
        val ownerRegistration = UUID.randomUUID().toString()
        val owner = AccountTaskOwner(ownerOrigin, ownerRegistration)
        val summaryText = "Moved\\reply to Monday, \"Friday\" cancelled."
        val model = CompanionModel("fixture", TextModel { _, messages ->
            flow {
                if (messages.last().content == "Update this Shared Memory summary.") {
                    assertTrue(messages.any { it.content == "Friday\n\"Reply\"" })
                    assertTrue(messages.any { it.content == "Move to\\Monday" })
                    emit(ModelEvent.Text(summaryText))
                } else {
                    emit(ModelEvent.Text("Received: ${messages.last().content}"))
                }
                emit(ModelEvent.Finish())
            }
        }) {}
        fun companion() = CompanionDialogue(original, owner, model) {}

        var dialogue = companion().read()
        for (question in listOf("Friday\n\"Reply\"", "Move to\\Monday", "Noodles for lunch", "A bit tired", "Evening walk", "Bring water bottle", "Which day to reply?")) {
            dialogue = companion().send(UUID.randomUUID(), dialogue.revision, question, null)
        }
        assertEquals(2, dialogue.recent.size)

        val snapshot = original.snapshotForBackup()
        val companionBackup = snapshot.companion
        assertNotNull(companionBackup)
        assertEquals(dialogue.revision, companionBackup!!.revision)
        assertEquals(summaryText, companionBackup.summary)
        assertEquals(2, companionBackup.turns.size)
        assertEquals("Bring water bottle", companionBackup.turns[0].question)
        assertEquals("Which day to reply?", companionBackup.turns[1].question)

        val archive = MemoryBackup.prepare(snapshot)
        val ciphertextText = archive.encrypted.decodeToString()
        for (marker in listOf("Synthetic record ABC", "Browser sample", "Moved\\reply", "Which day to reply", ownerOrigin, ownerRegistration, archive.recoveryCode)) {
            assertFalse(ciphertextText.contains(marker))
        }

        val replacement = original.correctMemory(saved.memoryId, saved.revision, "Updated synthetic text")
        val turn8 = companion().send(UUID.randomUUID(), dialogue.revision, "Turn 8 follow-up", null)

        val isolated = DeviceStore(context, target, targetPrefix)
        val decoded = MemoryBackup.restore(archive.encrypted, archive.recoveryCode)
        assertEquals(snapshot.records, decoded.records)
        assertEquals(companionBackup, decoded.companion)
        assertTrue(decoded.records.any { it.memoryId == browser.memoryId && it.sourceId == client.toString() })

        val gsonParsed = JsonParser.parseString(encodeCompanionTurns(decoded.companion!!.turns)).asJsonArray.exchanges()
        assertEquals(dialogue.recent, gsonParsed)

        val expectedReport = BackupReport(
            createdAt = snapshot.createdAt,
            recordCount = 2,
            hasCompanion = true,
            companionRevision = companionBackup.revision,
            companionRecentCount = 2,
        )
        assertEquals(expectedReport, isolated.rehearseBackup(decoded))
        assertEquals(identity, original.read()?.identity)
        assertEquals(replacement, original.getMemory(UUID.fromString(saved.memoryId)) {})
        assertEquals(turn8.revision, original.readCompanion(owner) {}.revision)

        val originalKeys = DeviceKeys(sourcePrefix)
        originalKeys.keystore.deleteEntry(originalKeys.wrappingAlias)
        assertEquals(expectedReport, isolated.rehearseBackup(
            MemoryBackup.restore(archive.encrypted, archive.recoveryCode),
        ))
        assertNull(isolated.read())
        assertFalse(target.exists())
        assertFalse(DeviceKeys(targetPrefix).hasAnyKey())
    }

    @Test
    fun rehearsesBackupWithoutCompanionIntoIsolation() = runBlocking {
        val original = DeviceStore(context, source, sourcePrefix)
        original.initialize()
        original.save("Only one legacy note")

        val snapshot = original.snapshotForBackup()
        assertNull(snapshot.companion)
        val archive = MemoryBackup.prepare(snapshot)
        val decoded = MemoryBackup.restore(archive.encrypted, archive.recoveryCode)
        assertNull(decoded.companion)

        val isolated = DeviceStore(context, target, targetPrefix)
        assertEquals(
            BackupReport(snapshot.createdAt, 1, hasCompanion = false, companionRevision = null, companionRecentCount = 0),
            isolated.rehearseBackup(decoded),
        )
        assertNull(isolated.read())
        assertFalse(target.exists())
        assertFalse(DeviceKeys(targetPrefix).hasAnyKey())
    }
}
