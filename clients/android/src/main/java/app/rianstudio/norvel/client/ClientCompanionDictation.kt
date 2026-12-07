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
                cancelDictation("Audio interrupted. Voice input stopped.", isError = false)
            }
        }
    }

    override var state by mutableStateOf(CompanionDictationState())
        private set

    private var generation = 0L
    private var activeRecognizer: SpeechRecognizer? = null
    private var latestPartial = ""
    private val inputLimit = Runnable {
        finishCurrent("Maximum 30 seconds per input. Finalizing transcription…")
    }

    private fun finishCurrent(notice: String) {
        val recognizer = activeRecognizer ?: return
        if (state.phase == CompanionDictationPhase.FINISHING) return
        state = state.copy(phase = CompanionDictationPhase.FINISHING, notice = notice, isError = false)
        recognizer.stopListening()
    }

    override fun toggle(onTranscript: (String) -> Unit) {
        if (activeRecognizer != null) {
            finishCurrent("Finalizing transcription…")
            return
        }
        if (state.active) return
        if (!hasFocus() || !appContext.canStartLocalMedia()) {
            state = CompanionDictationState(notice = "Unlock the device and keep the app in the foreground to use voice input.", isError = true)
            return
        }
        if (appContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            state = CompanionDictationState(notice = "Microphone permission is required. Tap \"Voice input\" again after granting access.", isError = false)
            requestMicrophonePermission { granted ->
                main.post {
                    state = if (granted) {
                        CompanionDictationState(notice = "Microphone granted. Tap \"Voice input\" to start speaking.", isError = false)
                    } else {
                        CompanionDictationState(notice = "Microphone permission denied. Cannot use voice input.", isError = true)
                    }
                }
            }
            return
        }
        val useOnDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
        if (!useOnDevice && !SpeechRecognizer.isRecognitionAvailable(appContext)) {
            state = CompanionDictationState(notice = "No speech recognition service is available on this device. Please use the keyboard.", isError = true)
            return
        }
        if (!audio.acquire()) {
            state = CompanionDictationState(notice = "Microphone is in use by another app.", isError = true)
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
            notice = "Preparing speech recognition…",
            isError = false,
        )
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (request != generation) return
                state = state.copy(
                    phase = CompanionDictationPhase.LISTENING,
                    notice = "Listening… Speak now (up to 30 seconds).",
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
                    state = state.copy(phase = CompanionDictationPhase.FINISHING, notice = "Finalizing transcription…")
                }
            }

            override fun onError(error: Int) {
                if (request != generation) return
                val fallback = latestPartial.trim()
                cleanupRecognizer()
                if (fallback.isNotEmpty() && error == SpeechRecognizer.ERROR_NO_MATCH) {
                    onTranscript(fallback)
                    state = CompanionDictationState(notice = "Transcription inserted into the input box. Review before sending.", isError = false)
                } else {
                    val msg = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH,
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected. Please try again."
                        SpeechRecognizer.ERROR_AUDIO -> "Microphone capture failed. Check permissions or active audio apps."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission denied. Cannot use voice input."
                        else -> "Speech recognition is temporarily unavailable. Please use the keyboard."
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
                    state = CompanionDictationState(notice = "No speech detected. Please try again.", isError = false)
                } else {
                    onTranscript(recognized)
                    state = CompanionDictationState(notice = "Transcription inserted into the input box. Review before sending.", isError = false)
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
                state = CompanionDictationState(notice = "Could not start speech recognition. Please use the keyboard.", isError = true)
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
