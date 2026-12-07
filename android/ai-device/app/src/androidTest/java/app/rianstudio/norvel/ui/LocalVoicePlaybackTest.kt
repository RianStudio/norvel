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
        val sample = "1. Downlight price is $12.50.\n2. He said, \"Check samples first.\" Run `check.run()` to verify. Formula \$a.b = 1.5\$ verified! Also check spare kitchen bulb specs. Confirm no orders before Friday pending notice."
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
            ui.click("Stop Reading")
            ui.visible("Reading stopped")
            SystemClock.sleep(1_500)
            ui.visible("Reading stopped")
            assertNull(ui.find(instrument.uiAutomation.rootInActiveWindow, "Reading aloud"))
            assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
            assertEquals(sample, requireNotNull(editable(instrument.uiAutomation.rootInActiveWindow)).text?.toString())

            // 2. Interrupt playback and start dictation -> stops TTS and obeys microphone permission gate.
            val rootBeforeInterrupt = instrument.uiAutomation.rootInActiveWindow
            if (ui.find(rootBeforeInterrupt, "Read Aloud Locally") == null) scrollDown(rootBeforeInterrupt)
            ui.click("Read Aloud Locally")
            ui.visible("Reading aloud")
            ui.click("Interrupt & Speak")
            val deadline = SystemClock.elapsedRealtime() + 10_000
            while (SystemClock.elapsedRealtime() < deadline) {
                val win = instrument.uiAutomation.rootInActiveWindow
                val deny = ui.find(win, "Don't allow") ?: ui.find(win, "Deny") ?: ui.find(win, "\u4e0d\u5141\u8bb8") ?: ui.find(win, "\u62d2\u7edd")
                if (deny != null) {
                    var target: AccessibilityNodeInfo? = deny
                    while (target != null && !target.isClickable) target = target.parent
                    target?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    break
                }
                if (ui.find(win, "Voice input requires microphone permission. You can still type.") != null) break
                SystemClock.sleep(150)
            }
            ui.visible("Voice input requires microphone permission. You can still type.")
            SystemClock.sleep(1_500)
            ui.visible("Voice input requires microphone permission. You can still type.")
            assertNull(ui.find(instrument.uiAutomation.rootInActiveWindow, "Finished reading"))
            assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))

            // 3. Lose window focus mid-playback -> stops TTS, keeps mic closed, does not resume.
            startReading(ui, sample)
            assertTrue(instrument.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS))
            SystemClock.sleep(1_000)
            assertTrue(instrument.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
            ui.visible("Reading stopped")
            SystemClock.sleep(1_500)
            ui.visible("Reading stopped")
            assertNull(ui.find(instrument.uiAutomation.rootInActiveWindow, "Reading aloud"))
            assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))

            // 4. Play a short 2-chunk sentence pair to natural completion.
            val shortSample = "Price is $12.50. Need a lamp!"
            assertEquals(listOf("Price is $12.50. ", "Need a lamp!"), speechChunks(shortSample, 20))
            startReading(ui, shortSample)
            ui.visible("Finished reading", timeoutMs = 25_000)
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
            startReading(ui, "Synthetic local read-aloud test sentence. ".repeat(6))
            try {
                assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, manager.requestAudioFocus(other))
                ui.visible("Audio interrupted. Restart if needed.")
            } finally {
                manager.abandonAudioFocusRequest(other)
            }
            ui.visible("Audio interrupted. Restart if needed.")
            val root = instrument.uiAutomation.rootInActiveWindow
            if (ui.find(root, "Read Aloud Locally") == null) scrollDown(root)
            ui.click("Read Aloud Locally")
            ui.visible("Reading aloud")
            ui.click("Stop Reading")
            ui.visible("Reading stopped")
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
            startReading(ui, "Bluetooth read-aloud test sentence. ".repeat(160))
            instrument.sendStatus(1, Bundle().apply { putString("voiceRoute", "reading_before_disconnect") })
            ui.visible("Audio interrupted. Restart if needed.", timeoutMs = 120_000)
            val deadline = SystemClock.elapsedRealtime() + 10_000
            while (hasA2dp() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
            assertTrue("A2DP output still connected", !hasA2dp())
            SystemClock.sleep(2_000)
            ui.visible("Audio interrupted. Restart if needed.")
            val root = instrument.uiAutomation.rootInActiveWindow
            if (ui.find(root, "Read Aloud Locally") == null) scrollDown(root)
            ui.click("Read Aloud Locally")
            ui.visible("Reading aloud")
            ui.click("Stop Reading")
            ui.visible("Reading stopped")
        } finally {
            instrument.runOnMainSync { activity.finish() }
        }
    }

    private fun startReading(ui: ForegroundControls, text: String) {
        val instrument = InstrumentationRegistry.getInstrumentation()
        ui.visible("Read Aloud Locally")
        val field = requireNotNull(editable(instrument.uiAutomation.rootInActiveWindow))
        assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }))
        instrument.uiAutomation.waitForIdle(250, 5_000)
        val root = instrument.uiAutomation.rootInActiveWindow
        if (ui.find(root, "Read Aloud Locally") == null) scrollDown(root)
        ui.click("Read Aloud Locally")
        ui.visible("Reading aloud")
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
