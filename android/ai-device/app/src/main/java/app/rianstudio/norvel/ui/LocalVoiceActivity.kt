package app.rianstudio.norvel.ui

import java.util.UUID
import android.Manifest
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rianstudio.designsystem.theme.RianDefaults
import com.rianstudio.designsystem.theme.RianMargin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import app.rianstudio.norvel.R
import app.rianstudio.norvel.core.speech.LocalMediaInterrupted
import app.rianstudio.norvel.core.speech.SpeechQueueRunner
import app.rianstudio.norvel.core.speech.VoiceAudioFocus
import app.rianstudio.norvel.core.speech.canStartLocalMedia
import app.rianstudio.norvel.core.speech.localMandarinVoice
import app.rianstudio.norvel.core.speech.markdownToSpokenText

class LocalVoiceActivity : ChatActivity() {
    companion object { const val LOCAL_TOOLS = "app.rianstudio.norvel.LOCAL_VOICE_TOOLS" }

    private val main = Handler(Looper.getMainLooper())
    private var engine: TextToSpeech? = null
    private var generation = 0L
    private var text by mutableStateOf("")
    private var speaking by mutableStateOf(false)
    private var status by mutableStateOf(0)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var dictation by mutableStateOf<LocalDictation?>(null)
    private var stopAtSentenceEnd by mutableStateOf(false)
    private var finishingInput by mutableStateOf(false)
    private var preview by mutableStateOf("")
    private val audio by lazy { VoiceAudioFocus(applicationContext, ::audioInterrupted) }
    private val speechModels = lazy { ForegroundSpeechModel(applicationContext) }

    private fun clearSpeechModel() {
        if (!isDestroyed && speechModels.isInitialized()) speechModels.value.clear()
    }

    private val inputLimit = Runnable {
        dictation?.let {
            finishingInput = true
            status = R.string.voice_finishing
            it.stop()
        }
    }

    private fun audioInterrupted() {
        cancelDictation()
        clearSpeechModel()
        if (speaking) stopSpeech(0)
        status = R.string.voice_interrupted
    }

    private fun acquireAudio(): Boolean {
        if (audio.acquire()) return true
        status = R.string.voice_busy
        return false
    }

    private val microphonePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        status = if (granted) R.string.voice_ready else R.string.voice_permission
    }

    private var inChat by mutableStateOf(false)
    private var readingReply by mutableStateOf<UUID?>(null)
    override val voiceBusy: Boolean get() = dictation != null || speaking

    @Composable
    private fun DictationButton() {
        if (voiceBusy) return
        Row(
            modifier = Modifier.heightIn(min = 48.dp).toggleable(value = stopAtSentenceEnd, enabled = !voiceBusy,
                role = Role.Checkbox, onValueChange = { stopAtSentenceEnd = it }).padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Checkbox(checked = stopAtSentenceEnd, onCheckedChange = null, enabled = !voiceBusy)
            Text(stringResource(R.string.voice_stop_at_sentence))
        }
        Button(onClick = ::toggleDictation) {
            Text(stringResource(R.string.voice_start))
        }
    }

    @Composable
    override fun VoiceBar() {
        if (status == 0 && !voiceBusy) return
        Surface {
            Column(
                Modifier.fillMaxWidth().windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
                ).padding(horizontal = RianMargin, vertical = 6.dp),
            ) {
                if (status != 0) Text(stringResource(status))
                if (preview.isNotEmpty()) Text(stringResource(R.string.voice_preview, preview),
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (dictation != null) Button(onClick = ::toggleDictation, enabled = !finishingInput) {
                    Text(stringResource(R.string.voice_finish))
                }
                if (speaking) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { stopSpeech(R.string.voice_stopped) }) { Text(stringResource(R.string.voice_stop)) }
                    TextButton(onClick = ::toggleDictation) { Text(stringResource(R.string.voice_interrupt_and_start)) }
                }
            }
        }
    }

    @Composable
    override fun MessageVoiceControls() = DictationButton()

    @Composable
    override fun ReplyVoiceControls(id: UUID, reply: String) {
        val active = speaking && readingReply == id
        TextButton(
            enabled = active || !voiceBusy,
            onClick = {
                if (active) stopSpeech(R.string.voice_stopped) else speak(reply, id)
            },
        ) { Text(stringResource(if (active) R.string.voice_stop else R.string.voice_read_reply)) }
    }

    @Composable
    override fun Content() {
        if (inChat) {
            super.Content()
            return
        }
        Scaffold(bottomBar = { VoiceBar() }) { insets ->
            Column(
                Modifier.padding(insets).verticalScroll(rememberScrollState()).padding(RianMargin),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TextButton(onClick = ::finish) { Text(stringResource(R.string.chat_back)) }
                Text(stringResource(R.string.voice_title))
                OutlinedTextField(
                    value = text,
                    onValueChange = { if (it.length <= TextToSpeech.getMaxSpeechInputLength()) text = it },
                    label = { Text(stringResource(R.string.voice_text)) },
                    maxLines = 4,
                    enabled = !speaking && dictation == null,
                    modifier = Modifier.fillMaxWidth(),
                    colors = RianDefaults.textFieldColors(),
                )
                DictationButton()
                if (!voiceBusy) Button(onClick = { speak(text) }, enabled = text.isNotBlank()) {
                    Text(stringResource(R.string.voice_read))
                }
                if (intent.action != LOCAL_TOOLS) TextButton(
                    onClick = {
                        setMessageDraft(text)
                        text = ""
                        status = 0
                        inChat = true
                    },
                    enabled = text.isNotBlank() && !speaking && dictation == null,
                ) { Text(stringResource(R.string.voice_use_draft)) }
            }
        }
    }

    private fun toggleDictation() {
        if (!hasWindowFocus() || !canStartLocalMedia()) return
        dictation?.let {
            finishingInput = true
            status = R.string.voice_finishing
            it.stop()
            return
        }
        if (speaking) stopSpeech(R.string.voice_stopped)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        if (!acquireAudio()) return
        val session = LocalDictation(applicationContext, stopAtSentenceEnd)
        dictation = session
        status = R.string.voice_loading
        scope.launch {
            try {
                val transcript = session.transcribe(speechModels.value, started = {
                    main.post {
                        if (dictation === session && !finishingInput) {
                            status = R.string.voice_listening
                            main.postDelayed(inputLimit, 30_000)
                        }
                    }
                }, preview = { partial ->
                    main.post { if (dictation === session && !finishingInput) preview = partial }
                })
                if (dictation !== session) return@launch
                val current = if (inChat) messageDraft() else text
                val combined = listOf(current, transcript).filter(String::isNotBlank).joinToString("\n")
                status = when {
                    transcript.isBlank() -> R.string.voice_no_speech
                    combined.length > TextToSpeech.getMaxSpeechInputLength() -> R.string.voice_too_long
                    else -> {
                        if (inChat) setMessageDraft(combined) else text = combined
                        R.string.voice_transcribed
                    }
                }
            } catch (_: MicrophoneSilenced) {
                if (dictation === session) status = R.string.voice_microphone_silenced
            } catch (_: LocalMediaInterrupted) {
                if (dictation === session) status = R.string.voice_interrupted
            } catch (_: Exception) {
                if (dictation === session) status = R.string.voice_input_error
            } finally {
                if (dictation === session) {
                    preview = ""
                    main.removeCallbacks(inputLimit)
                    audio.release()
                    dictation = null
                    finishingInput = false
                }
            }
        }
    }

    private fun cancelDictation() {
        val session = dictation ?: return
        preview = ""
        main.removeCallbacks(inputLimit)
        session.stop()
        audio.release()
        dictation = null
        finishingInput = false
        status = R.string.voice_input_stopped
    }

    private fun speak(content: String, replyId: UUID? = null) {
        val spoken = markdownToSpokenText(content)
        if (!hasWindowFocus() || voiceBusy || spoken.isBlank()) return
        if (!acquireAudio()) return
        val request = ++generation
        readingReply = replyId
        speaking = true
        status = R.string.voice_preparing
        engine = TextToSpeech(applicationContext) { result ->
            main.post {
                if (request != generation) return@post
                if (!hasWindowFocus() || !canStartLocalMedia()) {
                    stopSpeech(R.string.voice_interrupted)
                    return@post
                }
                val tts = engine
                if (result != TextToSpeech.SUCCESS || tts == null) {
                    stopSpeech(R.string.voice_error)
                    return@post
                }
                val voice = localMandarinVoice(tts)
                if (voice == null || tts.setVoice(voice) != TextToSpeech.SUCCESS) {
                    stopSpeech(R.string.voice_unavailable)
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
                                    failed -> stopSpeech(R.string.voice_error)
                                    finished -> stopSpeech(R.string.voice_finished)
                                    reading -> status = R.string.voice_reading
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
                })
                if (queue.submit(spoken, TextToSpeech.getMaxSpeechInputLength()).isEmpty() && request == generation) {
                    stopSpeech(0)
                }
            }
        }
    }

    private fun stopSpeech(message: Int) {
        generation++
        engine?.stop()
        engine?.shutdown()
        if (speaking) audio.release()
        engine = null
        readingReply = null
        speaking = false
        status = message
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) {
            cancelDictation()
            if (speaking) stopSpeech(R.string.voice_stopped)
            clearSpeechModel()
        }
    }

    override fun clearConversation() {
        cancelDictation()
        clearSpeechModel()
        stopSpeech(0)
        text = ""
        super.clearConversation()
    }

    override fun onDestroy() {
        scope.cancel()
        if (speechModels.isInitialized()) speechModels.value.close()
        super.onDestroy()
    }
}
