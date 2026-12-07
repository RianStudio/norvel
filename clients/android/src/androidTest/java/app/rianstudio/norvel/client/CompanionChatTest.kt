package app.rianstudio.norvel.client

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.test.platform.app.InstrumentationRegistry
import com.rianstudio.designsystem.theme.RianTheme
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.rianstudio.norvel.companion.CompanionChat
import app.rianstudio.norvel.companion.CompanionChatPane
import app.rianstudio.norvel.companion.CompanionNoteRef
import app.rianstudio.norvel.companion.CompanionReferenceCandidate
import app.rianstudio.norvel.companion.CompanionReferenceDetail
import app.rianstudio.norvel.companion.CompanionSpeaker
import app.rianstudio.norvel.companion.CompanionSpeechPhase
import app.rianstudio.norvel.companion.CompanionSpeechState
import app.rianstudio.norvel.companion.CreatedCompanionTask
import app.rianstudio.norvel.companion.Dialogue
import app.rianstudio.norvel.companion.DialogueChannel
import app.rianstudio.norvel.companion.DialogueFailure
import app.rianstudio.norvel.companion.DialogueUsage
import app.rianstudio.norvel.companion.Exchange
import app.rianstudio.norvel.companion.MAX_COMPANION_TASK_INSTRUCTION_BYTES
import app.rianstudio.norvel.companion.SavedCompanionNote

class CompanionChatTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val automation get() = runner.uiAutomation

    private fun node(match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        fun visit(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null || !n.isVisibleToUser) return null
            if (match(n)) return n
            for (i in 0 until n.childCount) visit(n.getChild(i))?.let { return it }
            return null
        }
        if (Build.VERSION.SDK_INT >= 33) automation.clearCache()
        return visit(automation.rootInActiveWindow)
    }

    private fun awaitNode(label: String, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        val end = SystemClock.elapsedRealtime() + 8000
        do {
            node(match)?.let { return it }
            SystemClock.sleep(80)
        } while (SystemClock.elapsedRealtime() < end)
        error("Missing $label")
    }

    private fun visible(label: String) = awaitNode(label) {
        it.text?.toString() == label || it.contentDescription?.toString() == label
    }

    private fun awaitGone(label: String, match: (AccessibilityNodeInfo) -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 4_000
        while (SystemClock.elapsedRealtime() < end) {
            if (node(match) == null) return
            SystemClock.sleep(80)
        }
        assertNull(node(match))
    }

    private fun clickable(label: String): AccessibilityNodeInfo =
        visible(label).let { n -> generateSequence(n) { it.parent }.first { it.isClickable } }

    private fun click(label: String) {
        val end = SystemClock.elapsedRealtime() + 8_000
        do {
            val target = node { n ->
                (n.text?.toString() == label || n.contentDescription?.toString() == label) &&
                    generateSequence(n) { it.parent }.firstOrNull { it.isClickable }?.isEnabled == true
            }?.let { n -> generateSequence(n) { it.parent }.firstOrNull { it.isClickable } }
            if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
            SystemClock.sleep(80)
        } while (SystemClock.elapsedRealtime() < end)
        error("Failed to click $label")
    }

    private fun scrollForward(): Boolean {
        fun advance(n: AccessibilityNodeInfo?): Boolean {
            if (n == null || !n.isVisibleToUser) return false
            if (n.isScrollable && n.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return true
            for (i in 0 until n.childCount) if (advance(n.getChild(i))) return true
            return false
        }
        return advance(automation.rootInActiveWindow)
    }

    private fun scrollVisible(label: String) {
        val end = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < end) {
            node { n -> n.text?.toString() == label || n.contentDescription?.toString() == label }?.let { return }
            scrollForward()
            SystemClock.sleep(150)
        }
        error("Missing $label after scrolling")
    }

    private fun scrollAndClick(label: String) {
        val end = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < end) {
            node { n ->
                (n.text?.toString() == label || n.contentDescription?.toString() == label) &&
                    generateSequence(n) { it.parent }.firstOrNull { it.isClickable }?.isEnabled == true
            }?.let { n ->
                val target = generateSequence(n) { it.parent }.first { it.isClickable }
                assertTrue(target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                return
            }
            scrollForward()
            SystemClock.sleep(150)
        }
        error("Missing clickable $label after scrolling")
    }

    private fun type(text: String) {
        val field = awaitNode("composer") { it.isEditable && it.isEnabled }
        assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }))
    }

    @Test
    fun sendingInAFullConversationShowsTheNewReply() {
        val activity = runner.startActivitySync(
            Intent(runner.targetContext, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val previous = (1..6).map {
            Exchange(UUID.randomUUID().toString(), "旧问题 $it", "段落内容。\n".repeat(12))
        }
        val host = object : DialogueChannel {
            override suspend fun read() = Dialogue(12, previous, true)
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                return Dialogue(14, previous.takeLast(1) + Exchange(id.toString(), question, "新回答在这里。"), true)
            }
            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused in test")
            override suspend fun compress(revision: Long) = error("Unused in test")
        }
        try {
            runner.runOnMainSync { activity.setContent { RianTheme { CompanionChat { host } } } }
            click("和 Norvel 聊天")
            type("现在聊什么？")
            click("发送")
            visible("新回答在这里。")
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun reopenSameConversationAndInterruptNextAnswer() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val finish = CompletableDeferred<Unit>()
        val fail = CompletableDeferred<Unit>()
        var state = Dialogue(0, emptyList(), true)
        val host = object : DialogueChannel {
            override suspend fun read() = state
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                assertEquals(state.revision, revision)
                progress("第一段。")
                if (question == "第二问") {
                    fail.await()
                    throw IOException()
                }
                finish.await()
                state = Dialogue(2, listOf(Exchange(id.toString(), question, "第一段。完整回答。")), true)
                return state
            }
            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused in test")
            override suspend fun compress(revision: Long) = error("Unused in test")
        }
        try {
            runner.runOnMainSync { activity.setContent { RianTheme { CompanionChat { host } } } }
            click("和 Norvel 聊天")
            type("第一问")
            click("发送")
            visible("第一段。")
            visible("正在回答…")
            finish.complete(Unit)
            awaitGone("正在回答…") { it.text?.toString() == "正在回答…" }
            visible("第一段。完整回答。")
            click("返回")
            click("和 Norvel 聊天")
            visible("第一问")
            type("第二问")
            click("发送")
            visible("第一段。")
            fail.complete(Unit)
            visible("回答中断")
            visible("第一段。完整回答。")
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun retryInterruptedTurnReusesOriginalIdAndFreshRevision() {
        val activity = runner.startActivitySync(
            Intent(runner.targetContext, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        var state = Dialogue(0, emptyList(), true)
        val attempts = mutableListOf<Pair<UUID, Long>>()
        val host = object : DialogueChannel {
            override suspend fun read() = state
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                attempts += id to revision
                if (attempts.size == 1) {
                    withContext(Dispatchers.IO) { progress("第一段。") }
                    delay(120)
                    state = state.copy(revision = 1L)
                    throw IOException("network dropped")
                }
                assertEquals(attempts[0].first, id)
                assertEquals(1L, revision)
                val reply = "重试后的完整回答。"
                state = Dialogue(revision + 1, listOf(Exchange(id.toString(), question, reply)), true)
                return state
            }
            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused in test")
            override suspend fun compress(revision: Long) = error("Unused in test")
        }
        try {
            runner.runOnMainSync { activity.setContent { RianTheme { CompanionChat { host } } } }
            click("和 Norvel 聊天")
            type("明天早上提醒我吗？")
            click("发送")
            visible("回答中断")
            visible("重试本轮")
            visible("放回输入框")
            click("重试本轮")
            awaitGone("回答中断") { it.text?.toString() == "回答中断" }
            visible("重试后的完整回答。")
            assertNull(node { it.text?.toString() == "重试本轮" })
            assertEquals(2, attempts.size)
            assertEquals(attempts[0].first, attempts[1].first)
            assertEquals(0L, attempts[0].second)
            assertEquals(1L, attempts[1].second)
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun retryReconcilesLateHostCommitWithoutDoubleGeneration() {
        val activity = runner.startActivitySync(
            Intent(runner.targetContext, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        var readCalls = 0
        var modelCalls = 0
        var committed = Dialogue(0, emptyList(), true)
        val attemptIds = mutableListOf<UUID>()
        val host = object : DialogueChannel {
            override suspend fun read(): Dialogue {
                readCalls++
                return if (readCalls <= 2) Dialogue(if (readCalls == 1) 0 else 1, emptyList(), true) else committed
            }

            override suspend fun verify() = Unit

            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                attemptIds += id
                if (attemptIds.size == 1) {
                    modelCalls++
                    committed = Dialogue(2, listOf(Exchange(id.toString(), question, "宿主晚到提交的回答。")), true)
                    throw IOException("reply lost")
                }
                assertEquals(attemptIds[0], id)
                assertEquals(1L, revision)
                return committed
            }

            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused in test")
            override suspend fun compress(revision: Long) = error("Unused in test")
        }
        try {
            runner.runOnMainSync { activity.setContent { RianTheme { CompanionChat { host } } } }
            click("和 Norvel 聊天")
            type("帮我记下周三开会")
            click("发送")
            visible("本轮未收到完整回答。已重新核对宿主会话。")
            visible("回答中断")
            click("重试本轮")
            awaitGone("回答中断") { it.text?.toString() == "回答中断" }
            visible("宿主晚到提交的回答。")
            assertEquals(1, modelCalls)
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun stopDuringGenerationAndRestoreDraftAndOverLimitNotice() {
        val activity = runner.startActivitySync(
            Intent(runner.targetContext, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val hold = CompletableDeferred<Unit>()
        var state = Dialogue(0, emptyList(), true)
        var stoppedFirst = false
        val host = object : DialogueChannel {
            override suspend fun read() = state
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                if (!stoppedFirst) {
                    stoppedFirst = true
                    state = state.copy(revision = 1L)
                    progress("正在思考")
                    hold.await()
                }
                val answer = "散步挺好，记得带水。"
                state = Dialogue(revision + 1, listOf(Exchange(id.toString(), question, answer)), true)
                return state
            }
            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused in test")
            override suspend fun compress(revision: Long) = error("Unused in test")
        }
        try {
            runner.runOnMainSync { activity.setContent { RianTheme { CompanionChat { host } } } }
            click("和 Norvel 聊天")
            visible("还没有近期对话。直接发消息，Norvel 会在这台宿主上接着聊。")
            type("测".repeat(683))
            visible("单条消息不能超过 2,048 字节。")
            assertFalse(clickable("发送").isEnabled)
            type("今晚去散步吗？")
            click("发送")
            visible("正在回答…")
            visible("停止")
            click("停止")
            visible("已停止接收。已送出的内容可能仍由云端处理，可重试本轮或放回输入框。")
            visible("回答中断")
            click("放回输入框")
            awaitNode("restored draft") {
                it.isEditable && it.text?.toString() == "今晚去散步吗？"
            }
            assertNull(node { it.text?.toString() == "回答中断" })
            click("发送")
            awaitGone("正在回答…") { it.text?.toString() == "正在回答…" }
            visible("散步挺好，记得带水。")
        } finally {
            hold.cancel()
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun viewAndCorrectCompanionSummaryWithConflictAndLengthCheck() {
        val activity = runner.startActivitySync(
            Intent(runner.targetContext, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val initialTurns = listOf(Exchange(UUID.randomUUID().toString(), "中午吃什么？", "番茄鸡蛋面。"))
        var state = Dialogue(14L, initialTurns, enabled = false, summary = "旧概述：周五回信。")
        val updateAttempts = mutableListOf<Pair<Long, String>>()
        val host = object : DialogueChannel {
            override suspend fun read() = state
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) =
                error("Unused in test")

            override suspend fun updateSummary(revision: Long, summary: String): Dialogue {
                updateAttempts += revision to summary
                if (updateAttempts.size == 1) {
                    state = state.copy(revision = 15L, summary = "后台压缩同步内容")
                    throw IOException("conflict")
                }
                assertEquals(15L, revision)
                assertEquals("新概述：已改为下周一回复青梧客户。", summary)
                state = state.copy(revision = 16L, summary = summary)
                return state
            }

            override suspend fun compress(revision: Long) = error("Unused in test")
        }
        try {
            runner.runOnMainSync { activity.setContent { RianTheme { CompanionChat { host } } } }
            click("和 Norvel 聊天")
            visible("在宿主账号页启用云端对话后即可发送。")
            click("共同经历")
            visible("旧概述：周五回信。")
            visible("在宿主账号页启用云端对话后，可将当前 1 轮近期对话压缩到共同经历。")
            assertFalse(clickable("压缩近期对话").isEnabled)
            click("编辑概述")
            type("测".repeat(1366))
            visible("概述不能超过 4,096 字节。")
            assertFalse(clickable("保存概述").isEnabled)
            type("新概述：已改为下周一回复青梧客户。")
            click("保存概述")
            visible("概述未保存，已同步宿主最新状态。请核对后重试。")
            click("保存概述")
            visible("概述已保存。")
            visible("新概述：已改为下周一回复青梧客户。")
            assertEquals(2, updateAttempts.size)
            assertEquals(14L, updateAttempts[0].first)
            assertEquals(15L, updateAttempts[1].first)
            click("返回对话")
            visible("番茄鸡蛋面。")
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun compressOnDemandFromSummaryPanelAndReconcileLostReply() {
        val activity = runner.startActivitySync(
            Intent(runner.targetContext, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val turns = listOf(
            Exchange(UUID.randomUUID().toString(), "周五回复青梧客户", "好的，先按周五记着。"),
            Exchange(UUID.randomUUID().toString(), "改到下周一再回", "明白，已改为下周一。"),
        )
        var state = Dialogue(4L, turns, enabled = true, summary = "早间待办。")
        var compressCalls = 0
        val host = object : DialogueChannel {
            override suspend fun read() = state
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) =
                error("Unused in test")

            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused in test")

            override suspend fun compress(revision: Long): Dialogue {
                compressCalls++
                assertEquals(4L, revision)
                state = Dialogue(6L, emptyList(), enabled = true, summary = "合并概述：已改至下周一回复青梧客户。")
                throw IOException("reply lost")
            }
        }
        try {
            runner.runOnMainSync { activity.setContent { RianTheme { CompanionChat { host } } } }
            click("和 Norvel 聊天")
            click("共同经历")
            visible("当前有 2 轮近期对话，可按需合并到共同经历概述（需要云端推理）。")
            click("压缩近期对话")
            visible("将近期对话压缩到共同经历？")
            click("取消")
            assertEquals(0, compressCalls)
            click("压缩近期对话")
            visible("将近期对话压缩到共同经历？")
            click("确认压缩")
            visible("宿主已完成压缩并同步最新概述。")
            visible("合并概述：已改至下周一回复青梧客户。")
            visible("当前没有待压缩的近期对话。")
            assertFalse(clickable("压缩近期对话").isEnabled)
            assertEquals(1, compressCalls)
            click("返回对话")
            visible("较早的对话已压缩保存在「共同经历」中。直接发消息，Norvel 会接着聊。")
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun structuredDialogueFailuresShowActionableReasonAndClearOnLock() {
        val activity = runner.startActivitySync(
            Intent(runner.targetContext, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val turns = listOf(Exchange(UUID.randomUUID().toString(), "晚饭吃什么？", "番茄鸡蛋面。"))
        val state = Dialogue(3L, turns, enabled = true, summary = "午间安排。")
        var sendAttempts = 0
        val host = object : DialogueChannel {
            override suspend fun read() = state
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                sendAttempts++
                if (sendAttempts == 1) throw DialogueFailure("MODEL_AUTHENTICATION")
                throw DialogueFailure("DEVICE_LOCKED")
            }

            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused in test")

            override suspend fun compress(revision: Long): Dialogue {
                throw DialogueFailure("CONVERSATION_BUSY")
            }
        }
        try {
            runner.runOnMainSync { activity.setContent { RianTheme { CompanionChat { host } } } }
            click("和 Norvel 聊天")
            visible("番茄鸡蛋面。")
            type("晚上去散步")
            click("发送")
            visible("宿主的云端模型 API Key 无效，请在宿主重新启用并输入有效密钥。")
            click("共同经历")
            click("压缩近期对话")
            click("确认压缩")
            visible("宿主正在处理这段对话，请稍后再试。")
            click("返回对话")
            visible("番茄鸡蛋面。")
            type("再试一句")
            click("发送")
            visible("宿主已锁屏。请先解锁宿主，再点刷新。")
            assertNull(node { it.text?.toString() == "番茄鸡蛋面。" })
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun providerLabelAndUsageDisplayAndClearOnRefreshFailureAndStop() {
        val activity = runner.startActivitySync(
            Intent(runner.targetContext, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val provider = "Google AI Studio（gemini-3.8-flash）"
        var state = Dialogue(0L, emptyList(), enabled = true, providerLabel = provider)
        var failNextSend = false
        val holdSend = CompletableDeferred<Unit>()
        var blockSend = false
        val host = object : DialogueChannel {
            override suspend fun read() = state
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                if (failNextSend) {
                    failNextSend = false
                    throw DialogueFailure("MODEL_TIMEOUT")
                }
                if (blockSend) {
                    blockSend = false
                    progress("一半回答")
                    holdSend.await()
                }
                state = Dialogue(
                    revision = revision + 2,
                    recent = state.recent + Exchange(id.toString(), question, "好的，已记下。"),
                    enabled = true,
                    summary = state.summary,
                    providerLabel = provider,
                    lastUsage = DialogueUsage(120, 28, 40),
                )
                return state
            }

            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused in test")

            override suspend fun compress(revision: Long): Dialogue {
                state = Dialogue(
                    revision = revision + 2,
                    recent = emptyList(),
                    enabled = true,
                    summary = "已压缩为周一回信。",
                    providerLabel = provider,
                    lastUsage = DialogueUsage(300, 55, null),
                )
                return state
            }
        }
        try {
            runner.runOnMainSync { activity.setContent { RianTheme { CompanionChat { host } } } }
            click("和 Norvel 聊天")
            visible("你好，我是 Norvel")
            assertNull(node { it.text?.toString()?.contains("当前云端模型：") == true })

            type("周五回青梧客户")
            click("发送")
            visible("好的，已记下。")
            assertNull(node { it.text?.toString()?.contains("本次模型用量") == true })

            click("刷新")
            visible("好的，已记下。")

            failNextSend = true
            type("触发超时失败")
            click("发送")
            visible("等待云端模型回复超时，可重试或稍后再试。")

            blockSend = true
            type("触发手动停止")
            click("发送")
            visible("停止")
            click("停止")
            visible("回答中断")
            click("放回输入框")

            click("共同经历")
            visible("当前云端模型：$provider")
            click("压缩近期对话")
            visible("将近期对话压缩到共同经历？")
            awaitNode("dialog with provider name") { it.text?.toString()?.contains(provider) == true }
            click("确认压缩")
            visible("近期对话已压缩到共同经历。")
            visible("本次模型用量 · 输入 300、输出 55 token")

            click("刷新")
            click("共同经历")
            awaitGone("本次模型用量") { it.text?.toString()?.contains("本次模型用量") == true }
        } finally {
            holdSend.cancel()
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun saveChatTurnAsNoteSupportsSourceSwitchLengthCheckIdempotentRetryAndLockClear() {
        val activity = runner.startActivitySync(
            Intent(runner.targetContext, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val turns = listOf(Exchange(UUID.randomUUID().toString(), "下周二上午蓝宝石物料到 4 号月台", "好的，已按周二上午 4 号月台记下。"))
        val state = Dialogue(2L, turns, enabled = true, summary = "早间待办。")
        var prepareCalls = 0
        val commitRequests = mutableListOf<Pair<String, String>>()
        val preparedId = "11111111-2222-4333-8444-555555555555"
        var commitMode = "io_fail_once"
        val host = object : DialogueChannel {
            override val supportsSaveNote = true
            override suspend fun read() = state
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) =
                error("Unused in test")

            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused in test")
            override suspend fun compress(revision: Long) = error("Unused in test")

            override suspend fun prepareSaveNote(): String {
                prepareCalls++
                return preparedId
            }

            override suspend fun commitSaveNote(requestId: String, content: String): SavedCompanionNote {
                commitRequests += requestId to content
                return when (commitMode) {
                    "io_fail_once" -> {
                        commitMode = "ok"
                        throw IOException("receipt lost")
                    }
                    "locked" -> throw DialogueFailure("DEVICE_LOCKED")
                    else -> SavedCompanionNote("abcdef12-3456-4789-8000-000000000000", 1)
                }
            }
        }
        try {
            runner.runOnMainSync { activity.setContent { RianTheme { CompanionChat { host } } } }
            click("和 Norvel 聊天")
            visible("下周二上午蓝宝石物料到 4 号月台")

            click("存为笔记")
            visible("保存这段内容为加密笔记？")
            awaitNode("pre-filled question note") { it.isEditable && it.text?.toString() == "下周二上午蓝宝石物料到 4 号月台" }

            click("Norvel 的回复")
            awaitNode("switched answer note") { it.isEditable && it.text?.toString() == "好的，已按周二上午 4 号月台记下。" }

            type("测".repeat(1366))
            visible("笔记不能超过 4,096 字节。")
            assertFalse(clickable("确认保存").isEnabled)

            click("我的原话")
            type("核对后笔记：周二上午 4 号月台收蓝宝石物料")
            click("确认保存")
            visible("保存未收到明确回执，请点重试保存以核对，避免重复写入。")
            click("重试保存")

            visible("已存为加密笔记（编号 abcdef12）。")
            assertEquals(1, prepareCalls)
            assertEquals(2, commitRequests.size)
            assertEquals(preparedId, commitRequests[0].first)
            assertEquals(preparedId, commitRequests[1].first)
            assertEquals("核对后笔记：周二上午 4 号月台收蓝宝石物料", commitRequests[0].second)
            assertEquals(commitRequests[0].second, commitRequests[1].second)

            commitMode = "locked"
            click("存为笔记")
            visible("保存这段内容为加密笔记？")
            click("确认保存")
            visible("宿主已锁屏。请先解锁宿主，再点刷新。")
            assertNull(node { it.text?.toString() == "保存这段内容为加密笔记？" })
            assertNull(node { it.text?.toString() == "下周二上午蓝宝石物料到 4 号月台" })
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun readAloudControlsToggleSwitchAutoStopAndErrorState() {
        val activity = runner.startActivitySync(
            Intent(runner.targetContext, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val turn1 = Exchange("turn-1", "第一句原话", "1. 客厅筒灯价格12.50元。还有备用灯泡？")
        val turn2 = Exchange("turn-2", "第二句原话", "好的，周五前不再下单。")
        var turns = listOf(turn1, turn2)
        val speakCalls = mutableListOf<Pair<String, String>>()
        val stopNotices = mutableListOf<String>()
        var released = false
        var failNextSpeak = false
        val speaker = object : CompanionSpeaker {
            override var state by mutableStateOf(CompanionSpeechState())
                private set

            override fun speak(turnId: String, text: String) {
                speakCalls += turnId to text
                if (failNextSpeak) {
                    failNextSpeak = false
                    state = CompanionSpeechState(
                        notice = "本机未安装可用的离线中文语音包，无法离线朗读。",
                        isError = true,
                    )
                    return
                }
                state = CompanionSpeechState(
                    turnId = turnId,
                    phase = CompanionSpeechPhase.READING,
                    notice = "正在离线朗读…",
                    isError = false,
                )
            }

            override fun stop(notice: String) {
                stopNotices += notice
                state = CompanionSpeechState(notice = notice, isError = false)
            }

            override fun release() {
                released = true
                state = CompanionSpeechState()
            }
        }
        val host = object : DialogueChannel {
            override val supportsSaveNote = true
            override suspend fun read() = Dialogue(4L, turns, enabled = true, summary = "共同经历摘要。")
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                turns = turns + Exchange(id.toString(), question, "第三句回答。")
                return Dialogue(revision + 2, turns, enabled = true, summary = "共同经历摘要。")
            }
            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused in test")
            override suspend fun compress(revision: Long) = error("Unused in test")
        }
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme {
                        CompanionChat(speakerFactory = { _, _ -> speaker }) { host }
                    }
                }
            }
            click("和 Norvel 聊天")
            awaitNode("turn1 body") { it.text?.toString()?.contains("客厅筒灯价格12.50元。还有备用灯泡？") == true }
            visible(turn2.answer)

            // 1. Start reading and toggle stop via inline button.
            click("朗读")
            visible("正在离线朗读…")
            visible("停止朗读")
            visible("停止播报")
            assertEquals(1, speakCalls.size)
            val firstRead = speakCalls.single()
            click("停止朗读")
            visible("已停止朗读。")
            assertNull(node { it.text?.toString() == "停止朗读" })
            assertNull(node { it.text?.toString() == "停止播报" })

            // 2. Start reading first turn again, then switch directly to the other turn.
            click("朗读")
            visible("停止朗读")
            click("朗读")
            assertEquals(3, speakCalls.size)
            assertFalse(speakCalls.last().first == firstRead.first)
            val secondExpected = if (firstRead.first == turn1.id) turn2 else turn1
            assertEquals(secondExpected.id to secondExpected.answer, speakCalls.last())
            visible("正在离线朗读…")

            // 3. Stop via bottom composer button.
            click("停止播报")
            visible("已停止朗读。")
            assertFalse(speaker.state.active)

            // 4. Opening summary stops playback.
            click("朗读")
            visible("停止朗读")
            click("共同经历")
            visible("共同经历摘要。")
            assertFalse(speaker.state.active)
            click("返回对话")

            // 5. Opening save-note stops playback.
            click("朗读")
            visible("停止朗读")
            click("存为笔记")
            visible("保存这段内容为加密笔记？")
            assertFalse(speaker.state.active)
            click("取消")

            // 6. Refresh stops playback.
            click("朗读")
            visible("停止朗读")
            click("刷新")
            visible(turn2.answer)
            assertFalse(speaker.state.active)

            // 7. Sending a new message stops playback cleanly.
            click("朗读")
            visible("停止朗读")
            type("晚饭后去散步吗")
            click("发送")
            visible("第三句回答。")
            assertFalse(speaker.state.active)

            // 8. Missing offline Mandarin voice reports error cleanly and refresh clears notice.
            failNextSpeak = true
            click("朗读")
            visible("本机未安装可用的离线中文语音包，无法离线朗读。")
            assertFalse(speaker.state.active)
            click("刷新")
            awaitGone("speech error notice") { it.text?.toString() == "本机未安装可用的离线中文语音包，无法离线朗读。" }

            // 9. Closing chat dialog releases speaker.
            click("返回")
            awaitNode("reopened launcher button") { it.text?.toString() == "和 Norvel 聊天" }
            assertTrue(released)
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun markdownRenderingFormatsTextWithoutRawMarkersAndBlocksUntrustedLinks() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val mdTurn = Exchange(
            id = "md-1",
            question = "给我看看排期小结",
            answer = "## 进度小结\n\n- **重点结论** 已核对\n- 核对码 `code-token`\n- [恶意链接](https://example.invalid)",
        )
        val host = object : DialogueChannel {
            override suspend fun read() = Dialogue(
                revision = 2,
                recent = listOf(mdTurn),
                enabled = true,
                summary = "**摘要重点** 已保存",
            )
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) = error("Unused")
            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused")
            override suspend fun compress(revision: Long) = error("Unused")
        }
        try {
            runner.runOnMainSync { activity.setContent { RianTheme { CompanionChat { host } } } }
            click("和 Norvel 聊天")
            awaitNode("heading") { it.text?.toString()?.contains("进度小结") == true }
            awaitNode("bold item") { it.text?.toString()?.contains("重点结论 已核对") == true }
            awaitNode("code token") { it.text?.toString()?.contains("code-token") == true }
            val linkNode = awaitNode("link text") { it.text?.toString()?.contains("恶意链接") == true }
            assertNull(node { it.text?.toString()?.contains("**") == true })
            linkNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            SystemClock.sleep(300)
            // Untrusted link must stay inside the app via NoOpUriHandler.
            awaitNode("heading") { it.text?.toString()?.contains("进度小结") == true }

            click("共同经历")
            awaitNode("rendered summary") { it.text?.toString()?.contains("摘要重点 已保存") == true }
            assertNull(node { it.text?.toString()?.contains("**") == true })
            click("返回对话")
            awaitNode("heading") { it.text?.toString()?.contains("进度小结") == true }
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun switchingHostProviderPreservesHistoryAndShowsInheritanceNotice() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        var providerLabel = "DeepSeek（deepseek-flash）"
        val turn1 = Exchange("t-switch-1", "周末什么时候回信？", "原定周五，先为你记着。")
        var current = Dialogue(
            revision = 2L,
            recent = listOf(turn1),
            enabled = true,
            summary = "## 当前约定与未决事项\n下周一上午回复邮件。",
            providerLabel = providerLabel,
        )
        var reloadTrigger by mutableStateOf(0)
        val channel = object : DialogueChannel {
            override suspend fun read() = current.copy(providerLabel = providerLabel)
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                val updated = current.copy(
                    revision = revision + 2L,
                    recent = current.recent + Exchange(id.toString(), question, "新模型接着聊。"),
                    providerLabel = providerLabel,
                )
                current = updated
                return updated
            }
            override suspend fun updateSummary(revision: Long, summary: String) = current
            override suspend fun compress(revision: Long) = current
        }
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme {
                        CompanionChatPane(
                            connect = { channel },
                            reloadSignal = reloadTrigger,
                        )
                    }
                }
            }
            visible("原定周五，先为你记着。")
            click("共同经历")
            scrollVisible("当前云端模型：DeepSeek（deepseek-flash）")
            scrollAndClick("返回对话")

            providerLabel = "Google AI Studio（gemini-3.8-flash）"
            runner.runOnMainSync { reloadTrigger++ }

            visible("已切换至 Google AI Studio（gemini-3.8-flash），继续同一段对话并继承全部记忆。")
            visible("原定周五，先为你记着。")
            click("共同经历")
            scrollVisible("当前云端模型：Google AI Studio（gemini-3.8-flash）")
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun structuredProfileCardsSectionedEditAndTurnTimestamps() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val now = System.currentTimeMillis()
        var current = Dialogue(
            revision = 1L,
            recent = listOf(Exchange(UUID.randomUUID().toString(), "早安，今天喝美式。", "早上好，先帮你记着无糖美式。", at = now)),
            enabled = true,
            summary = "",
            providerLabel = "DeepSeek（deepseek-flash）",
        )
        val channel = object : DialogueChannel {
            override suspend fun read() = current
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) =
                error("Unused in test")
            override suspend fun updateSummary(revision: Long, summary: String): Dialogue {
                assertEquals(current.revision, revision)
                current = current.copy(revision = revision + 1L, summary = summary)
                return current
            }
            override suspend fun compress(revision: Long) = error("Unused in test")
        }

        fun editableNodes(): List<AccessibilityNodeInfo> {
            val found = mutableListOf<AccessibilityNodeInfo>()
            fun visit(n: AccessibilityNodeInfo?) {
                if (n == null || !n.isVisibleToUser) return
                if (n.isEditable && n.isEnabled) found += n
                for (i in 0 until n.childCount) visit(n.getChild(i))
            }
            if (Build.VERSION.SDK_INT >= 33) automation.clearCache()
            visit(automation.rootInActiveWindow)
            return found
        }

        fun scrollUntilVisible(label: String, forward: Boolean = true) {
            val action = if (forward) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            } else {
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            }
            repeat(4) {
                if (node { it.text?.toString() == label } != null) return
                val container = node { it.isScrollable } ?: return@repeat
                container.performAction(action)
                SystemClock.sleep(150)
            }
        }

        try {
            runner.runOnMainSync {
                activity.setContent { RianTheme { CompanionChatPane(connect = { channel }) } }
            }
            visible("早上好，先帮你记着无糖美式。")
            awaitNode("today timestamp") { it.text?.toString()?.startsWith("今天 ") == true }

            click("共同经历")
            awaitNode("window metric") { it.text?.toString()?.startsWith("短期记忆窗口：1 / 6 轮") == true }
            awaitNode("summary metric") { it.text?.toString() == "长期人物档案：0 / 4,096 字节" }

            click("编辑概述")
            visible("分区编辑")
            visible("原文编辑")
            awaitNode("four section fields") {
                editableNodes().size >= 2
            }
            val fields = editableNodes()
            assertTrue(fields[0].performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "叫我小宇，喜欢无糖美式。")
            }))
            assertTrue(fields[1].performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "回答简明直接。")
            }))

            click("原文编辑")
            awaitNode("raw markdown field") {
                val raw = it.text?.toString().orEmpty()
                it.isEditable && "## 关于你" in raw && "## 相处默契" in raw
            }
            click("分区编辑")
            awaitNode("sectioned round-trip") {
                it.isEditable && it.text?.toString() == "叫我小宇，喜欢无糖美式。"
            }

            scrollUntilVisible("保存概述", forward = true)
            click("保存概述")
            scrollUntilVisible("概述已保存。", forward = false)
            visible("概述已保存。")
            visible("关于你")
            visible("叫我小宇，喜欢无糖美式。")
            visible("相处默契")
            visible("回答简明直接。")
            assertTrue(current.summary.contains("## 关于你"))
            assertTrue(current.summary.contains("## 相处默契"))
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun explicitNoteReferencesAttachPreviewSendAndHandleStaleRevision() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val note1 = CompanionReferenceCandidate("m-ref-1", 1, "客厅筒灯单价 25 元，共需 8 盏。", related = false)
        val note2 = CompanionReferenceCandidate("m-ref-2", 2, "阳台灯已取消采购。", related = true)
        var current = Dialogue(revision = 0L, recent = emptyList(), enabled = true, supportsReferences = true)
        val recordedSends = mutableListOf<List<CompanionNoteRef>>()
        var failFirstRefSend = true
        val channel = object : DialogueChannel {
            override val supportsReferenceNotes = true
            override suspend fun read() = current
            override suspend fun verify() = Unit
            override suspend fun searchReferences(query: String): List<CompanionReferenceCandidate> =
                if (query.isBlank()) listOf(note1, note2) else listOf(note1, note2).filter { query in it.excerpt }
            override suspend fun readReference(memoryId: String): CompanionReferenceDetail = when (memoryId) {
                note1.memoryId -> CompanionReferenceDetail(note1.memoryId, note1.revision, note1.excerpt, "device")
                else -> CompanionReferenceDetail(note2.memoryId, note2.revision, note2.excerpt, "client")
            }
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) =
                sendWithReferences(id, revision, question, emptyList(), progress)
            override suspend fun sendWithReferences(
                id: UUID,
                revision: Long,
                question: String,
                references: List<CompanionNoteRef>,
                progress: (String) -> Unit,
            ): Dialogue {
                recordedSends += references
                if (references.isNotEmpty() && failFirstRefSend) {
                    failFirstRefSend = false
                    throw DialogueFailure("REFERENCE_STALE")
                }
                val answer = if (references.isNotEmpty()) "已按 8 盏 200 元核对完毕。" else "普通日常回复。"
                current = current.copy(
                    revision = revision + 2L,
                    recent = current.recent + Exchange(id.toString(), question, answer),
                )
                return current
            }
            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused")
            override suspend fun compress(revision: Long) = error("Unused")
        }

        try {
            runner.runOnMainSync {
                activity.setContent { RianTheme { CompanionChatPane(connect = { channel }) } }
            }
            val moreButton = awaitNode("更多功能") { n ->
                n.contentDescription?.toString() == "更多功能" &&
                    generateSequence(n) { it.parent }.firstOrNull { it.isClickable }?.isEnabled == true
            }.let { n -> generateSequence(n) { it.parent }.first { it.isClickable } }
            assertTrue(moreButton.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            visible("引用笔记")
            click("引用笔记")
            visible("勾选本轮引用的加密笔记")
            visible("客厅筒灯单价 25 元，共需 8 盏。")
            type("筒灯")
            click("搜索")
            awaitGone("filtered away note2") { it.text?.toString() == "阳台灯已取消采购。" }

            val box = awaitNode("candidate checkbox") { it.isCheckable && it.isEnabled }
            assertTrue(box.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            awaitNode("picked metric") { it.text?.toString()?.startsWith("已选 1 / 3 条") == true }
            click("确认本轮引用")

            awaitNode("attached banner") { it.text?.toString()?.startsWith("本轮附带 1 条加密笔记") == true }
            visible("清空引用")

            type("对比这份报价")
            click("发送")
            visible("所选加密笔记已被修改或删除，本次未发送。请重新打开「引用笔记」核对或清空后再试。")
            awaitNode("restored draft") { it.isEditable && it.text?.toString() == "对比这份报价" }
            awaitNode("retained attachment") { it.text?.toString()?.startsWith("本轮附带 1 条加密笔记") == true }

            click("发送")
            visible("已按 8 盏 200 元核对完毕。")
            awaitGone("cleared attachment after send") { it.text?.toString()?.startsWith("本轮附带 ") == true }

            type("晚点散步吗？")
            click("发送")
            visible("普通日常回复。")

            assertEquals(3, recordedSends.size)
            assertEquals(listOf(CompanionNoteRef("m-ref-1", 1)), recordedSends[0])
            assertEquals(listOf(CompanionNoteRef("m-ref-1", 1)), recordedSends[1])
            assertEquals(emptyList<CompanionNoteRef>(), recordedSends[2])
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun dueReviewBannerAndRetryAfterCountdownDisplayAndClearOnRetry() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        var openedReviews = false
        var sendAttempts = 0
        var state = Dialogue(revision = 0L, recent = emptyList(), enabled = true, dueReviewCount = 2)
        val channel = object : DialogueChannel {
            override suspend fun read() = state
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                sendAttempts++
                if (sendAttempts == 1) {
                    throw DialogueFailure("MODEL_RATE_LIMIT", retryAfterSeconds = 30)
                }
                state = Dialogue(
                    revision = revision + 2L,
                    recent = listOf(Exchange(id.toString(), question, "限流解除后正常回复。")),
                    enabled = true,
                    dueReviewCount = 2,
                )
                return state
            }
            override suspend fun updateSummary(revision: Long, summary: String) = error("Unused")
            override suspend fun compress(revision: Long) = error("Unused")
        }
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme {
                        CompanionChatPane(
                            connect = { channel },
                            onOpenDueReviews = { openedReviews = true },
                        )
                    }
                }
            }
            visible("有 2 项复查提醒已到期")
            click("查看复查清单")
            assertTrue(openedReviews)

            type("午后复查邮件")
            click("发送")
            visible("云端模型请求过于频繁，建议约 30 秒后再试。")
            awaitNode("countdown advisory") { it.text?.toString()?.startsWith("建议等待 ") == true }
            SystemClock.sleep(1_300)
            // Must never auto-retry a billable call.
            assertEquals(1, sendAttempts)

            click("重试本轮")
            visible("限流解除后正常回复。")
            awaitGone("cleared countdown") { it.text?.toString()?.startsWith("建议等待 ") == true }
            assertEquals(2, sendAttempts)
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun saveNoteConvertToTaskWithReminderRetryAndOpenDetail() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val taskIds = mutableListOf<UUID>()
        val reminderCalls = mutableListOf<Pair<UUID, Long>>()
        var openedTaskId: String? = null
        val channel = object : DialogueChannel {
            override val supportsSaveNote = true
            override val supportsCreateTask = true
            override suspend fun read() = Dialogue(
                revision = 4L,
                recent = listOf(Exchange("t-task-1", "明早整理青梧合同报价", "好的，记下了明早整理。")),
                enabled = true,
            )
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) = read()
            override suspend fun updateSummary(revision: Long, summary: String) = read()
            override suspend fun compress(revision: Long) = read()
            override suspend fun prepareSaveNote() = "req-client-note-1"
            override suspend fun commitSaveNote(requestId: String, content: String): SavedCompanionNote {
                assertEquals("req-client-note-1", requestId)
                return SavedCompanionNote("22222222-2222-4222-8222-222222222222", 1)
            }
            override suspend fun createTaskFromNote(
                taskId: UUID,
                instruction: String,
                note: CompanionNoteRef,
            ): CreatedCompanionTask {
                taskIds += taskId
                if (taskIds.size == 1) throw IOException("network-drop-on-create")
                return CreatedCompanionTask(taskId.toString(), 1)
            }
            override suspend fun setTaskReminder(
                taskId: String,
                expectedRevision: Int,
                reminderToken: UUID,
                dueAtEpochMillis: Long,
            ): Long {
                assertEquals(1, expectedRevision)
                reminderCalls += reminderToken to dueAtEpochMillis
                if (reminderCalls.size == 1) throw IOException("network-drop-on-reminder")
                return dueAtEpochMillis
            }
        }
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme {
                        CompanionChatPane(
                            connect = { channel },
                            onOpenTask = { id -> openedTaskId = id },
                        )
                    }
                }
            }
            visible("好的，记下了明早整理。")
            click("存为笔记")
            click("确认保存")
            visible("已存为加密笔记（编号 22222222）。")

            click("转为整理任务")
            visible("已绑定加密笔记（编号 22222222 · 第 1 版）")

            // Enforce 4,096 byte limit on instruction.
            type("a".repeat(MAX_COMPANION_TASK_INSTRUCTION_BYTES + 1))
            visible("整理要求不能超过 4,096 字节。")
            assertFalse(clickable("确认创建任务").isEnabled)
            type("整理：青梧合同报价核对")
            click("1 小时后")

            // First create call fails -> retry reuses exact same taskId.
            click("确认创建任务")
            visible("创建任务未收到明确回执，请点重试创建任务以按原编号核对，避免重复创建。")
            assertEquals(1, taskIds.size)

            // Retry create succeeds, then first reminder fails -> task is not created a 2nd time, retry reminder reuses token & dueAt.
            click("重试创建任务")
            awaitNode("reminder retry error") { it.text?.toString()?.contains("复查提醒未收到明确回执") == true }
            assertEquals(2, taskIds.size)
            assertEquals(taskIds[0], taskIds[1])
            assertEquals(1, reminderCalls.size)

            click("重试设置提醒")
            val createdId = taskIds[0].toString()
            awaitNode("created banner") { it.text?.toString()?.startsWith("已创建整理任务（编号 ${createdId.take(8)}），复查时间 ") == true }
            assertEquals(2, taskIds.size)
            assertEquals(2, reminderCalls.size)
            assertEquals(reminderCalls[0].first, reminderCalls[1].first)
            assertEquals(reminderCalls[0].second, reminderCalls[1].second)

            click("查看任务详情")
            assertEquals(createdId, openedTaskId)
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }
}
