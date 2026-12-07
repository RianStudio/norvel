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
                cancelDictation("音频已中断，语音输入已停止。", isError = false, clearModel = true)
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
                notice = "单次最长录入 30 秒，正在整理识别内容…",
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
                notice = "正在整理语音识别结果…",
                isError = false,
            )
            session.stop()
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
                        CompanionDictationState(notice = "未授予麦克风权限，无法进行离线语音输入。", isError = true)
                    }
                }
            }
            return
        }
        if (!audio.acquire()) {
            state = CompanionDictationState(notice = "当前音频被其他应用占用，暂时无法录音。", isError = true)
            return
        }
        val request = ++generation
        val session = LocalDictation(appContext, stopAtSentenceEnd = false)
        activeSession = session
        state = CompanionDictationState(
            phase = CompanionDictationPhase.LOADING,
            notice = "正在准备离线语音识别…",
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
                                    notice = "麦克风已开启，请说话（最长 30 秒）。",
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
                    state = CompanionDictationState(notice = "未识别到语音，请重新说话。", isError = false)
                } else {
                    onTranscript(transcript)
                    state = CompanionDictationState(notice = "语音已填入输入框，可修改后发送。", isError = false)
                }
            } catch (_: CancellationException) {
                if (request == generation) state = CompanionDictationState()
            } catch (_: MicrophoneSilenced) {
                if (request == generation) {
                    state = CompanionDictationState(
                        notice = "系统已暂停麦克风输入，请检查权限或占用后再试。",
                        isError = true,
                    )
                }
            } catch (_: LocalMediaInterrupted) {
                if (request == generation) {
                    state = CompanionDictationState(notice = "设备状态变化，语音输入已停止。", isError = false)
                }
            } catch (_: Exception) {
                if (request == generation) {
                    state = CompanionDictationState(notice = "离线语音识别暂时不可用，请改用键盘输入。", isError = true)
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
