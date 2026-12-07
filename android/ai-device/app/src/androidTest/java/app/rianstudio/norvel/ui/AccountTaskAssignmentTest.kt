package app.rianstudio.norvel.ui

import android.content.Intent
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import app.rianstudio.norvel.chat.GenerationStopped
import app.rianstudio.norvel.chat.ModelEvent
import app.rianstudio.norvel.chat.TaskDraftRuns
import app.rianstudio.norvel.chat.TextModel
import app.rianstudio.norvel.chat.draftPreview
import app.rianstudio.norvel.chat.generateTaskDraft
import app.rianstudio.norvel.storage.currentInstruction
import app.rianstudio.norvel.storage.AccountTaskOwner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import app.rianstudio.norvel.storage.TaskChange
import app.rianstudio.norvel.storage.cancelLocalTask
import app.rianstudio.norvel.storage.listLocalTasks
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.storage.RECEIPT_WINDOW_MS
import app.rianstudio.norvel.storage.MutationKind
import app.rianstudio.norvel.storage.MemoryMutation
import app.rianstudio.norvel.storage.SelectedVersion
import java.io.File
import java.util.UUID

class AccountTaskAssignmentTest {
    @Test fun sameNameDevicesCanBeSelectedByTheirAccountNumbers() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck" && args.containsKey("directoryFixtureUser"))
        val marker = checkNotNull(args.getString("deviceMarker"))
        require(marker in setOf("Alpha", "Beta"))
        val store = DeviceStore(context)
        runBlocking {
            store.initialize()
            store.save("Directory fixture $marker")
        }
        val activity = runner.startActivitySync(Intent(context, DeviceAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val ui = ForegroundControls(runner.uiAutomation)
        try {
            fill(ui, "用户名", checkNotNull(args.getString("directoryFixtureUser")))
            fill(ui, "密码", checkNotNull(args.getString("fixturePassword")))
            ui.click("登录并登记本机")
            ui.click("我的")
            ui.visible("本机已登记到此账号")
            fun rename(value: String) {
                ui.click("修改本机名称")
                fill(ui, "本机名称", value)
                ui.visible(value)
                ui.click("保存名称")
                ui.visible("修改本机名称")
                ui.visible(value)
            }
            rename("Directory twins")
            ui.click("查看设备编号")
            ui.visible("收起设备编号")
            fun number(node: AccessibilityNodeInfo?): String? {
                if (node == null || !node.isVisibleToUser) return null
                val text = node.text?.toString().orEmpty()
                if (text.startsWith("设备编号 ")) return UUID.fromString(text.removePrefix("设备编号 ")).toString()
                for (i in 0 until node.childCount) number(node.getChild(i))?.let { return it }
                return null
            }
            val id = checkNotNull(number(runner.uiAutomation.rootInActiveWindow))
            runner.sendStatus(1, Bundle().apply { putString("fixtureRegistration", id) })
            val token = checkNotNull(args.getString("clientDone"))
            if (marker == "Alpha") {
                runBlocking { awaitFixtureSignal(context, "rename-device-", token, 360_000) }
                rename("Directory renamed")
                ui.visible("设备编号 $id")
                runner.sendStatus(1, Bundle().apply { putString("fixtureName", "renamed") })
            }
            runBlocking { awaitFixtureSignal(context, "queue-finished-", token, 360_000) }
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    @Test fun retryRegistrationWithOriginalIdentityAfterLocalStorageReturns() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck" && args.containsKey("registrationFixtureUser"))
        val store = DeviceStore(context)
        val (installation, note) = runBlocking {
            store.initialize().identity.deviceId to checkNotNull(store.save("Registration recovery note").latest)
        }
        val held = File(store.databaseFile.parentFile, "held-${UUID.randomUUID()}.db")
        val activity = runner.startActivitySync(Intent(context, DeviceAccountActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val ui = ForegroundControls(runner.uiAutomation)
        try {
            assertTrue(store.databaseFile.renameTo(held))
            fill(ui, "用户名", checkNotNull(args.getString("registrationFixtureUser")))
            fill(ui, "密码", checkNotNull(args.getString("fixturePassword")))
            ui.click("登录并登记本机")
            ui.visible("账号已登录，本机尚未登记。")
            ui.visible(context.getString(app.rianstudio.norvel.R.string.storage_unavailable))
            ui.visible("重新登记本机")
            assertNull(ui.find(runner.uiAutomation.rootInActiveWindow, "归入本机整理任务"))
            assertTrue(!store.databaseFile.exists())
            runner.sendStatus(1, Bundle().apply {
                putString("registrationFixture", "pending")
                putString("fixtureInstallation", installation)
            })
            args.getString("registrationFixtureDone")?.let { flag ->
                runBlocking { awaitFixtureSignal(context, "registration-checked-", flag) }
            }
            // Simulate a user pausing on the recovery screen before retrying registration.
            runBlocking { delay(5_000) }
            assertTrue(held.renameTo(store.databaseFile))
            assertEquals(installation, runBlocking { store.installationId() })
            ui.click("重新登记本机")
            ui.click("我的")
            ui.visible("本机已登记到此账号")
            ui.click("记忆")
            ui.scrollTo("归入本机整理任务", true)
            ui.click("归入本机整理任务")
            ui.visible("没有待归入的本机任务")
            runBlocking {
                assertEquals(installation, store.installationId())
                assertEquals(note.content, store.getMemory(UUID.fromString(note.memoryId)) {}.content)
            }
        } finally {
            runner.runOnMainSync { activity.finish() }
            if (held.exists()) check(!store.databaseFile.exists() && held.renameTo(store.databaseFile))
        }
    }

    @Test fun confirmOneLocalTaskForAuthenticatedDeviceRegistration() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val args = InstrumentationRegistry.getArguments()
        val fixtureUser = args.getString("assignmentFixtureUser") ?: "task-owner"
        assumeTrue(args.containsKey("fixturePassword") && (context.packageName == "app.rianstudio.norvel.taskcheck" ||
            (context.packageName == "app.rianstudio.norvel.remindercheck" && args.containsKey("assignmentFixtureUser"))))
        val store = DeviceStore(context)
        val chosen = runBlocking {
            store.initialize()
            val source = checkNotNull(store.save("Fixture selected source").latest)
            val refs = listOf(SelectedVersion(source.memoryId, source.revision))
            store.createLocalTask(UUID.randomUUID(), "Unassigned fixture", refs)
            val corrected = checkNotNull(store.save("Before assignment correction").latest)
            val deleted = checkNotNull(store.save("Before assignment deletion").latest)
            store.save("Unselected assignment note")
            store.createLocalTask(UUID.randomUUID(), "Assign this fixture", refs +
                listOf(corrected, deleted).map { SelectedVersion(it.memoryId, it.revision) })
        }
        val activity = runner.startActivitySync(Intent(context, DeviceAccountActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val ui = ForegroundControls(runner.uiAutomation)
        try {
            fill(ui, "用户名", fixtureUser)
            fill(ui, "密码", checkNotNull(args.getString("fixturePassword")))
            ui.click("登录并登记本机")
            ui.click("记忆")
            ui.scrollTo("归入本机整理任务", true)
            ui.click("归入本机整理任务")
            ui.click("Assign this fixture")
            ui.visible("账号  $fixtureUser")
            ui.click("查看选定来源")
            ui.scrollTo("Before assignment correction", true)
            runBlocking {
                val sources = store.localTaskDetail(chosen.taskId).sources
                val corrected = sources.single { it.content == "Before assignment correction" }
                store.correctMemory(corrected.memoryId, 1, "Replacement stays on device")
                val deleted = sources.single { it.content == "Before assignment deletion" }
                val client = UUID.randomUUID()
                val ticket = store.prepareMutation(client, MutationKind.DELETE) {}
                store.mutateMemory(client, UUID.fromString(ticket.requestId), MemoryMutation.Delete(UUID.fromString(deleted.memoryId))) {}
            }
            val remaining = runBlocking { store.localTaskDetail(chosen.taskId).sources }
            assertEquals(3, remaining.size)
            assertEquals(listOf("Fixture selected source"), remaining.mapNotNull { it.content })
            ui.scrollTo("收起选定来源", false)
            ui.scrollTo("来源已改为版本 2", true)
            ui.scrollTo("收起选定来源", false)
            ui.scrollTo("来源已删除", true)
            ui.scrollTo("收起选定来源", false)
            ui.click("收起选定来源")
            ui.click("关闭")
            assertNull(runBlocking { store.localTaskDetail(chosen.taskId).task.assignedAt })
            ui.click("归入本机整理任务")
            ui.click("Assign this fixture")
            ui.visible("整理要求版本 1")
            runBlocking { store.changeLocalTask(UUID.fromString(chosen.taskId), 1, TaskChange.Revise("Updated assignment fixture")) {} }
            ui.click("确认归入")
            ui.visible("任务或归属已变化，请重新核对。")
            assertNull(runBlocking { store.localTaskDetail(chosen.taskId).task.assignedAt })
            ui.click("重新核对")
            ui.click("Updated assignment fixture")
            ui.visible("整理要求版本 2")
            ui.click("确认归入")
            ui.visible("所选任务已归入当前账号")
            val assigned = runBlocking { store.localTaskDetail(chosen.taskId).task }
            assertNotNull(assigned.ownerRegistration)
            assertNotNull(assigned.assignedAt)
            assertEquals("Unassigned fixture", runBlocking { store.unassignedLocalTasks(null, 10).single().instruction })
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    @Test fun localAndAccountTaskListsSearchTheCurrentInstruction() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck" && args.containsKey("taskSearchUser"))
        val store = DeviceStore(context)
        val anchor = UUID.randomUUID()
        val refs = runBlocking {
            store.initialize()
            val source = checkNotNull(store.save("SearchTask private source").latest)
            listOf(SelectedVersion(source.memoryId, 1)).also {
                store.createLocalTask(anchor, "ArchiveFixtureOld", it)
                store.createLocalTask(UUID.randomUUID(), "RoomTask local only", it)
            }
        }
        val activity = runner.startActivitySync(Intent(context, DeviceAccountActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val ui = ForegroundControls(runner.uiAutomation)
        try {
            fill(ui, "用户名", checkNotNull(args.getString("taskSearchUser")))
            fill(ui, "密码", checkNotNull(args.getString("fixturePassword")))
            ui.click("登录并登记本机")
            ui.click("记忆")
            ui.scrollTo("归入本机整理任务", true)
            ui.click("归入本机整理任务")
            ui.click("ArchiveFixtureOld")
            ui.click("确认归入")
            ui.visible("所选任务已归入当前账号")
            runBlocking {
                val row = store.localTaskDetail(anchor.toString()).task
                val owner = AccountTaskOwner(checkNotNull(row.ownerOrigin), checkNotNull(row.ownerRegistration))
                store.changeLocalTask(anchor, 1, TaskChange.Revise("RoomTask updated")) {}
                if (args.getString("taskPageFixture") == "three") repeat(10) { index ->
                    store.createAccountTask(owner, UUID.randomUUID(), "RoomTask earlier " + (index + 1), refs) {}
                }
                repeat(11) { index ->
                    val id = UUID.randomUUID()
                    val changed = if (index == 8) checkNotNull(store.save("TaskSummary old source").latest) else null
                    val selection = changed?.let { listOf(SelectedVersion(it.memoryId, it.revision)) } ?: refs
                    store.createAccountTask(owner, id, "RoomTask " + (index + 1).toString().padStart(2, '0'), selection) {}
                    if (changed != null) store.correctMemory(changed.memoryId, changed.revision, "TaskSummary new source")
                    if (index == 6 || index >= 9) {
                        val draft = store.storeGeneratedDraft(owner, store.accountTask(owner, id) {}, "TaskSummary draft [1]") {}
                        if (index == 6) {
                            val saved = store.saveLocalDraft(id, UUID.fromString(draft.draftId), "Removed result") {}
                            val client = UUID.randomUUID()
                            val ticket = store.prepareMutation(client, MutationKind.DELETE) {}
                            store.mutateMemory(client, UUID.fromString(ticket.requestId),
                                MemoryMutation.Delete(UUID.fromString(saved.memoryId))) {}
                        }
                        if (index == 10) store.saveLocalDraft(id, UUID.fromString(draft.draftId), "TaskSummary saved") {}
                    }
                    if (index == 0) store.cancelLocalTask(id.toString())
                }
            }
            for (label in listOf("打开本机工作区", "管理记忆", "整理任务")) {
                ui.scrollTo(label, true)
                ui.click(label)
            }
            ui.scrollTo("草稿已存为记忆", true)
            ui.scrollTo("草稿待审阅", true)
            ui.scrollTo("所选来源已变化", true)
            ui.scrollTo("搜索整理要求或完整任务编号", false)
            fill(ui, "搜索整理要求或完整任务编号", "archivefixtureold")
            ui.click("搜索任务")
            ui.scrollTo("没有匹配的任务", true)
            ui.scrollTo("搜索整理要求或完整任务编号", false)
            fill(ui, "搜索整理要求或完整任务编号", "LOCAL ONLY")
            ui.click("搜索任务")
            ui.scrollTo("RoomTask local only", true)
            ui.click("RoomTask local only")
            ui.visible("修改整理要求")
            ui.click("返回")
            ui.scrollTo("清除搜索", true)
            ui.visible("LOCAL ONLY")
            val observeFilter = args.getString("observeFilter") == "true"
            if (observeFilter) {
                fill(ui, "搜索整理要求或完整任务编号", "RoomTask 07")
                ui.click("搜索任务")
                ui.scrollTo("曾存为记忆，记忆已删除", true)
            }
            runner.sendStatus(1, Bundle().apply { putString("taskSearchFixture", "ready") })
            runBlocking { awaitClientReceipt(context, args) }
            if (observeFilter) {
                ui.scrollTo("没有匹配的任务", true)
                ui.scrollTo("清除搜索", false)
                ui.visible("RoomTask 07")
            }
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    @Test fun ownerAndClientKeepTheFirstConfirmedInstructionForEachVersion() = runConcurrentTaskChange(cancel = false)

    @Test fun ownerCanOnlyCancelTheTaskRevisionTheyReviewed() = runConcurrentTaskChange(cancel = true)

    private fun runConcurrentTaskChange(cancel: Boolean) {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck" && args.containsKey("reviseFixtureUser"))
        val store = DeviceStore(context)
        val id = UUID.randomUUID()
        val token = checkNotNull(args.getString("clientDone"))
        val initial = "RevisionFixtureInitial"
        val source = runBlocking {
            store.initialize()
            val note = checkNotNull(store.save("RevisionFixtureNote").latest)
            store.createLocalTask(id, initial, listOf(SelectedVersion(note.memoryId, 1)))
            note
        }
        val activity = runner.startActivitySync(Intent(context, DeviceAccountActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val ui = ForegroundControls(runner.uiAutomation)
        try {
            fill(ui, "用户名", checkNotNull(args.getString("reviseFixtureUser")))
            fill(ui, "密码", checkNotNull(args.getString("fixturePassword")))
            ui.click("登录并登记本机")
            ui.click("记忆")
            ui.scrollTo("归入本机整理任务", true)
            ui.click("归入本机整理任务")
            ui.click(initial)
            ui.click("确认归入")
            ui.visible("所选任务已归入当前账号")
            val (saved, reminder) = runBlocking {
                val detail = store.localTaskDetail(id.toString())
                val owner = AccountTaskOwner(checkNotNull(detail.task.ownerOrigin), checkNotNull(detail.task.ownerRegistration))
                val draft = store.storeGeneratedDraft(owner, detail, "RevisionFixtureDraft [1]") {}
                store.saveLocalDraft(id, UUID.fromString(draft.draftId), "RevisionFixtureSaved") {} to
                    store.setReminder(detail.task, null, UUID.randomUUID(), System.currentTimeMillis() + 3_600_000)
            }
            fun status(stage: String) = runner.sendStatus(1, Bundle().apply { putString("revisionFixture", stage) })
            for (label in listOf("打开本机工作区", "管理记忆", "整理任务", initial)) {
                ui.scrollTo(label, forward = true)
                ui.click(label)
            }
            if (cancel) {
                fun openCancel() {
                    ui.scrollTo("取消此任务", true)
                    ui.click("取消此任务")
                    ui.visible("取消这项任务？")
                }
                openCancel()
                ui.click("返回")
                runBlocking {
                    assertNotNull(store.localTaskDetail(id.toString()).draft)
                    assertEquals(reminder, store.taskReminder(id.toString()))
                }
                openCancel()
                ui.visible(initial)
                status("device-editing")
                runBlocking {
                    awaitFixtureSignal(context, "client-revised-", token)
                    val edited = store.localTaskDetail(id.toString())
                    val owner = AccountTaskOwner(checkNotNull(edited.task.ownerOrigin), checkNotNull(edited.task.ownerRegistration))
                    store.storeGeneratedDraft(owner, edited, "RevisionReplacementDraft [1]") {}
                }
                ui.click("确认取消任务")
                ui.scrollTo("整理要求或任务状态已改变，请核对当前任务。", false)
                ui.visible("RevisionClientSaved")
                runBlocking {
                    val current = store.localTaskDetail(id.toString())
                    assertNull(current.task.cancelledAt)
                    assertEquals("RevisionReplacementDraft [1]", current.draft?.content)
                    assertEquals(reminder, store.taskReminder(id.toString()))
                }
                openCancel()
                ui.visible("RevisionClientSaved")
                ui.click("确认取消任务")
                ui.scrollTo("已取消", false)
                status("device-committed")
                runBlocking {
                    awaitClientReceipt(context, args)
                    val current = store.localTaskDetail(id.toString())
                    assertNotNull(current.task.cancelledAt)
                    assertNull(current.draft)
                    assertEquals(source.memoryId, current.sources.single().memoryId)
                    assertEquals("RevisionFixtureSaved", store.getMemory(UUID.fromString(saved.memoryId)) {}.content)
                    assertNotNull(store.taskReminder(id.toString())?.closedAt)
                }
                return
            }
            ui.click("修改整理要求")
            fill(ui, "整理要求", "RevisionDeviceStale")
            status("device-editing")
            runBlocking { awaitFixtureSignal(context, "client-revised-", token) }
            ui.click("保存整理要求")
            ui.visible("整理要求或任务状态已改变，请核对当前任务。")
            ui.visible("RevisionClientSaved")
            ui.click("修改整理要求")
            fill(ui, "整理要求", "RevisionDeviceFinal")
            status("device-ready")
            runBlocking { awaitFixtureSignal(context, "client-editing-", token) }
            ui.click("保存整理要求")
            ui.visible("RevisionDeviceFinal")
            status("device-committed")
            runBlocking {
                awaitClientReceipt(context, args)
                val detail = store.localTaskDetail(id.toString())
                assertEquals(3, detail.task.instructionRevision)
                assertEquals("RevisionDeviceFinal", detail.task.currentInstruction)
                assertEquals(source.memoryId, detail.sources.single().memoryId)
                assertNull(detail.draft)
                assertEquals("RevisionFixtureSaved", store.getMemory(UUID.fromString(saved.memoryId)) {}.content)
                assertEquals(reminder, store.taskReminder(id.toString()))
            }
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    @Test fun generationPickerRejectsAChangedDraftBeforeCallingTheProvider() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck" && args.containsKey("pickerFixtureUser"))
        val store = DeviceStore(context)
        val id = UUID.randomUUID()
        val twin = UUID.randomUUID()
        val instruction = "Picker preview fixture"
        runBlocking {
            store.initialize()
            val note = checkNotNull(store.save("Picker selected source").latest)
            store.createLocalTask(id, instruction, listOf(SelectedVersion(note.memoryId, note.revision)))
        }
        val activity = runner.startActivitySync(Intent(context, DeviceAccountActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val ui = ForegroundControls(runner.uiAutomation)
        try {
            fill(ui, "用户名", checkNotNull(args.getString("pickerFixtureUser")))
            fill(ui, "密码", checkNotNull(args.getString("fixturePassword")))
            ui.click("登录并登记本机")
            ui.click("记忆")
            ui.scrollTo("归入本机整理任务", true)
            ui.click("归入本机整理任务")
            ui.click(instruction)
            ui.click("确认归入")
            ui.visible("所选任务已归入当前账号")
            runBlocking {
                val detail = store.localTaskDetail(id.toString())
                val owner = AccountTaskOwner(checkNotNull(detail.task.ownerOrigin), checkNotNull(detail.task.ownerRegistration))
                val note = checkNotNull(store.save("Picker second selected source").latest)
                val source = detail.sources.single()
                store.createAccountTask(owner, twin, instruction, listOf(SelectedVersion(source.memoryId, source.revision),
                    SelectedVersion(note.memoryId, note.revision))) {}
            }
            ui.click("生成整理草稿")
            fill(ui, "DeepSeek API Key", "sk-" + "0".repeat(32))
            ui.click("启用本次会话")
            ui.visible("首次生成")
            fill(ui, "搜索整理要求或完整任务编号", "no such fixture")
            ui.click("搜索任务")
            ui.visible("没有匹配的可生成任务")
            fill(ui, "搜索整理要求或完整任务编号", twin.toString().uppercase())
            ui.click("搜索任务")
            ui.visible("任务编号 $twin")
            ui.visible("已选 2 条来源")
            assertNull(ui.find(runner.uiAutomation.rootInActiveWindow, "任务编号 $id"))
            fill(ui, "搜索整理要求或完整任务编号", "PICKER")
            ui.click("搜索任务")
            ui.visible("首次生成")
            ui.scrollTo("任务编号 $twin", true)
            ui.scrollTo("已选 2 条来源", true)
            ui.scrollTo("任务编号 $id", true)
            ui.scrollTo("已选 1 条来源", true)
            val draft = runBlocking {
                val detail = store.localTaskDetail(id.toString())
                val owner = AccountTaskOwner(checkNotNull(detail.task.ownerOrigin), checkNotNull(detail.task.ownerRegistration))
                store.storeGeneratedDraft(owner, detail, "Picker draft [1]") {}
            }
            fun refuseStale() {
                ui.scrollTo("任务编号 $id", true)
                ui.click("任务编号 $id")
                ui.visible("任务、来源或草稿已变化，请重新读取任务。")
                ui.click("重新读取任务")
            }
            refuseStale()
            ui.scrollTo("重新生成 · 替换待审阅草稿", true)
            runBlocking { store.saveLocalDraft(id, UUID.fromString(draft.draftId), "Picker final") {} }
            refuseStale()
            ui.scrollTo("重新生成 · 原草稿已存为记忆", true)
            runBlocking {
                val other = store.localTaskDetail(twin.toString())
                assertEquals(2, other.sources.size)
                assertNull(other.draft)
                assertNull(other.task.cancelledAt)
                store.cancelLocalTask(twin.toString())
                store.cancelLocalTask(id.toString())
            }
            refuseStale()
            ui.visible("没有匹配的可生成任务")
            ui.click("清除搜索")
            ui.visible("没有可生成草稿的任务")
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    /** Opt-in acceptance on the isolated test APK. Consume the private fixture before any model request. */
    @Test fun generateCitedProcurementDraftWithConfiguredProvider() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(context.packageName == "app.rianstudio.norvel.taskcheck" && args.getString("liveDraft") == "yes")
        val file = java.io.File(context.filesDir, "draft-test-key")
        val secret = try { file.readText().trim() } finally { check(file.delete()) }
        val store = DeviceStore(context)
        val instruction = "按房间列出要采购的物品和数量，每行引用来源序号"
        val task = runBlocking {
            store.initialize()
            val kitchen = checkNotNull(store.save("厨房采购两盏吸顶灯。").latest)
            val bedroom = checkNotNull(store.save("卧室采购三支灯泡。").latest)
            store.save("未选择的测试笔记")
            store.createLocalTask(UUID.randomUUID(), instruction,
                listOf(kitchen, bedroom).map { SelectedVersion(it.memoryId, it.revision) })
        }
        val activity = runner.startActivitySync(Intent(context, DeviceAccountActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val ui = ForegroundControls(runner.uiAutomation)
        try {
            fill(ui, "用户名", "task-owner")
            fill(ui, "密码", checkNotNull(args.getString("fixturePassword")))
            ui.click("登录并登记本机")
            ui.click("记忆")
            ui.scrollTo("归入本机整理任务", true)
            ui.click("归入本机整理任务")
            ui.click(instruction)
            ui.click("确认归入")
            ui.visible("所选任务已归入当前账号")
            ui.click("生成整理草稿")
            fill(ui, "DeepSeek API Key", secret)
            ui.click("启用本次会话")
            ui.click(instruction)
            ui.visible("草稿已保存，可在任务详情查看", 110_000)
            val detail = runBlocking { store.localTaskDetail(task.taskId) }
            val draft = checkNotNull(detail.draft).content
            assertTrue(draft.contains("吸顶灯") && draft.contains("灯泡"))
            assertTrue(draft.contains("[1]") && draft.contains("[2]"))
            assertTrue(!draft.contains("未选择的测试笔记"))
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    @Test fun clientReviewsAndSavesARealDeviceGeneratedProcurementDraft() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck" &&
            args.getString("liveClientProcurement") == "yes")
        val file = java.io.File(context.filesDir, "draft-test-key")
        val secret = try { file.readText().trim() } finally { check(file.delete()) }
        val token = checkNotNull(args.getString("clientDone"))
        val store = DeviceStore(context)
        val initial = "List the shopping items"
        val instruction = "Group by room. Keep each SKU and quantity. Cite every item."
        val finalText = "ReviewedMarketList kitchen 2 SKU-AM17 and bedroom 3 SKU-BL23"
        val sources = runBlocking {
            store.initialize()
            check(store.listLocalMemories(null, 10).items.isEmpty())
            val selected = listOf("Kitchen needs 2 units of SKU-AM17", "Bedroom needs 3 units of SKU-BL23")
                .map { checkNotNull(store.save(it).latest).memoryId }
            store.save("MarketUnselectedFixture SKU-ZZ90")
            selected
        }
        val activity = runner.startActivitySync(Intent(context, DeviceAccountActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val ui = ForegroundControls(runner.uiAutomation)
        try {
            fill(ui, "用户名", checkNotNull(args.getString("fixtureUser")))
            fill(ui, "密码", checkNotNull(args.getString("fixturePassword")))
            ui.click("登录并登记本机")
            ui.click("记忆")
            ui.scrollTo("生成整理草稿", true)
            ui.visible("生成整理草稿")
            runner.sendStatus(1, Bundle().apply { putString("procurementFixture", "registered") })
            runBlocking { awaitFixtureSignal(context, "begin-model-", token) }
            val request = runBlocking {
                val row = store.listLocalTasks(null, 10).single { it.instruction == initial }
                assertEquals(instruction, row.currentInstruction)
                assertEquals(2, row.instructionRevision)
                val detail = store.localTaskDetail(row.taskId)
                assertEquals(sources.toSet(), detail.sources.map { it.memoryId }.toSet())
                assertTrue(detail.sources.all { it.revision == 1 && it.content != null })
                assertNull(detail.draft)
                row
            }
            ui.click("生成整理草稿")
            fill(ui, "DeepSeek API Key", secret)
            ui.click("启用本次会话")
            ui.visible("首次生成")
            ui.click(instruction)
            ui.visible("草稿已保存，可在任务详情查看", 120_000)
            ui.click("停用草稿云推理")
            val draft = runBlocking { checkNotNull(store.localTaskDetail(request.taskId).draft) }
            assertNull(draft.savedMemoryId)
            assertTrue("SKU-AM17" in draft.content && "SKU-BL23" in draft.content && "SKU-ZZ90" !in draft.content)
            assertEquals(setOf(1, 2), app.rianstudio.norvel.core.tasks.draftCitations(draft.content, 2).flatMap { it.numbers }.toSet())
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(draft.content.encodeToByteArray())
            runner.sendStatus(1, Bundle().apply {
                putString("procurementDigest", android.util.Base64.encodeToString(digest, android.util.Base64.NO_WRAP))
            })
            runBlocking { awaitClientReceipt(context, args) }
            val saved = runBlocking {
                val current = checkNotNull(store.localTaskDetail(request.taskId).draft)
                assertEquals(draft.draftId, current.draftId)
                assertEquals(draft.content, current.content)
                val result = store.getMemory(UUID.fromString(checkNotNull(current.savedMemoryId))) {}
                assertEquals(finalText, result.content)
                assertEquals("client", result.sourceKind)
                assertEquals(4, store.listLocalMemories(null, 10).items.size)
                result
            }
            for (label in listOf("打开本机工作区", "管理记忆", "整理任务", instruction, "查看已保存的记忆")) {
                ui.scrollTo(label, forward = true)
                ui.click(label)
            }
            ui.visible("当前版本 1")
            ui.visible(finalText)
            runner.sendStatus(1, Bundle().apply { putString("procurementMemory", saved.memoryId) })
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    /** The client creates this task and cancels the controlled stream over the normal account transport. */
    @Test fun observeClientCancellationDuringControlledGeneration() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val context = runner.targetContext
        assumeTrue(context.packageName == "app.rianstudio.norvel.taskcheck" && args.containsKey("controlledTask"))
        val id = UUID.fromString(args.getString("controlledTask"))
        val store = DeviceStore(context)
        val detail = runBlocking { store.localTaskDetail(id.toString()) }
        check(detail.task.currentInstruction == "KitchenClientFixture" && detail.task.cancelledAt == null)
        val owner = AccountTaskOwner(checkNotNull(detail.task.ownerOrigin), checkNotNull(detail.task.ownerRegistration))
        val activity = runner.startActivitySync(Intent(context, DeviceAccountActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val ui = ForegroundControls(runner.uiAutomation)
        try {
            fill(ui, "用户名", "task-owner")
            fill(ui, "密码", checkNotNull(args.getString("fixturePassword")))
            ui.click("登录并登记本机")
            ui.click("我的")
            ui.visible("本机已登记到此账号")
            val controlled = TextModel { _, _ -> flow {
                emit(ModelEvent.Text("partial fixture"))
                runner.sendStatus(1, Bundle().apply { putString("norvelFixture", "streaming") })
                awaitCancellation()
            } }
            runBlocking {
                val before = store.listLocalMemories(null, 50).items
                val failure = runCatching {
                    withTimeout(180_000) {
                        TaskDraftRuns.run(owner, detail) {
                            val result = generateTaskDraft(controlled, "fixture", draftPreview(detail)) {
                                check(store.accountTask(owner, id) {} == detail)
                            }
                            store.storeGeneratedDraft(owner, detail, result.content) {}
                        }
                    }
                }.exceptionOrNull()
                assertTrue(failure is IllegalStateException)
                val stopped = store.accountTask(owner, id) {}
                assertNotNull(stopped.task.cancelledAt)
                assertNull(stopped.draft)
                assertEquals(before, store.listLocalMemories(null, 50).items)
            }
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    @Test fun deviceRetainsExactCustomMinuteAfterClientChangesZoneAndClosesReminder() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val expected = InstrumentationRegistry.getArguments().getString("customReminderMillis")?.toLongOrNull()
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck" && expected != null)
        val store = DeviceStore(context)
        val task = store.listLocalTasks(null, 20).single { it.instruction == "ReviewFromClient" }
        val entry = checkNotNull(store.taskReminder(task.taskId))
        assertEquals(checkNotNull(expected), entry.dueAt)
        assertNotNull(entry.closedAt)
    }

    @Test fun clientConfirmsTheSameDraftAfterDeviceOwnerSavesIt() = runOpenDeviceReview(OpenReviewAction.DEVICE_SAVES)

    @Test fun clientDeletesCandidateWhileDeviceReviewsSelectedNotes() = runOpenNoteReview(creatingTask = true)

    @Test fun clientDeletesNoteWhileDeviceCorrectsIt() = runOpenNoteReview(creatingTask = false)

    private fun runOpenNoteReview(creatingTask: Boolean) {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck" && args.containsKey("reviewFixtureUser"))
        val store = DeviceStore(context)
        val text = "SharedReview source"
        runBlocking { store.initialize(); store.save(text) }
        val activity = runner.startActivitySync(Intent(context, DeviceAccountActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val ui = ForegroundControls(runner.uiAutomation)
        try {
            fill(ui, "用户名", checkNotNull(args.getString("reviewFixtureUser")))
            fill(ui, "密码", checkNotNull(args.getString("fixturePassword")))
            ui.click("登录并登记本机")
            ui.click("我的")
            ui.visible("本机已登记到此账号")
            ui.click("记忆")
            val path = listOf("打开本机工作区", "管理记忆") + if (creatingTask) listOf("整理任务", "新建整理任务") else listOf("纠正记忆")
            for (label in path) {
                ui.scrollTo(label, true)
                ui.click(label)
            }
            val visibleText = if (creatingTask) {
                ui.scrollTo(text, true)
                ui.click(text)
                ui.scrollTo("核对已选笔记", false)
                ui.click("核对已选笔记")
                ui.click("查看未变化的笔记（1）")
                text
            } else {
                ui.visible("当前版本 1")
                val edited = "$text edited locally"
                fill(ui, context.getString(app.rianstudio.norvel.R.string.memory_label), edited)
                edited
            }
            ui.visible(visibleText)
            runner.sendStatus(1, Bundle().apply { putString("norvelFixture", "device-review") })
            val signal = checkNotNull(args.getString("clientDone"))
            runBlocking { awaitFixtureSignal(context, "declined-delete-", signal) }
            ui.visible(visibleText)
            runner.sendStatus(1, Bundle().apply { putString("norvelFixture", "review-retained") })
            runBlocking { awaitFixtureSignal(context, "source-deleted-", signal) }
            if (!creatingTask) {
                val root = ui.visible(context.getString(app.rianstudio.norvel.R.string.memory_editor_deleted)).window.root
                assertNull(ui.find(root, visibleText))
                assertNull(ui.find(root, "确认保存"))
                ui.scrollTo(context.getString(app.rianstudio.norvel.R.string.no_memory), true)
                assertTrue(runBlocking { store.listLocalMemories(null, 10).items.isEmpty() })
                return
            }
            val missing = ui.visible("已删除 · 原选版本 1").window.root
            assertNull(ui.find(missing, text))
            ui.click("返回编辑")
            ui.visible("选择来源（1/16）")
            ui.scrollTo(context.getString(app.rianstudio.norvel.R.string.no_memory), true)
            ui.scrollTo("核对已选笔记", false)
            ui.click("核对已选笔记")
            ui.click("移除已删除笔记")
            ui.click("应用核对结果")
            ui.visible("选择来源（0/16）")
            assertTrue(runBlocking { store.listLocalTasks(null, 10).isEmpty() })
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    @Test fun clientDeletesSourceWhileDeviceReviewsDraft() = runOpenDeviceReview(OpenReviewAction.DELETE_SOURCE)

    @Test fun clientReadsTheOriginalMemoryAfterTheSaveReceiptExpires() =
        runOpenDeviceReview(OpenReviewAction.EXPIRED_RECEIPT)

    @Test fun deviceKeepsItsUnsubmittedEditWhenClientSavesTheDraft() =
        runOpenDeviceReview(OpenReviewAction.CLIENT_SAVES)

    private enum class OpenReviewAction { DEVICE_SAVES, CLIENT_SAVES, DELETE_SOURCE, EXPIRED_RECEIPT }

    private fun runOpenDeviceReview(action: OpenReviewAction) {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck" && args.containsKey("reviewFixtureUser"))
        val store = DeviceStore(context)
        val id = UUID.randomUUID()
        val finalText = "SharedReview body [1]"
        runBlocking {
            store.initialize()
            val source = checkNotNull(store.save("SharedReview source").latest)
            store.createLocalTask(id, "SharedReview task", listOf(SelectedVersion(source.memoryId, 1)))
        }
        val activity = runner.startActivitySync(Intent(context, DeviceAccountActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val ui = ForegroundControls(runner.uiAutomation)
        try {
            fill(ui, "用户名", checkNotNull(args.getString("reviewFixtureUser")))
            fill(ui, "密码", checkNotNull(args.getString("fixturePassword")))
            ui.click("登录并登记本机")
            ui.click("记忆")
            ui.scrollTo("归入本机整理任务", true)
            ui.click("归入本机整理任务")
            ui.click("SharedReview task")
            ui.click("确认归入")
            ui.visible("所选任务已归入当前账号")
            runBlocking {
                val detail = store.localTaskDetail(id.toString())
                val owner = AccountTaskOwner(checkNotNull(detail.task.ownerOrigin), checkNotNull(detail.task.ownerRegistration))
                store.storeGeneratedDraft(owner, detail, finalText) {}
            }
            for (label in listOf("打开本机工作区", "管理记忆", "整理任务", "SharedReview task", "审阅并保存为记忆")) {
                ui.scrollTo(label, forward = true)
                ui.click(label)
            }
            ui.visible("确认记忆")
            val localEdit = "$finalText local edit"
            if (action == OpenReviewAction.CLIENT_SAVES) {
                fill(ui, context.getString(app.rianstudio.norvel.R.string.memory_label), localEdit)
                ui.visible(localEdit)
            }
            runner.sendStatus(1, Bundle().apply { putString("norvelFixture", "device-review") })
            if (action == OpenReviewAction.CLIENT_SAVES) {
                ui.visible("这份草稿已有保存记录", timeoutMs = 180_000)
                val stored = runBlocking { store.listLocalMemories(null, 10, finalText).items.single() }
                assertEquals(finalText, stored.content)
                assertEquals("client", stored.sourceKind)
                ui.visible("已保存的记忆编号 ${stored.memoryId}")
                val root = ui.visible(localEdit).window.root
                assertNull(ui.find(root, "确认保存"))
                ui.click("返回详情核对")
                ui.scrollTo("查看已保存的记忆", true)
                ui.click("查看已保存的记忆")
                ui.visible(finalText)
                assertNull(ui.find(runner.uiAutomation.rootInActiveWindow, localEdit))
                runner.sendStatus(1, Bundle().apply { putString("savedFixtureMemory", stored.memoryId) })
                runBlocking { awaitClientReceipt(context, args) }
                return
            }
            if (action == OpenReviewAction.DELETE_SOURCE) {
                val token = checkNotNull(args.getString("clientDone"))
                runBlocking { awaitFixtureSignal(context, "declined-delete-", token) }
                ui.visible("确认记忆")
                assertNotNull(runBlocking { store.localTaskDetail(id.toString()).draft })
                runner.sendStatus(1, Bundle().apply { putString("norvelFixture", "review-retained") })
                runBlocking { awaitFixtureSignal(context, "source-deleted-", token) }
                ui.scrollTo("所选来源已变化", false)
                ui.scrollTo("来源已删除", true)
                val root = runner.uiAutomation.rootInActiveWindow
                assertNull(ui.find(root, "确认记忆"))
                assertNull(ui.find(root, "SharedReview source"))
                assertNull(ui.find(root, finalText))
                val after = runBlocking { store.localTaskDetail(id.toString()) }
                assertNull(after.draft)
                assertNull(after.sources.single().content)
                assertNull(after.task.cancelledAt)
                assertTrue(runBlocking { store.listLocalMemories(null, 10).items.isEmpty() })
                return
            }
            runBlocking { awaitFixtureSignal(context, "confirm-review-", checkNotNull(args.getString("clientDone"))) }
            if (action == OpenReviewAction.EXPIRED_RECEIPT) {
                ui.click(context.getString(app.rianstudio.norvel.R.string.memory_cancel))
                val committedAt = System.currentTimeMillis() - RECEIPT_WINDOW_MS - 1_000
                val historical = DeviceStore(context, clock = { committedAt })
                runBlocking {
                    val draft = checkNotNull(store.localTaskDetail(id.toString()).draft)
                    historical.saveLocalDraft(id, UUID.fromString(draft.draftId), finalText) {}
                }
            } else {
                ui.click("确认保存")
            }
            ui.scrollTo("草稿已存为记忆", forward = false)
            val saved = runBlocking { checkNotNull(store.localTaskDetail(id.toString()).draft?.savedMemoryId) }
            runner.sendStatus(1, Bundle().apply { putString("savedFixtureMemory", saved) })
            runBlocking {
                if (args.getString("readSavedResult") == "true") {
                    awaitFixtureSignal(context, "read-first-version-", checkNotNull(args.getString("clientDone")))
                    store.correctMemory(saved, 1, "$finalText corrected")
                    runner.sendStatus(1, Bundle().apply { putString("savedResult", "corrected") })
                }
                awaitClientReceipt(context, args)
                val matches = store.listLocalMemories(null, 10, finalText).items
                assertEquals(saved, matches.single().memoryId)
                assertEquals("device", matches.single().sourceKind)
                val expected = if (args.getString("readSavedResult") == "true") "$finalText corrected" else finalText
                assertEquals(expected, matches.single().content)
            }
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    @Test fun clientCanSetChangeAndCloseAssignedReminder() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck" && args.containsKey("fixtureUser"))
        val store = DeviceStore(context)
        val task = runBlocking {
            store.initialize()
            val source = checkNotNull(store.save("cross-end fixture source").latest)
            store.createLocalTask(UUID.randomUUID(), "ReviewFromClient", listOf(SelectedVersion(source.memoryId, 1)))
        }
        val activity = runner.startActivitySync(Intent(context, DeviceAccountActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val ui = ForegroundControls(runner.uiAutomation)
        try {
            fill(ui, "用户名", checkNotNull(args.getString("fixtureUser")))
            fill(ui, "密码", checkNotNull(args.getString("fixturePassword")))
            ui.click("登录并登记本机")
            ui.click("记忆")
            ui.scrollTo("归入本机整理任务", true)
            ui.click("归入本机整理任务")
            ui.click(task.currentInstruction)
            ui.click("确认归入")
            ui.visible("所选任务已归入当前账号")
            if (args.getString("watchDue") == "true") {
                val signal = checkNotNull(args.getString("clientDone"))
                runner.sendStatus(1, Bundle().apply { putString("norvelFixture", "ready") })
                runBlocking {
                    awaitFixtureSignal(context, "start-clock-", signal)
                    val assigned = store.localTaskDetail(task.taskId)
                    val owner = AccountTaskOwner(checkNotNull(assigned.task.ownerOrigin), checkNotNull(assigned.task.ownerRegistration))
                    val sources = assigned.sources.map { SelectedVersion(it.memoryId, it.revision) }
                    val second = store.createAccountTask(owner, UUID.randomUUID(), "ReviewNextFixture", sources) {}
                    val now = System.currentTimeMillis()
                    val firstReminder = store.setReminder(assigned.task, null, UUID.randomUUID(), now + 30_000)
                    val laterReminder = store.setReminder(second, null, UUID.randomUUID(), now + 65_000)
                    runner.sendStatus(1, Bundle().apply { putString("norvelFixture", "clock-ready") })
                    awaitFixtureSignal(context, "seen-due-", signal)
                    assertTrue(System.currentTimeMillis() >= laterReminder.dueAt)
                    assertEquals(firstReminder, store.taskReminder(task.taskId))
                    assertEquals(laterReminder, store.taskReminder(second.taskId))
                    runner.sendStatus(1, Bundle().apply { putString("norvelFixture", "still-open") })
                    awaitClientReceipt(context, args)
                    assertEquals(firstReminder, store.taskReminder(task.taskId))
                    val closed = checkNotNull(store.taskReminder(second.taskId))
                    assertEquals(laterReminder.token, closed.token)
                    assertNotNull(closed.closedAt)
                }
                return
            }
            val watchedId = if (args.getString("queuePages") == "true") runBlocking {
                val assigned = store.localTaskDetail(task.taskId)
                val owner = AccountTaskOwner(checkNotNull(assigned.task.ownerOrigin), checkNotNull(assigned.task.ownerRegistration))
                val sources = assigned.sources.map { SelectedVersion(it.memoryId, it.revision) }
                val start = System.currentTimeMillis() + 3_600_000
                (1..11).map { index ->
                    val row = store.createAccountTask(owner, UUID.randomUUID(), "Queue page " + index.toString().padStart(2, '0'), sources) {}
                    store.setReminder(row, null, UUID.randomUUID(), start + index * 60_000L)
                    row.taskId
                }.last()
            } else task.taskId
            runner.sendStatus(1, Bundle().apply { putString("norvelFixture", "ready") })
            runBlocking {
                withTimeout(240_000) {
                    var first: String? = null
                    while (true) {
                        val entry = store.taskReminder(watchedId)
                        if (entry != null) {
                            if (first == null) first = entry.token
                            if (entry.closedAt != null) {
                                assertTrue(entry.token != first)
                                break
                            }
                        }
                        delay(800)
                    }
                }
                awaitClientReceipt(context, args)
            }
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    @Test fun clientStopsSingleControlledRunAndRetainsAssignedTask() = runClientStreamFixture(finishNormally = false)

    @Test fun clientObservesCompletedDraftWithoutManualRefresh() = runClientStreamFixture(finishNormally = true)

    @Test fun clientObservesGenerationOnTheSecondSearchPage() =
        runClientStreamFixture(finishNormally = true, secondPage = true)

    private fun runClientStreamFixture(finishNormally: Boolean, secondPage: Boolean = false) {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val args = InstrumentationRegistry.getArguments()
        val userArgument = if (finishNormally) "progressFixtureUser" else "stopFixtureUser"
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck" && args.containsKey(userArgument))
        val store = DeviceStore(context)
        val id = UUID.randomUUID()
        val task = runBlocking {
            store.initialize()
            val source = checkNotNull(store.save("stop-scoped-source-marker").latest)
            store.createLocalTask(id, "StopRunFixture", listOf(SelectedVersion(source.memoryId, 1)))
        }
        val activity = runner.startActivitySync(Intent(context, DeviceAccountActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val ui = ForegroundControls(runner.uiAutomation)
        try {
            fill(ui, "用户名", checkNotNull(args.getString(userArgument)))
            fill(ui, "密码", checkNotNull(args.getString("fixturePassword")))
            ui.click("登录并登记本机")
            ui.click("记忆")
            ui.scrollTo("归入本机整理任务", true)
            ui.click("归入本机整理任务")
            ui.click(task.currentInstruction)
            ui.click("确认归入")
            runBlocking {
                val original = withTimeout(30_000) {
                    var assigned = store.localTaskDetail(task.taskId)
                    while (assigned.task.ownerRegistration == null) {
                        delay(250)
                        assigned = store.localTaskDetail(task.taskId)
                    }
                    assigned
                }
                val owner = AccountTaskOwner(checkNotNull(original.task.ownerOrigin), checkNotNull(original.task.ownerRegistration))
                if (secondPage) {
                    val selected = original.sources.map { SelectedVersion(it.memoryId, it.revision) }
                    store.createAccountTask(owner, UUID.randomUUID(), "Other group", selected) {}
                    repeat(10) { index ->
                        store.createAccountTask(owner, UUID.randomUUID(), "StopRun newer $index", selected) {}
                    }
                }
                val before = store.listLocalMemories(null, 50).items
                var streamClosed = false
                val model = TextModel { _, _ -> flow {
                    try {
                        emit(ModelEvent.Text("controlled fixture"))
                        runner.sendStatus(1, Bundle().apply { putString("norvelFixture", "controlled-running") })
                        if (!finishNormally) awaitCancellation()
                        awaitFixtureSignal(context, "finish-stream-", checkNotNull(args.getString("clientDone")))
                        emit(ModelEvent.Text(" [1]"))
                        emit(ModelEvent.Finish())
                    } finally { streamClosed = true }
                } }
                val failure = runCatching {
                    withTimeout(240_000) {
                        TaskDraftRuns.run(owner, original) {
                            val result = generateTaskDraft(model, "fixture", draftPreview(original)) {
                                check(store.accountTask(owner, id) {} == original)
                            }
                            store.storeGeneratedDraft(owner, original, result.content) {}
                        }
                    }
                }.exceptionOrNull()
                val current = store.accountTask(owner, id) {}
                if (finishNormally) {
                    assertNull(failure)
                    assertEquals("controlled fixture [1]", current.draft?.content)
                    assertEquals(original, current.copy(draft = null))
                } else {
                    assertTrue(failure is GenerationStopped)
                    assertEquals(original, current)
                }
                assertTrue(streamClosed)
                assertEquals(before, store.listLocalMemories(null, 50).items)
                awaitClientReceipt(context, args)
            }
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    @Test fun clientCreatesTaskUsingOnlyChosenSearchResults() = runSearchFixture(browseOnly = false)

    @Test fun clientBrowsesFilteredMemoryWithoutWriting() = runSearchFixture(browseOnly = true)

    @Test fun clientRevisitsEarlierPagesWhenSelectingTaskSources() = runSearchFixture(browseOnly = false, revisit = true)

    private fun runSearchFixture(browseOnly: Boolean, revisit: Boolean = false) {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val args = InstrumentationRegistry.getArguments()
        val userArg = when {
            revisit -> "pageFixtureUser"
            browseOnly -> "browseFixtureUser"
            else -> "searchFixtureUser"
        }
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck" && args.containsKey(userArg))
        val store = DeviceStore(context)
        val legacy = args.getString("legacySources") == "true"
        val (rooms, other) = runBlocking {
            store.initialize()
            val count = if (revisit) 23 else 12
            val rooms = (1..count).map { number ->
                checkNotNull(store.save("KitchenFixture " + number.toString().padStart(2, '0')).latest)
            }
            val other = checkNotNull(store.save("OtherFixture note").latest)
            rooms to other
        }
        val activity = runner.startActivitySync(Intent(context, DeviceAccountActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val ui = ForegroundControls(runner.uiAutomation)
        try {
            fill(ui, "用户名", checkNotNull(args.getString(userArg)))
            fill(ui, "密码", checkNotNull(args.getString("fixturePassword")))
            ui.click("登录并登记本机")
            ui.click("我的")
            ui.visible("本机已登记到此账号")
            runner.sendStatus(1, Bundle().apply { putString("norvelFixture", "sources-ready") })
            runBlocking {
                if (browseOnly) {
                    val before = store.listLocalMemories(null, 50).items
                    awaitFixtureSignal(context, "queue-finished-", checkNotNull(args.getString("clientDone")), 360_000)
                    assertEquals(before, store.listLocalMemories(null, 50).items)
                    assertTrue(store.listLocalTasks(null, 10).isEmpty())
                    return@runBlocking
                }
                if (revisit) {
                    awaitFixtureSignal(context, "third-page-", checkNotNull(args.getString("clientDone")), 360_000)
                    store.correctMemory(rooms[12].memoryId, 1, "KitchenFixture 13 revised")
                    runner.sendStatus(1, Bundle().apply { putString("norvelFixture", "previous-page-updated") })
                }
                val expected = if (args.getString("reconcileSources") == "true") {
                    awaitFixtureSignal(context, "revise-sources-", checkNotNull(args.getString("clientDone")))
                    val corrected = store.correctMemory(rooms.last().memoryId, 1, "KitchenFixture updated")
                    val client = UUID.randomUUID()
                    val ticket = store.prepareMutation(client, MutationKind.DELETE) {}
                    store.mutateMemory(client, UUID.fromString(ticket.requestId),
                        MemoryMutation.Delete(UUID.fromString(rooms[10].memoryId))) {}
                    runner.sendStatus(1, Bundle().apply { putString("norvelFixture", "sources-changed") })
                    if (args.getString("reviewRevoked") == "true") {
                        awaitClientReceipt(context, args)
                        assertTrue(store.listLocalTasks(null, 10).isEmpty())
                        return@runBlocking
                    }
                    if (args.getString("removeUnchanged") == "true") listOf(corrected) else listOf(corrected, other)
                } else if (legacy) listOf(other) else listOf(rooms.first(), rooms.last(), other)
                val task = withTimeout(360_000) {
                    var row = store.listLocalTasks(null, 10).firstOrNull { it.currentInstruction == "SearchFixturePlan" }
                    while (row == null) {
                        delay(800)
                        row = store.listLocalTasks(null, 10).firstOrNull { it.currentInstruction == "SearchFixturePlan" }
                    }
                    row
                }
                val detail = store.localTaskDetail(task.taskId)
                assertNotNull(detail.task.ownerRegistration)
                assertEquals(expected.map { it.memoryId to it.revision }.toSet(),
                    detail.sources.map { it.memoryId to it.revision }.toSet())
                assertEquals(expected.size, detail.sources.size)
                assertNull(detail.draft)
                awaitClientReceipt(context, args)
            }
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    private suspend fun awaitClientReceipt(context: android.content.Context, args: Bundle) {
        val value = args.getString("clientDone") ?: return
        awaitFixtureSignal(context, "queue-finished-", value)
    }

    private suspend fun awaitFixtureSignal(context: android.content.Context, prefix: String, value: String, timeout: Long = 180_000) {
        val signal = java.io.File(context.cacheDir, prefix + UUID.fromString(value))
        try {
            withTimeout(timeout) { while (!signal.exists()) delay(250) }
        } finally { signal.delete() }
    }

    private fun fill(ui: ForegroundControls, label: String, text: String) {
        var node: AccessibilityNodeInfo? = ui.visible(label)
        while (node != null && !node.isEditable) node = node.parent
        assertTrue(checkNotNull(node).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }))
    }
}
