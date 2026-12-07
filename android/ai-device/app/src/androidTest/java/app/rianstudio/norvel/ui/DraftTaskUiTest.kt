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
                var field: AccessibilityNodeInfo? = ui.scrollTo("Search instructions or full task ID", false)
                while (field != null && !field.isEditable) field = field.parent
                assertTrue(checkNotNull(field).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
                }))
                ui.click("Search Tasks")
            }
            searchTasks(tag)
            ui.scrollTo("No matching tasks", true)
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
            ui.visible("Cancelled")
            ui.click("$tag revised oldest")
            ui.visible("Task ID $oldest")
            runBlocking { store.changeAccountTask(owner, neighbor, 1, TaskChange.Revise("$tag updated nearby")) {} }
            ui.click("Back")
            ui.visible("$tag updated nearby")
            ui.visible("$tag revised oldest")
            ui.click("$tag revised oldest")
            ui.visible("Task ID $oldest")
            assertTrue(runner.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK))
            ui.visible("$tag updated nearby")
            ui.visible("$tag revised oldest")
            ui.scrollTo("$tag newest", false)
            ui.scrollTo("Clear Search", false)
            ui.visible(tag)
            ui.click("Clear Search")
            ui.scrollTo(unfilteredHead, true)
            ui.scrollTo(more, true)
            ui.click(more)
            ui.visible("$tag updated nearby")
            ui.scrollTo(outsideFilter, true)
            ui.click(outsideFilter)
            ui.visible("Task ID $boundary")
            ui.click("Back")
            searchTasks(oldest.toString().uppercase())
            ui.scrollTo("$tag revised oldest", true)
            ui.visible("Cancelled")
            ui.click("$tag revised oldest")
            ui.visible("Task ID $oldest")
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
                ui.scrollTo("Review & Save as Memory", true)
                ui.click("Review & Save as Memory")
                var field: AccessibilityNodeInfo? = ui.visible("Memory content")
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
                ui.scrollTo("Selected sources changed", false)
                ui.scrollTo("Draft status changed. Review the current task.", true)
                assertNull(ui.find(runner.uiAutomation.rootInActiveWindow, "Save"))
                assertTrue(runBlocking { store.localTaskDetail(id.toString()).draft == null })
                assertTrue(runBlocking { store.listLocalMemories(null, 10, edited).items.isEmpty() })
            } else {
                ui.click("Save")
                ui.scrollTo("Draft saved as memory", false)
                val saved = checkNotNull(runBlocking { store.accountTask(owner, id) {}.draft })
                assertEquals(original.content, saved.content)
                val memory = runBlocking { store.getMemory(UUID.fromString(saved.savedMemoryId)) {} }
                assertEquals(edited, memory.content)
                assertEquals("device", memory.sourceKind)
                ui.scrollTo("View Saved Memory", true)
                ui.click("View Saved Memory")
                ui.visible("Version 1")
                ui.visible(edited)
                val corrected = "$edited corrected"
                runBlocking { store.correctMemory(memory.memoryId, memory.revision, corrected) }
                ui.visible("Version 2")
                ui.visible(corrected)
                runBlocking {
                    val client = UUID.randomUUID()
                    val ticket = store.prepareMutation(client, MutationKind.DELETE) {}
                    store.mutateMemory(client, UUID.fromString(ticket.requestId), MemoryMutation.Delete(UUID.fromString(memory.memoryId))) {}
                }
                val missing = ui.visible("This memory can no longer be found for this task.").window.root
                assertTrue(ui.find(missing, corrected) == null)
                ui.click("Close")
                ui.scrollTo("Saved as memory, then deleted", false)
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
            ui.click("New Task")
            fill("Instructions", instruction)
            for (note in notes) {
                ui.scrollTo(note.content, true)
                ui.click(note.content)
            }
            val term = notes.first().content
            fill("Search memory text", term)
            ui.scrollTo("Search", false)
            ui.click("Search")
            ui.visible("Results for \"$term\"")
            ui.click("Verify Selected Notes")
            ui.visible("All 3 notes are unchanged.")
            ui.click("Show unchanged notes (3)")
            ui.scrollTo("Remove note", true)
            ui.click("Remove note")
            ui.visible("Undo removal")
            ui.click("Undo removal")
            ui.click("Remove note")
            ui.click("Back to Edit")
            val updated = "corrected $tag"
            runBlocking {
                store.correctMemory(notes[1].memoryId, 1, updated)
                val client = UUID.randomUUID()
                val ticket = store.prepareMutation(client, MutationKind.DELETE) {}
                store.mutateMemory(client, UUID.fromString(ticket.requestId),
                    MemoryMutation.Delete(UUID.fromString(notes[2].memoryId))) {}
            }
            ui.click("Create Task")
            ui.visible("Apply")
            ui.scrollTo("The remaining 1 selected notes will be kept.", false)
            ui.scrollTo(updated, true)
            ui.click("Use v2")
            ui.click("Back to Edit")
            ui.visible("Select Sources (3/16)")
            assertTrue(runBlocking { store.listLocalTasks(null, 10).none { it.instruction == instruction } })
            ui.click("Create Task")
            ui.click("Use v2")
            ui.click("Remove deleted note")
            val thirdVersion = "$updated again"
            runBlocking { store.correctMemory(notes[1].memoryId, 2, thirdVersion) }
            val refreshed = ui.visible(thirdVersion).window.root
            assertNull(ui.find(refreshed, updated))
            var submit: AccessibilityNodeInfo? = ui.visible("Apply")
            while (submit != null && submit.className != "android.widget.Button" && !submit.isClickable) submit = submit.parent
            assertTrue(!checkNotNull(submit).isEnabled)
            ui.click("Use v3")
            ui.scrollTo("Show unchanged notes (1)", true)
            ui.click("Show unchanged notes (1)")
            ui.scrollTo(notes[0].content, true)
            ui.scrollTo("Remove note", true)
            ui.click("Remove note")
            ui.click("Apply")
            ui.visible("Select Sources (1/16)")
            ui.visible("Results for \"$term\"")
            ui.click("Create Task")
            ui.visible(instruction)
            ui.visible("Pending")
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
            val downlight = checkNotNull(store.save("Packaging specification details. ".repeat(10) + "Living room lighting downlight quote $tag unselected marker").latest)
            val tile = checkNotNull(store.save("Bathroom tiles $tag").latest)
            val budget = checkNotNull(store.save("Living room lighting budget $tag").latest)
            repeat(21) { n -> store.save("Living room sofa $tag v${n + 1}") }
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
                fill("Search memory text", value)
                ui.click("Search")
                ui.visible("Results for \"$value\"")
            }
            ui.click("New Task")
            fill("Instructions", instruction)
            search("Living room lighting")
            ui.scrollTo(exact.content, true)
            ui.click(exact.content)
            val more = context.getString(app.rianstudio.norvel.R.string.memory_load_more)
            ui.scrollTo(more, true)
            ui.click(more)
            val expectedExcerpt = runBlocking { store.localTaskSources("Living room lighting", 20, 20).single { it.memoryId == lighting.memoryId }.excerpt }
            assertTrue(expectedExcerpt.contains("Living room lighting downlight quote $tag"))
            val relatedNode = ui.scrollTo(expectedExcerpt, true)
            ui.visible("Related note")
            assertNull(ui.find(relatedNode.window.root, tiles.content))
            ui.click(expectedExcerpt)
            search("tiles")
            ui.scrollTo(tiles.content, true)
            ui.scrollTo("Select Sources (2/16)", false)
            val updated = "Living room lighting budget revised $tag"
            runBlocking {
                store.correctMemory(exact.memoryId, exact.revision, updated)
                val client = UUID.randomUUID()
                val ticket = store.prepareMutation(client, MutationKind.DELETE) {}
                store.mutateMemory(client, UUID.fromString(ticket.requestId),
                    MemoryMutation.Delete(UUID.fromString(lighting.memoryId))) {}
            }
            ui.click("Create Task")
            ui.visible("Apply")
            val reviewRoot = ui.scrollTo(updated, true).window.root
            assertNull(ui.find(reviewRoot, "Living room lighting downlight quote $tag"))
            assertTrue(runBlocking { store.listLocalTasks(null, 10).none { it.instruction == instruction } })
            ui.click("Use v2")
            ui.click("Remove deleted note")
            ui.click("Apply")
            ui.visible("Select Sources (1/16)")
            ui.click("Create Task")
            ui.visible("Pending")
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
            ui.click("New Task")
            fun fill(label: String, value: String) {
                var node: AccessibilityNodeInfo? = ui.scrollTo(label, forward = false)
                while (node != null && !node.isEditable) node = node.parent
                assertTrue(checkNotNull(node).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
                }))
            }
            fun search(value: String) {
                fill("Search memory text", value)
                ui.click("Search")
                ui.visible("Results for \"$value\"")
            }
            fun clickRow(label: String) {
                ui.scrollTo(label, forward = true)
                ui.click(label)
            }
            fill("Instructions", instruction)
            search(room.lowercase())
            clickRow(notes.last().content)
            clickRow("Load More")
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
            ui.visible("No matching memories")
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
            val empty = ui.scrollTo("No matching memories", true).window.root
            assertNull(ui.find(empty, arriving))
            ui.visible("Select Sources (2/16)")
            ui.click("Clear Search")
            search(other.lowercase())
            clickRow(other)
            ui.scrollTo("Select Sources (3/16)", false)
            runBlocking { store.correctMemory(separate.memoryId, 1, "$other updated") }
            ui.scrollTo("$other updated", true)
            ui.scrollTo("Selected v1, current v2.", true)
            clickRow("Use Current Version")
            ui.scrollTo("Select Sources (3/16)", false)
            ui.click("Create Task")
            ui.visible("Pending")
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
            ui.visible("Cited Notes")
            ui.visible("Source [2] · v1")
            val single = ui.visible(cited(2)).window.root
            assertTrue(ui.find(single, "Source [2] · v1") != null)
            assertTrue(ui.find(single, cited(1)) == null)
            dismissCitation()
            tapCharacter(draft, draft.indexOf("[1,3]") + 1)
            val group = ui.visible("Source [3] · v1").window.root
            assertTrue(ui.find(group, "Source [1] · v1") != null)
            assertTrue(ui.find(group, cited(1)) != null && ui.find(group, cited(3)) != null)
            assertTrue(ui.find(group, cited(2)) == null)
            val source = detail.sources[0]
            runBlocking { store.correctMemory(source.memoryId, source.revision, "new source version") }
            ui.scrollTo("Selected sources changed", false)
            val changed = ui.scrollTo("Source updated to v2", true).window.root
            assertNull(ui.find(changed, "Cited Notes"))
            assertNull(ui.find(changed, cited(1)))
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    private fun dismissCitation() {
        val node = ui.visible("Close")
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
            ui.click("Set Review Reminder")
            ui.visible("Confirm Reminder")
            val external = runBlocking {
                store.changeAccountReminder(owner, id, 1, UUID.randomUUID(), System.currentTimeMillis() + 3_600_000, null) {}
            }
            ui.click("Confirm Reminder")
            ui.visible("Task or reminder changed. Please reload.")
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
                    if (!fromReminder) ui.click("All Review Reminders")
                    fun laterPage() {
                        ui.scrollTo("Next Page", true)
                        ui.click("Next Page")
                        ui.visible(tasks.last().instruction)
                    }
                    laterPage()
                    ui.click(tasks.last().instruction)
                    ui.visible("Task ID " + tasks.last().taskId)
                    ui.click("Back")
                    ui.visible("Previous Page")
                    ui.visible(tasks.last().instruction)
                    assertTrue(runner.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK))
                    ui.visible("Review Queue")
                    ui.visible(tasks.first().instruction)
                    laterPage()
                    ui.click("Back")
                    ui.visible("Review Queue")
                    ui.visible(tasks.first().instruction)
                    ui.click("Back")
                    if (fromReminder) {
                        runner.waitForIdleSync()
                        assertTrue(activity.isFinishing || activity.isDestroyed)
                    } else ui.visible("All Review Reminders")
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
            ui.click("All Review Reminders")
            ui.visible("Review Queue")
            ui.visible(first.instruction)
            runBlocking { store.changeAccountTask(owner, firstId, 1, TaskChange.Revise("updated queue task")) {} }
            ui.click("updated queue task")
            ui.click("Cancel Reminder")
            ui.visible("Set Review Reminder")
            ui.click("Back")
            ui.visible("Review Queue")
            ui.visible(second.instruction)
            assertTrue(ui.find(runner.uiAutomation.rootInActiveWindow, "updated queue task") == null)
            runBlocking { store.cancelLocalTask(second.taskId) }
            ui.visible("No tasks waiting for review.")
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
            ui.click("Set Review Reminder")
            val today = java.time.LocalDate.now()
            if (today.dayOfMonth > 1 && today == java.time.LocalDateTime.now().plusMinutes(15).toLocalDate()) {
                ui.click("Choose Date & Time")
                ui.visible("Select Time")
                val yesterday = today.minusDays(1)
                val formatter = android.icu.text.DateFormat.getInstanceForSkeleton("yMMMMEEEEd", context.resources.configuration.locales[0])
                val label = formatter.format(java.util.Date.from(yesterday.atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant()))
                ui.click(label)
                ui.click("Select Time")
                ui.click("Confirm Time")
                ui.visible("Please select a future review time.")
                ui.click("Back to Date")
                ui.click("Back")
                ui.visible("Confirm Reminder")
                assertTrue(runBlocking { store.taskReminder(task.taskId) == null })
            }
            ui.click("In 24 hours")
            ui.click("Choose Date & Time")
            ui.click("Back")
            assertTrue(runBlocking { store.taskReminder(task.taskId) == null })
            ui.click("Choose Date & Time")
            ui.click("Select Time")
            ui.click("Confirm Time")
            assertTrue(runBlocking { store.taskReminder(task.taskId) == null })
            val now = System.currentTimeMillis()
            ui.click("Confirm Reminder")
            ui.visible("Cancel Reminder")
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
            ui.click("Set Review Reminder")
            ui.click("In 1 hour")
            ui.click("Confirm Reminder")
            ui.visible("Cancel Reminder")
        } finally { runner.runOnMainSync { first.finish() } }
        val second = launch()
        try {
            ui.click("Next Review")
            ui.click("Cancel Reminder")
            ui.visible("Set Review Reminder")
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
            ui.click("Tasks")
            if (reopen) {
                ui.click("Group by room")
            } else {
                ui.click("New Task")
                ui.click("Kitchen fixture")
                val field = ui.visible("Instructions")
                var node: AccessibilityNodeInfo? = field
                while (node != null && !node.isEditable) node = node.parent
                checkNotNull(node).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Group by room")
                }).also { assertTrue(it) }
                ui.click("Create Task")
            }
            ui.visible("Pending")
            ui.visible("Kitchen fixture")
            val task = runBlocking { store.listLocalTasks(null, 2).single() }
            ui.visible("Task ID " + task.taskId)
            assertEquals(listOf("Kitchen fixture"), runBlocking { store.localTaskDetail(task.taskId).sources.map { it.content } })
            if (reopen) {
                ui.scrollTo("Cancel Task", true)
                ui.click("Cancel Task")
                ui.visible("Cancel this task?")
                ui.click("Back")
                ui.visible("Group by room")
                assertNull(runBlocking { store.localTaskDetail(task.taskId).task.cancelledAt })
                ui.scrollTo("Cancel Task", true)
                ui.click("Cancel Task")
                ui.visible("Cancel this task?")
                ui.click("Confirm Cancel")
                ui.visible("Cancelled")
                assertTrue(runBlocking { store.localTaskDetail(task.taskId).task.cancelledAt != null })
            }
        } finally { runner.runOnMainSync { entry.finish() } }
    }
}
