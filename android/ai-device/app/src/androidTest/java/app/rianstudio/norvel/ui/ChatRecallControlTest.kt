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
            store.confirmMemory(MemoryReviewTicket(), "南向那套临街太吵，标记青竹12")
        }
        val other = runBlocking { store.confirmMemory(MemoryReviewTicket(), "南向备选，标记白桦23") }
        val unrelated = runBlocking { store.confirmMemory(MemoryReviewTicket(), "游泳课，标记红枫34") }
        val updatedText = "南向那套已换隔音窗，标记紫藤56"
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
            val stream = """data: {"choices":[{"delta":{"content":"合成回显紫藤56"},"finish_reason":"stop"}]}""" + "\n\n"
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(stream.toResponseBody("text/event-stream".toMediaType())).build()
        }.build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val conversation = Conversation(scope, DeepSeekChat(client))
        val draft = TextFieldState("幽兰9988")
        val key = TextFieldState()
        val activity = runner.startActivitySync(Intent(context, ChatActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ChatActivity
        val ui = ForegroundControls(runner.uiAutomation)
        val send = "发送给 DeepSeek"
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
            ui.click("回想本机记忆")
            ui.visible("没有找到相关记忆。可改单个关键词，清空搜索可查看最近记忆。")
            ui.click("返回")
            assertEquals(0, requests.size)
            runner.runOnMainSync { draft.setTextAndPlaceCursorAtEnd("南向") }
            ui.click("本轮引用 0 条 · 查看与选择")
            ui.visible(first.content)
            ui.visible(other.content)
            ui.click(other.content)
            ui.click(other.content)
            ui.click(first.content)
            ui.click("使用所选记忆")
            runBlocking { store.correctMemory(first.memoryId, first.revision, updatedText) }
            ui.visible("重新核对本轮引用")
            fun assertSendDisabled() {
                var button = ui.visible(send)
                while (!button.isClickable && button.parent != null) button = button.parent
                assertFalse(button.isEnabled)
            }
            assertSendDisabled()
            ui.click("重新核对本轮引用")
            ui.click(updatedText)
            ui.click("使用所选记忆")
            runner.runOnMainSync { draft.setTextAndPlaceCursorAtEnd("南向房怎么样") }
            ui.visible("重新核对本轮引用")
            assertSendDisabled()
            ui.click("重新核对本轮引用")
            ui.click(updatedText)
            ui.click("使用所选记忆")
            assertEquals(0, requests.size)
            ui.click(send)
            ui.scrollTo("合成回显紫藤56", true)
            val body = requests.single()
            val messages = JSONObject(body).getJSONArray("messages")
            assertEquals(3, messages.length())
            assertEquals("本轮参考资料 1：\n$updatedText", messages.getJSONObject(1).getString("content"))
            assertEquals("南向房怎么样", messages.getJSONObject(2).getString("content"))
            for (excluded in listOf(first.content, other.content, unrelated.content, first.memoryId, first.sourceId)) {
                assertFalse(body.contains(excluded))
            }
            val receipt = "查看本轮引用（1）"
            ui.scrollTo(receipt, true)
            ui.click(receipt)
            ui.visible("资料 1 · 版本 2 · 设备保存\n$updatedText")
            runBlocking { store.correctMemory(first.memoryId, 2, "南向更新版本") }
            ui.visible("资料 1 · 版本 2 · 来源已更正")
            ui.click("返回")
            runner.runOnMainSync { draft.setTextAndPlaceCursorAtEnd("南向") }
            val picker = "本轮引用 0 条 · 查看与选择"
            ui.scrollTo(picker, false)
            ui.click(picker)
            ui.click(other.content)
            ui.click("使用所选记忆")
            runBlocking {
                val clientId = UUID.randomUUID()
                val ticket = store.prepareMutation(clientId, MutationKind.DELETE) {}
                store.mutateMemory(clientId, UUID.fromString(ticket.requestId),
                    MemoryMutation.Delete(UUID.fromString(other.memoryId))) {}
            }
            ui.visible("重新核对本轮引用")
            assertSendDisabled()
            ui.click("关闭回想")
            ui.click(send)
            ui.scrollTo("发送时保留的对话中，已带入 0 轮，略过 1 轮。", true)
            assertEquals(2, requests.size)
            val next = JSONObject(requests.last()).getJSONArray("messages")
            assertEquals(2, next.length())
            assertEquals("南向", next.getJSONObject(1).getString("content"))
            assertFalse(next.toString().contains("紫藤56"))

            runner.runOnMainSync { draft.setTextAndPlaceCursorAtEnd("游泳课") }
            ui.scrollTo("回想本机记忆", false)
            ui.click("回想本机记忆")
            ui.click(unrelated.content)
            ui.click("使用所选记忆")
            ui.click(send)
            check(delayed.await(10, TimeUnit.SECONDS))
            ui.click("关闭回想")
            ui.scrollTo("已停止生成", true)
            release.countDown()
            check(cancelled.await(10, TimeUnit.SECONDS))

            runner.runOnMainSync { draft.setTextAndPlaceCursorAtEnd("游泳课") }
            ui.scrollTo("回想本机记忆", false)
            ui.click("回想本机记忆")
            ui.click(unrelated.content)
            ui.click("使用所选记忆")
            val keys = DeviceKeys(DEVICE_KEY_PREFIX)
            keys.keystore.deleteEntry(keys.wrappingAlias)
            ui.click(send)
            ui.visible("无法核对所选版本，本次未发送。请解锁或重新选择。")
            assertEquals(3, requests.size)
        } finally {
            release.countDown()
            scope.cancel()
            runner.runOnMainSync { activity.finish() }
        }
    }
}
