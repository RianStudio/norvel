package app.rianstudio.norvel.client

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.rianstudio.designsystem.theme.Product
import com.rianstudio.designsystem.theme.RianTheme
import java.time.Instant
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.rianstudio.norvel.core.account.AccountApi
import app.rianstudio.norvel.core.account.AccountDevice
import app.rianstudio.norvel.core.account.AccountMemoryKeys
import app.rianstudio.norvel.core.account.AccountSessionActions
import app.rianstudio.norvel.core.account.AccountSessionState
import app.rianstudio.norvel.core.account.DeviceDetail
import app.rianstudio.norvel.companion.CompanionNoteRef
import app.rianstudio.norvel.companion.CreatedCompanionTask
import app.rianstudio.norvel.companion.Dialogue
import app.rianstudio.norvel.companion.DialogueChannel
import app.rianstudio.norvel.companion.Exchange
import app.rianstudio.norvel.companion.SavedCompanionNote
import app.rianstudio.norvel.core.ui.NorvelListDetailPane
import app.rianstudio.norvel.core.ui.NorvelWindowClass
import app.rianstudio.norvel.core.ui.ThemePreferences

class ClientShellTest {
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

    private fun visibleContains(part: String) = awaitNode(part) { it.text?.toString()?.contains(part) == true }

    private fun click(label: String) {
        val target = awaitNode("enabled $label") { n ->
            (n.text?.toString() == label || n.contentDescription?.toString() == label) &&
                generateSequence(n) { it.parent }.firstOrNull { it.isClickable }?.isEnabled == true
        }.let { n -> generateSequence(n) { it.parent }.first { it.isClickable } }
        assertTrue(target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private fun scrollAndClick(label: String) {
        val end = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < end) {
            node { n ->
                n.text?.toString() == label &&
                    generateSequence(n) { it.parent }.firstOrNull { it.isClickable }?.isEnabled == true
            }?.let { n ->
                val target = generateSequence(n) { it.parent }.first { it.isClickable }
                assertTrue(target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                return
            }
            fun scrollForward(n: AccessibilityNodeInfo?): Boolean {
                if (n == null || !n.isVisibleToUser) return false
                if (n.isScrollable && n.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return true
                for (i in 0 until n.childCount) if (scrollForward(n.getChild(i))) return true
                return false
            }
            scrollForward(automation.rootInActiveWindow)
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
    fun embeddedChatAndThreeTabAdaptiveShellWorkAcrossSections() {
        val ctx = runner.targetContext
        ThemePreferences.prefs(ctx).edit().clear().commit()
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity

        val hostId = UUID.randomUUID()
        val hostDevice = AccountDevice(hostId, "Demo Phone", true)
        val keys = AccountMemoryKeys()
        val api = AccountApi("https://127.0.0.1")
        var dialogueState = Dialogue(
            revision = 2L,
            recent = listOf(Exchange("t-1", "旧问题", "这是早期回复。")),
            enabled = true,
            summary = "已保存共同经历。",
            providerLabel = "Google AI Studio（gemini-3.8-flash）",
        )
        val channel = object : DialogueChannel {
            override suspend fun read() = dialogueState
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue {
                dialogueState = dialogueState.copy(
                    revision = revision + 2,
                    recent = dialogueState.recent + Exchange(id.toString(), question, "新页面直接回复。"),
                )
                return dialogueState
            }
            override suspend fun updateSummary(revision: Long, summary: String) = dialogueState
            override suspend fun compress(revision: Long) = dialogueState
        }
        val state = AccountSessionState(
            username = "trial-user",
            api = api,
            keys = keys,
            devices = listOf(hostDevice),
            detail = DeviceDetail(hostDevice, Instant.now(), false, null),
            registeredDevice = null,
            busy = false,
            presenceIssue = false,
            message = "",
        )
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
                        ClientShell(
                            state = state,
                            actions = actions,
                            directReview = false,
                            focusGeneration = 0,
                            companionConnect = { { channel } },
                            openPairingActivity = {},
                            tasksPane = { _, _, _, windowClass, section, sectionControls, _, onStateChanged ->
                                var picked by remember(section) { mutableStateOf<String?>(null) }
                                LaunchedEffect(picked) {
                                    onStateChanged(picked != null, if (picked != null) ({ picked = null }) else null) {}
                                }
                                NorvelListDetailPane(
                                    windowClass = windowClass,
                                    hasSelection = picked != null,
                                    listPane = {
                                        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                            sectionControls()
                                            OutlinedButton(onClick = { picked = "task-demo" }) {
                                                Text("清单项：${section.label}")
                                            }
                                        }
                                    },
                                    detailPane = {
                                        Column(Modifier.fillMaxSize().padding(16.dp)) {
                                            Text("详情正文：${picked.orEmpty()}")
                                        }
                                    },
                                    emptyDetail = {
                                        Column(Modifier.fillMaxSize().padding(16.dp)) {
                                            Text("双栏占位提示")
                                        }
                                    },
                                )
                            },
                        )
                    }
                }
            }
            // Home opens straight into full-screen embedded CompanionChatPane (no bottom nav / rail).
            visible("Demo Phone · 在线")
            visible("这是早期回复。")
            assertNull(node { it.text?.toString() == "对话" })
            visible("任务")
            visible("用户设置")
            type("直接内嵌发送")
            click("发送")
            visible("新页面直接回复。")

            click("共同经历")
            visible("已保存共同经历。")
            click("返回对话")

            // Open Tasks from top-right button and check segmented control + dual-pane detail behavior.
            click("任务")
            visible("全部任务")
            visible("复查清单")
            visible("旧笔记")
            visible("清单项：全部任务")
            click("清单项：全部任务")
            visible("详情正文：task-demo")
            if (ctx.resources.configuration.screenWidthDp >= 600) {
                visible("清单项：全部任务")
            } else {
                click("返回")
            }

            click("复查清单")
            visible("清单项：复查清单")
            click("返回")
            visible("新页面直接回复。")

            // Open User Settings from top-right button and check RianStudio settings + appearance preference.
            click("用户设置")
            visible("用户设置")
            visible("Demo Phone")
            visibleContains(hostId.toString())
            scrollAndClick("深色模式")
            assertEquals("dark", ThemePreferences.read(ctx).storageValue)
            scrollAndClick("跟随系统")
            assertEquals("system", ThemePreferences.read(ctx).storageValue)
            scrollAndClick("退出账号")
            click("返回")
            visible("新页面直接回复。")
        } finally {
            ThemePreferences.prefs(ctx).edit().clear().commit()
            api.close()
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun multiDevicePickerShowsWhenMultipleDevicesAndNoneSelected() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val dev1 = AccountDevice(UUID.randomUUID(), "客厅宿主", true)
        val dev2 = AccountDevice(UUID.randomUUID(), "书房宿主", false)
        val api = AccountApi("https://127.0.0.1")
        var pickedId: UUID? = null
        val state = AccountSessionState(
            username = "multi-user",
            api = api,
            keys = AccountMemoryKeys(),
            devices = listOf(dev1, dev2),
            detail = null,
            registeredDevice = null,
            busy = false,
            presenceIssue = false,
            message = "",
        )
        val actions = AccountSessionActions(
            refreshDevices = {},
            selectDevice = { id, _ -> pickedId = id },
            clearSelection = {},
            signOut = {},
        )
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        ClientShell(
                            state = state,
                            actions = actions,
                            directReview = false,
                            focusGeneration = 0,
                            companionConnect = { error("Unused") },
                            openPairingActivity = {},
                        )
                    }
                }
            }
            visible("选择宿主设备")
            visible("客厅宿主")
            click("书房宿主")
            assertEquals(dev2.id, pickedId)
        } finally {
            api.close()
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun dueReviewBannerInChatNavigatesToReviewListSection() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val hostDevice = AccountDevice(UUID.randomUUID(), "Demo Phone", true)
        val api = AccountApi("https://127.0.0.1")
        val channel = object : DialogueChannel {
            override suspend fun read() = Dialogue(1L, emptyList(), enabled = true, dueReviewCount = 1)
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) = read()
            override suspend fun updateSummary(revision: Long, summary: String) = read()
            override suspend fun compress(revision: Long) = read()
        }
        val state = AccountSessionState(
            username = "review-bridge-user",
            api = api,
            keys = AccountMemoryKeys(),
            devices = listOf(hostDevice),
            detail = DeviceDetail(hostDevice, Instant.now(), false, null),
            registeredDevice = null,
            busy = false,
            presenceIssue = false,
            message = "",
        )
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
                        ClientShell(
                            state = state,
                            actions = actions,
                            directReview = false,
                            focusGeneration = 0,
                            companionConnect = { { channel } },
                            openPairingActivity = {},
                            tasksPane = { _, _, _, _, section, sectionControls, _, onStateChanged ->
                                LaunchedEffect(section) { onStateChanged(false, null) {} }
                                Column(Modifier.fillMaxSize().padding(16.dp)) {
                                    sectionControls()
                                    Text("当前分区：${section.label}")
                                }
                            },
                        )
                    }
                }
            }
            visible("有 1 项复查提醒已到期")
            click("查看复查清单")
            visible("当前分区：复查清单")
        } finally {
            api.close()
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun createdTaskBannerInChatNavigatesToAllTasksSection() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val hostDevice = AccountDevice(UUID.randomUUID(), "Demo Phone", true)
        val api = AccountApi("https://127.0.0.1")
        val channel = object : DialogueChannel {
            override val supportsSaveNote = true
            override val supportsCreateTask = true
            override suspend fun read() = Dialogue(
                1L,
                listOf(Exchange("t-shell-task-1", "核对合同条款细节", "已记下合同条款核对需求。")),
                enabled = true,
            )
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) = read()
            override suspend fun updateSummary(revision: Long, summary: String) = read()
            override suspend fun compress(revision: Long) = read()
            override suspend fun prepareSaveNote() = "req-shell-note-1"
            override suspend fun commitSaveNote(requestId: String, content: String) =
                SavedCompanionNote("33333333-3333-4333-8333-333333333333", 1)
            override suspend fun createTaskFromNote(
                taskId: UUID,
                instruction: String,
                note: CompanionNoteRef,
            ) = CreatedCompanionTask(taskId.toString(), 1)
        }
        val state = AccountSessionState(
            username = "task-nav-user",
            api = api,
            keys = AccountMemoryKeys(),
            devices = listOf(hostDevice),
            detail = DeviceDetail(hostDevice, Instant.now(), false, null),
            registeredDevice = null,
            busy = false,
            presenceIssue = false,
            message = "",
        )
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
                        ClientShell(
                            state = state,
                            actions = actions,
                            directReview = false,
                            focusGeneration = 0,
                            companionConnect = { { channel } },
                            openPairingActivity = {},
                            tasksPane = { _, _, _, _, section, sectionControls, _, onStateChanged ->
                                LaunchedEffect(section) { onStateChanged(false, null) {} }
                                Column(Modifier.fillMaxSize().padding(16.dp)) {
                                    sectionControls()
                                    Text("当前分区：${section.label}")
                                }
                            },
                        )
                    }
                }
            }
            visible("已记下合同条款核对需求。")
            click("存为笔记")
            click("确认保存")
            click("转为整理任务")
            click("确认创建任务")
            click("查看任务详情")
            visible("当前分区：全部任务")
        } finally {
            api.close()
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun memoryListPaneSupportsCreatingNewNoteAndHidesWriteDuringPendingReview() {
        val ctx = runner.targetContext
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity
        val savedNotes = mutableListOf<String>()
        try {
            runner.runOnMainSync {
                activity.setContent {
                    RianTheme(product = Product.Norvel) {
                        val draftState = remember { androidx.compose.foundation.text.input.TextFieldState() }
                        var reviewLocked by remember { mutableStateOf(false) }
                        var screen by remember {
                            mutableStateOf<MemoryScreen>(
                                MemoryScreen.Page(MemoryPage(emptyList(), null, supportsSearch = false)),
                            )
                        }
                        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            when (val current = screen) {
                                is MemoryScreen.Page -> {
                                    OutlinedButton(onClick = { reviewLocked = !reviewLocked }) {
                                        Text(if (reviewLocked) "解除核对锁定" else "模拟待核对状态")
                                    }
                                    MemoryListPane(
                                        page = current.page,
                                        laterPage = false,
                                        list = {},
                                        read = {},
                                        write = if (reviewLocked) null else {
                                            { screen = MemoryScreen.Draft }
                                        },
                                        filtered = false,
                                    )
                                }
                                MemoryScreen.Draft -> MemoryDraft(
                                    draft = draftState,
                                    save = { text ->
                                        savedNotes += text
                                        screen = MemoryScreen.Committed(
                                            MutationReceipt("44444444-4444-4444-8444-444444444444", 1, false),
                                            removed = false,
                                        )
                                    },
                                    cancel = { screen = MemoryScreen.Page(MemoryPage(emptyList(), null, false)) },
                                )
                                is MemoryScreen.Committed -> MemoryCommitted(current) {
                                    screen = MemoryScreen.Page(MemoryPage(emptyList(), null, false))
                                }
                                else -> Unit
                            }
                        }
                    }
                }
            }
            // During unconfirmed review lock, "写入记忆" must be hidden.
            visible("写入记忆")
            click("模拟待核对状态")
            visible("解除核对锁定")
            assertNull(node { it.text?.toString() == "写入记忆" })
            click("解除核对锁定")
            click("写入记忆")

            visible("保存到设备")
            assertFalse(awaitNode("disabled save") { it.text?.toString() == "保存到设备" }.let { n ->
                generateSequence(n) { it.parent }.firstOrNull { it.isClickable }?.isEnabled ?: false
            })
            val field = awaitNode("note input") { it.isEditable && it.isEnabled }
            assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "  客户端直建加密笔记  ")
            }))
            click("保存到设备")
            visible("设备已保存 · 版本 1")
            visible("44444444-4444-4444-8444-444444444444")
            assertEquals(listOf("客户端直建加密笔记"), savedNotes)
            click("返回记忆列表")
            visible("写入记忆")
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun hostDeviceStatusScreenDisplaysTelemetryAndReturnsToChat() {
        val ctx = runner.targetContext
        ThemePreferences.prefs(ctx).edit().clear().commit()
        val activity = runner.startActivitySync(
            Intent(ctx, ClientAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ClientAccountActivity

        val hostId = UUID.randomUUID()
        val hostDevice = AccountDevice(hostId, "Demo Tablet", true)
        val keys = AccountMemoryKeys()
        val api = AccountApi("https://127.0.0.1")
        val channel = object : DialogueChannel {
            override suspend fun read() = Dialogue(1L, emptyList(), enabled = true)
            override suspend fun verify() = Unit
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) = read()
            override suspend fun updateSummary(revision: Long, summary: String) = read()
            override suspend fun compress(revision: Long) = read()
        }
        val status = HostDeviceStatus(
            sampledAt = 1_760_000_123_000L,
            battery = HostBatteryStatus(
                levelPercent = 82,
                charging = true,
                status = "charging",
                powerSource = "ac",
                temperatureC = 32.4,
                voltageMv = 4210,
                health = "good",
                powerSaveMode = false,
                ignoringBatteryOptimizations = true,
            ),
            network = HostNetworkStatus(
                type = "wifi",
                metered = false,
                downstreamKbps = 120_000,
                upstreamKbps = 45_000,
                wifiLinkSpeedMbps = 866,
                wifiFrequencyMhz = 5220,
                wifiRssiDbm = -48,
                wifiStandard = "wifi6",
                rxBytesPerSec = 524_288L,
                txBytesPerSec = 65_536L,
            ),
            storage = HostStorageStatus(
                totalBytes = 128L * 1024L * 1024L * 1024L,
                availableBytes = 64L * 1024L * 1024L * 1024L,
                usedBytes = 64L * 1024L * 1024L * 1024L,
            ),
            memory = HostMemoryStatus(
                totalBytes = 12L * 1024L * 1024L * 1024L,
                availableBytes = 5L * 1024L * 1024L * 1024L,
                usedBytes = 7L * 1024L * 1024L * 1024L,
                lowMemory = false,
                thresholdBytes = 256L * 1024L * 1024L,
                appHeapUsedBytes = 96L * 1024L * 1024L,
                appHeapMaxBytes = 512L * 1024L * 1024L,
            ),
            thermal = HostThermalStatus(status = "none", batteryTempC = 32.4),
            system = HostSystemStatus(
                model = "Demo Tablet",
                androidVersion = "15",
                sdkInt = 35,
                cpuCores = 8,
                uptimeMs = 93_780_000L,
                screenOn = true,
                deviceLocked = false,
                standbyActive = true,
                chargingKeepAlive = true,
                pushWakeReady = true,
            ),
        )
        val state = AccountSessionState(
            username = "telemetry-user",
            api = api,
            keys = keys,
            devices = listOf(hostDevice),
            detail = DeviceDetail(hostDevice, Instant.now(), false, null),
            registeredDevice = null,
            busy = false,
            presenceIssue = false,
            message = "",
        )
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
                        ClientShell(
                            state = state,
                            actions = actions,
                            directReview = false,
                            focusGeneration = 0,
                            companionConnect = { { channel } },
                            openPairingActivity = {},
                            fetchHostStatus = { { status } },
                        )
                    }
                }
            }
            visible("Demo Tablet · 在线")
            click("设备状态")
            visible("宿主设备状态")
            visible("82")
            visible("充电中 · 电源适配器")
            visible("Wi-Fi 6 · 5 GHz")
            visibleContains("512.0 KB/s")
            click("返回")
            visible("Demo Tablet · 在线")
            visibleContains("82% 充电中 · Wi-Fi")
        } finally {
            ThemePreferences.prefs(ctx).edit().clear().commit()
            api.close()
            runner.runOnMainSync { activity.finish() }
        }
    }
}
