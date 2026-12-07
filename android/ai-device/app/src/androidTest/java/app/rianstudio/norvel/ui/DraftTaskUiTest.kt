package app.rianstudio.norvel.ui

import android.content.Intent
import android.graphics.RectF
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID
import app.rianstudio.norvel.storage.AccountTaskOwner
import app.rianstudio.norvel.storage.TaskChange
import app.rianstudio.norvel.storage.SelectedVersion
import app.rianstudio.norvel.storage.MemoryMutation
import app.rianstudio.norvel.storage.MutationKind
import app.rianstudio.norvel.storage.cancelLocalTask
import app.rianstudio.norvel.storage.listLocalTasks
import app.rianstudio.norvel.storage.MemoryCursor
import app.rianstudio.norvel.storage.DeviceStore

class DraftTaskUiTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val ui = ForegroundControls(runner.uiAutomation)
    private val context = runner.targetContext

    @Test fun openTaskListFollowsAccountChangesAcrossLoadedPages() {
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck")
        val store = DeviceStore(context)
        val owner = AccountTaskOwner("https://fixture.invalid/", UUID.randomUUID().toString())
        val tag = "LiveList" + UUID.randomUUID().toString().take(8)
        val oldest = UUID.randomUUID()
        val boundary = UUID.randomUUID()
        val outsideFilter = "Revised $boundary"
        val unfilteredHead = "Unfiltered $boundary"
        val neighbor = UUID.randomUUID()
        val sources = runBlocking {
            store.initialize()
            val note = checkNotNull(store.save("list fixture source").latest)
            listOf(SelectedVersion(note.memoryId, note.revision))
        }
        val activity = runner.startActivitySync(Intent(context, DraftTaskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            fun searchTasks(value: String) {
                var field: AccessibilityNodeInfo? = ui.scrollTo("搜索整理要求或完整任务编号", false)
                while (field != null && !field.isEditable) field = field.parent
                assertTrue(checkNotNull(field).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
                }))
                ui.click("搜索任务")
            }
            searchTasks(tag)
            ui.scrollTo("没有匹配的任务", true)
            runBlocking { store.createAccountTask(owner, oldest, "$tag oldest", sources) {} }
            ui.scrollTo("$tag oldest", true)
            runBlocking {
                store.createAccountTask(owner, boundary, "$tag boundary", sources) {}
                repeat(19) { index ->
                    val id = if (index == 0) neighbor else UUID.randomUUID()
                    store.createAccountTask(owner, id, "$tag row $index", sources) {}
                }
            }
            val more = context.getString(app.rianstudio.norvel.R.string.memory_load_more)
            ui.scrollTo(more, true)
            ui.click(more)
            ui.visible("$tag oldest")
            runBlocking {
                store.changeAccountTask(owner, boundary, 1, TaskChange.Revise(outsideFilter)) {}
                store.createAccountTask(owner, UUID.randomUUID(), "$tag newest", sources) {}
                store.changeAccountTask(owner, oldest, 1, TaskChange.Revise("$tag revised oldest")) {}
                store.changeAccountTask(owner, oldest, 2, TaskChange.Cancel) {}
                store.createAccountTask(owner, UUID.randomUUID(), unfilteredHead, sources) {}
            }
            ui.scrollTo("$tag revised oldest", true)
            ui.visible("已取消")
            ui.click("$tag revised oldest")
            ui.visible("任务编号 $oldest")
            runBlocking { store.changeAccountTask(owner, neighbor, 1, TaskChange.Revise("$tag updated nearby")) {} }
            ui.click("返回")
            ui.visible("$tag updated nearby")
            ui.visible("$tag revised oldest")
            ui.click("$tag revised oldest")
            ui.visible("任务编号 $oldest")
            assertTrue(runner.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK))
            ui.visible("$tag updated nearby")
            ui.visible("$tag revised oldest")
            ui.scrollTo("$tag newest", false)
            ui.scrollTo("清除搜索", false)
            ui.visible(tag)
            ui.click("清除搜索")
            ui.scrollTo(unfilteredHead, true)
            ui.scrollTo(more, true)
            ui.click(more)
            ui.visible("$tag updated nearby")
            ui.scrollTo(outsideFilter, true)
            ui.click(outsideFilter)
            ui.visible("任务编号 $boundary")
            ui.click("返回")
            searchTasks(oldest.toString().uppercase())
            ui.scrollTo("$tag revised oldest", true)
            ui.visible("已取消")
            ui.click("$tag revised oldest")
            ui.visible("任务编号 $oldest")
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    @Test fun holderEditsAndSavesTaskDraftOnDevice() = reviewTaskDraft(changeSource = false)

    @Test fun changedSourceInvalidatesAnOpenDeviceDraftReview() = reviewTaskDraft(changeSource = true)

    private fun reviewTaskDraft(changeSource: Boolean) {
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck")
        val store = DeviceStore(context)
        val owner = AccountTaskOwner("https://fixture.invalid/", UUID.randomUUID().toString())
        val id = UUID.randomUUID()
        val instruction = "Review locally " + id.toString().take(8)
        val edited = "edited local " + id.toString().take(8)
        val (note, original) = runBlocking {
            store.initialize()
            val note = checkNotNull(store.save("reviewed source").latest)
            store.createAccountTask(owner, id, instruction, listOf(SelectedVersion(note.memoryId, 1))) {}
            note to store.storeGeneratedDraft(owner, store.accountTask(owner, id) {}, "original draft [1]") {}
        }
        val activity = runner.startActivitySync(Intent(context, DraftTaskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            ui.click(instruction)
            fun edit() {
                ui.scrollTo("审阅并保存为记忆", true)
                ui.click("审阅并保存为记忆")
                var field: AccessibilityNodeInfo? = ui.visible("记忆内容")
                while (field != null && !field.isEditable) field = field.parent
                assertTrue(checkNotNull(field).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, edited)
                }))
            }
            edit()
            ui.click(context.getString(app.rianstudio.norvel.R.string.memory_cancel))
            assertEquals(original, runBlocking { store.localTaskDetail(id.toString()).draft })
            edit()
            if (changeSource) {
                runBlocking { store.correctMemory(note.memoryId, note.revision, "corrected") }
                ui.scrollTo("所选来源已变化", false)
                ui.scrollTo("草稿状态已变化，请核对当前任务。", true)
                assertNull(ui.find(runner.uiAutomation.rootInActiveWindow, "确认保存"))
                assertTrue(runBlocking { store.localTaskDetail(id.toString()).draft == null })
                assertTrue(runBlocking { store.listLocalMemories(null, 10, edited).items.isEmpty() })
            } else {
                ui.click("确认保存")
                ui.scrollTo("草稿已存为记忆", false)
                val saved = checkNotNull(runBlocking { store.accountTask(owner, id) {}.draft })
                assertEquals(original.content, saved.content)
                val memory = runBlocking { store.getMemory(UUID.fromString(saved.savedMemoryId)) {} }
                assertEquals(edited, memory.content)
                assertEquals("device", memory.sourceKind)
                ui.scrollTo("查看已保存的记忆", true)
                ui.click("查看已保存的记忆")
                ui.visible("当前版本 1")
                ui.visible(edited)
                val corrected = "$edited corrected"
                runBlocking { store.correctMemory(memory.memoryId, memory.revision, corrected) }
                ui.visible("当前版本 2")
                ui.visible(corrected)
                runBlocking {
                    val client = UUID.randomUUID()
                    val ticket = store.prepareMutation(client, MutationKind.DELETE) {}
                    store.mutateMemory(client, UUID.fromString(ticket.requestId), MemoryMutation.Delete(UUID.fromString(memory.memoryId))) {}
                }
                val missing = ui.visible("当前任务已无法找到这条记忆。").window.root
                assertTrue(ui.find(missing, corrected) == null)
                ui.click("关闭")
                ui.scrollTo("曾存为记忆，记忆已删除", false)
                assertEquals(memory.memoryId, runBlocking { store.localTaskDetail(id.toString()).draft?.savedMemoryId })
            }
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    @Test fun localSourceReviewKeepsTheInstructionFilterAndUnchangedSelections() {
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck")
        val store = DeviceStore(context)
        val tag = UUID.randomUUID().toString().take(8)
        val instruction = "Review selections $tag"
        val notes = runBlocking {
            store.initialize()
            listOf("keep", "correct", "remove").map { checkNotNull(store.save("$it $tag").latest) }
        }
        val activity = runner.startActivitySync(Intent(context, DraftTaskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            fun fill(label: String, value: String) {
                var node: AccessibilityNodeInfo? = ui.scrollTo(label, false)
                while (node != null && !node.isEditable) node = node.parent
                assertTrue(checkNotNull(node).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
                }))
            }
            ui.click("新建整理任务")
            fill("整理要求", instruction)
            for (note in notes) {
                ui.scrollTo(note.content, true)
                ui.click(note.content)
            }
            val term = notes.first().content
            fill("搜索记忆正文", term)
            ui.scrollTo("搜索", false)
            ui.click("搜索")
            ui.visible("“$term”的搜索结果")
            ui.click("核对已选笔记")
            ui.visible("3 条笔记的版本均未变化。")
            ui.click("查看未变化的笔记（3）")
            ui.scrollTo("移除此笔记", true)
            ui.click("移除此笔记")
            ui.visible("撤销移除")
            ui.click("撤销移除")
            ui.click("移除此笔记")
            ui.click("返回编辑")
            val updated = "corrected $tag"
            runBlocking {
                store.correctMemory(notes[1].memoryId, 1, updated)
                val client = UUID.randomUUID()
                val ticket = store.prepareMutation(client, MutationKind.DELETE) {}
                store.mutateMemory(client, UUID.fromString(ticket.requestId),
                    MemoryMutation.Delete(UUID.fromString(notes[2].memoryId))) {}
            }
            ui.click("确认创建任务")
            ui.visible("应用核对结果")
            ui.scrollTo("其余 1 条笔记的选择将保留。", false)
            ui.scrollTo(updated, true)
            ui.click("采用版本 2")
            ui.click("返回编辑")
            ui.visible("选择来源（3/16）")
            assertTrue(runBlocking { store.listLocalTasks(null, 10).none { it.instruction == instruction } })
            ui.click("确认创建任务")
            ui.click("采用版本 2")
            ui.click("移除已删除笔记")
            val thirdVersion = "$updated again"
            runBlocking { store.correctMemory(notes[1].memoryId, 2, thirdVersion) }
            val refreshed = ui.visible(thirdVersion).window.root
            assertNull(ui.find(refreshed, updated))
            var submit: AccessibilityNodeInfo? = ui.visible("应用核对结果")
            while (submit != null && submit.className != "android.widget.Button" && !submit.isClickable) submit = submit.parent
            assertTrue(!checkNotNull(submit).isEnabled)
            ui.click("采用版本 3")
            ui.scrollTo("查看未变化的笔记（1）", true)
            ui.click("查看未变化的笔记（1）")
            ui.scrollTo(notes[0].content, true)
            ui.scrollTo("移除此笔记", true)
            ui.click("移除此笔记")
            ui.click("应用核对结果")
            ui.visible("选择来源（1/16）")
            ui.visible("“$term”的搜索结果")
            ui.click("确认创建任务")
            ui.visible(instruction)
            ui.visible("待整理")
            runBlocking {
                val task = store.listLocalTasks(null, 10).single { it.instruction == instruction }
                val detail = store.localTaskDetail(task.taskId)
                assertEquals(setOf(notes[1].memoryId to 3),
                    detail.sources.map { it.memoryId to it.revision }.toSet())
                assertTrue(task.ownerRegistration == null && detail.draft == null)
            }
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    @Test fun relatedSourceCandidatesSelectAcrossPagesAndRejectStaleClientChanges() {
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck")
        val store = DeviceStore(context)
        val tag = UUID.randomUUID().toString().take(8)
        val instruction = "Related sources $tag"
        val (lighting, tiles, exact) = runBlocking {
            store.initialize()
            val downlight = checkNotNull(store.save("包装说明".repeat(60) + "客厅筒灯报价 $tag 未选标记").latest)
            val tile = checkNotNull(store.save("浴室瓷砖 $tag").latest)
            val budget = checkNotNull(store.save("客厅照明预算 $tag").latest)
            repeat(21) { n -> store.save("客厅沙发 $tag 第${n + 1}版") }
            Triple(downlight, tile, budget)
        }
        val activity = runner.startActivitySync(Intent(context, DraftTaskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            fun fill(label: String, value: String) {
                var node: AccessibilityNodeInfo? = ui.scrollTo(label, false)
                while (node != null && !node.isEditable) node = node.parent
                assertTrue(checkNotNull(node).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
                }))
            }
            fun search(value: String) {
                fill("搜索记忆正文", value)
                ui.click("搜索")
                ui.visible("“$value”的搜索结果")
            }
            ui.click("新建整理任务")
            fill("整理要求", instruction)
            search("客厅照明")
            ui.scrollTo(exact.content, true)
            ui.click(exact.content)
            val more = context.getString(app.rianstudio.norvel.R.string.memory_load_more)
            ui.scrollTo(more, true)
            ui.click(more)
            val expectedExcerpt = runBlocking { store.localTaskSources("客厅照明", 20, 20).single { it.memoryId == lighting.memoryId }.excerpt }
            assertTrue(expectedExcerpt.contains("客厅筒灯报价 $tag"))
            val relatedNode = ui.scrollTo(expectedExcerpt, true)
            ui.visible("相关笔记")
            assertNull(ui.find(relatedNode.window.root, tiles.content))
            ui.click(expectedExcerpt)
            search("瓷砖")
            ui.scrollTo(tiles.content, true)
            ui.scrollTo("选择来源（2/16）", false)
            val updated = "客厅照明预算修订 $tag"
            runBlocking {
                store.correctMemory(exact.memoryId, exact.revision, updated)
                val client = UUID.randomUUID()
                val ticket = store.prepareMutation(client, MutationKind.DELETE) {}
                store.mutateMemory(client, UUID.fromString(ticket.requestId),
                    MemoryMutation.Delete(UUID.fromString(lighting.memoryId))) {}
            }
            ui.click("确认创建任务")
            ui.visible("应用核对结果")
            val reviewRoot = ui.scrollTo(updated, true).window.root
            assertNull(ui.find(reviewRoot, "客厅筒灯报价 $tag"))
            assertTrue(runBlocking { store.listLocalTasks(null, 10).none { it.instruction == instruction } })
            ui.click("采用版本 2")
            ui.click("移除已删除笔记")
            ui.click("应用核对结果")
            ui.visible("选择来源（1/16）")
            ui.click("确认创建任务")
            ui.visible("待整理")
            val detail = runBlocking {
                val task = store.listLocalTasks(null, 10).single { it.instruction == instruction }
                store.localTaskDetail(task.taskId)
            }
            assertEquals(setOf(exact.memoryId to 2), detail.sources.map { it.memoryId to it.revision }.toSet())
            assertTrue(detail.task.ownerRegistration == null && detail.draft == null)
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    @Test fun localSourceSearchPreservesSelectionsAndRequiresChoosingTheCorrectedVersion() {
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck")
        val store = DeviceStore(context)
        val tag = UUID.randomUUID().toString().take(8)
        val room = "Room$tag"
        val other = "Other$tag"
        val instruction = "Search local $tag"
        val (notes, separate) = runBlocking {
            store.initialize()
            val rows = (1..21).map { n -> checkNotNull(store.save("$room $n").latest) }
            rows to checkNotNull(store.save(other).latest)
        }
        val activity = runner.startActivitySync(Intent(context, DraftTaskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            ui.click("新建整理任务")
            fun fill(label: String, value: String) {
                var node: AccessibilityNodeInfo? = ui.scrollTo(label, forward = false)
                while (node != null && !node.isEditable) node = node.parent
                assertTrue(checkNotNull(node).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
                }))
            }
            fun search(value: String) {
                fill("搜索记忆正文", value)
                ui.click("搜索")
                ui.visible("“$value”的搜索结果")
            }
            fun clickRow(label: String) {
                ui.scrollTo(label, forward = true)
                ui.click(label)
            }
            fill("整理要求", instruction)
            search(room.lowercase())
            clickRow(notes.last().content)
            clickRow("加载更多")
            clickRow(notes.first().content)
            ui.visible(notes[1].content)
            val revisedBoundary = "$room revised near end"
            runBlocking {
                store.correctMemory(notes[1].memoryId, 1, revisedBoundary)
                val boundary = MemoryCursor(notes[1].createdAt, UUID.fromString(notes[1].memoryId))
                val result = store.listLocalMemories(boundary, 20, room, includeEarlier = true)
                assertEquals(21, result.items.size)
                assertEquals(revisedBoundary, result.items.single { it.memoryId == notes[1].memoryId }.content)
            }
            ui.visible(revisedBoundary)
            ui.scrollTo(notes.first().content, true)
            search("NoMatch$tag")
            ui.visible("没有匹配的记忆")
            val client = UUID.randomUUID()
            val arriving = "NoMatch$tag remote source"
            val transient = runBlocking {
                val ticket = store.prepareMutation(client, MutationKind.CREATE) {}
                store.mutateMemory(client, UUID.fromString(ticket.requestId), MemoryMutation.Create(arriving)) {}
            }
            ui.scrollTo(arriving, true)
            runBlocking {
                val ticket = store.prepareMutation(client, MutationKind.DELETE) {}
                store.mutateMemory(client, UUID.fromString(ticket.requestId), MemoryMutation.Delete(UUID.fromString(transient.memoryId))) {}
            }
            val empty = ui.scrollTo("没有匹配的记忆", true).window.root
            assertNull(ui.find(empty, arriving))
            ui.visible("选择来源（2/16）")
            ui.click("清除搜索")
            search(other.lowercase())
            clickRow(other)
            ui.scrollTo("选择来源（3/16）", false)
            runBlocking { store.correctMemory(separate.memoryId, 1, "$other updated") }
            ui.scrollTo("$other updated", true)
            ui.scrollTo("已选版本 1，当前版本 2。", true)
            clickRow("使用当前版本")
            ui.scrollTo("选择来源（3/16）", false)
            ui.click("确认创建任务")
            ui.visible("待整理")
            val detail = runBlocking {
                val task = store.listLocalTasks(null, 10).single { it.instruction == instruction }
                store.localTaskDetail(task.taskId)
            }
            assertEquals(setOf(notes.first().memoryId to 1, notes.last().memoryId to 1, separate.memoryId to 2),
                detail.sources.map { it.memoryId to it.revision }.toSet())
            assertTrue(detail.task.ownerRegistration == null && detail.draft == null)
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    @Test fun draftLinksOpenOnlyCitedVersionsAndRejectChangedSources() {
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck")
        val store = DeviceStore(context)
        val id = UUID.randomUUID()
        val owner = AccountTaskOwner("https://accounts.invalid/", UUID.randomUUID().toString())
        val draft = "A [2]\nB [1,3]"
        val detail = runBlocking {
            store.initialize()
            val refs = (1..3).map { n ->
                val source = checkNotNull(store.save("cited local fixture $n").latest)
                SelectedVersion(source.memoryId, source.revision)
            }
            store.createAccountTask(owner, id, "Open citation fixture", refs) {}
            val original = store.accountTask(owner, id) {}
            store.storeGeneratedDraft(owner, original, draft) {}
            original
        }
        val activity = runner.startActivitySync(Intent(context, DraftTaskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            ui.click(detail.task.instruction)
            fun cited(index: Int) = checkNotNull(detail.sources[index - 1].content)
            tapCharacter(draft, draft.indexOf("[2]") + 1)
            ui.visible("引用的笔记")
            ui.visible("来源 [2] · 版本 1")
            val single = ui.visible(cited(2)).window.root
            assertTrue(ui.find(single, "来源 [2] · 版本 1") != null)
            assertTrue(ui.find(single, cited(1)) == null)
            dismissCitation()
            tapCharacter(draft, draft.indexOf("[1,3]") + 1)
            val group = ui.visible("来源 [3] · 版本 1").window.root
            assertTrue(ui.find(group, "来源 [1] · 版本 1") != null)
            assertTrue(ui.find(group, cited(1)) != null && ui.find(group, cited(3)) != null)
            assertTrue(ui.find(group, cited(2)) == null)
            val source = detail.sources[0]
            runBlocking { store.correctMemory(source.memoryId, source.revision, "new source version") }
            ui.scrollTo("所选来源已变化", false)
            val changed = ui.scrollTo("来源已改为版本 2", true).window.root
            assertNull(ui.find(changed, "引用的笔记"))
            assertNull(ui.find(changed, cited(1)))
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    private fun dismissCitation() {
        val node = ui.visible("关闭")
        val rect = android.graphics.Rect()
        node.getBoundsInScreen(rect)
        tapScreen(rect.exactCenterX(), rect.exactCenterY())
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

    @Test fun openApprovalCannotReplaceReminderChangedByAnotherSession() {
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck")
        val store = DeviceStore(context)
        val id = UUID.randomUUID()
        val owner = AccountTaskOwner("https://accounts.invalid/", UUID.randomUUID().toString())
        val task = runBlocking {
            store.initialize()
            val source = checkNotNull(store.save("approval fixture").latest)
            store.createAccountTask(owner, id, "Concurrent reminder fixture", listOf(SelectedVersion(source.memoryId, 1))) {}
        }
        val activity = runner.startActivitySync(Intent(context, DraftTaskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            ui.click(task.instruction)
            ui.click("设置复查提醒")
            ui.visible("确认提醒时间")
            val external = runBlocking {
                store.changeAccountReminder(owner, id, 1, UUID.randomUUID(), System.currentTimeMillis() + 3_600_000, null) {}
            }
            ui.click("确认提醒时间")
            ui.visible("任务或提醒已改变，请重新读取。")
            assertEquals(external, runBlocking { store.taskReminder(task.taskId) })
        } finally {
            runner.runOnMainSync { activity.finish() }
            runBlocking { store.cancelLocalTask(task.taskId) }
        }
    }

    @Test fun backVisitsEarlierReminderPagesBeforeLeavingTheQueue() {
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck")
        val store = DeviceStore(context)
        val tag = "Paged review " + UUID.randomUUID().toString().take(8)
        val tasks = runBlocking {
            store.initialize()
            val source = checkNotNull(store.save("synthetic paged reminder source").latest)
            val refs = listOf(SelectedVersion(source.memoryId, source.revision))
            val start = System.currentTimeMillis() + 3_600_000
            (0..20).map { index ->
                val task = store.createLocalTask(UUID.randomUUID(), "$tag $index", refs)
                store.setReminder(task, null, UUID.randomUUID(), start + index * 60_000L)
                task
            }
        }
        try {
            for (fromReminder in listOf(false, true)) {
                val intent = Intent(context, DraftTaskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (fromReminder) intent.action = DraftTaskActivity.OPEN_REVIEWS
                val activity = runner.startActivitySync(intent)
                try {
                    if (!fromReminder) ui.click("全部复查提醒")
                    fun laterPage() {
                        ui.scrollTo("下一页", true)
                        ui.click("下一页")
                        ui.visible(tasks.last().instruction)
                    }
                    laterPage()
                    ui.click(tasks.last().instruction)
                    ui.visible("任务编号 " + tasks.last().taskId)
                    ui.click("返回")
                    ui.visible("上一页")
                    ui.visible(tasks.last().instruction)
                    assertTrue(runner.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK))
                    ui.visible("复查清单")
                    ui.visible(tasks.first().instruction)
                    laterPage()
                    ui.click("返回")
                    ui.visible("复查清单")
                    ui.visible(tasks.first().instruction)
                    ui.click("返回")
                    if (fromReminder) {
                        runner.waitForIdleSync()
                        assertTrue(activity.isFinishing || activity.isDestroyed)
                    } else ui.visible("全部复查提醒")
                } finally { runner.runOnMainSync { activity.finish() } }
            }
        } finally { runBlocking { tasks.forEach { store.cancelLocalTask(it.taskId) } } }
    }

    @Test fun queueUpdatesAfterAccountEditAndReturnsToRemainingReminders() {
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck")
        val store = DeviceStore(context)
        val owner = AccountTaskOwner("https://accounts.invalid/", UUID.randomUUID().toString())
        val firstId = UUID.randomUUID()
        val (first, second) = runBlocking {
            store.initialize()
            val memory = checkNotNull(store.save("queue fixture source").latest)
            val refs = listOf(SelectedVersion(memory.memoryId, 1))
            val a = store.createAccountTask(owner, firstId, "queue soon", refs) {}
            val b = store.createLocalTask(UUID.randomUUID(), "queue later", refs)
            store.setReminder(a, null, UUID.randomUUID(), System.currentTimeMillis() + 600_000)
            store.setReminder(b, null, UUID.randomUUID(), System.currentTimeMillis() + 3_600_000)
            a to b
        }
        val activity = runner.startActivitySync(Intent(context, DraftTaskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            ui.click("全部复查提醒")
            ui.visible("复查清单")
            ui.visible(first.instruction)
            runBlocking { store.changeAccountTask(owner, firstId, 1, TaskChange.Revise("updated queue task")) {} }
            ui.click("updated queue task")
            ui.click("撤销提醒")
            ui.visible("设置复查提醒")
            ui.click("返回")
            ui.visible("复查清单")
            ui.visible(second.instruction)
            assertTrue(ui.find(runner.uiAutomation.rootInActiveWindow, "updated queue task") == null)
            runBlocking { store.cancelLocalTask(second.taskId) }
            ui.visible("没有待复查的任务。")
        } finally {
            runner.runOnMainSync { activity.finish() }
            runBlocking { store.cancelLocalTask(first.taskId); store.cancelLocalTask(second.taskId) }
        }
    }

    @Test fun customTimeIsOnlySavedAfterFinalApproval() {
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck")
        val store = DeviceStore(context)
        val task = runBlocking {
            store.initialize()
            val memory = checkNotNull(store.save("date picker source").latest)
            val id = UUID.randomUUID()
            store.createLocalTask(id, "Select review " + id.toString().take(8), listOf(SelectedVersion(memory.memoryId, 1)))
        }
        val activity = runner.startActivitySync(Intent(context, DraftTaskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            ui.click(task.instruction)
            ui.click("设置复查提醒")
            val today = java.time.LocalDate.now()
            if (today.dayOfMonth > 1 && today == java.time.LocalDateTime.now().plusMinutes(15).toLocalDate()) {
                ui.click("指定日期和时间")
                ui.visible("选择时刻")
                val yesterday = today.minusDays(1)
                val formatter = android.icu.text.DateFormat.getInstanceForSkeleton("yMMMMEEEEd", context.resources.configuration.locales[0])
                val label = formatter.format(java.util.Date.from(yesterday.atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant()))
                ui.click(label)
                ui.click("选择时刻")
                ui.click("核对所选时间")
                ui.visible("请选择将来的复查时间。")
                ui.click("返回日期")
                ui.click("返回提醒")
                ui.visible("确认提醒时间")
                assertTrue(runBlocking { store.taskReminder(task.taskId) == null })
            }
            ui.click("24 小时后")
            ui.click("指定日期和时间")
            ui.click("返回提醒")
            assertTrue(runBlocking { store.taskReminder(task.taskId) == null })
            ui.click("指定日期和时间")
            ui.click("选择时刻")
            ui.click("核对所选时间")
            assertTrue(runBlocking { store.taskReminder(task.taskId) == null })
            val now = System.currentTimeMillis()
            ui.click("确认提醒时间")
            ui.visible("撤销提醒")
            val entry = checkNotNull(runBlocking { store.taskReminder(task.taskId) })
            assertEquals(0L, entry.dueAt % 60_000)
            assertTrue(entry.dueAt - now in (24L * 60 - 2) * 60_000..24L * 60 * 60_000)
        } finally {
            runner.runOnMainSync { activity.finish() }
            runBlocking { store.cancelLocalTask(task.taskId) }
        }
    }

    @Test fun scheduleReloadAndWithdrawReminder() {
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck")
        val store = DeviceStore(context)
        val task = runBlocking {
            store.initialize()
            val memory = checkNotNull(store.save("review source").latest)
            store.createLocalTask(UUID.randomUUID(), "Review fixture", listOf(SelectedVersion(memory.memoryId, 1)))
        }
        fun launch() = runner.startActivitySync(Intent(context, DraftTaskActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val first = launch()
        try {
            ui.click(task.instruction)
            ui.click("设置复查提醒")
            ui.click("1 小时后")
            ui.click("确认提醒时间")
            ui.visible("撤销提醒")
        } finally { runner.runOnMainSync { first.finish() } }
        val second = launch()
        try {
            ui.click("下次复查")
            ui.click("撤销提醒")
            ui.visible("设置复查提醒")
            assertTrue(runBlocking { store.nextReminder() == null })
        } finally { runner.runOnMainSync { second.finish() } }
    }

    @Test fun createAndReopenThroughMemoryManagement() {
        assumeTrue(context.packageName == "app.rianstudio.norvel.taskcheck")
        val store = DeviceStore(context)
        val reopen = InstrumentationRegistry.getArguments().getString("verifyAfterRestart") == "true"
        if (!reopen) runBlocking {
            store.initialize()
            check(store.listLocalTasks(null, 1).isEmpty())
            store.save("Kitchen fixture")
            store.save("Unselected fixture")
        }
        val entry = runner.startActivitySync(Intent(context, MemoryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            ui.click("整理任务")
            if (reopen) {
                ui.click("Group by room")
            } else {
                ui.click("新建整理任务")
                ui.click("Kitchen fixture")
                val field = ui.visible("整理要求")
                var node: AccessibilityNodeInfo? = field
                while (node != null && !node.isEditable) node = node.parent
                checkNotNull(node).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Group by room")
                }).also { assertTrue(it) }
                ui.click("确认创建任务")
            }
            ui.visible("待整理")
            ui.visible("Kitchen fixture")
            val task = runBlocking { store.listLocalTasks(null, 2).single() }
            ui.visible("任务编号 " + task.taskId)
            assertEquals(listOf("Kitchen fixture"), runBlocking { store.localTaskDetail(task.taskId).sources.map { it.content } })
            if (reopen) {
                ui.scrollTo("取消此任务", true)
                ui.click("取消此任务")
                ui.visible("取消这项任务？")
                ui.click("返回")
                ui.visible("Group by room")
                assertNull(runBlocking { store.localTaskDetail(task.taskId).task.cancelledAt })
                ui.scrollTo("取消此任务", true)
                ui.click("取消此任务")
                ui.visible("取消这项任务？")
                ui.click("确认取消任务")
                ui.visible("已取消")
                assertTrue(runBlocking { store.localTaskDetail(task.taskId).task.cancelledAt != null })
            }
        } finally { runner.runOnMainSync { entry.finish() } }
    }
}
