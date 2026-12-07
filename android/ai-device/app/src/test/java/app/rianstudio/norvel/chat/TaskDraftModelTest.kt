package app.rianstudio.norvel.chat

import com.google.gson.JsonParser
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import app.rianstudio.norvel.storage.DraftTask
import app.rianstudio.norvel.storage.SourceDetail
import app.rianstudio.norvel.storage.TaskDetail

class TaskDraftModelTest {
    private val source = SourceDetail("internal-note-id", 3, 3, "Quoted \"lamp\"\nNext line")
    private val task = DraftTask("internal-task-id", "Old instruction", 1, revisedInstruction = "Group by room")
    private val detail = TaskDetail(task, listOf(source))

    @Test fun sendsExactlyTheCurrentInstructionAndVersionedBodiesOnce() = runBlocking {
        var calls = 0
        val model = TextModel { _, messages ->
            calls++
            assertEquals(listOf("system", "user"), messages.map { it.role })
            assertEquals(TASK_DRAFT_PROMPT, messages.first().content)
            val user = JsonParser.parseString(messages.last().content).asJsonObject
            assertEquals(setOf("instruction", "notes"), user.keySet())
            assertEquals("Group by room", user["instruction"].asString)
            val item = user.getAsJsonArray("notes").single().asJsonObject
            assertEquals(setOf("content", "index"), item.keySet())
            assertEquals(1, item["index"].asInt)
            assertEquals(source.content, item["content"].asString)
            flowOf(ModelEvent.Text("Lamp "), ModelEvent.Text("[1]"), ModelEvent.Finish())
        }
        assertEquals("Lamp [1]", generateTaskDraft(model, "test", draftPreview(detail)) {}.content)
        assertEquals("Lamp. [1]", checkedDraft("Lamp. [1]", 1))
        assertEquals(1, calls)
    }

    @Test fun changedSourceOrCancelledTaskCannotBuildRequest() {
        for (invalid in listOf(detail.copy(sources = emptyList()), detail.copy(task = task.copy(cancelledAt = 2)),
            detail.copy(sources = listOf(source.copy(currentRevision = 4))), detail.copy(sources = listOf(source.copy(content = null))))) {
            assertThrows(IllegalArgumentException::class.java) { draftPreview(invalid) }
        }
    }

    @Test fun revokedBeforeSendMakesZeroCallsAndFailureAfterSendDropsResult() {
        var calls = 0
        val model = TextModel { _, _ -> calls++; flowOf(ModelEvent.Text("Lamp [1]"), ModelEvent.Finish()) }
        val request = draftPreview(detail)
        assertThrows(IllegalStateException::class.java) {
            runBlocking { generateTaskDraft(model, "test", request) { error("revoked") } }
        }
        assertEquals(0, calls)
        var checks = 0
        assertThrows(IllegalStateException::class.java) {
            runBlocking { generateTaskDraft(model, "test", request) { check(++checks == 1) } }
        }
        assertEquals(1, calls)
    }

    @Test fun periodicRevocationCancelsAnOpenStream() {
        var checks = 0
        var closed = false
        val waiting = TextModel { _, _ -> flow {
            try { emit(ModelEvent.Text("Incomplete")); awaitCancellation() } finally { closed = true }
        } }
        assertThrows(IllegalStateException::class.java) {
            runBlocking { generateTaskDraft(waiting, "fixture", draftPreview(detail)) { check(++checks == 1) } }
        }
        assertTrue(closed)
    }

    @Test fun missingInvalidOrTruncatedCitationsCannotBecomeDrafts() {
        for (events in listOf(listOf(ModelEvent.Text("Missing citation"), ModelEvent.Finish()),
            listOf(ModelEvent.Text("Lamp [2]"), ModelEvent.Finish()), listOf(ModelEvent.Text("Lamp [1]."), ModelEvent.Finish()),
            listOf(ModelEvent.Text("Lamp [1]")), listOf(ModelEvent.Text("Lamp [1]"), ModelEvent.Finish(true)))) {
            assertThrows(ChatFailure::class.java) {
                runBlocking { generateTaskDraft(TextModel { _, _ -> flow { events.forEach { emit(it) } } },
                    "test", draftPreview(detail)) {} }
            }
        }
        assertThrows(CancellationException::class.java) {
            runBlocking { generateTaskDraft(TextModel { _, _ -> flow { throw CancellationException() } },
                "test", draftPreview(detail)) {} }
        }
    }
}
