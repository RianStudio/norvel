package app.rianstudio.norvel.chat

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CompanionModelTest {
    private val messages = listOf(ModelMessage("user", "今晚走走？"))

    @Test fun publishFirstSentenceAndRequireCompletion() = runBlocking {
        val model = CompanionModel(
            "fixture",
            TextModel { _, _ ->
                flowOf(
                    ModelEvent.Text("我们"),
                    ModelEvent.Text("慢慢走。"),
                    ModelEvent.Text("天还亮着。"),
                    ModelEvent.Finish(usage = ModelUsage(12, 4, 2)),
                )
            },
            { 0 },
            providerLabel = "Google AI Studio（gemini-3.8-flash）",
        ) {}
        assertEquals("Google AI Studio（gemini-3.8-flash）", model.providerLabel)
        val frames = mutableListOf<String>()
        val reply = model.generate(messages, frames::add) {}
        assertEquals("我们慢慢走。天还亮着。", reply.text)
        assertEquals(ModelUsage(12, 4, 2), reply.usage)
        assertEquals(listOf("我们", "我们慢慢走。"), frames)
        model.close()
        assertThrows(FollowUpFailure::class.java) { runBlocking { model.generate(messages, null) {} } }
        Unit
    }

    @Test fun omittedUsageReturnsNullUsage() = runBlocking {
        val model = CompanionModel("fixture", TextModel { _, _ -> flowOf(ModelEvent.Text("好。"), ModelEvent.Finish()) }, { 0 }) {}
        assertNull(model.providerLabel)
        val reply = model.generate(messages, null) {}
        assertEquals("好。", reply.text)
        assertNull(reply.usage)
    }

    @Test fun incompleteReplyNeverReturnsACompleteAnswer() {
        val model = CompanionModel("fixture", TextModel { _, _ -> flowOf(ModelEvent.Text("第一句。"),
            ModelEvent.Finish(limited = true, usage = ModelUsage(9, 2))) }, { 0 }) {}
        val frames = mutableListOf<String>()
        assertThrows(FollowUpFailure::class.java) { runBlocking { model.generate(messages, frames::add) {} } }
        assertEquals(listOf("第一句。"), frames)
    }
}
