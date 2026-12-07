package app.rianstudio.norvel.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Build
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import app.rianstudio.norvel.core.speech.LocalMediaInterrupted
import app.rianstudio.norvel.core.speech.canStartLocalMedia

internal object MandarinModel {
    private const val ASSET_DIR = "sherpa-mandarin"

    fun createRecognizer(context: Context): OnlineRecognizer {
        val config = OnlineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = LocalDictation.SAMPLE_RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = "$ASSET_DIR/encoder.onnx",
                    decoder = "$ASSET_DIR/decoder.onnx",
                    joiner = "$ASSET_DIR/joiner.onnx",
                ),
                tokens = "$ASSET_DIR/tokens.txt",
                numThreads = 2,
                debug = false,
                provider = "cpu",
            ),
            endpointConfig = EndpointConfig(
                rule1 = EndpointRule(mustContainNonSilence = false, minTrailingSilence = 2.4f, minUtteranceLength = 0.0f),
                rule2 = EndpointRule(mustContainNonSilence = true, minTrailingSilence = 1.2f, minUtteranceLength = 0.0f),
                rule3 = EndpointRule(mustContainNonSilence = false, minTrailingSilence = 0.0f, minUtteranceLength = 20.0f),
            ),
            enableEndpoint = true,
            decodingMethod = "greedy_search",
        )
        return OnlineRecognizer(assetManager = context.assets, config = config)
    }
}

internal class MicrophoneSilenced : IOException()

internal class LocalDictation(private val context: Context, private val stopAtSentenceEnd: Boolean) {
    @Volatile private var ended = false
    private var recorder: AudioRecord? = null

    // Called on the main thread when the user finishes or the page loses focus.
    @Synchronized fun stop() {
        ended = true
        recorder?.let { if (it.recordingState == AudioRecord.RECORDSTATE_RECORDING) it.stop() }
    }

    suspend fun transcribe(models: ForegroundSpeechModel, started: () -> Unit, preview: (String) -> Unit): String {
        if (ended) return ""
        if (!context.canStartLocalMedia()) throw LocalMediaInterrupted()
        return models.withModel { recognizer ->
            if (ended) return@withModel ""
            MandarinTranscript(recognizer, SAMPLE_RATE, preview, stopAtSentenceEnd).use { transcript ->
                record(transcript, started)
            }
        }
    }

    private fun record(transcript: MandarinTranscript, started: () -> Unit): String {
        val channel = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, channel, encoding)
        if (minimum <= 0) throw IOException("Audio input unavailable")
        val audio = synchronized(this) {
            if (ended) return ""
            if (!context.canStartLocalMedia()) throw LocalMediaInterrupted()
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                throw SecurityException("Microphone permission required")
            }
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                channel,
                encoding,
                maxOf(minimum, 8192),
            ).also { recorder = it }
        }
        val buffer = ShortArray(1600)
        val silenced = AtomicBoolean()
        val callback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                // This callback belongs to this AudioRecord. Preserve even a transient interruption.
                if (Build.VERSION.SDK_INT >= 29 && configs.any { it.isClientSilenced }) silenced.set(true)
            }
        }
        var observing = false
        try {
            synchronized(this) {
                if (ended) return ""
                if (audio.state != AudioRecord.STATE_INITIALIZED) throw IOException("Microphone unavailable")
                if (!context.canStartLocalMedia()) throw LocalMediaInterrupted()
                if (Build.VERSION.SDK_INT >= 29) {
                    audio.registerAudioRecordingCallback(context.mainExecutor, callback)
                    observing = true
                }
                audio.startRecording()
                if (audio.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw IOException("Microphone unavailable")
            }
            if (Build.VERSION.SDK_INT >= 29 && audio.activeRecordingConfiguration?.isClientSilenced == true) {
                throw MicrophoneSilenced()
            }
            started()
            var samples = 0
            while (!ended && samples < SAMPLE_RATE * 30) {
                val count = audio.read(buffer, 0, buffer.size)
                if (silenced.get()) throw MicrophoneSilenced()
                if (count <= 0) {
                    if (ended) break
                    throw IOException("Audio input interrupted")
                }
                samples += count
                if (transcript.accept(buffer, count)) break
            }
            stop()
            if (silenced.get()) throw MicrophoneSilenced()
            return transcript.finish()
        } finally {
            synchronized(this) {
                recorder = null
                try {
                    if (Build.VERSION.SDK_INT >= 29 && observing) audio.unregisterAudioRecordingCallback(callback)
                    if (audio.recordingState == AudioRecord.RECORDSTATE_RECORDING) audio.stop()
                } finally {
                    audio.release()
                    buffer.fill(0)
                }
            }
        }
    }

    companion object {
        const val SAMPLE_RATE = 16000
    }
}

internal class MandarinTranscript(
    private val recognizer: OnlineRecognizer,
    private val sampleRate: Int,
    private val preview: (String) -> Unit,
    private val stopAtSentenceEnd: Boolean = false,
) : AutoCloseable {
    private val stream = recognizer.createStream()
    private val segments = mutableListOf<String>()
    private var sincePreview = 0
    private var lastPreview = ""
    private var released = false

    // True only when the user selected single-sentence input and speech reached an endpoint.
    fun accept(buffer: ShortArray, count: Int): Boolean {
        if (released || count <= 0) return false
        val floats = FloatArray(count) { idx -> buffer[idx] / 32768.0f }
        try {
            stream.acceptWaveform(floats, sampleRate)
        } finally {
            floats.fill(0f)
        }
        while (recognizer.isReady(stream)) {
            recognizer.decode(stream)
        }
        sincePreview += count
        val current = recognizer.getResult(stream).text.trim()
        val endpoint = recognizer.isEndpoint(stream)
        var hasSentence = false
        if (endpoint) {
            if (current.isNotBlank()) {
                segments += current
                hasSentence = true
            }
            recognizer.reset(stream)
        }
        if (hasSentence || sincePreview >= sampleRate / 4) {
            sincePreview = 0
            val active = if (endpoint) "" else current
            val text = joinSegments(segments + listOfNotNull(active.takeIf { it.isNotBlank() }))
            if (text != lastPreview) {
                lastPreview = text
                preview(text)
            }
        }
        return stopAtSentenceEnd && hasSentence
    }

    fun finish(): String {
        if (released) return joinSegments(segments)
        try {
            // Feed 300ms zero tail so the Zipformer encoder flushes final lookahead frames before inputFinished.
            val tail = FloatArray(sampleRate * 3 / 10)
            stream.acceptWaveform(tail, sampleRate)
            stream.inputFinished()
            while (recognizer.isReady(stream)) {
                recognizer.decode(stream)
            }
            val remainder = recognizer.getResult(stream).text.trim()
            if (remainder.isNotBlank()) segments += remainder
            return joinSegments(segments)
        } finally {
            close()
        }
    }

    override fun close() {
        if (!released) {
            released = true
            stream.release()
        }
    }

    private fun joinSegments(parts: List<String>): String {
        if (parts.isEmpty()) return ""
        val out = StringBuilder()
        for (part in parts) {
            val trimmed = part.trim()
            if (trimmed.isEmpty()) continue
            if (out.isNotEmpty() && out.last().code < 128 && trimmed.first().code < 128 &&
                out.last().isLetterOrDigit() && trimmed.first().isLetterOrDigit()
            ) {
                out.append(' ')
            }
            out.append(trimmed)
        }
        return out.toString()
    }
}
