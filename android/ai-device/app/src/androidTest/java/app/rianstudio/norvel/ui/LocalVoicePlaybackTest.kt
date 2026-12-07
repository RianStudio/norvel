package app.rianstudio.norvel.ui

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import app.rianstudio.norvel.core.speech.canStartLocalMedia
import app.rianstudio.norvel.core.speech.localMandarinVoice
import app.rianstudio.norvel.core.speech.speechChunks

class LocalVoicePlaybackTest {
    @Test fun multiChunkOfflinePlaybackStopsOnStopInterruptAndWindowFocusLoss() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        assumeTrue(InstrumentationRegistry.getArguments().getString("sentenceChunkPlayback") == "true" &&
            context.canStartLocalMedia())
        assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
        val sample = "1. 客厅筒灯价格12.50元。\n2. 他说：“先看样品。”运行 `check.run()` 确认。公式 \$a。b = 1.5\$ 已核对！还有厨房备用灯泡需要核对规格。最后确认本周五前不再下单，等待进一步通知。"
        val chunks = speechChunks(sample, TextToSpeech.getMaxSpeechInputLength())
        assertEquals(6, chunks.size)
        assertEquals(sample, chunks.joinToString(""))

        val ready = CountDownLatch(1)
        var voiceInfo = ""
        lateinit var probe: TextToSpeech
        probe = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val voice = localMandarinVoice(probe)
                voiceInfo = if (voice == null) "none" else "${voice.name} (${voice.locale})"
            }
            ready.countDown()
        }
        assertTrue("TTS probe timed out", ready.await(15, TimeUnit.SECONDS))
        probe.shutdown()
        assertTrue("Missing offline Mandarin voice", voiceInfo.isNotEmpty() && voiceInfo != "none")
        instrument.sendStatus(1, Bundle().apply {
            putString("deviceModel", "${Build.MODEL} Android ${Build.VERSION.RELEASE} API ${Build.VERSION.SDK_INT}")
            putString("offlineVoice", voiceInfo)
            putInt("chunkCount", chunks.size)
            putString("chunkLengths", chunks.joinToString(",") { it.length.toString() })
        })

        val activity = instrument.startActivitySync(
            Intent(context, LocalVoiceActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        val ui = ForegroundControls(instrument.uiAutomation)
        try {
            // 1. Stop mid-way through multi-chunk playback.
            startReading(ui, sample)
            ui.click("停止朗读")
            ui.visible("朗读已停止")
            SystemClock.sleep(1_500)
            ui.visible("朗读已停止")
            assertNull(ui.find(instrument.uiAutomation.rootInActiveWindow, "正在朗读"))
            assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
            assertEquals(sample, requireNotNull(editable(instrument.uiAutomation.rootInActiveWindow)).text?.toString())

            // 2. Interrupt playback and start dictation -> stops TTS and obeys microphone permission gate.
            val rootBeforeInterrupt = instrument.uiAutomation.rootInActiveWindow
            if (ui.find(rootBeforeInterrupt, "本地朗读") == null) scrollDown(rootBeforeInterrupt)
            ui.click("本地朗读")
            ui.visible("正在朗读")
            ui.click("打断朗读并说话")
            val deadline = SystemClock.elapsedRealtime() + 10_000
            while (SystemClock.elapsedRealtime() < deadline) {
                val win = instrument.uiAutomation.rootInActiveWindow
                val deny = ui.find(win, "不允许") ?: ui.find(win, "拒绝") ?: ui.find(win, "Don't allow") ?: ui.find(win, "Deny")
                if (deny != null) {
                    var target: AccessibilityNodeInfo? = deny
                    while (target != null && !target.isClickable) target = target.parent
                    target?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    break
                }
                if (ui.find(win, "语音输入需要麦克风权限，仍可输入文字。") != null) break
                SystemClock.sleep(150)
            }
            ui.visible("语音输入需要麦克风权限，仍可输入文字。")
            SystemClock.sleep(1_500)
            ui.visible("语音输入需要麦克风权限，仍可输入文字。")
            assertNull(ui.find(instrument.uiAutomation.rootInActiveWindow, "朗读完成"))
            assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))

            // 3. Lose window focus mid-playback -> stops TTS, keeps mic closed, does not resume.
            startReading(ui, sample)
            assertTrue(instrument.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS))
            SystemClock.sleep(1_000)
            assertTrue(instrument.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
            ui.visible("朗读已停止")
            SystemClock.sleep(1_500)
            ui.visible("朗读已停止")
            assertNull(ui.find(instrument.uiAutomation.rootInActiveWindow, "正在朗读"))
            assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))

            // 4. Play a short 2-chunk sentence pair to natural completion.
            val shortSample = "价格12.50元。还有灯泡！"
            assertEquals(listOf("价格12.50元。", "还有灯泡！"), speechChunks(shortSample, 9))
            startReading(ui, shortSample)
            ui.visible("朗读完成", timeoutMs = 25_000)
        } finally {
            instrument.runOnMainSync { activity.finish() }
        }
    }

    @Test fun offlineReadingStopsOnFocusLossAndCanRestartManually() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticPlayback") == "true" &&
            context.canStartLocalMedia())
        assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
        val activity = instrument.startActivitySync(
            Intent(context, LocalVoiceActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        val ui = ForegroundControls(instrument.uiAutomation)
        val manager = context.getSystemService(AudioManager::class.java)
        val other = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setOnAudioFocusChangeListener { }
            .build()
        try {
            startReading(ui, "这是本机朗读的合成测试。".repeat(6))
            try {
                assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, manager.requestAudioFocus(other))
                ui.visible("音频已中断，需要时可重新开始。")
            } finally {
                manager.abandonAudioFocusRequest(other)
            }
            ui.visible("音频已中断，需要时可重新开始。")
            val root = instrument.uiAutomation.rootInActiveWindow
            if (ui.find(root, "本地朗读") == null) scrollDown(root)
            ui.click("本地朗读")
            ui.visible("正在朗读")
            ui.click("停止朗读")
            ui.visible("朗读已停止")
        } finally {
            instrument.runOnMainSync { activity.finish() }
        }
    }

    // Start with a physical A2DP output selected. Disconnect the accessory during playback.
    @Test fun bluetoothDisconnectStopsReadingUntilManualRestart() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("bluetoothPlayback") == "true")
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        assertTrue("Unlock the device before starting", context.canStartLocalMedia())
        assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
        val manager = context.getSystemService(AudioManager::class.java)
        fun hasA2dp() = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
        assertTrue("Connect an A2DP output before starting", hasA2dp())
        val activity = instrument.startActivitySync(
            Intent(context, LocalVoiceActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        val ui = ForegroundControls(instrument.uiAutomation)
        try {
            startReading(ui, "这是蓝牙朗读测试。".repeat(160))
            instrument.sendStatus(1, Bundle().apply { putString("voiceRoute", "reading_before_disconnect") })
            ui.visible("音频已中断，需要时可重新开始。", timeoutMs = 120_000)
            val deadline = SystemClock.elapsedRealtime() + 10_000
            while (hasA2dp() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
            assertTrue("A2DP output still connected", !hasA2dp())
            SystemClock.sleep(2_000)
            ui.visible("音频已中断，需要时可重新开始。")
            val root = instrument.uiAutomation.rootInActiveWindow
            if (ui.find(root, "本地朗读") == null) scrollDown(root)
            ui.click("本地朗读")
            ui.visible("正在朗读")
            ui.click("停止朗读")
            ui.visible("朗读已停止")
        } finally {
            instrument.runOnMainSync { activity.finish() }
        }
    }

    private fun startReading(ui: ForegroundControls, text: String) {
        val instrument = InstrumentationRegistry.getInstrumentation()
        ui.visible("本地朗读")
        val field = requireNotNull(editable(instrument.uiAutomation.rootInActiveWindow))
        assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }))
        instrument.uiAutomation.waitForIdle(250, 5_000)
        val root = instrument.uiAutomation.rootInActiveWindow
        if (ui.find(root, "本地朗读") == null) scrollDown(root)
        ui.click("本地朗读")
        ui.visible("正在朗读")
    }

    private fun scrollDown(node: AccessibilityNodeInfo?): Boolean {
        if (node == null || !node.isVisibleToUser) return false
        if (node.isScrollable && !node.isEditable && node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return true
        for (i in 0 until node.childCount) if (scrollDown(node.getChild(i))) return true
        return false
    }

    private fun editable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null || !node.isVisibleToUser) return null
        if (node.isEditable) return node
        for (i in 0 until node.childCount) editable(node.getChild(i))?.let { return it }
        return null
    }
}
