package app.rianstudio.norvel.ui

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.RectF
import android.view.MotionEvent
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.storage.listLocalTasks
import app.rianstudio.norvel.core.tasks.citationAtLineEnd

class DayMailWalkthrough {
    private val morning = "早上的决定：答复客户前先核对交期。"
    private val bulletin = "白天的网页摘录：青梧批次预计周五下午发货，运单号待补。"
    private val unrelated = "午饭资料：红枫餐厅有荔枝冰茶。"
    private val instruction = "写两行给客户的回复，先说明已核对交期，再给出青梧批次的发货时间。每行末尾标注对应来源。"
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val context = runner.targetContext
    private val ui by lazy { ForegroundControls(runner.uiAutomation) }
    private val store by lazy { DeviceStore(context) }

    private fun fill(label: String, value: String) {
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
        repeat(20) {
            var node: AccessibilityNodeInfo? = ui.visible(label)
            while (node != null && !node.isEditable) node = node.parent
            if (node?.isEnabled == true && node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return
            SystemClock.sleep(150)
        }
        error("Unable to fill $label")
    }

    private fun enter(label: String, forward: Boolean = true) {
        ui.scrollTo(label, forward)
        ui.click(label)
    }

    private fun secret(name: String): String {
        val file = File(context.filesDir, name)
        return try { file.readText().trim() } finally { check(file.delete()) }
    }

    private fun launch() {
        val intent = checkNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
        runner.startActivitySync(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }

    @Test fun prepareFromLauncher() {
        assumeTrue(context.packageName == "app.rianstudio.norvel.daymail")
        launch()
        enter("打开本机工作区")
        enter("初始化设备")
        for (note in listOf(morning, bulletin, unrelated)) {
            ui.scrollTo("记忆内容", false)
            fill("记忆内容", note)
            enter("保存记忆")
            ui.scrollTo(note, true)
        }
        enter("管理记忆")
        enter("整理任务")
        enter("新建整理任务")
        fill("整理要求", instruction)
        enter(morning)
        enter(bulletin, false)
        enter("确认创建任务", false)
        ui.visible(instruction)
        val task = runBlocking { store.listLocalTasks(null, 10).single() }
        val detail = runBlocking { store.localTaskDetail(task.taskId) }
        assertEquals(setOf(morning, bulletin), detail.sources.map { it.content }.toSet())
        assertNull(detail.draft)
    }

    @Test fun pasteBulletinIntoWorkspace() {
        assumeTrue(context.packageName == "app.rianstudio.norvel.daymail")
        launch()
        enter("打开本机工作区")
        ui.scrollTo("记忆内容", false)
        var field: AccessibilityNodeInfo? = ui.visible("记忆内容")
        while (field != null && !field.isEditable) field = field.parent
        val input = checkNotNull(field)
        assertTrue(input.performAction(AccessibilityNodeInfo.ACTION_FOCUS))
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        assumeTrue("Preserve the device owner's clipboard", !clipboard.hasPrimaryClip())
        val label = "daymail-" + UUID.randomUUID()
        val text = "交期更新：第二批改为下周一发货。"
        try {
            clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
            assertTrue(input.performAction(AccessibilityNodeInfo.ACTION_PASTE))
            ui.visible(text)
            enter("保存记忆")
            ui.scrollTo(text, true)
            assertEquals(text, runBlocking { store.listLocalMemories(null, 2, text).items.single().content })
            runner.sendStatus(1, Bundle().apply { putString("dayMailPaste", "verified") })
        } finally {
            if (clipboard.primaryClipDescription?.label == label) clipboard.clearPrimaryClip()
        }
    }

    @Test fun generateOnDevice() {
        assumeTrue(context.packageName == "app.rianstudio.norvel.daymail" &&
            InstrumentationRegistry.getArguments().getString("liveDraft") == "yes")
        launch()
        fill("用户名", secret("day-user"))
        fill("密码", secret("day-password"))
        enter("登录并登记本机")
        enter("归入本机整理任务")
        enter(instruction)
        enter("确认归入")
        ui.visible("所选任务已归入当前账号")
        enter("生成整理草稿")
        fill("DeepSeek API Key", secret("day-key"))
        enter("启用本次会话")
        enter(instruction)
        ui.visible("草稿已保存，可在任务详情查看", 110_000)
        val task = runBlocking { store.listLocalTasks(null, 10).single() }
        val detail = runBlocking { store.localTaskDetail(task.taskId) }
        val draft = checkNotNull(detail.draft)
        val line = draft.content.lines().first { it.contains("周五下午") || it.contains("星期五下午") }
        val sources = checkNotNull(citationAtLineEnd(line, detail.sources.size)).numbers.map { detail.sources[it - 1] }
        assertTrue(sources.any { it.content == bulletin && it.revision == 1 })
        assertFalse(draft.content.contains("红枫") || draft.content.contains("荔枝"))
        assertNull(draft.savedMemoryId)
        enter("查看这份草稿")
        ui.visible("任务编号 ${task.taskId}")
        ui.scrollTo(draft.content, true)
        val citationOffset = draft.content.indexOf(line) + line.lastIndexOf('[') + 1
        tapCharacter(draft.content, citationOffset)
        ui.visible("引用的笔记")
        ui.visible(bulletin)
        val sourceNumber = detail.sources.indexOfFirst { it.content == bulletin } + 1
        ui.visible("来源 [$sourceNumber] · 版本 1")
        ui.click("关闭")
        val decision = "青梧批次预计周五下午发货，等运单号确认后再回复客户。"
        enter("审阅并保存为记忆")
        fill("记忆内容", decision)
        ui.click("确认保存")
        ui.scrollTo("草稿已存为记忆", false)
        val saved = runBlocking { store.localTaskDetail(task.taskId).draft?.savedMemoryId }
        assertEquals(decision, runBlocking { store.getMemory(UUID.fromString(saved)) {}.content })
        verifyMailHandoff(task.taskId, draft.content)
    }

    private fun verifyMailHandoff(taskId: String, original: String) {
        val editor = "net.thunderbird.android/com.fsck.k9.activity.MessageCompose"
        val address = "approved@example.invalid"
        val edited = original.lines().filter { it.isNotBlank() }
            .joinToString("\n") { it.substringBeforeLast('[').trimEnd() } + "\n运单号确认后再告知您。"
        enter("用邮件打开草稿")
        fill("收件人邮箱", address)
        enter("编辑此次邮件正文")
        fill("此次邮件正文", edited)
        enter(editor)
        ui.visible("收件人 · $address")
        ui.visible(edited)
        ui.click("取消")
        assertNull(runBlocking { store.lastMailHandoff(taskId) })
        enter("用邮件打开草稿")
        fill("收件人邮箱", address)
        enter("编辑此次邮件正文")
        fill("此次邮件正文", edited)
        enter(editor)
        ui.visible("主题 · 整理草稿")
        ui.visible(edited)
        ui.click("确认打开邮件编辑器")
        acceptOneTimeEditorPrompt(edited)
        val automation = runner.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        assertEquals("net.thunderbird.android", ui.visible(edited).packageName.toString())
        val root = checkNotNull(automation.rootInActiveWindow)
        fun field(id: String) = root.findAccessibilityNodeInfosByViewId("net.thunderbird.android:id/$id").single().text.toString()
        assertEquals(address, field("to").trimEnd().removeSuffix(","))
        assertEquals("整理草稿", field("subject"))
        assertEquals(edited, field("message_content"))
        assertTrue(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
        ui.visible("Discard message?")
        ui.click("Discard")
        ui.visible("任务编号 $taskId")
        val receipt = checkNotNull(runBlocking { store.lastMailHandoff(taskId) })
        assertEquals("opened", receipt.outcome)
        assertEquals(address, receipt.address)
        assertEquals(Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(edited.encodeToByteArray())), receipt.bodyDigest)
        assertEquals(original, runBlocking { store.localTaskDetail(taskId).draft?.content })
    }
    // Some devices ask for a second, system-owned confirmation on the app switch.
    private fun acceptOneTimeEditorPrompt(edited: String) {
        val until = SystemClock.elapsedRealtime() + 20_000
        while (SystemClock.elapsedRealtime() < until) {
            val root = runner.uiAutomation.rootInActiveWindow
            if (root?.packageName == "net.thunderbird.android" && ui.find(root, edited) != null) return
            if (root?.packageName == "android" && ui.find(root, "总是允许") != null &&
                ui.find(root, "打开") != null && ui.find(root, "取消") != null) {
                ui.click("打开")
                return
            }
            SystemClock.sleep(200)
        }
    }

    private fun tapCharacter(text: String, offset: Int) {
        val node = ui.visible(text)
        val key = AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY
        assertTrue(node.refreshWithExtraData(key, Bundle().apply {
            putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, offset)
            putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, 1)
        }))
        @Suppress("DEPRECATION")
        val rect = checkNotNull(node.extras.getParcelableArray(key)?.firstOrNull() as? RectF)
        tapScreen(rect.centerX(), rect.centerY())
    }

    private fun tapScreen(x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            try { assertTrue(runner.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
        }
    }

}
