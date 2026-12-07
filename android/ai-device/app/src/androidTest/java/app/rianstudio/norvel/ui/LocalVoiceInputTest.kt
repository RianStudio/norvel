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
            ui.click("开始说话")
            ui.visible("麦克风已开启，最多录入 30 秒。")
            microphonePrivacy(true)
            val interrupted = "系统已暂停麦克风输入。请检查麦克风访问或占用情况，再点「开始说话」。"
            ui.visible(interrupted, timeoutMs = 5_000)
            microphonePrivacy(false)
            ui.visible(interrupted)
            assertTrue(audio.activeRecordingConfigurations.isEmpty())
            ui.click("开始说话")
            ui.visible("麦克风已开启，最多录入 30 秒。")
            ui.click("结束输入")
            ui.visible("未识别到语音，请重新输入。")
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
            controls.visible("开始说话")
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
            controls.click("说完一句自动结束")
            controls.click("开始说话")
            controls.visible("麦克风已开启，最多录入 30 秒。")
            assertTrue(Debug.getNativeHeapAllocatedSize() > idleHeap + 64L * 1024 * 1024)
            controls.click("结束输入")
            controls.visible("未识别到语音，请重新输入。")
            controls.click("开始说话")
            controls.visible("麦克风已开启，最多录入 30 秒。")
            val manager = target.getSystemService(AudioManager::class.java)
            val competing = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setOnAudioFocusChangeListener { }
                .build()
            try {
                assertTrue(manager.requestAudioFocus(competing) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
                controls.visible("音频已中断，需要时可重新开始。")
                expectWeightsReleased()
            } finally {
                manager.abandonAudioFocusRequest(competing)
            }
            controls.visible("开始说话")
            controls.click("开始说话")
            controls.visible("麦克风已开启，最多录入 30 秒。")
            automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
            instrumentation.waitForIdleSync()
            expectWeightsReleased()
            target.startActivity(Intent(target, LocalVoiceActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP,
            ))
            controls.visible("开始说话")
            assertTrue(controls.find(automation.rootInActiveWindow, "麦克风已开启，最多录入 30 秒。") == null)
            controls.click("开始说话")
            controls.visible("麦克风已开启，最多录入 30 秒。")
            controls.visible("未识别到语音，请重新输入。", timeoutMs = 40_000)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
