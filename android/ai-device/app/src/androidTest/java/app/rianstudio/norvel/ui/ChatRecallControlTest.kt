package app.rianstudio.norvel.ui

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.test.platform.app.InstrumentationRegistry
import com.rianstudio.designsystem.theme.Product
import com.rianstudio.designsystem.theme.RianTheme
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import app.rianstudio.norvel.chat.Conversation
import app.rianstudio.norvel.chat.DeepSeekChat
import app.rianstudio.norvel.storage.DEVICE_KEY_PREFIX
import app.rianstudio.norvel.storage.DeviceKeys
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.storage.MemoryMutation
import app.rianstudio.norvel.storage.MemoryReviewTicket
import app.rianstudio.norvel.storage.MutationKind

class ChatRecallControlTest {
    @Test fun previewRevocationAndNextRequestRespectSelectedVersion() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        assumeTrue(context.packageName == "app.rianstudio.norvel.dayrecallcheck")
        val store = DeviceStore(context)
        val first = runBlocking {
            store.initialize()
            store.confirmMemory(MemoryReviewTicket(), "South-facing unit is noisy by street, tag Bamboo12")
        }
        val other = runBlocking { store.confirmMemory(MemoryReviewTicket(), "South-facing backup, tag Birch23") }
        val unrelated = runBlocking { store.confirmMemory(MemoryReviewTicket(), "Swim class, tag Maple34") }
        val updatedText = "South-facing unit installed soundproof windows, tag Wisteria56"
        val requests = CopyOnWriteArrayList<String>()
        val delayed = CountDownLatch(1)
        val release = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val buffer = Buffer()
            requireNotNull(chain.request().body).writeTo(buffer)
            requests.add(buffer.readUtf8())
            if (requests.size == 3) {
                delayed.countDown()
                check(release.await(30, TimeUnit.SECONDS))
                if (chain.call().isCanceled()) cancelled.countDown()
            }
            val stream = """data: {"choices":[{"delta":{"content":"Synthetic echo Wisteria56"},"finish_reason":"stop"}]}""" + "\n\n"
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(stream.toResponseBody("text/event-stream".toMediaType())).build()
        }.build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val conversation = Conversation(scope, DeepSeekChat(client))
        val draft = TextFieldState("Orchid9988")
        val key = TextFieldState()
        val activity = runner.startActivitySync(Intent(context, ChatActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ChatActivity
        val ui = ForegroundControls(runner.uiAutomation)
        val send = "Send to DeepSeek"
        try {
            runner.runOnMainSync {
                conversation.enable("fixture-key")
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        ChatScreen(conversation, key, draft, activity::finish, conversation::disable, false,
                            inputControls = {}, voiceBar = {}, replyControls = { _, _ -> }, store = store,
                            saveMemory = { _, _ -> error("Unexpected write") })
                    }
                }
            }
            ui.click("Recall Local Memories")
            ui.visible("No matching memories found. Try a single keyword or clear search to view recent notes.")
            ui.click("Back")
            assertEquals(0, requests.size)
            runner.runOnMainSync { draft.setTextAndPlaceCursorAtEnd("South-facing") }
            ui.click("0 Cited · Review & Select")
            ui.visible(first.content)
            ui.visible(other.content)
            ui.click(other.content)
            ui.click(other.content)
            ui.click(first.content)
            ui.click("Use Selected")
            runBlocking { store.correctMemory(first.memoryId, first.revision, updatedText) }
            ui.visible("Re-verify Cited Notes")
            fun assertSendDisabled() {
                var button = ui.visible(send)
                while (!button.isClickable && button.parent != null) button = button.parent
                assertFalse(button.isEnabled)
            }
            assertSendDisabled()
            ui.click("Re-verify Cited Notes")
            ui.click(updatedText)
            ui.click("Use Selected")
            runner.runOnMainSync { draft.setTextAndPlaceCursorAtEnd("How is the south-facing unit") }
            ui.visible("Re-verify Cited Notes")
            assertSendDisabled()
            ui.click("Re-verify Cited Notes")
            ui.click(updatedText)
            ui.click("Use Selected")
            assertEquals(0, requests.size)
            ui.click(send)
            ui.scrollTo("Synthetic echo Wisteria56", true)
            val body = requests.single()
            val messages = JSONObject(body).getJSONArray("messages")
            assertEquals(3, messages.length())
            assertEquals("Reference note 1:\n$updatedText", messages.getJSONObject(1).getString("content"))
            assertEquals("How is the south-facing unit", messages.getJSONObject(2).getString("content"))
            for (excluded in listOf(first.content, other.content, unrelated.content, first.memoryId, first.sourceId)) {
                assertFalse(body.contains(excluded))
            }
            val receipt = "View Cited (1)"
            ui.scrollTo(receipt, true)
            ui.click(receipt)
            ui.visible("Source 1 · v2 · Saved on device\n$updatedText")
            runBlocking { store.correctMemory(first.memoryId, 2, "South-facing updated version") }
            ui.visible("Source 1 · v2 · Source updated")
            ui.click("Back")
            runner.runOnMainSync { draft.setTextAndPlaceCursorAtEnd("South-facing") }
            val picker = "0 Cited · Review & Select"
            ui.scrollTo(picker, false)
            ui.click(picker)
            ui.click(other.content)
            ui.click("Use Selected")
            runBlocking {
                val clientId = UUID.randomUUID()
                val ticket = store.prepareMutation(clientId, MutationKind.DELETE) {}
                store.mutateMemory(clientId, UUID.fromString(ticket.requestId),
                    MemoryMutation.Delete(UUID.fromString(other.memoryId))) {}
            }
            ui.visible("Re-verify Cited Notes")
            assertSendDisabled()
            ui.click("Turn Off Recall")
            ui.click(send)
            ui.scrollTo("Included 0 recent turn(s), skipped 1.", true)
            assertEquals(2, requests.size)
            val next = JSONObject(requests.last()).getJSONArray("messages")
            assertEquals(2, next.length())
            assertEquals("South-facing", next.getJSONObject(1).getString("content"))
            assertFalse(next.toString().contains("Wisteria56"))

            runner.runOnMainSync { draft.setTextAndPlaceCursorAtEnd("Swim class") }
            ui.scrollTo("Recall Local Memories", false)
            ui.click("Recall Local Memories")
            ui.click(unrelated.content)
            ui.click("Use Selected")
            ui.click(send)
            check(delayed.await(10, TimeUnit.SECONDS))
            ui.click("Turn Off Recall")
            ui.scrollTo("Generation stopped", true)
            release.countDown()
            check(cancelled.await(10, TimeUnit.SECONDS))

            runner.runOnMainSync { draft.setTextAndPlaceCursorAtEnd("Swim class") }
            ui.scrollTo("Recall Local Memories", false)
            ui.click("Recall Local Memories")
            ui.click(unrelated.content)
            ui.click("Use Selected")
            val keys = DeviceKeys(DEVICE_KEY_PREFIX)
            keys.keystore.deleteEntry(keys.wrappingAlias)
            ui.click(send)
            ui.visible("Unable to verify selected version; message not sent. Unlock or reselect.")
            assertEquals(3, requests.size)
        } finally {
            release.countDown()
            scope.cancel()
            runner.runOnMainSync { activity.finish() }
        }
    }
}
