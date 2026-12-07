package app.rianstudio.norvel.chat

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.rianstudio.norvel.storage.Memory

class ConversationTest {
    @Test
    fun approvedMemoryOnlyEntersOneRequestAndAnOversizedSelectionSendsNothing() = runBlocking {
        val note = Memory("private-id", "核对交期-47", "device", "private-source", 0L, 0L, 2)
        val requests = mutableListOf<List<ModelMessage>>()
        val session = Conversation(this, TextModel { _, messages ->
            requests.add(messages)
            flow {
                emit(ModelEvent.Text("答复回显：核对交期-47"))
                emit(ModelEvent.Finish())
            }
        })
        assertTrue(session.enable("fixture-key"))
        val oversize = List(4) { note.copy(memoryId = "id-$it", content = "汉".repeat(1200)) }
        assertFalse(session.send("本轮问题", oversize))
        assertTrue(requests.isEmpty())
        assertTrue(session.send("本轮问题", listOf(note)))
        withTimeout(2000) { session.view.first { !it.generating } }
        val payload = requests.single()
        assertEquals(listOf("system", "user", "user"), payload.map { it.role })
        assertEquals("本轮参考资料 1：\n核对交期-47", payload[1].content)
        assertEquals("本轮问题", payload.last().content)
        assertTrue(payload.none { it.content.contains("private-") })
        assertEquals(2, session.view.value.turns.single().referencedMemories.single().revision)
        assertTrue(session.send("下一轮问题"))
        withTimeout(2000) { session.view.first { !it.generating } }
        assertEquals(listOf("下一轮问题"), requests.last().drop(1).map { it.content })
        assertEquals(HistoryUse(0, 1), session.view.value.turns.last().historyUse)
    }

    @Test
    fun activationSendsNothingAndNextTurnUsesStablePersonaAndCompletedContext() = runBlocking {
        val requests = mutableListOf<List<ModelMessage>>()
        val model = TextModel { key, messages ->
            assertEquals("fixture-key", key)
            requests.add(messages)
            flow {
                emit(ModelEvent.Text("fixture answer"))
                emit(ModelEvent.Finish())
            }
        }
        val session = Conversation(this, model)
        assertFalse(session.send("disabled"))
        assertFalse(session.enable("invalid key"))
        assertTrue(session.enable("fixture-key"))
        assertTrue(requests.isEmpty())
        assertFalse(session.send("测".repeat(683)))
        assertTrue(session.send("first question"))
        val firstId = session.view.value.turns.last().id
        assertFalse(session.send("overlap"))
        withTimeout(2_000) { session.view.first { !it.generating } }
        assertEquals(firstId, session.view.value.turns.last().id)
        assertFalse(session.view.value.turns.last().savedAsMemory)
        session.markSavedAsMemory(firstId)
        assertTrue(session.view.value.turns.last().savedAsMemory)
        assertTrue(session.send("second question"))
        withTimeout(2_000) { session.view.first { !it.generating } }

        assertNull(session.view.value.turns.last().historyUse)
        val first = requests.first()
        val second = requests.last()
        assertEquals(listOf("system", "user"), first.map { it.role })
        assertTrue(first[0].content.contains("Norvel"))
        assertEquals(first[0].content, second[0].content)
        assertEquals(listOf("system", "user", "assistant", "user"), second.map { it.role })
        assertEquals(listOf("first question", "fixture answer", "second question"), second.drop(1).map { it.content })
        session.disable()
        assertFalse(session.view.value.enabled)
        assertTrue(session.view.value.turns.isEmpty())
        assertFalse(session.send("disabled again"))
    }

    @Test
    fun cancelledOrTruncatedRepliesAreVisibleButAreNeverSentInLaterContext() = runBlocking {
        val requests = mutableListOf<List<ModelMessage>>()
        val session = Conversation(this, TextModel { _, messages ->
            requests.add(messages)
            flow {
                emit(ModelEvent.Text("partial fixture"))
                if (requests.size == 1) awaitCancellation()
                emit(ModelEvent.Finish(limited = true))
            }
        })
        assertTrue(session.enable("fixture-key"))
        assertTrue(session.send("will be stopped"))
        withTimeout(2_000) { session.view.first { it.turns.lastOrNull()?.reply?.isNotEmpty() == true } }
        session.stop()
        assertEquals(TurnStatus.STOPPED, session.view.value.turns.last().status)
        assertNull(session.view.value.turns.last().usage)
        assertEquals("partial fixture", session.view.value.turns.last().reply)

        assertTrue(session.send("will be truncated"))
        withTimeout(2_000) { session.view.first { !it.generating } }
        assertEquals(TurnStatus.LIMITED, session.view.value.turns.last().status)
        assertEquals(listOf("system", "user"), requests.last().map { it.role })
        assertEquals(HistoryUse(0, 1), session.view.value.turns.last().historyUse)
        assertTrue(session.send("after both"))
        withTimeout(2_000) { session.view.first { !it.generating } }
        assertEquals(listOf("system", "user"), requests.last().map { it.role })
        assertEquals(HistoryUse(0, 2), session.view.value.turns.last().historyUse)
    }

    @Test
    fun historyRetainsAtMostFourCompletedTurnsAndRejectsImplicitCompletion() = runBlocking {
        val requests = mutableListOf<List<ModelMessage>>()
        val session = Conversation(this, TextModel { _, messages ->
            requests.add(messages)
            flow {
                emit(ModelEvent.Text("fixture"))
                if (requests.size != 7) emit(ModelEvent.Finish())
            }
        })
        assertTrue(session.enable("fixture-key"))
        repeat(7) { index ->
            assertTrue(session.send("question $index"))
            withTimeout(2_000) { session.view.first { !it.generating } }
        }
        val turn = session.view.value.turns.last()
        assertEquals(TurnStatus.FAILED, turn.status)
        assertEquals(ChatIssue.INVALID_RESPONSE, turn.issue)
        assertEquals("fixture", turn.reply)
        assertEquals(HistoryUse(4, 2), turn.historyUse)
        assertEquals(listOf("question 2", "question 3", "question 4", "question 5", "question 6"),
            requests.last().filter { it.role == "user" }.map { it.content })
        session.disable()
        assertNull(session.view.value.turns.lastOrNull())
    }

    @Test
    fun historyUseMatchesTheByteBudgetAndOnlyCountsRetainedTurns() = runBlocking {
        val requests = mutableListOf<List<ModelMessage>>()
        val answer = "汉".repeat(2048)
        val session = Conversation(this, TextModel { _, messages ->
            requests.add(messages)
            flow {
                emit(ModelEvent.Text(answer))
                emit(ModelEvent.Finish())
            }
        })
        assertTrue(session.enable("fixture-key"))
        repeat(10) { index ->
            assertTrue(session.send("问题 $index"))
            withTimeout(2_000) { session.view.first { !it.generating } }
            val contents = requests.last().drop(1).map { it.content }
            val expected = if (index == 0) listOf("问题 0") else listOf("问题 ${index - 1}", answer, "问题 $index")
            assertEquals(expected, contents)
            val omitted = index.coerceAtMost(8) - 1
            val history = if (omitted > 0) HistoryUse(1, omitted) else null
            assertEquals(history, session.view.value.turns.last().historyUse)
        }
        session.disable()
        assertTrue(session.enable("fixture-key"))
        assertTrue(session.send("新会话"))
        withTimeout(2_000) { session.view.first { !it.generating } }
        assertEquals(listOf("新会话"), requests.last().drop(1).map { it.content })
        assertNull(session.view.value.turns.single().historyUse)
    }
}
