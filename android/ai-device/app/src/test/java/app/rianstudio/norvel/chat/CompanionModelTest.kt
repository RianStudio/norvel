package app.rianstudio.norvel.chat

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CompanionModelTest {
    private val messages = listOf(ModelMessage("user", "Walk tonight?"))

    @Test fun publishFirstSentenceAndRequireCompletion() = runBlocking {
        val model = CompanionModel(
            "fixture",
            TextModel { _, _ ->
                flowOf(
                    ModelEvent.Text("Let's "),
                    ModelEvent.Text("walk slowly. "),
                    ModelEvent.Text("Still bright."),
                    ModelEvent.Finish(usage = ModelUsage(12, 4, 2)),
                )
            },
            { 0 },
            providerLabel = "Google AI Studio (gemini-3.8-flash)",
        ) {}
        assertEquals("Google AI Studio (gemini-3.8-flash)", model.providerLabel)
        val frames = mutableListOf<String>()
        val reply = model.generate(messages, frames::add) {}
        assertEquals("Let's walk slowly. Still bright.", reply.text)
        assertEquals(ModelUsage(12, 4, 2), reply.usage)
        assertEquals(listOf("Let's ", "Let's walk slowly. "), frames)
        model.close()
        assertThrows(FollowUpFailure::class.java) { runBlocking { model.generate(messages, null) {} } }
        Unit
    }

    @Test fun omittedUsageReturnsNullUsage() = runBlocking {
        val model = CompanionModel("fixture", TextModel { _, _ -> flowOf(ModelEvent.Text("Sure."), ModelEvent.Finish()) }, { 0 }) {}
        assertNull(model.providerLabel)
        val reply = model.generate(messages, null) {}
        assertEquals("Sure.", reply.text)
        assertNull(reply.usage)
    }

    @Test fun incompleteReplyNeverReturnsACompleteAnswer() {
        val model = CompanionModel("fixture", TextModel { _, _ -> flowOf(ModelEvent.Text("First sentence."),
            ModelEvent.Finish(limited = true, usage = ModelUsage(9, 2))) }, { 0 }) {}
        val frames = mutableListOf<String>()
        assertThrows(FollowUpFailure::class.java) { runBlocking { model.generate(messages, frames::add) {} } }
        assertEquals(listOf("First sentence."), frames)
    }
}
