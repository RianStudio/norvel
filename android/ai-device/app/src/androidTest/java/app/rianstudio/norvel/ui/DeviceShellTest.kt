package app.rianstudio.norvel.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.test.platform.app.InstrumentationRegistry
import com.rianstudio.designsystem.theme.Product
import com.rianstudio.designsystem.theme.RianTheme
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.rianstudio.norvel.core.account.AccountApi
import app.rianstudio.norvel.core.account.AccountMemoryKeys
import app.rianstudio.norvel.core.account.AccountSessionActions
import app.rianstudio.norvel.core.account.AccountSessionState
import app.rianstudio.norvel.core.account.AiQuotaStatus
import app.rianstudio.norvel.core.account.ManagedAiCatalog
import app.rianstudio.norvel.core.account.ManagedModelOption
import app.rianstudio.norvel.core.account.RegisteredDevice
import app.rianstudio.norvel.chat.ModelProvider
import app.rianstudio.norvel.companion.CompanionDictationController
import app.rianstudio.norvel.companion.CompanionDictationPhase
import app.rianstudio.norvel.companion.CompanionDictationState
import app.rianstudio.norvel.companion.CompanionNoteRef
import app.rianstudio.norvel.companion.CreatedCompanionTask
import app.rianstudio.norvel.companion.Dialogue
import app.rianstudio.norvel.companion.DialogueChannel
import app.rianstudio.norvel.companion.Exchange
import app.rianstudio.norvel.companion.SavedCompanionNote
import app.rianstudio.norvel.core.ui.ThemePreferences

class DeviceShellTest {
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
        assertNull("Still present: $label", node(match))
    }

    private fun visibleContains(part: String) = awaitNode(part) { it.text?.toString()?.contains(part) == true }

    private fun click(label: String) {
        val target = awaitNode("enabled $label") { n ->
            (n.text?.toString() == label || n.contentDescription?.toString() == label) &&
                generateSequence(n) { it.parent }.firstOrNull { it.isClickable }?.isEnabled == true
        }.let { n -> generateSequence(n) { it.parent }.first { it.isClickable } }
        assertTrue(target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private fun scrollAndClick(label: String) {
        fun performScroll(n: AccessibilityNodeInfo?, action: Int): Boolean {
            if (n == null || !n.isVisibleToUser) return false
            if (n.isScrollable && n.performAction(action)) return true
            for (i in 0 until n.childCount) if (performScroll(n.getChild(i), action)) return true
            return false
        }
        val end = SystemClock.elapsedRealtime() + 10_000
        var direction = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        while (SystemClock.elapsedRealtime() < end) {
            node { n ->
                n.text?.toString() == label &&
                    generateSequence(n) { it.parent }.firstOrNull { it.isClickable }?.isEnabled == true
            }?.let { n ->
                val target = generateSequence(n) { it.parent }.first { it.isClickable }
                assertTrue(target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                return
            }
            if (!performScroll(automation.rootInActiveWindow, direction)) {
                direction = if (direction == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) {
                    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                } else {
                    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                }
                performScroll(automation.rootInActiveWindow, direction)
            }
            SystemClock.sleep(150)
        }
        error("Missing clickable $label after scrolling")
    }

    private fun scrollVisible(label: String) {
        val end = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < end) {
            node { n -> n.text?.toString() == label }?.let { return }
            fun scrollForward(n: AccessibilityNodeInfo?): Boolean {
                if (n == null || !n.isVisibleToUser) return false
                if (n.isScrollable && n.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return true
                for (i in 0 until n.childCount) if (scrollForward(n.getChild(i))) return true
                return false
            }
            scrollForward(automation.rootInActiveWindow)
            SystemClock.sleep(150)
        }
        error("Missing $label after scrolling")
    }

    private fun type(label: String?, text: String) {
        val field = if (label == null) {
            awaitNode("composer") { it.isEditable && it.isEnabled }
        } else {
            var n: AccessibilityNodeInfo? = visible(label)
            while (n != null && !n.isEditable) n = n.parent
            checkNotNull(n)
        }
        assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }))
    }

    @Test
    fun hostThreeTabShellOpensDirectlyIntoEmbeddedChatAndSwitchesWorkspaceAndHost() {
        val ctx = runner.targetContext
        ThemePreferences.prefs(ctx).edit().clear().commit()
        val activity = runner.startActivitySync(
            Intent(ctx, DeviceAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as DeviceAccountActivity

        val hostId = UUID.randomUUID()
        val api = AccountApi("https://127.0.0.1")
        var registered by mutableStateOf(RegisteredDevice(hostId, "Demo Phone"))
        var followUpProvider by mutableStateOf<ModelProvider?>(null)
        var dialogueState = Dialogue(
            revision = 2L,
            recent = listOf(Exchange("t-1", "早上好", "早上好，宿主已准备好。")),
            enabled = true,
            summary = "宿主上的共同经历概要。",
            providerLabel = "Google AI Studio（gemini-3.8-flash）",
        )
        val channel = object : DialogueChannel {
            override suspend fun read() = dialogueState
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                dialogueState = dialogueState.copy(
                    revision = revision + 2,
                    recent = dialogueState.recent + Exchange(id.toString(), question, "宿主直接回复完成。"),
                )
                return dialogueState
            }
            override suspend fun updateSummary(revision: Long, summary: String) = dialogueState
            override suspend fun compress(revision: Long) = dialogueState
        }
        var cloudRequested = false
        var draftTasksOpened = false
        var memoriesOpened = false
        var personaMemoryOpened = false
        var e2eeSyncOpened = false
        var signedOut = false
        val actions = AccountSessionActions(
            refreshDevices = {},
            selectDevice = { _, _ -> },
            clearSelection = {},
            signOut = { signedOut = true },
            renameDevice = { newName -> registered = registered.copy(name = newName) },
        )
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        DeviceShell(
                            state = AccountSessionState(
                                username = "demo-host",
                                api = api,
                                keys = AccountMemoryKeys(),
                                devices = emptyList(),
                                detail = null,
                                registeredDevice = registered,
                                busy = false,
                                presenceIssue = false,
                                message = "",
                            ),
                            actions = actions,
                            followUpProvider = followUpProvider,
                            followUpGeneration = 0,
                            onRequestEnableCloud = {
                                cloudRequested = true
                                followUpProvider = ModelProvider.GOOGLE_AI_STUDIO
                            },
                            onDisableCloud = { followUpProvider = null },
                            companionConnect = { { channel } },
                            openLocalDevice = {},
                            openMemories = { memoriesOpened = true },
                            openDraftTasks = { _ -> draftTasksOpened = true },
                            openLocalVoice = {},
                            openLocalVision = {},
                            openLegacyChat = {},
                            openBackup = {},
                            openPersonaMemory = { personaMemoryOpened = true },
                            openE2eeSync = { e2eeSyncOpened = true },
                            workspaceAccountControls = { Column { Text("任务归属控件演示") } },
                            reminderSettings = { Text("提醒设置占位") },
                        )
                    }
                }
            }
            // Tab 1 opens directly into embedded CompanionChatPane + cloud strip.
            visible("本机已就绪 · 未启用云端模型")
            visible("早上好，宿主已准备好。")
            click("启用云端对话")
            assertTrue(cloudRequested)
            awaitGone("未启用云端模型") { it.text?.toString() == "本机已就绪 · 未启用云端模型" }
            type(null, "检查宿主直聊")
            click("发送")
            visible("宿主直接回复完成。")

            click("共同经历")
            visible("宿主上的共同经历概要。")
            click("返回对话")

            // Switch to Tab 2 Memory & Tasks and check sections and callbacks.
            click("记忆")
            click("打开整理任务")
            assertTrue(draftTasksOpened)
            visible("整理任务与复查")
            scrollAndClick("记忆与笔记")
            assertTrue(memoriesOpened)
            scrollAndClick("人格与情景记忆")
            assertTrue(personaMemoryOpened)
            scrollVisible("任务归属控件演示")

            // Switch to Tab 3 Mine and check identity, cloud toggle, rename, ID reveal, advanced companion expand, theme switch, RianStudio card, and sign-out.
            click("我的")
            visible("停用云端对话")
            visible("本机已登记到此账号")
            visible("Demo Phone")
            scrollAndClick("查看设备编号")
            visibleContains(hostId.toString())
            scrollAndClick("修改本机名称")
            type("本机名称", "客厅宿主机")
            click("保存名称")
            visible("客厅宿主机")

            scrollAndClick("E2EE 加密云同步")
            assertTrue(e2eeSyncOpened)

            scrollAndClick("展开专用设备与伴侣模式")
            scrollVisible("锁屏保持连接")
            scrollAndClick("收起专用设备与伴侣模式")

            scrollAndClick("深色模式")
            assertEquals("dark", ThemePreferences.read(ctx).storageValue)
            scrollAndClick("跟随系统")
            assertEquals("system", ThemePreferences.read(ctx).storageValue)

            scrollVisible("Norvel 由 RianStudio 设计与维护。")
            scrollAndClick("退出账号")
            assertTrue(signedOut)
        } finally {
            ThemePreferences.prefs(ctx).edit().clear().commit()
            api.close()
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun unregisteredHostShowsRecoveryState() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, DeviceAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as DeviceAccountActivity
        val api = AccountApi("https://127.0.0.1")
        var retried = false
        val actions = AccountSessionActions(
            refreshDevices = { retried = true },
            selectDevice = { _, _ -> },
            clearSelection = {},
            signOut = {},
        )
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        DeviceShell(
                            state = AccountSessionState(
                                username = "demo-host",
                                api = api,
                                keys = AccountMemoryKeys(),
                                devices = emptyList(),
                                detail = null,
                                registeredDevice = null,
                                busy = false,
                                presenceIssue = false,
                                message = "",
                            ),
                            actions = actions,
                            followUpProvider = null,
                            followUpGeneration = 0,
                            onRequestEnableCloud = {},
                            onDisableCloud = {},
                            companionConnect = { error("Unused") },
                            openLocalDevice = {},
                            openMemories = {},
                            openDraftTasks = {},
                            openLocalVoice = {},
                            openLocalVision = {},
                            openLegacyChat = {},
                            openBackup = {},
                            workspaceAccountControls = {},
                            reminderSettings = { Text("提醒设置占位") },
                        )
                    }
                }
            }
            visible("账号已登录，本机尚未登记。")
            click("重新登记本机")
            assertTrue(retried)
        } finally {
            api.close()
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun pairingQrCardRendersScannableHttpsOriginOnly() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, DeviceAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as DeviceAccountActivity
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        Column {
                            PairingQrCard("https://192.168.1.88:44319")
                            PairingQrCard("http://insecure.local")
                        }
                    }
                }
            }
            visible("扫码填入本机局域网配对地址（仍须在页面核对指纹与配对码）")
            awaitNode("HTTPS QR contentDescription") {
                it.contentDescription?.toString() == "局域网配对地址二维码：https://192.168.1.88:44319"
            }
            assertNull(node { it.contentDescription?.toString()?.contains("insecure.local") == true })
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun hostUnifiedChatDictationPopulatesEditableDraftAndStopsOnTabSwitch() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, DeviceAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as DeviceAccountActivity
        val api = AccountApi("https://127.0.0.1")
        val hostId = UUID.randomUUID()
        val registered = RegisteredDevice(hostId, "Demo Phone")
        var sentText: String? = null
        val channel = object : DialogueChannel {
            private var dialogue = Dialogue(
                revision = 1L,
                enabled = true,
                providerLabel = "本地语音测试宿主",
                summary = "",
                recent = listOf(Exchange("t0", "你好", "准备就绪。")),
            )

            override suspend fun read() = dialogue
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                sentText = question
                val updated = dialogue.copy(
                    revision = revision + 1L,
                    recent = dialogue.recent + Exchange(id.toString(), question, "语音转文字发送成功。"),
                )
                dialogue = updated
                return updated
            }
            override suspend fun updateSummary(revision: Long, summary: String) = dialogue
            override suspend fun compress(revision: Long) = dialogue
        }
        val fakeDictation = object : CompanionDictationController {
            override var state by mutableStateOf(CompanionDictationState())
            private var callback: ((String) -> Unit)? = null
            var releaseCalls = 0
            override fun toggle(onTranscript: (String) -> Unit) {
                if (state.phase == CompanionDictationPhase.IDLE) {
                    callback = onTranscript
                    state = CompanionDictationState(
                        phase = CompanionDictationPhase.LISTENING,
                        preview = "明天上午",
                        notice = "麦克风已开启，请说话（最长 30 秒）。",
                    )
                } else {
                    state = CompanionDictationState(notice = "语音已填入输入框，可修改后发送。")
                    callback?.invoke("帮我整理客厅清单")
                }
            }
            override fun stop(notice: String) {
                state = CompanionDictationState(notice = notice)
            }
            override fun release() {
                releaseCalls++
                state = CompanionDictationState()
            }
        }
        val actions = AccountSessionActions(
            refreshDevices = {},
            selectDevice = { _, _ -> },
            clearSelection = {},
            signOut = {},
        )
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        DeviceShell(
                            state = AccountSessionState(
                                username = "demo-host",
                                api = api,
                                keys = AccountMemoryKeys(),
                                devices = emptyList(),
                                detail = null,
                                registeredDevice = registered,
                                busy = false,
                                presenceIssue = false,
                                message = "",
                            ),
                            actions = actions,
                            followUpProvider = ModelProvider.GOOGLE_AI_STUDIO,
                            followUpGeneration = 0,
                            onRequestEnableCloud = {},
                            onDisableCloud = {},
                            companionConnect = { { channel } },
                            openLocalDevice = {},
                            openMemories = {},
                            openDraftTasks = {},
                            openLocalVoice = {},
                            openLocalVision = {},
                            openLegacyChat = {},
                            openBackup = {},
                            workspaceAccountControls = {},
                            reminderSettings = { Text("提醒设置占位") },
                            dictationFactory = { _, _ -> fakeDictation },
                        )
                    }
                }
            }
            visible("准备就绪。")
            click("语音输入")
            visible("结束说话")
            visible("正在识别：明天上午")
            assertEquals(null, sentText)
            click("结束说话")
            visible("语音已填入输入框，可修改后发送。")
            visible("帮我整理客厅清单")
            assertEquals(null, sentText)
            click("发送")
            visible("语音转文字发送成功。")
            assertEquals("帮我整理客厅清单", sentText)

            click("语音输入")
            visible("结束说话")
            click("记忆")
            visible("整理任务与复查")
            assertTrue(fakeDictation.releaseCalls >= 1)
        } finally {
            api.close()
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun switchingCloudModelKeepsConversationAndDraftAndRemovesLegacyChatEntry() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, DeviceAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as DeviceAccountActivity
        val api = AccountApi("https://127.0.0.1")
        val hostId = UUID.randomUUID()
        val registered = RegisteredDevice(hostId, "Demo Phone")
        var followUpProvider by mutableStateOf<ModelProvider?>(ModelProvider.DEEPSEEK)
        var followUpGeneration by mutableStateOf(0)
        val dialogueState = Dialogue(
            revision = 3L,
            recent = listOf(Exchange("t-1", "周末什么时候回信？", "原定周五，先记着。")),
            enabled = true,
            summary = "## 关于你\n用户叫小宇。\n## 当前约定与未决事项\n下周一上午回信。",
            providerLabel = ModelProvider.DEEPSEEK.displayName,
        )
        val channel = object : DialogueChannel {
            override suspend fun read() = dialogueState.copy(providerLabel = followUpProvider?.displayName)
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) = dialogueState
            override suspend fun updateSummary(revision: Long, summary: String) = dialogueState
            override suspend fun compress(revision: Long) = dialogueState
        }
        val actions = AccountSessionActions(
            refreshDevices = {},
            selectDevice = { _, _ -> },
            clearSelection = {},
            signOut = {},
        )
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        DeviceShell(
                            state = AccountSessionState(
                                username = "demo-host",
                                api = api,
                                keys = AccountMemoryKeys(),
                                devices = emptyList(),
                                detail = null,
                                registeredDevice = registered,
                                busy = false,
                                presenceIssue = false,
                                message = "",
                            ),
                            actions = actions,
                            followUpProvider = followUpProvider,
                            followUpGeneration = followUpGeneration,
                            onRequestEnableCloud = {},
                            onRequestSwitchCloud = {
                                followUpProvider = ModelProvider.GOOGLE_AI_STUDIO
                                followUpGeneration++
                            },
                            onDisableCloud = { followUpProvider = null },
                            companionConnect = { { channel } },
                            openLocalDevice = {},
                            openMemories = {},
                            openDraftTasks = {},
                            openLocalVoice = {},
                            openLocalVision = {},
                            openBackup = {},
                            workspaceAccountControls = {},
                            reminderSettings = { Text("提醒设置占位") },
                        )
                    }
                }
            }
            visible("原定周五，先记着。")
            click("共同经历")
            scrollVisible("当前云端模型：DeepSeek（deepseek-flash）")
            scrollAndClick("返回对话")

            click("我的")
            scrollVisible("云端模型已启用：DeepSeek（deepseek-flash）")
            scrollAndClick("切换模型")
            scrollVisible("云端模型已启用：Google AI Studio（gemini-3.8-flash）")

            click("对话")
            visible("已切换至 Google AI Studio（gemini-3.8-flash），继续同一段对话并继承全部记忆。")
            visible("原定周五，先记着。")
            click("共同经历")
            scrollVisible("当前云端模型：Google AI Studio（gemini-3.8-flash）")
            scrollAndClick("返回对话")

            type(null, "还没发送的草稿")
            runner.runOnMainSync {
                followUpProvider = ModelProvider.DEEPSEEK
                followUpGeneration++
            }
            visible("已切换至 DeepSeek（deepseek-flash），继续同一段对话并继承全部记忆。")
            visible("还没发送的草稿")

            click("记忆")
            scrollVisible("本地语音工具")
            scrollVisible("单次视觉提问")
            assertNull(node { it.text?.toString() == "经典对话工具" })

            click("我的")
            scrollVisible("切换模型")
        } finally {
            api.close()
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun dueReviewBannerOpensHostReviewListDirectly() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, DeviceAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as DeviceAccountActivity
        val api = AccountApi("https://127.0.0.1")
        val registered = RegisteredDevice(UUID.randomUUID(), "Demo Phone")
        var openedReviewsFirst: Boolean? = null
        val channel = object : DialogueChannel {
            override suspend fun read() = Dialogue(
                revision = 1L,
                recent = emptyList(),
                enabled = true,
                dueReviewCount = 2,
            )
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) = read()
            override suspend fun updateSummary(revision: Long, summary: String) = read()
            override suspend fun compress(revision: Long) = read()
        }
        val actions = AccountSessionActions(
            refreshDevices = {},
            selectDevice = { _, _ -> },
            clearSelection = {},
            signOut = {},
        )
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        DeviceShell(
                            state = AccountSessionState(
                                username = "demo-host",
                                api = api,
                                keys = AccountMemoryKeys(),
                                devices = emptyList(),
                                detail = null,
                                registeredDevice = registered,
                                busy = false,
                                presenceIssue = false,
                                message = "",
                            ),
                            actions = actions,
                            followUpProvider = ModelProvider.DEEPSEEK,
                            followUpGeneration = 0,
                            onRequestEnableCloud = {},
                            onDisableCloud = {},
                            companionConnect = { { channel } },
                            openLocalDevice = {},
                            openMemories = {},
                            openDraftTasks = { reviewsFirst -> openedReviewsFirst = reviewsFirst },
                            openLocalVoice = {},
                            openLocalVision = {},
                            openBackup = {},
                            workspaceAccountControls = {},
                            reminderSettings = { Text("提醒设置占位") },
                        )
                    }
                }
            }
            visible("有 2 项复查提醒已到期")
            click("查看复查清单")
            assertEquals(true, openedReviewsFirst)
        } finally {
            api.close()
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun saveNoteAndConvertToTaskOpensHostDraftTaskDetail() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, DeviceAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as DeviceAccountActivity
        val api = AccountApi("https://127.0.0.1")
        val registered = RegisteredDevice(UUID.randomUUID(), "Demo Phone")
        var openedTaskId: String? = null
        var recordedTaskId: UUID? = null
        var recordedInstruction: String? = null
        var recordedNote: CompanionNoteRef? = null
        val channel = object : DialogueChannel {
            override val supportsSaveNote = true
            override val supportsCreateTask = true
            override suspend fun read() = Dialogue(
                revision = 2L,
                recent = listOf(Exchange("t-save-task-1", "周五之前确认青梧客户交期并回复", "好的，可以先存为笔记。")),
                enabled = true,
            )
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) = read()
            override suspend fun updateSummary(revision: Long, summary: String) = read()
            override suspend fun compress(revision: Long) = read()
            override suspend fun prepareSaveNote() = "req-host-note-1"
            override suspend fun commitSaveNote(requestId: String, content: String): SavedCompanionNote {
                assertEquals("req-host-note-1", requestId)
                return SavedCompanionNote("11111111-1111-4111-8111-111111111111", 1)
            }
            override suspend fun createTaskFromNote(
                taskId: UUID,
                instruction: String,
                note: CompanionNoteRef,
            ): CreatedCompanionTask {
                recordedTaskId = taskId
                recordedInstruction = instruction
                recordedNote = note
                return CreatedCompanionTask(taskId.toString(), 1)
            }
        }
        val actions = AccountSessionActions(
            refreshDevices = {},
            selectDevice = { _, _ -> },
            clearSelection = {},
            signOut = {},
        )
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        DeviceShell(
                            state = AccountSessionState(
                                username = "demo-host",
                                api = api,
                                keys = AccountMemoryKeys(),
                                devices = emptyList(),
                                detail = null,
                                registeredDevice = registered,
                                busy = false,
                                presenceIssue = false,
                                message = "",
                            ),
                            actions = actions,
                            followUpProvider = ModelProvider.DEEPSEEK,
                            followUpGeneration = 0,
                            onRequestEnableCloud = {},
                            onDisableCloud = {},
                            companionConnect = { { channel } },
                            openLocalDevice = {},
                            openMemories = {},
                            openDraftTasks = {},
                            openDraftTask = { id -> openedTaskId = id },
                            openLocalVoice = {},
                            openLocalVision = {},
                            openBackup = {},
                            workspaceAccountControls = {},
                            reminderSettings = { Text("提醒设置占位") },
                        )
                    }
                }
            }
            visible("好的，可以先存为笔记。")
            click("存为笔记")
            click("确认保存")
            visible("已存为加密笔记（编号 11111111）。")
            click("转为整理任务")
            visible("已绑定加密笔记（编号 11111111 · 第 1 版）")
            click("确认创建任务")
            visible("查看任务详情")
            val expectedTaskId = checkNotNull(recordedTaskId).toString()
            assertEquals("整理：周五之前确认青梧客户交期并回复", recordedInstruction)
            assertEquals(CompanionNoteRef("11111111-1111-4111-8111-111111111111", 1), recordedNote)
            visible("已创建整理任务（编号 ${expectedTaskId.take(8)}）。")
            click("查看任务详情")
            assertEquals(expectedTaskId, openedTaskId)
        } finally {
            api.close()
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun managedModelsQuotaRefreshAndDeleteAccountDialogWorkInMineTab() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, DeviceAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as DeviceAccountActivity
        val api = AccountApi("https://127.0.0.1")
        val registered = RegisteredDevice(UUID.randomUUID(), "Demo Tablet")
        val deepseek = ManagedModelOption(
            id = "deepseek/deepseek-chat",
            provider = "deepseek",
            model = "deepseek-chat",
            label = "DeepSeek（deepseek-chat）",
            supportsImages = false,
        )
        val gemini = ManagedModelOption(
            id = "gemini/gemini-2.5-flash",
            provider = "gemini",
            model = "gemini-2.5-flash",
            label = "Google AI Studio（gemini-2.5-flash）",
            supportsImages = true,
        )
        var catalog by mutableStateOf(
            ManagedAiCatalog(
                enabled = true,
                defaultModelId = deepseek.id,
                models = listOf(deepseek, gemini),
                quota = AiQuotaStatus(
                    tier = "free",
                    dailyRequestLimit = 30,
                    dailyRequestsUsed = 3,
                    monthlyTokenLimit = 150_000,
                    monthlyTokensUsed = 1_200,
                ),
            ),
        )
        var activeManaged by mutableStateOf<ManagedModelOption?>(deepseek)
        var quotaRefreshed = false
        val channel = object : DialogueChannel {
            override suspend fun read() = Dialogue(revision = 1L, recent = emptyList(), enabled = true)
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) = read()
            override suspend fun updateSummary(revision: Long, summary: String) = read()
            override suspend fun compress(revision: Long) = read()
        }
        val actions = AccountSessionActions(
            refreshDevices = {},
            selectDevice = { _, _ -> },
            clearSelection = {},
            signOut = {},
        )
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        DeviceShell(
                            state = AccountSessionState(
                                username = "trial-owner",
                                api = api,
                                keys = AccountMemoryKeys(),
                                devices = emptyList(),
                                detail = null,
                                registeredDevice = registered,
                                busy = false,
                                presenceIssue = false,
                                message = "",
                            ),
                            actions = actions,
                            followUpProvider = null,
                            followUpGeneration = 0,
                            managedCatalog = catalog,
                            activeManagedModel = activeManaged,
                            onSelectManagedModel = { chosen -> activeManaged = chosen },
                            onRefreshQuota = {
                                quotaRefreshed = true
                                catalog = catalog.copy(
                                    quota = catalog.quota?.copy(dailyRequestsUsed = 4),
                                )
                            },
                            onRequestEnableCloud = {},
                            onDisableCloud = {},
                            companionConnect = { { channel } },
                            openLocalDevice = {},
                            openMemories = {},
                            openDraftTasks = {},
                            openLocalVoice = {},
                            openLocalVision = {},
                            openBackup = {},
                            workspaceAccountControls = {},
                            reminderSettings = { Text("提醒设置占位") },
                        )
                    }
                }
            }
            awaitGone("未启用云端模型") { it.text?.toString()?.contains("未启用云端模型") == true }
            click("我的")
            visible("托管模型已就绪")
            visible("当前托管模型：DeepSeek（deepseek-chat）")
            scrollAndClick("Google AI Studio（gemini-2.5-flash）")
            visible("当前托管模型：Google AI Studio（gemini-2.5-flash）")
            scrollVisible("免费版 · 今日 3/30 次 · 本月 1200/150000 tokens")
            scrollAndClick("刷新额度")
            assertTrue(quotaRefreshed)
            scrollVisible("免费版 · 今日 4/30 次 · 本月 1200/150000 tokens")
            scrollAndClick("注销账号")
            visible("永久注销账号")
            click("取消")
            awaitGone("永久注销账号") { it.text?.toString() == "永久注销账号" }
        } finally {
            api.close()
            runner.runOnMainSync { activity.finish() }
        }
    }
}
