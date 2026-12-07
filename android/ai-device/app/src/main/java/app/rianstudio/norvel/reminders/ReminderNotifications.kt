package app.rianstudio.norvel.reminders

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.storage.StoreFailure
import app.rianstudio.norvel.storage.StoreIssue
import app.rianstudio.norvel.ui.DraftTaskActivity
import java.time.ZoneId

internal class ReminderNotifications(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("task_notice_policy", Context.MODE_PRIVATE)
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val alarms = app.getSystemService(AlarmManager::class.java)
    private val alarm get() = PendingIntent.getBroadcast(app, 0, refreshIntent(), PendingIntent.FLAG_IMMUTABLE)
    private fun refreshIntent() = Intent(app, ReminderReceiver::class.java).setAction(REFRESH)

    fun policy() = ReminderPolicy(prefs.getBoolean("enabled", false), prefs.getInt("start", 22),
        prefs.getInt("end", 8), prefs.getInt("gap", 60))

    fun requestRefresh() {
        if (prefs.getBoolean("enabled", false)) app.sendBroadcast(refreshIntent())
    }

    suspend fun configure(policy: ReminderPolicy): Boolean = mutex.withLock {
        val written = prefs.edit().putBoolean("enabled", policy.enabled).putInt("start", policy.quietStart)
            .putInt("end", policy.quietEnd).putInt("gap", policy.gapMinutes).commit()
        if (written) {
            if (policy.enabled) app.sendBroadcast(refreshIntent()) else clear()
        }
        written
    }

    fun permitted(): Boolean = manager.areNotificationsEnabled() &&
        manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE

    private fun clear() {
        alarms.cancel(alarm)
        manager.cancel(NOTICE)
    }

    private fun plan(at: Long) = alarms.set(AlarmManager.RTC, at, alarm)

    suspend fun reconcile() = mutex.withLock {
        val policy = policy()
        if (!policy.enabled || !permitted()) {
            clear()
            return@withLock
        }
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Task Review", NotificationManager.IMPORTANCE_DEFAULT)
            .apply { lockscreenVisibility = Notification.VISIBILITY_SECRET })
        fun allowedAt(due: Long, now: Long) = policy.allowedAt(due, now, prefs.getLong("last_notice", 0), ZoneId.systemDefault())
        try {
            val result = DeviceStore(app).dispatchDueReminder(::allowedAt) { now ->
                if (prefs.edit().putLong("last_notice", now).commit()) post()
            }
            if (!result.keepNotification) manager.cancel(NOTICE)
            val due = result.nextDue
            if (due == null) alarms.cancel(alarm) else plan(allowedAt(due, System.currentTimeMillis()))
        } catch (_: SecurityException) {
            clear()
        } catch (failure: StoreFailure) {
            manager.cancel(NOTICE)
            if (failure.issue == StoreIssue.LOCKED) retryLater() else alarms.cancel(alarm)
        }
    }

    fun retryLater() {
        if (prefs.getBoolean("enabled", false) && permitted()) plan(System.currentTimeMillis() + 15 * 60_000L)
    }

    private fun post() {
        if (Build.VERSION.SDK_INT >= 33 &&
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val open = PendingIntent.getActivity(app, 0, Intent(app, DraftTaskActivity::class.java).setAction(DraftTaskActivity.OPEN_REVIEWS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE)
        manager.notify(NOTICE, Notification.Builder(app, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle("Task Review").setContentText("Open Norvel to view due review reminders.")
            .setVisibility(Notification.VISIBILITY_SECRET).setContentIntent(open).setAutoCancel(true).build())
    }

    companion object {
        internal const val REFRESH = "app.rianstudio.norvel.REFRESH_TASK_REMINDERS"
        internal const val CHANNEL = "task_review"
        internal const val NOTICE = 4102
        private val mutex = Mutex()
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(ReminderNotifications.REFRESH, Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED)) return
        val pending = goAsync()
        val service = ReminderNotifications(context)
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (withTimeoutOrNull(6_000) { service.reconcile(); true } == null) service.retryLater()
            } finally {
                pending.finish()
            }
        }
    }
}
