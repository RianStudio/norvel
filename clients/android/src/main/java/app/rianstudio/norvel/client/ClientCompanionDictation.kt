package app.rianstudio.norvel.client

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.rianstudio.norvel.companion.CompanionDictationController
import app.rianstudio.norvel.companion.CompanionDictationPhase
import app.rianstudio.norvel.companion.CompanionDictationState
import app.rianstudio.norvel.core.speech.VoiceAudioFocus
import app.rianstudio.norvel.core.speech.canStartLocalMedia

/**
 * Push-to-talk SpeechRecognizer dictation controller for the Android client chat screen.
 * Keeps microphone off by default and stops capture on focus loss, pause, lock, or audio interruption.
 */
internal class AndroidClientDictation(
    context: Context,
    private val hasFocus: () -> Boolean,
    private val requestMicrophonePermission: ((Boolean) -> Unit) -> Unit,
) : CompanionDictationController {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val audio = VoiceAudioFocus(appContext) {
        main.post {
            if (activeRecognizer != null || state.active) {
                cancelDictation("音频已中断，语音输入已停止。", isError = false)
            }
        }
    }

    override var state by mutableStateOf(CompanionDictationState())
        private set

    private var generation = 0L
    private var activeRecognizer: SpeechRecognizer? = null
    private var latestPartial = ""
    private val inputLimit = Runnable {
        finishCurrent("单次最长录入 30 秒，正在整理识别内容…")
    }

    private fun finishCurrent(notice: String) {
        val recognizer = activeRecognizer ?: return
        if (state.phase == CompanionDictationPhase.FINISHING) return
        state = state.copy(phase = CompanionDictationPhase.FINISHING, notice = notice, isError = false)
        recognizer.stopListening()
    }

    override fun toggle(onTranscript: (String) -> Unit) {
        if (activeRecognizer != null) {
            finishCurrent("正在整理语音识别结果…")
            return
        }
        if (state.active) return
        if (!hasFocus() || !appContext.canStartLocalMedia()) {
            state = CompanionDictationState(notice = "设备未处于解锁前台，无法开启语音输入。", isError = true)
            return
        }
        if (appContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            state = CompanionDictationState(notice = "需要麦克风权限，授权后请再次点「语音输入」。", isError = false)
            requestMicrophonePermission { granted ->
                main.post {
                    state = if (granted) {
                        CompanionDictationState(notice = "麦克风已授权，请点「语音输入」开始说话。", isError = false)
                    } else {
                        CompanionDictationState(notice = "未授予麦克风权限，无法进行语音输入。", isError = true)
                    }
                }
            }
            return
        }
        val useOnDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
        if (!useOnDevice && !SpeechRecognizer.isRecognitionAvailable(appContext)) {
            state = CompanionDictationState(notice = "当前系统未安装可用的语音识别服务，请使用键盘输入。", isError = true)
            return
        }
        if (!audio.acquire()) {
            state = CompanionDictationState(notice = "当前音频被其他应用占用，暂时无法录音。", isError = true)
            return
        }
        val request = ++generation
        val recognizer = if (useOnDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
        } else {
            SpeechRecognizer.createSpeechRecognizer(appContext)
        }
        activeRecognizer = recognizer
        latestPartial = ""
        state = CompanionDictationState(
            phase = CompanionDictationPhase.LOADING,
            notice = "正在准备语音识别…",
            isError = false,
        )
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (request != generation) return
                state = state.copy(
                    phase = CompanionDictationPhase.LISTENING,
                    notice = "麦克风已开启，请说话（最长 30 秒）。",
                    isError = false,
                )
                main.postDelayed(inputLimit, 30_000)
            }

            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() {
                if (request != generation) return
                if (state.phase == CompanionDictationPhase.LISTENING) {
                    state = state.copy(phase = CompanionDictationPhase.FINISHING, notice = "正在整理语音识别结果…")
                }
            }

            override fun onError(error: Int) {
                if (request != generation) return
                val fallback = latestPartial.trim()
                cleanupRecognizer()
                if (fallback.isNotEmpty() && error == SpeechRecognizer.ERROR_NO_MATCH) {
                    onTranscript(fallback)
                    state = CompanionDictationState(notice = "语音已填入输入框，可修改后发送。", isError = false)
                } else {
                    val msg = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH,
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "未识别到语音，请重新说话。"
                        SpeechRecognizer.ERROR_AUDIO -> "麦克风采集失败，请检查权限或占用后再试。"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "未授予麦克风权限，无法进行语音输入。"
                        else -> "语音识别暂时不可用，请改用键盘输入。"
                    }
                    val isErr = error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                    state = CompanionDictationState(notice = msg, isError = isErr)
                }
            }

            override fun onResults(results: Bundle?) {
                if (request != generation) return
                val recognized = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                    .ifEmpty { latestPartial.trim() }
                cleanupRecognizer()
                if (recognized.isEmpty()) {
                    state = CompanionDictationState(notice = "未识别到语音，请重新说话。", isError = false)
                } else {
                    onTranscript(recognized)
                    state = CompanionDictationState(notice = "语音已填入输入框，可修改后发送。", isError = false)
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (request != generation) return
                val text = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (text.isNotEmpty()) {
                    latestPartial = text
                    state = state.copy(preview = text)
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
        runCatching { recognizer.startListening(intent) }.onFailure {
            if (request == generation) {
                cleanupRecognizer()
                state = CompanionDictationState(notice = "无法启动语音识别，请改用键盘输入。", isError = true)
            }
        }
    }

    override fun stop(notice: String) {
        if (!state.active && state.notice.isEmpty() && state.preview.isEmpty() && activeRecognizer == null) return
        cancelDictation(notice, isError = false)
    }

    override fun release() {
        cancelDictation("", isError = false)
    }

    private fun cleanupRecognizer() {
        main.removeCallbacks(inputLimit)
        val recognizer = activeRecognizer
        activeRecognizer = null
        latestPartial = ""
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        audio.release()
    }

    private fun cancelDictation(notice: String, isError: Boolean) {
        generation++
        cleanupRecognizer()
        state = CompanionDictationState(notice = notice, isError = isError)
    }
}
