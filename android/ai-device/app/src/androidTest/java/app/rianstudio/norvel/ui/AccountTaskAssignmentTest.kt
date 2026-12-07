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
            fill(ui, "Username", checkNotNull(args.getString("directoryFixtureUser")))
            fill(ui, "Password", checkNotNull(args.getString("fixturePassword")))
            ui.click("Sign In & Register Device")
            ui.click("Me")
            ui.visible("This device is registered to this account")
            fun rename(value: String) {
                ui.click("Rename Device")
                fill(ui, "Device name", value)
                ui.visible(value)
                ui.click("Save Name")
                ui.visible("Rename Device")
                ui.visible(value)
            }
            rename("Directory twins")
            ui.click("Show Device ID")
            ui.visible("Hide Device ID")
            fun number(node: AccessibilityNodeInfo?): String? {
                if (node == null || !node.isVisibleToUser) return null
                val text = node.text?.toString().orEmpty()
                if (text.startsWith("Device ID: ")) return UUID.fromString(text.removePrefix("Device ID: ")).toString()
                for (i in 0 until node.childCount) number(node.getChild(i))?.let { return it }
                return null
            }
            val id = checkNotNull(number(runner.uiAutomation.rootInActiveWindow))
            runner.sendStatus(1, Bundle().apply { putString("fixtureRegistration", id) })
            val token = checkNotNull(args.getString("clientDone"))
            if (marker == "Alpha") {
                runBlocking { awaitFixtureSignal(context, "rename-device-", token, 360_000) }
                rename("Directory renamed")
                ui.visible("Device ID: $id")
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
            fill(ui, "Username", checkNotNull(args.getString("registrationFixtureUser")))
            fill(ui, "Password", checkNotNull(args.getString("fixturePassword")))
            ui.click("Sign In & Register Device")
            ui.visible("Signed in, but this device is not registered yet.")
            ui.visible(context.getString(app.rianstudio.norvel.R.string.storage_unavailable))
            ui.visible("Register Device")
            assertNull(ui.find(runner.uiAutomation.rootInActiveWindow, "Assign Local Task"))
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
            ui.click("Register Device")
            ui.click("Me")
            ui.visible("This device is registered to this account")
            ui.click("Memory")
            ui.scrollTo("Assign Local Task", true)
            ui.click("Assign Local Task")
            ui.visible("No unassigned local tasks")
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
            fill(ui, "Username", fixtureUser)
            fill(ui, "Password", checkNotNull(args.getString("fixturePassword")))
            ui.click("Sign In & Register Device")
            ui.click("Memory")
            ui.scrollTo("Assign Local Task", true)
            ui.click("Assign Local Task")
            ui.click("Assign this fixture")
            ui.visible("Account: $fixtureUser")
            ui.click("View Selected Sources")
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
            ui.scrollTo("Hide Selected Sources", false)
            ui.scrollTo("Source updated to v2", true)
            ui.scrollTo("Hide Selected Sources", false)
            ui.scrollTo("Source deleted", true)
            ui.scrollTo("Hide Selected Sources", false)
            ui.click("Hide Selected Sources")
            ui.click("Close")
            assertNull(runBlocking { store.localTaskDetail(chosen.taskId).task.assignedAt })
            ui.click("Assign Local Task")
            ui.click("Assign this fixture")
            ui.visible("Instructions v1")
            runBlocking { store.changeLocalTask(UUID.fromString(chosen.taskId), 1, TaskChange.Revise("Updated assignment fixture")) {} }
            ui.click("Assign")
            ui.visible("Task or ownership changed. Please check again.")
            assertNull(runBlocking { store.localTaskDetail(chosen.taskId).task.assignedAt })
            ui.click("Re-check")
            ui.click("Updated assignment fixture")
            ui.visible("Instructions v2")
            ui.click("Assign")
            ui.visible("Selected task assigned to this account")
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
            fill(ui, "Username", checkNotNull(args.getString("taskSearchUser")))
            fill(ui, "Password", checkNotNull(args.getString("fixturePassword")))
            ui.click("Sign In & Register Device")
            ui.click("Memory")
            ui.scrollTo("Assign Local Task", true)
            ui.click("Assign Local Task")
            ui.click("ArchiveFixtureOld")
            ui.click("Assign")
            ui.visible("Selected task assigned to this account")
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
            for (label in listOf("Open Local Workspace", "Manage Memories", "Tasks")) {
                ui.scrollTo(label, true)
                ui.click(label)
            }
            ui.scrollTo("Draft saved as memory", true)
            ui.scrollTo("Draft ready for review", true)
            ui.scrollTo("Selected sources changed", true)
            ui.scrollTo("Search instructions or full task ID", false)
            fill(ui, "Search instructions or full task ID", "archivefixtureold")
            ui.click("Search Tasks")
            ui.scrollTo("No matching tasks", true)
            ui.scrollTo("Search instructions or full task ID", false)
            fill(ui, "Search instructions or full task ID", "LOCAL ONLY")
            ui.click("Search Tasks")
            ui.scrollTo("RoomTask local only", true)
            ui.click("RoomTask local only")
            ui.visible("Edit Instructions")
            ui.click("Back")
            ui.scrollTo("Clear Search", true)
            ui.visible("LOCAL ONLY")
            val observeFilter = args.getString("observeFilter") == "true"
            if (observeFilter) {
                fill(ui, "Search instructions or full task ID", "RoomTask 07")
                ui.click("Search Tasks")
                ui.scrollTo("Saved as memory, then deleted", true)
            }
            runner.sendStatus(1, Bundle().apply { putString("taskSearchFixture", "ready") })
            runBlocking { awaitClientReceipt(context, args) }
            if (observeFilter) {
                ui.scrollTo("No matching tasks", true)
                ui.scrollTo("Clear Search", false)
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
            fill(ui, "Username", checkNotNull(args.getString("reviseFixtureUser")))
            fill(ui, "Password", checkNotNull(args.getString("fixturePassword")))
            ui.click("Sign In & Register Device")
            ui.click("Memory")
            ui.scrollTo("Assign Local Task", true)
            ui.click("Assign Local Task")
            ui.click(initial)
            ui.click("Assign")
            ui.visible("Selected task assigned to this account")
            val (saved, reminder) = runBlocking {
                val detail = store.localTaskDetail(id.toString())
                val owner = AccountTaskOwner(checkNotNull(detail.task.ownerOrigin), checkNotNull(detail.task.ownerRegistration))
                val draft = store.storeGeneratedDraft(owner, detail, "RevisionFixtureDraft [1]") {}
                store.saveLocalDraft(id, UUID.fromString(draft.draftId), "RevisionFixtureSaved") {} to
                    store.setReminder(detail.task, null, UUID.randomUUID(), System.currentTimeMillis() + 3_600_000)
            }
            fun status(stage: String) = runner.sendStatus(1, Bundle().apply { putString("revisionFixture", stage) })
            for (label in listOf("Open Local Workspace", "Manage Memories", "Tasks", initial)) {
                ui.scrollTo(label, forward = true)
                ui.click(label)
            }
            if (cancel) {
                fun openCancel() {
                    ui.scrollTo("Cancel Task", true)
                    ui.click("Cancel Task")
                    ui.visible("Cancel this task?")
                }
                openCancel()
                ui.click("Back")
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
                ui.click("Confirm Cancel")
                ui.scrollTo("Instructions or task status changed. Review the current task.", false)
                ui.visible("RevisionClientSaved")
                runBlocking {
                    val current = store.localTaskDetail(id.toString())
                    assertNull(current.task.cancelledAt)
                    assertEquals("RevisionReplacementDraft [1]", current.draft?.content)
                    assertEquals(reminder, store.taskReminder(id.toString()))
                }
                openCancel()
                ui.visible("RevisionClientSaved")
                ui.click("Confirm Cancel")
                ui.scrollTo("Cancelled", false)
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
            ui.click("Edit Instructions")
            fill(ui, "Instructions", "RevisionDeviceStale")
            status("device-editing")
            runBlocking { awaitFixtureSignal(context, "client-revised-", token) }
            ui.click("Save Instructions")
            ui.visible("Instructions or task status changed. Review the current task.")
            ui.visible("RevisionClientSaved")
            ui.click("Edit Instructions")
            fill(ui, "Instructions", "RevisionDeviceFinal")
            status("device-ready")
            runBlocking { awaitFixtureSignal(context, "client-editing-", token) }
            ui.click("Save Instructions")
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
            fill(ui, "Username", checkNotNull(args.getString("pickerFixtureUser")))
            fill(ui, "Password", checkNotNull(args.getString("fixturePassword")))
            ui.click("Sign In & Register Device")
            ui.click("Memory")
            ui.scrollTo("Assign Local Task", true)
            ui.click("Assign Local Task")
            ui.click(instruction)
            ui.click("Assign")
            ui.visible("Selected task assigned to this account")
            runBlocking {
                val detail = store.localTaskDetail(id.toString())
                val owner = AccountTaskOwner(checkNotNull(detail.task.ownerOrigin), checkNotNull(detail.task.ownerRegistration))
                val note = checkNotNull(store.save("Picker second selected source").latest)
                val source = detail.sources.single()
                store.createAccountTask(owner, twin, instruction, listOf(SelectedVersion(source.memoryId, source.revision),
                    SelectedVersion(note.memoryId, note.revision))) {}
            }
            ui.click("Generate Draft")
            fill(ui, "DeepSeek API Key", "sk-" + "0".repeat(32))
            ui.click("Enable Session")
            ui.visible("First generation")
            fill(ui, "Search instructions or full task ID", "no such fixture")
            ui.click("Search Tasks")
            ui.visible("No matching tasks")
            fill(ui, "Search instructions or full task ID", twin.toString().uppercase())
            ui.click("Search Tasks")
            ui.visible("Task ID $twin")
            ui.visible("2 sources selected")
            assertNull(ui.find(runner.uiAutomation.rootInActiveWindow, "Task ID $id"))
            fill(ui, "Search instructions or full task ID", "PICKER")
            ui.click("Search Tasks")
            ui.visible("First generation")
            ui.scrollTo("Task ID $twin", true)
            ui.scrollTo("2 sources selected", true)
            ui.scrollTo("Task ID $id", true)
            ui.scrollTo("1 source selected", true)
            val draft = runBlocking {
                val detail = store.localTaskDetail(id.toString())
                val owner = AccountTaskOwner(checkNotNull(detail.task.ownerOrigin), checkNotNull(detail.task.ownerRegistration))
                store.storeGeneratedDraft(owner, detail, "Picker draft [1]") {}
            }
            fun refuseStale() {
                ui.scrollTo("Task ID $id", true)
                ui.click("Task ID $id")
                ui.visible("Task, sources, or draft changed. Reload tasks.")
                ui.click("Reload Tasks")
            }
            refuseStale()
            ui.scrollTo("Regenerate · Replaces draft pending review", true)
            runBlocking { store.saveLocalDraft(id, UUID.fromString(draft.draftId), "Picker final") {} }
            refuseStale()
            ui.scrollTo("Regenerate · Previous draft saved as memory", true)
            runBlocking {
                val other = store.localTaskDetail(twin.toString())
                assertEquals(2, other.sources.size)
                assertNull(other.draft)
                assertNull(other.task.cancelledAt)
                store.cancelLocalTask(twin.toString())
                store.cancelLocalTask(id.toString())
            }
            refuseStale()
            ui.visible("No matching tasks")
            ui.click("Clear Search")
            ui.visible("No tasks ready for draft generation")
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
        val instruction = "List the items and quantities to buy by room, citing the source number on each line"
        val task = runBlocking {
            store.initialize()
            val kitchen = checkNotNull(store.save("Kitchen: buy two ceiling lights.").latest)
            val bedroom = checkNotNull(store.save("Bedroom: buy three light bulbs.").latest)
            store.save("Unselected test note")
            store.createLocalTask(UUID.randomUUID(), instruction,
                listOf(kitchen, bedroom).map { SelectedVersion(it.memoryId, it.revision) })
        }
        val activity = runner.startActivitySync(Intent(context, DeviceAccountActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val ui = ForegroundControls(runner.uiAutomation)
        try {
            fill(ui, "Username", "task-owner")
            fill(ui, "Password", checkNotNull(args.getString("fixturePassword")))
            ui.click("Sign In & Register Device")
            ui.click("Memory")
            ui.scrollTo("Assign Local Task", true)
            ui.click("Assign Local Task")
            ui.click(instruction)
            ui.click("Assign")
            ui.visible("Selected task assigned to this account")
            ui.click("Generate Draft")
            fill(ui, "DeepSeek API Key", secret)
            ui.click("Enable Session")
            ui.click(instruction)
            ui.visible("Draft saved. View it in task details.", 110_000)
            val detail = runBlocking { store.localTaskDetail(task.taskId) }
            val draft = checkNotNull(detail.draft).content
            assertTrue(draft.contains("ceiling lights", ignoreCase = true) && draft.contains("light bulbs", ignoreCase = true))
            assertTrue(draft.contains("[1]") && draft.contains("[2]"))
            assertTrue(!draft.contains("Unselected test note"))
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
            fill(ui, "Username", checkNotNull(args.getString("fixtureUser")))
            fill(ui, "Password", checkNotNull(args.getString("fixturePassword")))
            ui.click("Sign In & Register Device")
            ui.click("Memory")
            ui.scrollTo("Generate Draft", true)
            ui.visible("Generate Draft")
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
            ui.click("Generate Draft")
            fill(ui, "DeepSeek API Key", secret)
            ui.click("Enable Session")
            ui.visible("First generation")
            ui.click(instruction)
            ui.visible("Draft saved. View it in task details.", 120_000)
            ui.click("Disable Draft Cloud Inference")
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
            for (label in listOf("Open Local Workspace", "Manage Memories", "Tasks", instruction, "View Saved Memory")) {
                ui.scrollTo(label, forward = true)
                ui.click(label)
            }
            ui.visible("Version 1")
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
            fill(ui, "Username", "task-owner")
            fill(ui, "Password", checkNotNull(args.getString("fixturePassword")))
            ui.click("Sign In & Register Device")
            ui.click("Me")
            ui.visible("This device is registered to this account")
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
            fill(ui, "Username", checkNotNull(args.getString("reviewFixtureUser")))
            fill(ui, "Password", checkNotNull(args.getString("fixturePassword")))
            ui.click("Sign In & Register Device")
            ui.click("Me")
            ui.visible("This device is registered to this account")
            ui.click("Memory")
            val path = listOf("Open Local Workspace", "Manage Memories") + if (creatingTask) listOf("Tasks", "New Task") else listOf("Edit Memory")
            for (label in path) {
                ui.scrollTo(label, true)
                ui.click(label)
            }
            val visibleText = if (creatingTask) {
                ui.scrollTo(text, true)
                ui.click(text)
                ui.scrollTo("Verify Selected Notes", false)
                ui.click("Verify Selected Notes")
                ui.click("Show unchanged notes (1)")
                text
            } else {
                ui.visible("Version 1")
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
                assertNull(ui.find(root, "Save"))
                ui.scrollTo(context.getString(app.rianstudio.norvel.R.string.no_memory), true)
                assertTrue(runBlocking { store.listLocalMemories(null, 10).items.isEmpty() })
                return
            }
            val missing = ui.visible("Deleted · Previously selected v1").window.root
            assertNull(ui.find(missing, text))
            ui.click("Back to Edit")
            ui.visible("Select Sources (1/16)")
            ui.scrollTo(context.getString(app.rianstudio.norvel.R.string.no_memory), true)
            ui.scrollTo("Verify Selected Notes", false)
            ui.click("Verify Selected Notes")
            ui.click("Remove deleted note")
            ui.click("Apply")
            ui.visible("Select Sources (0/16)")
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
            fill(ui, "Username", checkNotNull(args.getString("reviewFixtureUser")))
            fill(ui, "Password", checkNotNull(args.getString("fixturePassword")))
            ui.click("Sign In & Register Device")
            ui.click("Memory")
            ui.scrollTo("Assign Local Task", true)
            ui.click("Assign Local Task")
            ui.click("SharedReview task")
            ui.click("Assign")
            ui.visible("Selected task assigned to this account")
            runBlocking {
                val detail = store.localTaskDetail(id.toString())
                val owner = AccountTaskOwner(checkNotNull(detail.task.ownerOrigin), checkNotNull(detail.task.ownerRegistration))
                store.storeGeneratedDraft(owner, detail, finalText) {}
            }
            for (label in listOf("Open Local Workspace", "Manage Memories", "Tasks", "SharedReview task", "Review & Save as Memory")) {
                ui.scrollTo(label, forward = true)
                ui.click(label)
            }
            ui.visible("Review Memory")
            val localEdit = "$finalText local edit"
            if (action == OpenReviewAction.CLIENT_SAVES) {
                fill(ui, context.getString(app.rianstudio.norvel.R.string.memory_label), localEdit)
                ui.visible(localEdit)
            }
            runner.sendStatus(1, Bundle().apply { putString("norvelFixture", "device-review") })
            if (action == OpenReviewAction.CLIENT_SAVES) {
                ui.visible("This draft has already been saved", timeoutMs = 180_000)
                val stored = runBlocking { store.listLocalMemories(null, 10, finalText).items.single() }
                assertEquals(finalText, stored.content)
                assertEquals("client", stored.sourceKind)
                ui.visible("Saved memory ID: ${stored.memoryId}")
                val root = ui.visible(localEdit).window.root
                assertNull(ui.find(root, "Save"))
                ui.click("Back to Details")
                ui.scrollTo("View Saved Memory", true)
                ui.click("View Saved Memory")
                ui.visible(finalText)
                assertNull(ui.find(runner.uiAutomation.rootInActiveWindow, localEdit))
                runner.sendStatus(1, Bundle().apply { putString("savedFixtureMemory", stored.memoryId) })
                runBlocking { awaitClientReceipt(context, args) }
                return
            }
            if (action == OpenReviewAction.DELETE_SOURCE) {
                val token = checkNotNull(args.getString("clientDone"))
                runBlocking { awaitFixtureSignal(context, "declined-delete-", token) }
                ui.visible("Review Memory")
                assertNotNull(runBlocking { store.localTaskDetail(id.toString()).draft })
                runner.sendStatus(1, Bundle().apply { putString("norvelFixture", "review-retained") })
                runBlocking { awaitFixtureSignal(context, "source-deleted-", token) }
                ui.scrollTo("Selected sources changed", false)
                ui.scrollTo("Source deleted", true)
                val root = runner.uiAutomation.rootInActiveWindow
                assertNull(ui.find(root, "Review Memory"))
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
                ui.click("Save")
            }
            ui.scrollTo("Draft saved as memory", forward = false)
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
            fill(ui, "Username", checkNotNull(args.getString("fixtureUser")))
            fill(ui, "Password", checkNotNull(args.getString("fixturePassword")))
            ui.click("Sign In & Register Device")
            ui.click("Memory")
            ui.scrollTo("Assign Local Task", true)
            ui.click("Assign Local Task")
            ui.click(task.currentInstruction)
            ui.click("Assign")
            ui.visible("Selected task assigned to this account")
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
            fill(ui, "Username", checkNotNull(args.getString(userArgument)))
            fill(ui, "Password", checkNotNull(args.getString("fixturePassword")))
            ui.click("Sign In & Register Device")
            ui.click("Memory")
            ui.scrollTo("Assign Local Task", true)
            ui.click("Assign Local Task")
            ui.click(task.currentInstruction)
            ui.click("Assign")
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
            fill(ui, "Username", checkNotNull(args.getString(userArg)))
            fill(ui, "Password", checkNotNull(args.getString("fixturePassword")))
            ui.click("Sign In & Register Device")
            ui.click("Me")
            ui.visible("This device is registered to this account")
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
