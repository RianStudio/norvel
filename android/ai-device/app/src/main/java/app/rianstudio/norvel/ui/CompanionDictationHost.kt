package app.rianstudio.norvel.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import app.rianstudio.norvel.companion.CompanionDictationController
import app.rianstudio.norvel.companion.CompanionDictationPhase
import app.rianstudio.norvel.companion.CompanionDictationState
import app.rianstudio.norvel.core.speech.LocalMediaInterrupted
import app.rianstudio.norvel.core.speech.VoiceAudioFocus
import app.rianstudio.norvel.core.speech.canStartLocalMedia

/**
 * Push-to-talk offline Mandarin dictation controller for the unified host chat screen.
 * Keeps microphone off by default and stops capture on focus loss, pause, lock, or audio interruption.
 */
internal class AndroidCompanionDictation(
    context: Context,
    private val hasFocus: () -> Boolean,
    private val speechModels: Lazy<ForegroundSpeechModel>,
    private val scope: CoroutineScope,
    private val requestMicrophonePermission: ((Boolean) -> Unit) -> Unit,
) : CompanionDictationController {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val audio = VoiceAudioFocus(appContext) {
        main.post {
            if (activeSession != null || state.active) {
                cancelDictation("Audio interrupted. Voice input stopped.", isError = false, clearModel = true)
            }
        }
    }

    override var state by mutableStateOf(CompanionDictationState())
        private set

    private var generation = 0L
    private var activeJob: Job? = null
    private var activeSession: LocalDictation? = null
    private val inputLimit = Runnable {
        activeSession?.let { session ->
            state = state.copy(
                phase = CompanionDictationPhase.FINISHING,
                notice = "30-second single-input limit reached. Finalizing transcript…",
                isError = false,
            )
            session.stop()
        }
    }

    override fun toggle(onTranscript: (String) -> Unit) {
        activeSession?.let { session ->
            if (state.phase == CompanionDictationPhase.FINISHING) return
            state = state.copy(
                phase = CompanionDictationPhase.FINISHING,
                notice = "Finalizing speech recognition…",
                isError = false,
            )
            session.stop()
            return
        }
        if (state.active) return
        if (!hasFocus() || !appContext.canStartLocalMedia()) {
            state = CompanionDictationState(notice = "Device must be unlocked and in the foreground for voice input.", isError = true)
            return
        }
        if (appContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            state = CompanionDictationState(notice = "Microphone permission required. After granting, tap \"Voice input\" again.", isError = false)
            requestMicrophonePermission { granted ->
                main.post {
                    state = if (granted) {
                        CompanionDictationState(notice = "Microphone granted. Tap \"Voice input\" to start speaking.", isError = false)
                    } else {
                        CompanionDictationState(notice = "Microphone permission denied. Offline voice input is unavailable.", isError = true)
                    }
                }
            }
            return
        }
        if (!audio.acquire()) {
            state = CompanionDictationState(notice = "Audio is currently in use by another app. Cannot record.", isError = true)
            return
        }
        val request = ++generation
        val session = LocalDictation(appContext, stopAtSentenceEnd = false)
        activeSession = session
        state = CompanionDictationState(
            phase = CompanionDictationPhase.LOADING,
            notice = "Preparing offline speech recognition…",
            isError = false,
        )
        activeJob = scope.launch {
            try {
                val transcript = session.transcribe(
                    models = speechModels.value,
                    started = {
                        main.post {
                            if (request == generation && activeSession === session &&
                                state.phase != CompanionDictationPhase.FINISHING
                            ) {
                                state = state.copy(
                                    phase = CompanionDictationPhase.LISTENING,
                                    notice = "Microphone on. Speak now (up to 30 seconds).",
                                    isError = false,
                                )
                                main.postDelayed(inputLimit, 30_000)
                            }
                        }
                    },
                    preview = { partial ->
                        main.post {
                            if (request == generation && activeSession === session &&
                                state.phase != CompanionDictationPhase.FINISHING
                            ) {
                                state = state.copy(preview = partial)
                            }
                        }
                    },
                )
                if (request != generation) return@launch
                if (transcript.isBlank()) {
                    state = CompanionDictationState(notice = "No speech detected. Please speak again.", isError = false)
                } else {
                    onTranscript(transcript)
                    state = CompanionDictationState(notice = "Voice transcript added to input box.", isError = false)
                }
            } catch (_: CancellationException) {
                if (request == generation) state = CompanionDictationState()
            } catch (_: MicrophoneSilenced) {
                if (request == generation) {
                    state = CompanionDictationState(
                        notice = "Microphone input was paused by the system. Check permissions or other apps and retry.",
                        isError = true,
                    )
                }
            } catch (_: LocalMediaInterrupted) {
                if (request == generation) {
                    state = CompanionDictationState(notice = "Device state changed. Voice input stopped.", isError = false)
                }
            } catch (_: Exception) {
                if (request == generation) {
                    state = CompanionDictationState(notice = "Offline voice recognition is unavailable. Use keyboard input.", isError = true)
                }
            } finally {
                if (request == generation) {
                    main.removeCallbacks(inputLimit)
                    activeSession = null
                    activeJob = null
                    audio.release()
                }
            }
        }
    }

    override fun stop(notice: String) {
        if (!state.active && state.notice.isEmpty() && state.preview.isEmpty() && activeSession == null) return
        cancelDictation(notice, isError = false, clearModel = false)
    }

    override fun release() {
        cancelDictation("", isError = false, clearModel = true)
    }

    private fun cancelDictation(notice: String, isError: Boolean, clearModel: Boolean) {
        generation++
        main.removeCallbacks(inputLimit)
        val session = activeSession
        val job = activeJob
        activeSession = null
        activeJob = null
        session?.stop()
        job?.cancel()
        audio.release()
        if (clearModel && speechModels.isInitialized()) speechModels.value.clear()
        state = CompanionDictationState(notice = notice, isError = isError)
    }
}
