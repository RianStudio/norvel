package app.rianstudio.norvel.ui

import android.Manifest
import android.content.Intent
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class LocalVoiceInputTest {
    @Test fun systemMicrophonePrivacyStopsInputUntilExplicitRestart() {
        assumeTrue(Build.VERSION.SDK_INT >= 31 && Build.HARDWARE == "ranchu" &&
            InstrumentationRegistry.getArguments().getString("silentEmulator") == "true")
        val instrument = InstrumentationRegistry.getInstrumentation()
        val target = instrument.targetContext
        val ui = ForegroundControls(instrument.uiAutomation)
        val audio = target.getSystemService(AudioManager::class.java)
        fun microphonePrivacy(enabled: Boolean) {
            val operation = if (enabled) "enable" else "disable"
            val command = "cmd sensor_privacy $operation 0 microphone"
            ParcelFileDescriptor.AutoCloseInputStream(instrument.uiAutomation.executeShellCommand(command)).use {
                check(it.readBytes().isEmpty())
            }
        }
        val activity = instrument.startActivitySync(
            Intent(target, LocalVoiceActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        try {
            instrument.uiAutomation.grantRuntimePermission(target.packageName, Manifest.permission.RECORD_AUDIO)
            ui.click("Start Speaking")
            ui.visible("Microphone on (up to 30 seconds).")
            microphonePrivacy(true)
            val interrupted = "Microphone input was paused by the system. Check microphone access and tap \"Start Speaking\"."
            ui.visible(interrupted, timeoutMs = 5_000)
            microphonePrivacy(false)
            ui.visible(interrupted)
            assertTrue(audio.activeRecordingConfigurations.isEmpty())
            ui.click("Start Speaking")
            ui.visible("Microphone on (up to 30 seconds).")
            ui.click("Finish Input")
            ui.visible("No speech detected. Please speak again.")
        } finally {
            microphonePrivacy(false)
            instrument.runOnMainSync { activity.finish() }
        }
    }

    // Exercise the actual microphone lifecycle only on an emulator started with -no-audio.
    @Test fun silentEmulatorStopsInputOnButtonAndOnLeaving() {
        assumeTrue(Build.HARDWARE == "ranchu" && InstrumentationRegistry.getArguments().getString("silentEmulator") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val automation = instrumentation.uiAutomation
        val activity = instrumentation.startActivitySync(
            Intent(target, LocalVoiceActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        val controls = ForegroundControls(automation)
        try {
            controls.visible("Start Speaking")
            automation.grantRuntimePermission(target.packageName, Manifest.permission.RECORD_AUDIO)
            val idleHeap = Debug.getNativeHeapAllocatedSize()
            fun expectWeightsReleased() {
                val until = SystemClock.elapsedRealtime() + 5_000
                // Leave room for the UI/native libraries but not the measured 102 MiB model.
                val limit = idleHeap + 32L * 1024 * 1024
                while (Debug.getNativeHeapAllocatedSize() > limit && SystemClock.elapsedRealtime() < until) {
                    SystemClock.sleep(50)
                }
                assertTrue("Model still allocated after interruption", Debug.getNativeHeapAllocatedSize() <= limit)
            }
            controls.click("Stop after sentence")
            controls.click("Start Speaking")
            controls.visible("Microphone on (up to 30 seconds).")
            assertTrue(Debug.getNativeHeapAllocatedSize() > idleHeap + 64L * 1024 * 1024)
            controls.click("Finish Input")
            controls.visible("No speech detected. Please speak again.")
            controls.click("Start Speaking")
            controls.visible("Microphone on (up to 30 seconds).")
            val manager = target.getSystemService(AudioManager::class.java)
            val competing = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setOnAudioFocusChangeListener { }
                .build()
            try {
                assertTrue(manager.requestAudioFocus(competing) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
                controls.visible("Audio interrupted. Restart if needed.")
                expectWeightsReleased()
            } finally {
                manager.abandonAudioFocusRequest(competing)
            }
            controls.visible("Start Speaking")
            controls.click("Start Speaking")
            controls.visible("Microphone on (up to 30 seconds).")
            automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
            instrumentation.waitForIdleSync()
            expectWeightsReleased()
            target.startActivity(Intent(target, LocalVoiceActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP,
            ))
            controls.visible("Start Speaking")
            assertTrue(controls.find(automation.rootInActiveWindow, "Microphone on (up to 30 seconds).") == null)
            controls.click("Start Speaking")
            controls.visible("Microphone on (up to 30 seconds).")
            controls.visible("No speech detected. Please speak again.", timeoutMs = 40_000)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
