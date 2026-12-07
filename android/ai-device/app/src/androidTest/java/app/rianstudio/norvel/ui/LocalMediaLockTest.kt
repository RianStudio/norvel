package app.rianstudio.norvel.ui

import android.app.KeyguardManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import app.rianstudio.norvel.core.speech.LocalMediaInterrupted
import app.rianstudio.norvel.core.speech.VoiceAudioFocus
import app.rianstudio.norvel.core.speech.canStartLocalMedia

class LocalMediaLockTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val context = instrument.targetContext

    @Test fun lockedPhoneRejectsNewAudio() {
        assumeTrue(context.getSystemService(KeyguardManager::class.java).isKeyguardLocked)
        assertFalse(context.canStartLocalMedia())
        val focus = VoiceAudioFocus(context) {}
        try {
            assertFalse(focus.acquire())
        } finally {
            focus.release()
        }
        ForegroundSpeechModel(context).use { owner ->
            assertThrows(LocalMediaInterrupted::class.java) {
                runBlocking { LocalDictation(context, false).transcribe(owner, { error("Started capture") }, {}) }
            }
        }
    }

    @Test fun screenOffWhileWaitingForModelPreventsCapture() {
        assumeTrue(Build.HARDWARE == "ranchu" &&
            InstrumentationRegistry.getArguments().getString("silentEmulator") == "true")
        assertTrue(context.canStartLocalMedia())
        fun shell(command: String) {
            ParcelFileDescriptor.AutoCloseInputStream(instrument.uiAutomation.executeShellCommand(command)).use {
                it.readBytes()
            }
        }
        val ready = CountDownLatch(1)
        val resume = CountDownLatch(1)
        try {
            runBlocking {
                ForegroundSpeechModel(context).use { owner ->
                    val holding = async(start = CoroutineStart.UNDISPATCHED) {
                        owner.withModel {
                            ready.countDown()
                            check(resume.await(20, TimeUnit.SECONDS))
                        }
                    }
                    check(ready.await(20, TimeUnit.SECONDS))
                    val input = async(start = CoroutineStart.UNDISPATCHED) {
                        try {
                            LocalDictation(context, false).transcribe(owner, { error("Started capture") }, {})
                            false
                        } catch (_: LocalMediaInterrupted) {
                            true
                        }
                    }
                    try {
                        shell("input keyevent KEYCODE_SLEEP")
                        val deadline = SystemClock.elapsedRealtime() + 5_000
                        while (context.canStartLocalMedia() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50)
                        assertFalse(context.canStartLocalMedia())
                    } finally {
                        resume.countDown()
                    }
                    holding.await()
                    assertTrue(input.await())
                }
            }
        } finally {
            resume.countDown()
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
        }
    }
}
