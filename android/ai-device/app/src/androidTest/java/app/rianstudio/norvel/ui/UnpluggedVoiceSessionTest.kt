package app.rianstudio.norvel.ui

import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Test

class UnpluggedVoiceSessionTest {
    @Test fun reconnectionInvalidatesWindowEvenAfterUnpluggingAgain() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        assumeTrue(Build.HARDWARE == "ranchu" &&
            InstrumentationRegistry.getArguments().getString("batteryFixture") == "true")
        fun shell(command: String) {
            ParcelFileDescriptor.AutoCloseInputStream(instrument.uiAutomation.executeShellCommand(command)).use {
                it.readBytes()
            }
        }
        try {
            shell("cmd battery unplug")
            withUnpluggedVoiceSession { validate ->
                measureVoiceWindow("battery_fixture_only", 0, slots = 1, validate = validate) {}
            }
            var checkedAfterSecondDisconnect = false
            val failure = assertThrows(IllegalStateException::class.java) {
                withUnpluggedVoiceSession { validate ->
                    validate()
                    shell("cmd battery set usb 1")
                    val deadline = SystemClock.elapsedRealtime() + 5_000
                    while (runCatching { validate() }.isSuccess && SystemClock.elapsedRealtime() < deadline) {
                        SystemClock.sleep(50)
                    }
                    shell("cmd battery unplug")
                    val battery = instrument.targetContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                    assertEquals(0, battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1))
                    checkedAfterSecondDisconnect = true
                    validate()
                }
            }
            assertTrue(checkedAfterSecondDisconnect)
            assertTrue(failure.message.orEmpty().contains("Battery run invalid"))
        } finally {
            shell("cmd battery reset")
        }
    }
}
