package app.rianstudio.norvel.ui

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.test.platform.app.InstrumentationRegistry
import com.rianstudio.designsystem.theme.Product
import com.rianstudio.designsystem.theme.RianTheme
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import app.rianstudio.norvel.R
import app.rianstudio.norvel.chat.Conversation
import app.rianstudio.norvel.chat.DeepSeekChat
import app.rianstudio.norvel.storage.DeviceStore

class ChatProviderFeedbackTest {
    @Test fun failedAndCompletedTurnsShowOnlyTheirOwnProviderFacts() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck")
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val response = Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            when (calls.incrementAndGet()) {
                1 -> response.code(429).message("Limited").header("Retry-After", "7")
                    .body("private fixture diagnostic".toResponseBody()).build()
                2 -> {
                    val body = Buffer()
                    requireNotNull(chain.request().body).writeTo(body)
                    val messages = JSONObject(body.readUtf8()).getJSONArray("messages")
                    assertEquals(2, messages.length())
                    assertEquals("system", messages.getJSONObject(0).getString("role"))
                    assertEquals("Second fixture", messages.getJSONObject(1).getString("content"))
                    val stream = """data: {"choices":[{"delta":{"content":"Synthetic reply💡"},"finish_reason":null}]}

data: {"choices":[{"delta":{},"finish_reason":"stop"}],"usage":{"prompt_tokens":11,"completion_tokens":3,"total_tokens":14,"prompt_cache_hit_tokens":7,"prompt_cache_miss_tokens":4}}

data: [DONE]

"""
                    val bodyWithCarriageReturns = "\uFEFF" + stream.replace('\n', '\r')
                    response.code(200).message("OK")
                        .body(bodyWithCarriageReturns.toResponseBody("text/event-stream".toMediaType())).build()
                }
                3 -> {
                    val filtered = """data: {"choices":[{"delta":{"content":"temporary fragment"},"finish_reason":null}]}

data: {"choices":[{"delta":{"content":"filtered fixture"},"finish_reason":"content_filter"}]}

"""
                    response.code(200).message("OK")
                        .body(filtered.toResponseBody("text/event-stream".toMediaType())).build()
                }
                4 -> {
                    val interrupted = """data: {"choices":[{"delta":{},"finish_reason":"aborted"}]}""" + "\n\n"
                    response.code(200).message("OK")
                        .body(interrupted.toResponseBody("text/event-stream".toMediaType())).build()
                }
                else -> error("Unexpected extra model request")
            }
        }.build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val conversation = Conversation(scope, DeepSeekChat(client))
        val draft = TextFieldState("First fixture")
        val key = TextFieldState()
        val memoryStore = DeviceStore(context)
        val activity = runner.startActivitySync(Intent(context, ChatActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ChatActivity
        val ui = ForegroundControls(runner.uiAutomation)
        try {
            runner.runOnMainSync {
                conversation.enable("fixture-key")
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        ChatScreen(conversation, key, draft, activity::finish, conversation::disable, false,
                            inputControls = {}, voiceBar = {}, replyControls = { _, _ -> }, store = memoryStore, saveMemory = { _, _ -> error("Unexpected save") })
                    }
                }
            }
            val send = context.getString(R.string.chat_send)
            ui.click(send)
            val hint = context.getString(R.string.chat_error_rate) + " " + context.getString(R.string.chat_retry_after, 7)
            ui.scrollTo(hint, true)
            assertEquals(1, calls.get())
            assertNull(ui.find(runner.uiAutomation.rootInActiveWindow, "private fixture diagnostic"))
            runner.runOnMainSync { draft.setTextAndPlaceCursorAtEnd("Second fixture") }
            ui.scrollTo(send, false)
            ui.click(send)
            ui.scrollTo("Synthetic reply💡", true)
            val usage = context.getString(R.string.chat_usage_cached, 11, 7, 3)
            val history = context.getString(R.string.chat_history_use, 0, 1)
            ui.scrollTo(history, true)
            ui.scrollTo(usage, true)
            assertEquals(2, calls.get())
            runner.runOnMainSync { draft.setTextAndPlaceCursorAtEnd("Third fixture") }
            ui.scrollTo(send, false)
            ui.click(send)
            val filtered = context.getString(R.string.chat_error_filtered)
            ui.scrollTo(filtered, true)
            val lastTurn = conversation.view.value.turns.last()
            assertEquals("", lastTurn.reply)
            assertNull(lastTurn.usage)
            assertEquals(3, calls.get())
            runner.runOnMainSync { draft.setTextAndPlaceCursorAtEnd("Fourth fixture") }
            ui.scrollTo(send, false)
            ui.click(send)
            val interrupted = context.getString(R.string.chat_error_provider_interrupted)
            ui.scrollTo(interrupted, true)
            assertEquals(4, calls.get())
            val clear = context.getString(R.string.chat_clear)
            ui.scrollTo(clear, false)
            ui.click(clear)
            val keyLabel = context.getString(R.string.chat_key)
            ui.visible(keyLabel)
            runner.waitForIdleSync()
            val cleared = requireNotNull(runner.uiAutomation.rootInActiveWindow)
            requireNotNull(ui.find(cleared, keyLabel))
            assertTrue(conversation.view.value.turns.isEmpty())
            assertNull(ui.find(cleared, history))
            assertNull(ui.find(cleared, usage))
            assertNull(ui.find(cleared, hint))
            assertNull(ui.find(cleared, filtered))
            assertNull(ui.find(cleared, interrupted))
        } finally {
            scope.cancel()
            runner.runOnMainSync { activity.finish() }
        }
    }
}
