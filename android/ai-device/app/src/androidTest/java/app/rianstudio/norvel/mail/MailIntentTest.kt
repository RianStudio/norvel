package app.rianstudio.norvel.mail

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import app.rianstudio.norvel.storage.*
import java.util.UUID
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import app.rianstudio.norvel.ui.DraftTaskActivity
import app.rianstudio.norvel.ui.ForegroundControls
import app.rianstudio.norvel.ui.MemoryActivity

class MailIntentTest {
    @Test fun lockedDeviceRefusesMailBeforeExternalDispatch() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck" &&
            context.getSystemService(KeyguardManager::class.java).isDeviceLocked)
        val store = DeviceStore(context)
        val task = DraftTask(UUID.randomUUID().toString(), "locked fixture", System.currentTimeMillis())
        try {
            store.openMailDraft(UUID.randomUUID(), TaskDetail(task, emptyList(), null), "fixture@example.invalid",
                "fixture/Mail", "signer", EditorPreviewTime(task.createdAt)) { _, _ -> throw AssertionError("Locked dispatch") }
            fail("Expected locked storage")
        } catch (error: StoreFailure) { assertEquals(StoreIssue.LOCKED, error.issue) }
        try {
            store.mailHistory(task.taskId, null, 8)
            fail("Expected locked mail history")
        } catch (error: StoreFailure) { assertEquals(StoreIssue.LOCKED, error.issue) }
    }

    @Test fun cancelledTaskShowsOlderMailApprovals() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck")
        val store = DeviceStore(context)
        val task = runBlocking {
            store.initialize()
            val note = checkNotNull(store.save("mail history source").latest)
            val owner = AccountTaskOwner("https://fixture.invalid/", UUID.randomUUID().toString())
            val id = UUID.randomUUID()
            store.createAccountTask(owner, id, "Mail history " + id.toString().take(8), listOf(SelectedVersion(note.memoryId, 1))) {}
            store.storeGeneratedDraft(owner, store.accountTask(owner, id) {}, "mail history draft [1]") {}
            val detail = store.localTaskDetail(id.toString())
            repeat(9) { index ->
                store.openMailDraft(UUID.randomUUID(), detail, "audit$index@example.invalid", "fixture/Mail$index", "signer",
                    EditorPreviewTime()) { _, _ -> false }
            }
            store.cancelLocalTask(id.toString())
        }
        val activity = runner.startActivitySync(Intent(context, DraftTaskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            val ui = ForegroundControls(runner.uiAutomation)
            ui.click(task.instruction)
            ui.click("查看邮件交接记录")
            ui.visible("收件人 · audit8@example.invalid")
            ui.visible("原草稿已不可用，无法核对正文")
            ui.click("更早记录")
            ui.visible("收件人 · audit0@example.invalid")
            ui.visible("fixture/Mail0")
            ui.visible("未能打开邮件应用")
            ui.click("较新记录")
            ui.visible("收件人 · audit8@example.invalid")
            ui.click("关闭记录")
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    @Test fun versionTenCalendarReceiptsSurviveInstallingMailEnabledDevice() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck" &&
            InstrumentationRegistry.getArguments().getString("verifyCalendarUpgrade") == "yes")
        val store = DeviceStore(context)
        val task = store.listLocalTasks(null, 50).single { it.instruction.startsWith("Calendar history ") }
        val history = store.calendarHistory(task.taskId, null, 20)
        assertEquals((8 downTo 0).map { "fixture/Calendar$it" }, history.map { it.receipt.component })
        assertTrue(task.cancelledAt != null)
        assertEquals("calendar history source", store.localTaskDetail(task.taskId).sources.single().content)
        assertNull(store.lastMailHandoff(task.taskId))
    }

    @Test fun ownerPreviewsRecipientAndBodyBeforeOpeningOneMailEditor() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val mode = InstrumentationRegistry.getArguments().getString("mailFixture")
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck" && mode in listOf("present", "absent", "changed", "edited", "restored", "expired", "thunderbird25"))
        val thunderbird = mode == "thunderbird25"
        if (thunderbird) {
            assertEquals(28, Build.VERSION.SDK_INT)
            assertTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
            for (radio in listOf("wifi_on", "mobile_data")) {
                assertEquals(0, Settings.Global.getInt(context.contentResolver, radio, -1))
            }
        }
        val store = DeviceStore(context)
        val id = UUID.randomUUID()
        val owner = AccountTaskOwner("https://fixture.invalid/", UUID.randomUUID().toString())
        val body = "合成采购 [1]\n?bcc=fixture&subject=文字 [1]"
        val task = runBlocking {
            store.initialize()
            val note = checkNotNull(store.save("private mail source marker").latest)
            val row = store.createAccountTask(owner, id, "Mail fixture " + id.toString().take(8), listOf(SelectedVersion(note.memoryId, 1))) {}
            store.storeGeneratedDraft(owner, store.accountTask(owner, id) {}, body) {}
            row
        }
        val activity = runner.startActivitySync(Intent(context, DraftTaskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val ui = ForegroundControls(runner.uiAutomation)
        try {
            ui.click(task.instruction)
            ui.click("用邮件打开草稿")
            if (mode == "absent") {
                ui.visible("这台设备上没有可写邮件的应用。")
                ui.click("返回")
                assertNull(runBlocking { store.lastMailHandoff(task.taskId) })
                return
            }
            val component = if (thunderbird) ComponentName("net.thunderbird.android", "com.fsck.k9.activity.MessageCompose")
                else ComponentName(context.packageName + ".test", "app.rianstudio.norvel.mail.MailFixtureActivity")
            val editor = activity.mailEditors().single { it.component == component }
            if (thunderbird) {
                assertEquals("tlJHebPbvFrBelrCcd2ync+/cjV4wjjgPDwheBE1bdE=", editor.signer)
                assertEquals("25.0", context.packageManager.getPackageInfo(component.packageName, 0).versionName)
            }
            val address = if (thunderbird) "approved@example.invalid" else "fixture@example.invalid"
            runner.runOnMainSync { assertFalse(activity.openApprovedMail(editor.copy(signer = "replaced"), address, body)) }
            val edited = "仅采购清单\n预算待确认"
            val editBody = mode in setOf("edited", "changed", "expired") || thunderbird
            fun verifyPreview(recipient: String, content: String) {
                ui.visible("收件人 · $recipient")
                ui.visible("主题 · 整理草稿")
                ui.visible(content)
            }
            fun choose(restore: Boolean = false, recipient: String = address, content: String = edited) {
                ui.fill("收件人邮箱", recipient)
                if (editBody || mode == "restored") {
                    ui.click("编辑此次邮件正文")
                    ui.fill("此次邮件正文", content)
                    if (restore) ui.click("恢复任务原稿")
                }
                ui.click(component.flattenToShortString())
                verifyPreview(recipient, if (editBody && !restore) content else body)
            }
            choose(restore = true)
            ui.click("取消")
            assertNull(runBlocking { store.lastMailHandoff(task.taskId) })
            ui.click("用邮件打开草稿")
            if (mode == "edited") {
                val previousAddress = "previous@example.invalid"
                val previousBody = "这行待更正"
                choose(recipient = previousAddress, content = previousBody)
                ui.scrollTo("返回修改", true)
                ui.click("返回修改")
                ui.visible(previousAddress)
                ui.visible(previousBody)
                assertNull(runBlocking { store.lastMailHandoff(task.taskId) })
                ui.fill("收件人邮箱", address)
                ui.fill("此次邮件正文", edited)
                ui.click(component.flattenToShortString())
                verifyPreview(address, edited)
            } else if (mode == "restored") {
                ui.fill("收件人邮箱", address)
                var button: AccessibilityNodeInfo? = ui.visible(component.flattenToShortString())
                while (button != null && !button.isClickable) button = button.parent
                ui.fill("收件人邮箱", "missing-domain")
                checkNotNull(button).performAction(AccessibilityNodeInfo.ACTION_CLICK)
                ui.visible("missing-domain")
                assertNull(ui.find(runner.uiAutomation.rootInActiveWindow, "确认打开邮件编辑器"))
                assertNull(runBlocking { store.lastMailHandoff(task.taskId) })
                choose(restore = true)
            } else choose()
            if (mode == "expired") {
                ui.visible("预览已过期，重新核对", 145_000)
                assertNull(ui.find(runner.uiAutomation.rootInActiveWindow, "确认打开邮件编辑器"))
                assertNull(runBlocking { store.lastMailHandoff(task.taskId) })
                ui.click("预览已过期，重新核对")
                ui.visible(address)
                ui.visible(edited)
                ui.click(component.flattenToShortString())
                verifyPreview(address, edited)
            }
            if (mode == "changed") {
                val source = runBlocking { store.localTaskDetail(task.taskId).sources.single() }
                runBlocking { store.correctMemory(source.memoryId, source.revision, "corrected mail source") }
                ui.scrollTo("所选来源已变化", false)
                val root = ui.scrollTo("来源已改为版本 2", true).window.root
                assertNull(ui.find(root, "确认打开邮件编辑器"))
                assertNull(ui.find(root, body))
                assertNull(runBlocking { store.lastMailHandoff(task.taskId) })
                return
            }
            ui.click("确认打开邮件编辑器")
            if (thunderbird) {
                val automation = runner.uiAutomation
                automation.serviceInfo = automation.serviceInfo.apply {
                    flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                }
                assertEquals(component.packageName, ui.visible(edited).packageName.toString())
                val root = checkNotNull(automation.rootInActiveWindow)
                fun field(id: String) = root.findAccessibilityNodeInfosByViewId(component.packageName + ":id/" + id)
                    .single().text.toString()
                assertEquals(address, field("to").trimEnd().removeSuffix(","))
                assertEquals("整理草稿", field("subject"))
                assertEquals(edited, field("message_content"))
                assertTrue(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                ui.visible("Discard message?")
                ui.click("Discard")
            } else {
                val discard = if (editBody) "Discard edited email draft" else "Discard synthetic email draft"
                ui.visible(discard, 60_000)
                ui.click(discard)
            }
            val original = runBlocking { store.localTaskDetail(task.taskId) }
            assertEquals(body, original.draft?.content)
            val receipt = checkNotNull(runBlocking { store.lastMailHandoff(task.taskId) })
            assertEquals(receipt, runBlocking { store.mailHistory(task.taskId, null, 10).single().receipt })
            assertEquals("opened", receipt.outcome)
            assertEquals(address, receipt.address)
            assertEquals(editor.signer, receipt.signer)
            val delivered = if (editBody) edited else body
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(delivered.encodeToByteArray())
            assertEquals(java.util.Base64.getEncoder().encodeToString(digest), receipt.bodyDigest)
            assertEquals(component.flattenToString(), receipt.component)
            ui.click(task.instruction)
            ui.visible("上次邮件交接 · 系统已接受打开请求")
            ui.click("查看邮件交接记录")
            ui.visible("系统已接受打开请求")
            ui.visible(if (editBody) "批准正文与原稿不同" else "批准正文与原稿一致")
            if (mode == "present") {
                val replacement = runBlocking { store.storeGeneratedDraft(owner, store.accountTask(owner, id) {}, body) {} }
                assertTrue(receipt.draftId != replacement.draftId)
                ui.visible("原草稿已不可用，无法核对正文")
            }
            ui.click("关闭记录")
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    private fun ForegroundControls.fill(label: String, value: String) {
        var node: AccessibilityNodeInfo? = visible(label)
        while (node != null && !node.isEditable) node = node.parent
        assertTrue(checkNotNull(node).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }))
    }

    @Test fun oneCancelledTaskRetainsSeparateMailAndCalendarApprovals() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck" &&
            InstrumentationRegistry.getArguments().getString("connectorFixture") == "both")
        val store = DeviceStore(context)
        val id = UUID.randomUUID()
        val savedText = "Reviewed connector fixture"
        val (task, reminder, saved) = runBlocking {
            store.initialize()
            val note = checkNotNull(store.save("Joint connector source").latest)
            val owner = AccountTaskOwner("https://fixture.invalid/", UUID.randomUUID().toString())
            val row = store.createAccountTask(owner, id, "Joint review " + id.toString().take(8),
                listOf(SelectedVersion(note.memoryId, note.revision))) {}
            val draft = store.storeGeneratedDraft(owner, store.accountTask(owner, id) {}, "仅采购清单\n预算待确认") {}
            val memory = store.saveLocalDraft(id, UUID.fromString(draft.draftId), savedText) {}
            Triple(row, store.setReminder(row, null, UUID.randomUUID(), System.currentTimeMillis() + 3_600_000), memory)
        }
        val activity = runner.startActivitySync(Intent(context, DraftTaskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val ui = ForegroundControls(runner.uiAutomation)
        val calendar = ComponentName(context.packageName + ".test", "app.rianstudio.norvel.calendar.CalendarFixtureActivity")
        val mail = ComponentName(context.packageName + ".test", "app.rianstudio.norvel.mail.MailFixtureActivity")
        val address = "fixture@example.invalid"
        fun tap(label: String, forward: Boolean = true) {
            ui.scrollTo(label, forward)
            ui.click(label)
        }
        fun leavePreviewAndReturn(confirmLabel: String) {
            val workspace = runner.startActivitySync(Intent(context, MemoryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            try {
                ui.visible(context.getString(app.rianstudio.norvel.R.string.memory_search_body))
            } finally { runner.runOnMainSync { workspace.finish() } }
            val list = ui.scrollTo(task.instruction, true).window.root
            assertNull(ui.find(list, confirmLabel))
            tap(task.instruction)
        }
        try {
            tap(task.instruction)
            tap("在日历中安排复查")
            tap(calendar.flattenToShortString())
            ui.visible("标题 · 任务复查")
            leavePreviewAndReturn("确认打开编辑器")
            assertNull(runBlocking { store.lastCalendarHandoff(task.taskId) })
            assertEquals(reminder, runBlocking { store.taskReminder(task.taskId) })
            tap("在日历中安排复查")
            tap(calendar.flattenToShortString())
            ui.visible("标题 · 任务复查")
            ui.click("确认打开编辑器")
            val discardCalendar = "Discard fixture " + reminder.dueAt
            ui.visible(discardCalendar, 60_000)
            ui.click(discardCalendar)
            assertNull(runBlocking { store.lastMailHandoff(task.taskId) })

            tap(task.instruction)
            tap("用邮件打开草稿")
            val abandonedAddress = "abandoned@example.invalid"
            val abandonedBody = "Abandoned fixture body"
            ui.fill("收件人邮箱", abandonedAddress)
            ui.click("编辑此次邮件正文")
            ui.fill("此次邮件正文", abandonedBody)
            tap(mail.flattenToShortString())
            ui.visible("收件人 · $abandonedAddress")
            ui.visible(abandonedBody)
            leavePreviewAndReturn("确认打开邮件编辑器")
            assertNull(runBlocking { store.lastMailHandoff(task.taskId) })
            tap("用邮件打开草稿")
            val fresh = ui.visible("编辑此次邮件正文").window.root
            assertNull(ui.find(fresh, abandonedAddress))
            assertNull(ui.find(fresh, abandonedBody))
            ui.fill("收件人邮箱", address)
            tap(mail.flattenToShortString())
            ui.visible("收件人 · $address")
            ui.visible("仅采购清单\n预算待确认")
            ui.click("确认打开邮件编辑器")
            ui.visible("Discard edited email draft", 60_000)
            ui.click("Discard edited email draft")

            tap(task.instruction)
            tap("取消此任务")
            ui.click("确认取消任务")
            ui.scrollTo("已取消", false)
            tap("查看日历交接记录")
            ui.visible(calendar.flattenToString())
            ui.visible("系统已接受打开请求")
            ui.click("关闭记录")
            tap("查看邮件交接记录")
            ui.visible("收件人 · $address")
            ui.visible(mail.flattenToString())
            ui.visible("系统已接受打开请求")
            ui.click("关闭记录")

            runBlocking {
                val reopened = DeviceStore(context)
                val detail = reopened.localTaskDetail(task.taskId)
                assertTrue(detail.task.cancelledAt != null)
                assertTrue(reopened.taskReminder(task.taskId)?.closedAt != null)
                assertNull(detail.draft)
                assertEquals("Joint connector source", detail.sources.single().content)
                assertEquals(savedText, reopened.getMemory(UUID.fromString(saved.memoryId)) {}.content)
                val calendarReceipt = reopened.calendarHistory(task.taskId, null, 8).single().receipt
                val mailReceipt = reopened.mailHistory(task.taskId, null, 8).single().receipt
                assertEquals(calendar.flattenToString(), calendarReceipt.component)
                assertEquals(reminder.dueAt, calendarReceipt.start)
                assertEquals(mail.flattenToString(), mailReceipt.component)
                assertEquals(address, mailReceipt.address)
                assertTrue(calendarReceipt.id != mailReceipt.id)
            }
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    @Test fun operatingSystemDeliversOnlyApprovedMailFieldsToTheIsolatedReceiver() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val mode = InstrumentationRegistry.getArguments().getString("mailFixture")
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck" && mode in listOf("present", "absent"))
        val pkg = context.packageName + ".test"
        val component = ComponentName(pkg, "app.rianstudio.norvel.mail.MailFixtureActivity")
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).setPackage(pkg)
        val pm = context.packageManager
        val match = pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).any {
            ComponentName(it.activityInfo.packageName, it.activityInfo.name) == component
        }
        if (mode == "absent") {
            assertFalse(match)
            return
        }
        assertTrue(match)
        assertEquals(PackageManager.SIGNATURE_MATCH, pm.checkSignatures(context.packageName, pkg))
        assumeTrue(!context.getSystemService(KeyguardManager::class.java).isDeviceLocked)
        val activity = runner.startActivitySync(Intent(context, DraftTaskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            runner.runOnMainSync {
                activity.startActivity(intent.setComponent(component)
                    .putExtra(Intent.EXTRA_EMAIL, arrayOf("fixture@example.invalid"))
                    .putExtra(Intent.EXTRA_SUBJECT, "整理草稿")
                    .putExtra(Intent.EXTRA_TEXT, "合成采购 [1]\n?bcc=fixture&subject=文字 [1]"))
            }
            ForegroundControls(runner.uiAutomation).click("Discard synthetic email draft")
        } finally { runner.runOnMainSync { activity.finish() } }
    }
}
