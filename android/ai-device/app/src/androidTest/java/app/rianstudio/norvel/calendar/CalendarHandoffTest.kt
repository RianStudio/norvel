package app.rianstudio.norvel.calendar

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import app.rianstudio.norvel.storage.cancelLocalTask
import app.rianstudio.norvel.storage.EditorPreviewTime
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.storage.DraftTask
import app.rianstudio.norvel.storage.SelectedVersion
import app.rianstudio.norvel.storage.StoreFailure
import app.rianstudio.norvel.storage.StoreIssue
import app.rianstudio.norvel.storage.TaskReminder
import app.rianstudio.norvel.ui.DraftTaskActivity
import app.rianstudio.norvel.ui.ForegroundControls
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

class CalendarHandoffTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val context = runner.targetContext

    @Test fun lockedDeviceRejectsCalendarBeforeDispatch() {
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck" &&
            context.getSystemService(KeyguardManager::class.java).isDeviceLocked)
        val task = DraftTask(UUID.randomUUID().toString(), "Locked fixture", System.currentTimeMillis())
        val reminder = TaskReminder(task.taskId, UUID.randomUUID().toString(), task.createdAt + 3600000, null)
        try {
            runBlocking { DeviceStore(context).calendarHistory(task.taskId, null, 8) }
            fail("Locked history should be unreadable")
        } catch (error: StoreFailure) { assertEquals(StoreIssue.LOCKED, error.issue) }
        try {
            runBlocking {
                DeviceStore(context).openCalendarReview(UUID.randomUUID(), task, reminder, "fixture/Editor", "fixture",
                    EditorPreviewTime(task.createdAt)) { throw AssertionError("Locked dispatch") }
            }
            fail("Expected locked storage")
        } catch (error: StoreFailure) { assertEquals(StoreIssue.LOCKED, error.issue) }
    }

    @Test fun readOlderCalendarReceiptsFromTaskDetails() {
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck")
        val store = DeviceStore(context)
        val task = runBlocking {
            store.initialize()
            val source = checkNotNull(store.save("calendar history source").latest)
            val id = UUID.randomUUID()
            val task = store.createLocalTask(id, "Calendar history " + id.toString().take(8), listOf(SelectedVersion(source.memoryId, 1)))
            val reminder = store.setReminder(task, null, UUID.randomUUID(), System.currentTimeMillis() + 3_600_000)
            repeat(9) { index ->
                store.openCalendarReview(UUID.randomUUID(), task, reminder, "fixture/Calendar$index", "fixture-signer",
                    EditorPreviewTime()) { false }
            }
            store.cancelLocalTask(task.taskId)
        }
        val activity = runner.startActivitySync(Intent(context, DraftTaskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            val ui = ForegroundControls(runner.uiAutomation)
            ui.click(task.instruction)
            ui.click("View Calendar History")
            ui.visible("fixture/Calendar8")
            ui.click("Older")
            ui.visible("fixture/Calendar0")
            ui.click("Newer")
            ui.visible("fixture/Calendar8")
            ui.click("Close")
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    @Test fun dueReminderClosesRecipientAndApprovalUntilRescheduled() {
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck" &&
            InstrumentationRegistry.getArguments().getString("calendarFixture") == "true")
        val store = DeviceStore(context)
        val task = runBlocking {
            store.initialize()
            val source = checkNotNull(store.save("calendar expiry source").latest)
            val id = UUID.randomUUID()
            store.createLocalTask(id, "Calendar expiry " + id.toString().take(8), listOf(SelectedVersion(source.memoryId, 1)))
        }
        val activity = runner.startActivitySync(Intent(context, DraftTaskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val ui = ForegroundControls(runner.uiAutomation)
        try {
            ui.click(task.instruction)
            ui.visible("Set Review Reminder")
            fun schedule(delayMs: Long) = runBlocking {
                val current = store.taskReminder(task.taskId)
                store.setReminder(task, current, UUID.randomUUID(), System.currentTimeMillis() + delayMs)
            }
            fun checkExpired(reminder: TaskReminder) {
                ui.visible("Mark Reviewed", 50_000)
                val root = runner.uiAutomation.rootInActiveWindow
                assertNull(ui.find(root, "Schedule Review in Calendar"))
                assertNull(ui.find(root, "Choose Calendar App"))
                assertNull(ui.find(root, "Open Calendar Editor"))
                runBlocking {
                    assertNull(store.lastCalendarHandoff(task.taskId))
                    assertEquals(reminder, store.taskReminder(task.taskId))
                }
            }
            val choosing = schedule(25_000)
            ui.click("Schedule Review in Calendar")
            ui.visible("Choose Calendar App")
            checkExpired(choosing)

            val previewing = schedule(25_000)
            ui.click("Schedule Review in Calendar")
            val component = ComponentName(context.packageName + ".test", "app.rianstudio.norvel.calendar.CalendarFixtureActivity")
            ui.click(component.flattenToShortString())
            ui.visible("Open Calendar Editor")
            checkExpired(previewing)

            schedule(3_600_000)
            ui.click("Schedule Review in Calendar")
            ui.visible("Choose Calendar App")
            ui.click("Back")
            assertNull(runBlocking { store.lastCalendarHandoff(task.taskId) })
        } finally { runner.runOnMainSync { activity.finish() } }
    }

    @Test fun stockCalendarCanDeclineTheHandoffWithoutAnAccount() {
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck" && Build.VERSION.SDK_INT == 28 &&
            Build.HARDWARE in setOf("ranchu", "goldfish") &&
            InstrumentationRegistry.getArguments().getString("disposableStockCalendar") == "true")
        val calendar = "com.android.calendar"
        assertTrue(context.packageManager.getApplicationInfo(calendar, 0).flags and ApplicationInfo.FLAG_SYSTEM != 0)
        val store = DeviceStore(context)
        val task = runBlocking {
            store.initialize()
            val source = checkNotNull(store.save("stock-calendar-source").latest)
            val id = UUID.randomUUID()
            val task = store.createLocalTask(id, "Stock calendar " + id.toString().take(8), listOf(SelectedVersion(source.memoryId, 1)))
            store.setReminder(task, null, UUID.randomUUID(), System.currentTimeMillis() + 3_600_000)
            task
        }
        val activity = runner.startActivitySync(Intent(context, DraftTaskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            val ui = ForegroundControls(runner.uiAutomation)
            val editor = activity.calendarEditors().single { it.component.packageName == calendar }
            ui.click(task.instruction)
            ui.click("Schedule Review in Calendar")
            ui.click(editor.component.flattenToShortString())
            ui.click("Open Calendar Editor")
            val end = SystemClock.elapsedRealtime() + 20_000
            while (runner.uiAutomation.rootInActiveWindow?.packageName != calendar && SystemClock.elapsedRealtime() < end)
                SystemClock.sleep(100)
            assertEquals(calendar, runner.uiAutomation.rootInActiveWindow?.packageName)
            ui.visible("No calendars")
            ui.click("Cancel")
            assertEquals("opened", runBlocking { store.lastCalendarHandoff(task.taskId)?.outcome })
            val reopened = runner.startActivitySync(Intent(context, DraftTaskActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
            try {
                ui.click(task.instruction)
                ui.visible("Last calendar handoff · Open request accepted by system")
                runner.sendStatus(1, Bundle().apply { putString("norvelFixture", "stock-calendar-cancelled") })
            } finally { runner.runOnMainSync { reopened.finish() } }
        } finally {
            runner.runOnMainSync { activity.finish() }
            runBlocking { store.cancelLocalTask(task.taskId) }
        }
    }

    @Test fun previewCancelAndOpenOnlyChosenEditor() {
        val mode = InstrumentationRegistry.getArguments().getString("calendarFixture")
        val fossify = mode == "fossify25"
        assumeTrue(context.packageName == "app.rianstudio.norvel.remindercheck" && mode in listOf("true", "absent", "fossify25", "expired"))
        if (fossify) assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val start = if (fossify) LocalDate.now().plusDays(2).atTime(23, 45).atZone(ZoneId.systemDefault())
            .toInstant().toEpochMilli() else System.currentTimeMillis() + 3_600_000L
        val store = DeviceStore(context)
        val (task, reminder) = runBlocking {
            store.initialize()
            val memory = checkNotNull(store.save("private-calendar-source-fixture").latest)
            val id = UUID.randomUUID()
            val task = store.createLocalTask(id, "Calendar fixture ${id.toString().take(8)}", listOf(SelectedVersion(memory.memoryId, 1)))
            task to store.setReminder(task, null, UUID.randomUUID(), start)
        }
        val activity = runner.startActivitySync(Intent(context, DraftTaskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            val ui = ForegroundControls(runner.uiAutomation)
            val component = if (fossify) ComponentName("org.fossify.calendar", "org.fossify.calendar.activities.EventActivity")
                else ComponentName(context.packageName + ".test", "app.rianstudio.norvel.calendar.CalendarFixtureActivity")
            val choice = component.flattenToShortString()
            ui.click(task.instruction)
            ui.click("Schedule Review in Calendar")
            if (mode == "absent") {
                ui.visible("No calendar apps available on this device.")
                ui.click("Back")
                assertNull(runBlocking { store.lastCalendarHandoff(task.taskId) })
                return
            }
            val editor = activity.calendarEditors().single { it.component == component }
            runner.runOnMainSync {
                assertFalse(activity.openApprovedCalendar(editor.copy(signer = "changed-fixture-signer"), reminder.dueAt))
            }
            ui.click(choice)
            ui.visible("Title: Task Review")
            ui.click("Cancel")
            assertNull(runBlocking { store.lastCalendarHandoff(task.taskId) })
            ui.click("Schedule Review in Calendar")
            ui.click(choice)
            if (mode == "expired") {
                ui.visible("Preview expired; check again", 145_000)
                assertNull(ui.find(runner.uiAutomation.rootInActiveWindow, "Open Calendar Editor"))
                assertNull(runBlocking { store.lastCalendarHandoff(task.taskId) })
                ui.click("Preview expired; check again")
                ui.visible("Choose Calendar App")
                ui.click(choice)
            }
            ui.click("Open Calendar Editor")
            if (fossify) checkFossifyDraftAndDiscard(ui, component, start)
            else {
                val discard = "Discard fixture " + reminder.dueAt
                // The system may keep its app check in front of a freshly installed editor.
                ui.visible(discard, 60_000)
                ui.click(discard)
            }
            val receipt = checkNotNull(runBlocking { store.lastCalendarHandoff(task.taskId) })
            assertEquals("opened", receipt.outcome)
            assertEquals(editor.signer, receipt.signer)
            assertEquals(component.flattenToString(), receipt.component)
            assertEquals(reminder.dueAt, receipt.start)
            assertEquals(start + 30 * 60_000L, receipt.end)
            runBlocking { store.cancelLocalTask(task.taskId) }
            ui.click(task.instruction)
            ui.visible("Last calendar handoff · Open request accepted by system")
            ui.click("View Calendar History")
            ui.visible(component.flattenToString())
            ui.visible("Open request accepted by system")
            ui.click("Close")
        } finally {
            runner.runOnMainSync { activity.finish() }
            runBlocking { store.cancelLocalTask(task.taskId) }
        }
    }

    private fun checkFossifyDraftAndDiscard(ui: ForegroundControls, component: ComponentName, start: Long) {
        val automation = runner.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS }
        assertEquals(component.packageName, ui.visible("Task Review").packageName.toString())
        val root = checkNotNull(automation.rootInActiveWindow)
        fun field(name: String) = root.findAccessibilityNodeInfosByViewId("${component.packageName}:id/$name").single().text.toString()
        assertEquals("Task Review", field("event_title"))
        assertEquals("Location", field("event_location"))
        assertEquals("Description", field("event_description"))
        val begin = java.time.Instant.ofEpochMilli(start).atZone(ZoneId.systemDefault())
        for ((prefix, instant) in listOf("start" to begin, "end" to begin.plusMinutes(30))) {
            val date = if (instant.year == LocalDate.now().year) "MMMM d (EEE)" else "MMMM d yyyy (EEE)"
            assertEquals(instant.format(DateTimeFormatter.ofPattern(date, Locale.US)), field("event_${prefix}_date"))
            assertEquals(instant.format(DateTimeFormatter.ofPattern("hh:mm a", Locale.US)), field("event_${prefix}_time"))
        }
        ui.click("Back")
        ui.visible("You have unsaved changes. Save before exit?")
        ui.click("Discard")
    }
}
