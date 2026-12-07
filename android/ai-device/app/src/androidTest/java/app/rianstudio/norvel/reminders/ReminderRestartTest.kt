package app.rianstudio.norvel.reminders

import android.app.NotificationManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import app.rianstudio.norvel.storage.cancelLocalTask
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.storage.SelectedVersion
import java.util.UUID

/** The host observes the notification before starting the verification phase. */
class ReminderRestartTest {
    @Test fun reminderAcrossBoot() = checkDelivery(deepIdle = false)

    @Test fun reminderAcrossDeepIdle() = checkDelivery(deepIdle = true)

    private fun checkDelivery(deepIdle: Boolean): Unit = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        val phase = args.getString("restartPhase")
        assumeTrue(app.packageName == "app.rianstudio.norvel.remindercheck" &&
            Build.MODEL.contains("ATD") && phase in listOf("prepare", "verify") &&
            deepIdle == (args.getString("reminderScenario") == "deepIdle"))
        val taskId = UUID.fromString(args.getString("restartTask"))
        val due = requireNotNull(args.getString("restartDue")).toLong()
        val beforeBoot = requireNotNull(args.getString("restartBoot")).toInt()
        val boot = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT)
        val service = ReminderNotifications(app)
        val store = DeviceStore(app)
        if (phase == "prepare") {
            assertEquals(beforeBoot, boot)
            assertTrue(service.permitted())
            store.initialize()
            val memory = checkNotNull(store.save("restart-source-fixture").latest)
            val task = store.createLocalTask(taskId, "restart-review-fixture", listOf(SelectedVersion(memory.memoryId, 1)))
            val reminder = store.setReminder(task, null, UUID.randomUUID(), due)
            assertNull(reminder.notifiedAt)
            assertTrue(service.configure(ReminderPolicy(enabled = true, quietStart = 0, quietEnd = 0, gapMinutes = 15)))
            service.reconcile()
            assertTrue(System.currentTimeMillis() < due)
        } else {
            if (deepIdle) assertEquals(beforeBoot, boot) else assertTrue(boot > beforeBoot)
            val reminder = checkNotNull(store.taskReminder(taskId.toString()))
            assertEquals(due, reminder.dueAt)
            assertTrue(checkNotNull(reminder.notifiedAt) >= due)
            assertNull(reminder.closedAt)
            assertEquals(taskId.toString(), store.nextReminder()?.taskId)
            if (deepIdle) {
                val released = requireNotNull(args.getString("idleReleasedAt")).toLong()
                val notified = checkNotNull(reminder.notifiedAt)
                assertTrue(released > due && notified >= released)
                val manager = app.getSystemService(NotificationManager::class.java)
                fun notice() = manager.activeNotifications.single { it.id == ReminderNotifications.NOTICE }
                val posted = notice().postTime
                assertTrue(posted >= released)
                repeat(2) { service.reconcile() }
                assertEquals(posted, notice().postTime)
                assertEquals(notified, store.taskReminder(taskId.toString())?.notifiedAt)
                InstrumentationRegistry.getInstrumentation().sendStatus(1, Bundle().apply {
                    putLong("idleNoticeAfterDueMs", notified - due)
                    putLong("idleNoticeAfterReleaseMs", notified - released)
                })
            }
            assertTrue(service.configure(ReminderPolicy()))
            store.cancelLocalTask(taskId.toString())
        }
    }
}
