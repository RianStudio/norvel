package app.rianstudio.norvel.reminders

import android.content.Intent
import android.app.Notification
import android.app.NotificationManager
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import app.rianstudio.norvel.storage.cancelLocalTask
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.storage.SelectedVersion
import app.rianstudio.norvel.ui.DraftTaskActivity
import app.rianstudio.norvel.ui.ForegroundControls
import java.util.UUID

class ReminderNoticeTest {
    @Test fun enableAndDisableFromTaskSettings() = runBlocking {
        val runner = InstrumentationRegistry.getInstrumentation()
        val app = runner.targetContext
        assumeTrue(app.packageName == "app.rianstudio.norvel.remindercheck")
        val service = ReminderNotifications(app)
        check(service.permitted())
        service.configure(ReminderPolicy())
        DeviceStore(app).initialize()
        val activity = runner.startActivitySync(Intent(app, DraftTaskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val ui = ForegroundControls(runner.uiAutomation)
        try {
            ui.click("System Reminder Settings")
            ui.click("Enable system notifications")
            ui.click("Save Settings")
            ui.visible("System Reminder Settings")
            assertTrue(service.policy().enabled)
            ui.click("System Reminder Settings")
            ui.click("Enable system notifications")
            ui.click("Save Settings")
            ui.visible("System Reminder Settings")
            assertFalse(service.policy().enabled)
        } finally { runner.runOnMainSync { activity.finish() }; service.configure(ReminderPolicy()) }
    }

    @Test fun deniedPermissionLeavesTheDueReminderAvailable() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(app.packageName == "app.rianstudio.norvel.remindercheck" &&
            InstrumentationRegistry.getArguments().getString("denied") == "true")
        val service = ReminderNotifications(app)
        check(!service.permitted())
        val store = DeviceStore(app)
        store.initialize()
        val memory = checkNotNull(store.save("deny-fixture").latest)
        val task = store.createLocalTask(UUID.randomUUID(), "denied review", listOf(SelectedVersion(memory.memoryId, 1)))
        val entry = store.setReminder(task, null, UUID.randomUUID(), System.currentTimeMillis() + 2000)
        try {
            check(service.configure(ReminderPolicy(enabled = true)))
            delay(2100)
            service.reconcile()
            assertEquals(entry, store.taskReminder(task.taskId))
            assertNotNull(store.nextReminder())
        } finally {
            service.configure(ReminderPolicy())
            store.cancelLocalTask(task.taskId)
        }
    }

    @Test fun enabledPolicyPostsPrivateNoticeOnceAndCancellationRemovesIt() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(app.packageName == "app.rianstudio.norvel.remindercheck")
        val service = ReminderNotifications(app)
        val os = app.getSystemService(NotificationManager::class.java)
        val store = DeviceStore(app)
        val policy = ReminderPolicy(enabled = true, quietStart = 0, quietEnd = 0, gapMinutes = 15)
        check(service.permitted())
        check(service.configure(policy.copy(enabled = false)))
        store.initialize()
        val memory = checkNotNull(store.save("notice-source-fixture").latest)
        val task = store.createLocalTask(UUID.randomUUID(), "notice-private-fixture", listOf(SelectedVersion(memory.memoryId, 1)))
        val reminder = store.setReminder(task, null, UUID.randomUUID(), System.currentTimeMillis() + 2_500)
        try {
            delay(2_600)
            service.reconcile()
            assertNull(store.taskReminder(task.taskId)?.notifiedAt)
            val scheduled = store.setReminder(task, reminder, UUID.randomUUID(), System.currentTimeMillis() + 15_000)
            check(service.configure(policy))
            val deadline = SystemClock.elapsedRealtime() + 120_000
            while (os.activeNotifications.none { it.id == ReminderNotifications.NOTICE } && SystemClock.elapsedRealtime() < deadline) delay(100)
            val posted = os.activeNotifications.single { it.id == ReminderNotifications.NOTICE }
            assertEquals(Notification.VISIBILITY_SECRET, posted.notification.visibility)
            assertEquals("Task Review", posted.notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            assertEquals("Open Norvel to view due review reminders.", posted.notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            assertTrue(checkNotNull(store.taskReminder(task.taskId)?.notifiedAt) >= scheduled.dueAt)
            service.reconcile()
            assertEquals(posted.postTime, os.activeNotifications.single { it.id == ReminderNotifications.NOTICE }.postTime)
            if (InstrumentationRegistry.getArguments().getString("tapReviewNotice") == "true") {
                check(android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
                val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
                android.os.ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("cmd statusbar expand-notifications"))
                    .use { it.readBytes() }
                val ui = ForegroundControls(automation)
                ui.click("Open Norvel to view due review reminders.")
                ui.visible("Review Queue")
                ui.click(task.instruction)
                ui.click("Mark Reviewed")
                ui.visible("Set Review Reminder")
                ui.click("Back")
                ui.visible("No tasks waiting for review.")
                assertNotNull(store.taskReminder(task.taskId)?.closedAt)
            } else {
                store.closeReminder(scheduled)
            }
            service.reconcile()
            val removedBy = SystemClock.elapsedRealtime() + 5_000
            while (os.activeNotifications.any { it.id == ReminderNotifications.NOTICE } && SystemClock.elapsedRealtime() < removedBy) delay(100)
            assertTrue(os.activeNotifications.none { it.id == ReminderNotifications.NOTICE })
        } finally {
            service.configure(policy.copy(enabled = false))
            store.cancelLocalTask(task.taskId)
        }
    }
}
