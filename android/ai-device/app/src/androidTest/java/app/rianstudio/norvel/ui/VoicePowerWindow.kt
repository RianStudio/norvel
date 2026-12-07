package app.rianstudio.norvel.ui

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Bundle
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject

private fun snapshot(context: Context): JSONObject {
    val battery = context.getSystemService(BatteryManager::class.java)
    val state = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    return JSONObject().apply {
        put("elapsedMs", SystemClock.elapsedRealtime())
        put("processCpuMs", Process.getElapsedCpuTime())
        put("interactive", context.getSystemService(PowerManager::class.java).isInteractive)
        put("batteryStatus", state?.getIntExtra(BatteryManager.EXTRA_STATUS, -1))
        put("plugged", state?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1))
        put("voltageMv", state?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1))
        put("temperatureTenthsC", state?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1))
        val charge = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        if (charge != Int.MIN_VALUE) put("chargeUah", charge)
        val energy = battery.getLongProperty(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER)
        if (energy != Long.MIN_VALUE) put("energyNwh", energy)
    }
}

internal fun measureVoiceWindow(
    label: String,
    repetitions: Int,
    slots: Int = 6,
    validate: (() -> Unit)? = null,
    work: () -> Unit,
) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    require(repetitions in 0..slots)
    validate?.invoke()
    val initial = snapshot(context)
    val start = SystemClock.elapsedRealtime()
    val intervalMs = 5_000L
    val latencies = org.json.JSONArray()
    repeat(if (validate == null) repetitions else slots) { index ->
        val delay = start + index * intervalMs - SystemClock.elapsedRealtime()
        if (delay > 0) SystemClock.sleep(delay)
        validate?.invoke()
        if (index < repetitions) {
            val before = SystemClock.elapsedRealtime()
            work()
            latencies.put(SystemClock.elapsedRealtime() - before)
        }
    }
    val remaining = start + slots * intervalMs - SystemClock.elapsedRealtime()
    if (remaining > 0) SystemClock.sleep(remaining)
    validate?.invoke()
    val metrics = JSONObject().put("window", label).put("start", initial)
        .put("end", snapshot(context)).put("latencyMs", latencies)
    instrumentation.sendStatus(2, Bundle().apply { putString("voiceMetrics", metrics.toString()) })
}
