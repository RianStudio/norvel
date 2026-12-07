package app.rianstudio.norvel.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.core.content.ContextCompat
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assume.assumeTrue
import app.rianstudio.norvel.core.speech.canStartLocalMedia

/** Holds the test page on screen; a power connection or loss of focus invalidates all windows. */
internal fun withUnpluggedVoiceSession(measure: (validate: () -> Unit) -> Unit) {
    val instrument = InstrumentationRegistry.getInstrumentation()
    val context = instrument.targetContext
    assumeTrue("Unlock the test device before starting", context.canStartLocalMedia())
    val activity = instrument.startActivitySync(
        Intent(context, LocalVoiceActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
    val armed = AtomicBoolean(false)
    val interrupted = AtomicBoolean(false)
    val focus = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
        if (armed.get() && !focused) interrupted.set(true)
    }
    val reconnect = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (armed.get() && intent.action == Intent.ACTION_POWER_CONNECTED) interrupted.set(true)
        }
    }
    fun onBattery(): Boolean {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) == 0
    }
    val view = activity.window.decorView
    val screen = context.getSystemService(PowerManager::class.java)
    var registered = false
    try {
        instrument.runOnMainSync {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            view.viewTreeObserver.addOnWindowFocusChangeListener(focus)
        }
        ContextCompat.registerReceiver(context, reconnect, IntentFilter(Intent.ACTION_POWER_CONNECTED),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        registered = true
        ForegroundControls(instrument.uiAutomation).visible("Start Speaking")
        instrument.sendStatus(2, Bundle().apply { putString("voiceBattery", "waiting_for_unplug") })
        val deadline = SystemClock.elapsedRealtime() + 60_000
        while (!onBattery() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(250)
        assumeTrue("External power present; battery run skipped", onBattery())
        armed.set(true)
        fun validate() {
            var valid = false
            instrument.runOnMainSync {
                valid = !interrupted.get() && screen.isInteractive && view.hasWindowFocus() && onBattery()
            }
            check(valid) { "Battery run invalid: external power or foreground state changed" }
        }
        validate()
        measure(::validate)
        validate()
    } finally {
        armed.set(false)
        if (registered) context.unregisterReceiver(reconnect)
        instrument.runOnMainSync {
            if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnWindowFocusChangeListener(focus)
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            activity.finish()
        }
    }
}
