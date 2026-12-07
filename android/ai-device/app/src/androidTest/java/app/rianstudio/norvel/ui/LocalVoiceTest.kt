package app.rianstudio.norvel.ui

import android.app.ActivityManager
import android.os.Debug
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.test.platform.app.InstrumentationRegistry
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import app.rianstudio.norvel.core.speech.localMandarinVoice

class LocalVoiceTest {
    @Test fun installedOfflineMandarinVoiceProducesAudio() = withMandarinSample { file ->
        val wav = file.readBytes()
        assertTrue(wav.size > 500)
        assertEquals("RIFF", wav.decodeToString(0, 4))
        assertTrue(wav.asSequence().drop(44).any { it.toInt() != 0 })
    }

    @Test fun chineseModelTranscribesLocalSyntheticSpeech() = withMandarinSample { verifyTranscription(it) }

    @Test fun singleSentenceEndsOnSpeechButNotOnSilence() = withMandarinSample {
        verifyTranscription(it, stopAtSentenceEnd = true)
    }

    private fun verifyTranscription(file: File, stopAtSentenceEnd: Boolean = false) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val recognizer = MandarinModel.createRecognizer(context)
        try {
            verifyTranscription(file, recognizer, stopAtSentenceEnd)
        } finally {
            recognizer.release()
        }
    }

    private fun verifyTranscription(file: File, recognizer: OnlineRecognizer, stopAtSentenceEnd: Boolean = false) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val format = extractor.getTrackFormat(0)
            assertEquals("audio/raw", format.getString(MediaFormat.KEY_MIME))
            assertEquals(1, format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
            extractor.selectTrack(0)
            val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val previews = mutableListOf<String>()
            MandarinTranscript(recognizer, rate, previews::add, stopAtSentenceEnd).use { transcript ->
                val silence = ShortArray(rate / 10)
                if (stopAtSentenceEnd) repeat(30) {
                    assertFalse("Silence ended input", transcript.accept(silence, silence.size))
                }
                var ended = false
                val buffer = ByteBuffer.allocate(65536).order(ByteOrder.LITTLE_ENDIAN)
                val samples = ShortArray(1600)
                while (!ended) {
                    buffer.clear()
                    val length = extractor.readSampleData(buffer, 0)
                    if (length < 0) break
                    buffer.position(0)
                    buffer.limit(length)
                    val pcm = buffer.asShortBuffer()
                    while (pcm.hasRemaining() && !ended) {
                        val count = minOf(samples.size, pcm.remaining())
                        pcm.get(samples, 0, count)
                        ended = transcript.accept(samples, count)
                    }
                    extractor.advance()
                }
                if (stopAtSentenceEnd) {
                    repeat(40) { if (!ended) ended = transcript.accept(silence, silence.size) }
                    assertTrue("Missing sentence endpoint", ended)
                } else {
                    assertFalse(ended)
                }
                val decoded = transcript.finish().replace(" ", "")
                assertTrue("Missing live transcript", previews.any(String::isNotBlank))
                assertTrue("Synthetic transcript: $decoded", "\u516c\u56ed" in decoded && "\u6563\u6b65" in decoded)
            }
        } finally {
            extractor.release()
        }
    }

    @Test fun measureRepeatedDictationWhenRequested() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("voicePower") == "true")
        withMandarinSample { file ->
            verifyTranscription(file) // Exclude model extraction and initial native library loading.
            measureVoiceWindow("idle_before", 0) {}
            measureVoiceWindow("six_dictations", 6) { verifyTranscription(file) }
            measureVoiceWindow("idle_after", 0) {}
        }
    }

    @Test fun measureOnBatteryAfterDisconnect() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("voiceBattery") == "true")
        withMandarinSample { file ->
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            verifyTranscription(file)
            withUnpluggedVoiceSession { validate ->
                measureVoiceWindow("battery_idle_before", 0, 60, validate) {}
                ForegroundSpeechModel(context).use { owner ->
                    measureVoiceWindow("battery_dictation", 60, 60, validate) {
                        runBlocking { owner.withModel { verifyTranscription(file, it) } }
                    }
                }
                measureVoiceWindow("battery_idle_after", 0, 60, validate) {}
            }
        }
    }

    @Test fun foregroundWeightsExpireAndClearWithoutSharingUtterances() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val memory = context.getSystemService(ActivityManager::class.java)
        val info = ActivityManager.MemoryInfo().also(memory::getMemoryInfo)
        assumeTrue(!memory.isLowRamDevice && !info.lowMemory && info.availMem - info.threshold >= 128L * 1024 * 1024)
        withMandarinSample { file ->
            runBlocking {
                ForegroundSpeechModel(context).use { owner ->
                    val first = owner.withModel { model ->
                        verifyTranscription(file, model)
                        model
                    }
                    owner.withModel { model ->
                        assertTrue(first === model)
                        verifyTranscription(file, model)
                    }
                    owner.clear()
                    val reopened = owner.withModel { model ->
                        assertFalse(first === model)
                        verifyTranscription(file, model)
                        model
                    }
                    delay(13_000)
                    owner.withModel { model ->
                        assertFalse(reopened === model)
                        verifyTranscription(file, model)
                    }
                }
            }
        }
    }

    @Test fun compareModelReuseWhenRequested() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("voiceModelReuse") == "true")
        withMandarinSample { file ->
            val context = instrumentation.targetContext
            verifyTranscription(file)
            // Reverse the order on the second pass to cover changes during the run.
            for (reuse in listOf(false, true, true, false)) {
                val elapsed = SystemClock.elapsedRealtime()
                val cpu = Process.getElapsedCpuTime()
                val heapBefore = Debug.getNativeHeapAllocatedSize()
                val times = mutableListOf<Long>()
                val shared = if (reuse) MandarinModel.createRecognizer(context) else null
                try {
                    repeat(6) {
                        val start = SystemClock.elapsedRealtime()
                        if (shared == null) verifyTranscription(file) else verifyTranscription(file, shared)
                        times += SystemClock.elapsedRealtime() - start
                    }
                    instrumentation.sendStatus(2, Bundle().apply {
                        putString("reuse", reuse.toString())
                        putLong("batchMs", SystemClock.elapsedRealtime() - elapsed)
                        putLong("cpuMs", Process.getElapsedCpuTime() - cpu)
                        putLong("retainedNativeBytes", Debug.getNativeHeapAllocatedSize() - heapBefore)
                        putString("decodeMs", times.joinToString(","))
                    })
                } finally {
                    shared?.release()
                }
            }
        }
    }

    private fun withMandarinSample(check: (File) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val ready = ArrayBlockingQueue<Int>(1)
        val done = ArrayBlockingQueue<Boolean>(1)
        val file = File.createTempFile("synthesis-", ".wav", context.cacheDir)
        val engine = TextToSpeech(context) { ready.offer(it) }
        try {
            assertEquals(TextToSpeech.SUCCESS, ready.poll(15, TimeUnit.SECONDS))
            val voice = localMandarinVoice(engine)
            assumeTrue("No installed offline Mandarin voice", voice != null)
            assertFalse(voice!!.isNetworkConnectionRequired)
            assertEquals(TextToSpeech.SUCCESS, engine.setVoice(voice))
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) { done.offer(true) }
                @Deprecated("Android compatibility callback")
                override fun onError(utteranceId: String?) { done.offer(false) }
            })
            assertEquals(TextToSpeech.SUCCESS, engine.synthesizeToFile("\u4eca\u5929\u6211\u4eec\u4e00\u8d77\u53bb\u516c\u56ed\u6563\u6b65\u3002", null, file, "fixture"))
            assertEquals(true, done.poll(20, TimeUnit.SECONDS))
            check(file)
        } finally {
            engine.stop()
            engine.shutdown()
            assertTrue(file.delete())
        }
    }
}
