package app.rianstudio.norvel.companion

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.rianstudio.norvel.core.speech.SpeechQueueRunner
import app.rianstudio.norvel.core.speech.VoiceAudioFocus
import app.rianstudio.norvel.core.speech.canStartLocalMedia
import app.rianstudio.norvel.core.speech.localMandarinVoice
import app.rianstudio.norvel.core.speech.markdownToSpokenText

internal enum class CompanionSpeechPhase { IDLE, PREPARING, READING }

internal data class CompanionSpeechState(
    val turnId: String? = null,
    val phase: CompanionSpeechPhase = CompanionSpeechPhase.IDLE,
    val notice: String = "",
    val isError: Boolean = false,
) {
    val active: Boolean get() = phase != CompanionSpeechPhase.IDLE && turnId != null
}

internal interface CompanionSpeaker {
    val state: CompanionSpeechState
    fun speak(turnId: String, text: String)
    fun stop(notice: String = "")
    fun release()
}

/**
 * Strictly offline natural-sentence TTS playback for completed companion replies.
 * Never falls back to network voices and always stops when focus, audio focus, or lock state changes.
 */
internal class AndroidCompanionSpeaker(
    context: Context,
    private val hasFocus: () -> Boolean,
) : CompanionSpeaker {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val audio = VoiceAudioFocus(appContext) {
        main.post {
            if (generation > 0 && state.active) {
                stopInternal("朗读已因系统音频中断而停止。", isError = false)
            }
        }
    }
    private var generation = 0L
    private var engine: TextToSpeech? = null

    override var state by mutableStateOf(CompanionSpeechState())
        private set

    override fun speak(turnId: String, text: String) {
        val spoken = markdownToSpokenText(text)
        if (spoken.isBlank()) return
        stopInternal("", isError = false)
        if (!hasFocus() || !appContext.canStartLocalMedia()) {
            state = CompanionSpeechState(notice = "设备未处于解锁前台，无法朗读。", isError = true)
            return
        }
        if (!audio.acquire()) {
            state = CompanionSpeechState(notice = "当前音频被其他应用占用，暂时无法朗读。", isError = true)
            return
        }
        val request = ++generation
        state = CompanionSpeechState(
            turnId = turnId,
            phase = CompanionSpeechPhase.PREPARING,
            notice = "正在准备离线语音…",
            isError = false,
        )
        var created: TextToSpeech? = null
        created = TextToSpeech(appContext) { result ->
            main.post {
                val tts = created
                if (request != generation) {
                    tts?.stop()
                    tts?.shutdown()
                    return@post
                }
                if (!hasFocus() || !appContext.canStartLocalMedia()) {
                    stopInternal("设备未处于解锁前台，无法朗读。", isError = true)
                    return@post
                }
                if (result != TextToSpeech.SUCCESS || tts == null) {
                    stopInternal("离线朗读失败，请稍后重试。", isError = true)
                    return@post
                }
                val voice = localMandarinVoice(tts)
                if (voice == null || tts.setVoice(voice) != TextToSpeech.SUCCESS) {
                    stopInternal("本机未安装可用的离线中文语音包，无法离线朗读。", isError = true)
                    return@post
                }
                tts.setAudioAttributes(audio.attributes)
                val queue = SpeechQueueRunner(
                    request = request,
                    currentGeneration = { generation },
                    enqueue = { chunk, flush, utteranceId ->
                        val mode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                        tts.speak(chunk, mode, null, utteranceId) == TextToSpeech.SUCCESS
                    },
                    onStatus = { reading, finished, failed ->
                        main.post {
                            if (request == generation) {
                                when {
                                    failed -> stopInternal("离线朗读失败，请稍后重试。", isError = true)
                                    finished -> stopInternal("朗读已完成。", isError = false)
                                    reading -> state = CompanionSpeechState(
                                        turnId = turnId,
                                        phase = CompanionSpeechPhase.READING,
                                        notice = "正在离线朗读…",
                                        isError = false,
                                    )
                                }
                            }
                        }
                    },
                )
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = queue.onStart()
                    override fun onDone(utteranceId: String?) = queue.onDone(utteranceId)
                    @Deprecated("Android compatibility callback")
                    override fun onError(utteranceId: String?) = queue.onError()
                    override fun onError(utteranceId: String?, errorCode: Int) = queue.onError()
                })
                if (queue.submit(spoken, TextToSpeech.getMaxSpeechInputLength()).isEmpty() && request == generation) {
                    stopInternal("", isError = false)
                }
            }
        }
        engine = created
    }

    override fun stop(notice: String) {
        if (!state.active && state.notice.isEmpty() && engine == null) return
        stopInternal(notice, isError = false)
    }

    override fun release() {
        stopInternal("", isError = false)
    }

    private fun stopInternal(notice: String, isError: Boolean) {
        generation++
        engine?.stop()
        engine?.shutdown()
        engine = null
        audio.release()
        state = CompanionSpeechState(notice = notice, isError = isError)
    }
}
