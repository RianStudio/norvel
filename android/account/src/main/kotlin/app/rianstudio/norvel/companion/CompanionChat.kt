package app.rianstudio.norvel.companion

import android.content.Context
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.rianstudio.designsystem.theme.RianDefaults
import com.rianstudio.designsystem.theme.RianRuler
import com.rianstudio.designsystem.theme.RianSegmentMeter
import com.rianstudio.designsystem.theme.RianStatusDot
import com.rianstudio.designsystem.theme.RianTheme
import com.rianstudio.designsystem.theme.RianType
import com.rianstudio.designsystem.theme.rianPaperShadow
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.rianstudio.norvel.design.R as DesignR
import app.rianstudio.norvel.core.ui.NorvelBrandMark
import app.rianstudio.norvel.core.ui.NorvelCard
import app.rianstudio.norvel.core.ui.NorvelEmptyStateCard
import app.rianstudio.norvel.core.ui.NorvelMarkdown
import app.rianstudio.norvel.core.ui.NorvelStatusBanner
import app.rianstudio.norvel.core.ui.NorvelStatusPill
import app.rianstudio.norvel.core.ui.NorvelTopBar
import app.rianstudio.norvel.core.ui.norvelString

internal const val MAX_COMPANION_PROMPT_BYTES = 2_048
internal const val MAX_COMPANION_SUMMARY_BYTES = 4_096
internal const val MAX_COMPANION_NOTE_BYTES = 4_096

internal fun companionDraftTooLong(draft: String): Boolean =
    draft.trim().toByteArray(Charsets.UTF_8).size > MAX_COMPANION_PROMPT_BYTES

internal fun validCompanionDraft(draft: String): Boolean =
    draft.isNotBlank() && !companionDraftTooLong(draft)

internal fun companionSummaryTooLong(summary: String): Boolean =
    summary.trim().toByteArray(Charsets.UTF_8).size > MAX_COMPANION_SUMMARY_BYTES

internal fun validCompanionSummary(summary: String): Boolean =
    Charsets.UTF_8.newEncoder().canEncode(summary.trim()) && !companionSummaryTooLong(summary)

internal fun companionNoteTooLong(text: String): Boolean =
    text.trim().toByteArray(Charsets.UTF_8).size > MAX_COMPANION_NOTE_BYTES

internal fun validCompanionNote(text: String): Boolean = text.trim().let {
    it.isNotEmpty() &&
        Charsets.UTF_8.newEncoder().canEncode(it) &&
        it.toByteArray(Charsets.UTF_8).size <= MAX_COMPANION_NOTE_BYTES
}

internal fun isMonotonicProgress(previous: String, next: String): Boolean =
    next.length >= previous.length && next.startsWith(previous)

internal fun modelSwitchedNotice(previousProvider: String?, nextProvider: String?): String? {
    val previous = previousProvider?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val next = nextProvider?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (previous == next) return null
    return "Switched to $next. Continuing the same conversation with all memories preserved."
}

internal enum class CompanionAction { READ, SEND, UPDATE_SUMMARY, COMPRESS, SAVE_MEMORY, CREATE_TASK, SET_REMINDER }

internal fun isHostUnavailableCode(code: String?): Boolean = code in setOf(
    "DEVICE_LOCKED",
    "KEY_UNAVAILABLE",
    "STORAGE_UNAVAILABLE",
    "UNAUTHENTICATED",
    "SESSION_EXPIRED",
    "REVOKED",
    "FORBIDDEN",
)

internal fun compressionCommittedDuringReconnect(
    beforeRevision: Long,
    beforeRecentCount: Int,
    after: Dialogue,
): Boolean = beforeRecentCount > 0 &&
    after.revision >= beforeRevision + 2 &&
    after.recent.isEmpty() &&
    after.summary.isNotBlank()

internal fun formatRetryWaitSeconds(seconds: Int): String = when {
    seconds < 60 -> "$seconds s"
    seconds % 60 == 0 -> "${seconds / 60} min"
    else -> "${seconds / 60} min ${seconds % 60} s"
}

internal fun companionFailureMessage(
    code: String?,
    action: CompanionAction,
    retryAfterSeconds: Int? = null,
): String {
    val waitHint = retryAfterSeconds?.takeIf { it > 0 }?.let { "Try again in about ${formatRetryWaitSeconds(it)}." }
    return when (code) {
        "DEVICE_LOCKED" -> "Host is locked. Unlock the host device and tap Refresh."
        "KEY_UNAVAILABLE", "STORAGE_UNAVAILABLE" -> "Host cannot open encrypted storage right now. Check the host device and refresh."
        "UNAUTHENTICATED", "SESSION_EXPIRED", "REVOKED", "FORBIDDEN" -> "Account or memory authorization expired. Reconnect and try again."
        "FOLLOWUP_DISABLED" -> "Cloud chat is disabled on the host. Enable it on the host account page and try again."
        "CONVERSATION_BUSY" -> "Host is busy processing this conversation. Try again shortly."
        "NOTHING_TO_COMPRESS" -> "No recent chat turns to compress."
        "SUMMARY_TOO_LONG" -> "Compressed summary exceeds the 4,096-byte limit. Trim or edit the existing summary first."
        "MODEL_AUTHENTICATION" -> "The host's cloud model API key is invalid. Re-enable it on the host with a valid key."
        "MODEL_BALANCE" -> "The host's cloud model account has insufficient balance. Check your account and try again."
        "MODEL_RATE_LIMIT" -> waitHint?.let { "Cloud model rate limit reached. $it" } ?: "Cloud model rate limit reached. Try again later."
        "MODEL_PROVIDER_INTERRUPTED" -> waitHint?.let { "Cloud model interrupted this response. $it" } ?: "Cloud model interrupted this response. Try again shortly."
        "MODEL_INSUFFICIENT_RESOURCES" -> waitHint?.let { "Cloud model has insufficient capacity right now. $it" } ?: "Cloud model has insufficient capacity right now. Try again later."
        "MODEL_TIMEOUT" -> "Timed out waiting for the cloud model. You can retry or try again later."
        "MODEL_INCOMPLETE" -> "Cloud model returned an incomplete response. Please try again."
        "MODEL_FILTERED" -> "This message was blocked by model safety filters. Rephrase and try again."
        "MODEL_IMAGE_UNSUPPORTED" -> "The active cloud model does not support images. Switch to Google AI Studio (Gemini) on the host to send images."
        "MODEL_NETWORK" -> "Host encountered a network error reaching the cloud model. Check the host connection and try again."
        "MODEL_PROVIDER", "MODEL_INVALID_RESPONSE" -> waitHint?.let { "Cloud model could not complete the response. $it" }
            ?: "Cloud model could not complete the response. Try again shortly."
    "UNKNOWN_OPERATION" -> "The host version does not support this action. Update the host and try again."
    "REFERENCE_STALE" -> "A selected encrypted note was modified or deleted, so nothing was sent. Reopen \"Cite Notes\" to review or clear your selection."
    "REFERENCE_TOO_LARGE" -> "Selected encrypted notes exceed the 6,144-byte limit. Deselect some notes and try again."
    "IMAGE_TOO_LARGE" -> "The selected image still exceeds the transfer limit after compression. Choose another image."
    "REQUEST_EXPIRED" -> "Save token expired. Confirm again to save."
    "RECEIPT_LIMIT" -> "Too many pending receipts on the host. Please try again shortly."
    "NOT_FOUND" -> when (action) {
        CompanionAction.CREATE_TASK -> "Source note does not exist or was deleted. Cannot create task."
        CompanionAction.SET_REMINDER -> "Task changed or was not found. Check the Tasks tab."
        else -> "Target record not found. Refresh and try again."
    }
    "CONFLICT" -> when (action) {
        CompanionAction.UPDATE_SUMMARY -> "Summary or conversation version changed on the host. Review the latest state and retry."
        CompanionAction.COMPRESS -> "Conversation changed on the host. Latest state synced; review and try again."
        CompanionAction.SAVE_MEMORY -> "Content for this save request changed. Cancel, reopen, and save again."
        CompanionAction.CREATE_TASK -> "Source note changed or task request conflicted. Cancel, review, and try again."
        CompanionAction.SET_REMINDER -> "Review time expired or task version changed. Adjust the time or set it in task details."
        CompanionAction.SEND, CompanionAction.READ -> "Conversation state updated. Review and try again."
    }
    "INVALID_REQUEST" -> when (action) {
        CompanionAction.UPDATE_SUMMARY -> "Summary is invalid or exceeds 4,096 bytes. Edit it and try again."
        CompanionAction.SEND -> "Message is invalid or exceeds the length limit. Edit it and try again."
        CompanionAction.SAVE_MEMORY -> "Note is invalid or exceeds 4,096 bytes. Edit it and try again."
        CompanionAction.CREATE_TASK -> "Task instructions are invalid or exceed 4,096 bytes. Edit them and try again."
        CompanionAction.SET_REMINDER -> "Invalid review time. Choose another time and try again."
        CompanionAction.COMPRESS, CompanionAction.READ -> "Invalid request. Refresh and check the current conversation."
    }
    else -> when (action) {
        CompanionAction.SEND -> "Did not receive a complete reply. Host conversation has been synced."
        CompanionAction.UPDATE_SUMMARY -> "Summary was not saved. Latest host state synced; review and retry."
        CompanionAction.COMPRESS -> "No compression result received. Latest host state synced; check before retrying."
        CompanionAction.SAVE_MEMORY -> "No save confirmation received. Tap Retry Save to verify without duplicating."
        CompanionAction.CREATE_TASK -> "No task creation confirmation received. Tap Retry Task Creation to verify with the same ID."
        CompanionAction.SET_REMINDER -> "No reminder confirmation received. The task was kept; retry setting the reminder or configure it in task details."
        CompanionAction.READ -> "Unable to read this conversation. Ensure the host is online and unlocked, then tap Refresh."
    }
}
}

internal interface DialogueChannel {
    val supportsSaveNote: Boolean get() = false
    val supportsReferenceNotes: Boolean get() = false
    val supportsCreateTask: Boolean get() = false
    val supportsImageInput: Boolean get() = false
    suspend fun read(): Dialogue
    suspend fun verify()
    suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit): Dialogue
    suspend fun sendWithReferences(
        id: UUID,
        revision: Long,
        question: String,
        references: List<CompanionNoteRef>,
        progress: (String) -> Unit,
    ): Dialogue = if (references.isEmpty()) send(id, revision, question, progress) else throw DialogueFailure("UNKNOWN_OPERATION")
    suspend fun sendTurn(
        id: UUID,
        revision: Long,
        question: String,
        references: List<CompanionNoteRef>,
        image: CompanionImageAttachment?,
        progress: (String) -> Unit,
    ): Dialogue = if (image == null) {
        sendWithReferences(id, revision, question, references, progress)
    } else {
        throw DialogueFailure("UNKNOWN_OPERATION")
    }
    suspend fun updateSummary(revision: Long, summary: String): Dialogue
    suspend fun compress(revision: Long): Dialogue
    suspend fun prepareSaveNote(): String = throw DialogueFailure("UNKNOWN_OPERATION")
    suspend fun commitSaveNote(requestId: String, content: String): SavedCompanionNote =
        throw DialogueFailure("UNKNOWN_OPERATION")
    suspend fun searchReferences(query: String): List<CompanionReferenceCandidate> =
        throw DialogueFailure("UNKNOWN_OPERATION")
    suspend fun readReference(memoryId: String): CompanionReferenceDetail =
        throw DialogueFailure("UNKNOWN_OPERATION")
    suspend fun createTaskFromNote(taskId: UUID, instruction: String, note: CompanionNoteRef): CreatedCompanionTask =
        throw DialogueFailure("UNKNOWN_OPERATION")
    suspend fun setTaskReminder(
        taskId: String,
        expectedRevision: Int,
        reminderToken: UUID,
        dueAtEpochMillis: Long,
    ): Long = throw DialogueFailure("UNKNOWN_OPERATION")
}

@Composable
internal fun CompanionChat(
    speakerFactory: (Context, () -> Boolean) -> CompanionSpeaker = { context, hasFocus ->
        AndroidCompanionSpeaker(context, hasFocus)
    },
    connect: suspend () -> DialogueChannel,
) {
    var open by remember { mutableStateOf(false) }
    Button(onClick = { open = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text(norvelString(DesignR.string.norvel_chat_with_norvel)) }
    if (!open) return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) open = false }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    Dialog(
        onDismissRequest = { open = false },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            securePolicy = SecureFlagPolicy.SecureOn,
        ),
    ) {
        CompanionChatPane(
            connect = connect,
            speakerFactory = speakerFactory,
            onBack = { open = false },
            modifier = Modifier.safeDrawingPadding().fillMaxSize(),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun CompanionChatPane(
    connect: suspend () -> DialogueChannel,
    speakerFactory: (Context, () -> Boolean) -> CompanionSpeaker = { context, hasFocus ->
        AndroidCompanionSpeaker(context, hasFocus)
    },
    dictationFactory: ((Context, () -> Boolean) -> CompanionDictationController)? = null,
    onBack: (() -> Unit)? = null,
    onOpenDueReviews: (() -> Unit)? = null,
    onOpenTask: ((String) -> Unit)? = null,
    headerBanner: (@Composable () -> Unit)? = null,
    topBarActions: (@Composable RowScope.() -> Unit)? = null,
    onViewingSummaryChanged: (Boolean) -> Unit = {},
    reloadSignal: Int = 0,
    initialState: Dialogue? = null,
    onStateLoaded: (Dialogue?) -> Unit = {},
    initialChannel: DialogueChannel? = null,
    onChannelReady: (DialogueChannel?) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val appContext = LocalContext.current
    val dialogViewRef = remember { AtomicReference<View?>(null) }
    val speaker = remember(appContext) { speakerFactory(appContext) { dialogViewRef.get()?.hasWindowFocus() == true } }
    val dictation = remember(appContext, dictationFactory) {
        dictationFactory?.invoke(appContext) { dialogViewRef.get()?.hasWindowFocus() == true }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, speaker, dictation) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                speaker.release()
                dictation?.release()
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            speaker.release()
            dictation?.release()
        }
    }
    val speechState = speaker.state
    val dictationState = dictation?.state
    var reload by remember { mutableIntStateOf(0) }
    var channel by remember { mutableStateOf(initialChannel) }
    var state by remember { mutableStateOf(initialState) }
    LaunchedEffect(initialState) {
        if (state == null && initialState != null) {
            state = initialState
        }
    }
    LaunchedEffect(channel) { onChannelReady(channel) }
    LaunchedEffect(state) { onStateLoaded(state) }
    var issue by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<Exchange?>(null) }
    var busy by remember { mutableStateOf(false) }
    var reconciling by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf<Job?>(null) }
    var viewingSummary by remember { mutableStateOf(false) }
    var editingSummary by remember { mutableStateOf(false) }
    var summaryDraft by remember { mutableStateOf("") }
    var summaryIssue by remember { mutableStateOf("") }
    var summaryNotice by remember { mutableStateOf("") }
    var savingSummary by remember { mutableStateOf(false) }
    var compressing by remember { mutableStateOf(false) }
    var confirmingCompress by remember { mutableStateOf(false) }
    var summaryWork by remember { mutableStateOf<Job?>(null) }
    var lastReplyUsage by remember { mutableStateOf<DialogueUsage?>(null) }
    var lastCompressUsage by remember { mutableStateOf<DialogueUsage?>(null) }
    var savingTurn by remember { mutableStateOf<Exchange?>(null) }
    var noteSourceIsAnswer by remember { mutableStateOf(false) }
    var noteDraft by remember { mutableStateOf("") }
    var notePreparedId by remember { mutableStateOf<String?>(null) }
    var noteSubmittedText by remember { mutableStateOf<String?>(null) }
    var noteSaving by remember { mutableStateOf(false) }
    var noteIssue by remember { mutableStateOf("") }
    var noteWork by remember { mutableStateOf<Job?>(null) }
    var chatNotice by remember { mutableStateOf("") }
    var lastSavedNote by remember { mutableStateOf<CompanionNoteRef?>(null) }
    var lastSavedNotePreview by remember { mutableStateOf("") }
    var lastCreatedTaskId by remember { mutableStateOf<String?>(null) }
    var creatingTaskSource by remember { mutableStateOf<CompanionNoteRef?>(null) }
    var creatingTaskSourcePreview by remember { mutableStateOf("") }
    var taskInstructionDraft by remember { mutableStateOf("") }
    var taskReminderPreset by remember { mutableStateOf(CompanionReminderPreset.NONE) }
    var taskPendingId by remember { mutableStateOf<UUID?>(null) }
    var taskSubmittedInstruction by remember { mutableStateOf<String?>(null) }
    var createdTaskPendingReminder by remember { mutableStateOf<CreatedCompanionTask?>(null) }
    var reminderPendingToken by remember { mutableStateOf<UUID?>(null) }
    var reminderPendingDueAt by remember { mutableStateOf<Long?>(null) }
    var taskCreating by remember { mutableStateOf(false) }
    var taskIssue by remember { mutableStateOf("") }
    var taskWork by remember { mutableStateOf<Job?>(null) }
    var selectedReferences by remember { mutableStateOf<List<CompanionReferenceDetail>>(emptyList()) }
    var pendingReferences by remember { mutableStateOf<List<CompanionNoteRef>>(emptyList()) }
    var referencePickerOpen by remember { mutableStateOf(false) }
    var pendingImage by remember { mutableStateOf<CompanionImageAttachment?>(null) }
    var pendingTurnImage by remember { mutableStateOf<CompanionImageAttachment?>(null) }
    var pendingTurnRawQuestion by remember { mutableStateOf<String?>(null) }
    var loadingImage by remember { mutableStateOf(false) }
    var morePanelOpen by remember { mutableStateOf(false) }
    var retryCountdownSeconds by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val history = rememberLazyListState()
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        loadingImage = true
        issue = ""
        scope.launch {
            val loaded = withContext(Dispatchers.IO) { loadCompanionImage(appContext, uri) }
            loadingImage = false
            if (loaded != null) {
                pendingImage = loaded
                morePanelOpen = false
            } else {
                issue = companionFailureMessage("IMAGE_TOO_LARGE", CompanionAction.SEND)
            }
        }
    }

    LaunchedEffect(retryCountdownSeconds > 0) {
        while (retryCountdownSeconds > 0) {
            delay(1_000)
            retryCountdownSeconds = (retryCountdownSeconds - 1).coerceAtLeast(0)
        }
    }

    fun resetTaskCreateDialogFields() {
        creatingTaskSource = null
        creatingTaskSourcePreview = ""
        taskInstructionDraft = ""
        taskReminderPreset = CompanionReminderPreset.NONE
        taskPendingId = null
        taskSubmittedInstruction = null
        createdTaskPendingReminder = null
        reminderPendingToken = null
        reminderPendingDueAt = null
        taskIssue = ""
    }

    fun clearTaskCreateUi() {
        taskWork?.cancel()
        taskWork = null
        taskCreating = false
        resetTaskCreateDialogFields()
    }

    fun resetNoteDialogFields() {
        savingTurn = null
        noteSourceIsAnswer = false
        noteDraft = ""
        notePreparedId = null
        noteSubmittedText = null
        noteIssue = ""
    }

    fun clearNoteUi() {
        noteWork?.cancel()
        noteWork = null
        noteSaving = false
        resetNoteDialogFields()
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                selectedReferences = emptyList()
                pendingReferences = emptyList()
                referencePickerOpen = false
                pendingImage = null
                pendingTurnImage = null
                pendingTurnRawQuestion = null
                loadingImage = false
                morePanelOpen = false
                retryCountdownSeconds = 0
                lastSavedNote = null
                lastSavedNotePreview = ""
                lastCreatedTaskId = null
                clearTaskCreateUi()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    fun clearSummaryUi() {
        viewingSummary = false
        editingSummary = false
        summaryDraft = ""
        summaryIssue = ""
        summaryNotice = ""
        savingSummary = false
        compressing = false
        confirmingCompress = false
        lastCompressUsage = null
    }

    fun stopSpeechIfNeeded() {
        if (speaker.state.active || speaker.state.notice.isNotEmpty()) speaker.stop()
    }

    fun stopDictationIfNeeded() {
        val current = dictation?.state ?: return
        if (current.active || current.notice.isNotEmpty() || current.preview.isNotEmpty()) {
            dictation.stop()
        }
    }

    fun lost(reason: String? = null) {
        val interrupted = pending != null
        summaryWork?.cancel()
        summaryWork = null
        state = null
        channel = null
        pending = null
        draft = ""
        busy = false
        reconciling = false
        lastReplyUsage = null
        chatNotice = ""
        lastSavedNote = null
        lastSavedNotePreview = ""
        lastCreatedTaskId = null
        selectedReferences = emptyList()
        pendingReferences = emptyList()
        referencePickerOpen = false
        pendingImage = null
        pendingTurnImage = null
        pendingTurnRawQuestion = null
        loadingImage = false
        morePanelOpen = false
        retryCountdownSeconds = 0
        stopSpeechIfNeeded()
        stopDictationIfNeeded()
        clearNoteUi()
        clearTaskCreateUi()
        clearSummaryUi()
        issue = reason ?: if (interrupted) "Reply interrupted. Reconnect and tap Refresh to check if the host saved the full reply."
            else companionFailureMessage(null, CompanionAction.READ)
    }

    fun submit(
        id: UUID,
        question: String,
        references: List<CompanionNoteRef> = selectedReferences.map { CompanionNoteRef(it.memoryId, it.revision) },
        image: CompanionImageAttachment? = pendingImage,
    ) {
        val active = channel ?: return
        val version = state?.revision ?: return
        if (busy || savingSummary || compressing || noteSaving || taskCreating || loadingImage) return
        val turnId = id.toString()
        val expectedQuestion = if (image != null) formatStoredImageQuestion(question) else question
        val streamed = AtomicReference("")
        pending = Exchange(turnId, expectedQuestion, "")
        pendingReferences = references
        pendingTurnImage = image
        pendingTurnRawQuestion = question
        history.requestScrollToItem(0)
        issue = ""
        chatNotice = ""
        lastSavedNote = null
        lastSavedNotePreview = ""
        lastCreatedTaskId = null
        lastReplyUsage = null
        retryCountdownSeconds = 0
        stopSpeechIfNeeded()
        stopDictationIfNeeded()
        busy = true
        sending = scope.launch {
            try {
                val result = active.sendTurn(id, version, question, references, image) { body ->
                    var updated = false
                    while (true) {
                        val prev = streamed.get()
                        if (!isMonotonicProgress(prev, body) || body == prev) break
                        if (streamed.compareAndSet(prev, body)) {
                            updated = true
                            break
                        }
                    }
                    if (updated) {
                        scope.launch(Dispatchers.Main.immediate) {
                            val current = pending
                            val latest = streamed.get()
                            if (current?.id == turnId && busy && isMonotonicProgress(current.answer, latest)) {
                                pending = current.copy(answer = latest)
                            }
                        }
                    }
                }
                val completed = result.recent.last()
                require(
                    completed.id == turnId &&
                        (completed.question == expectedQuestion || completed.question == question) &&
                        completed.answer.isNotBlank() &&
                        completed.answer.startsWith(streamed.get()),
                )
                if (channel !== active) return@launch
                val switched = modelSwitchedNotice(state?.providerLabel, result.providerLabel)
                state = result
                pending = null
                pendingReferences = emptyList()
                pendingTurnImage = null
                pendingTurnRawQuestion = null
                selectedReferences = emptyList()
                issue = ""
                retryCountdownSeconds = 0
                lastReplyUsage = result.lastUsage
                if (switched != null) chatNotice = switched
            } catch (e: CancellationException) {
                throw e
            } catch (failure: Exception) {
                val dialogueFailure = failure as? DialogueFailure
                val code = dialogueFailure?.code
                val retryAfter = dialogueFailure?.retryAfterSeconds?.coerceIn(1, 3_600)
                if (isHostUnavailableCode(code)) {
                    lost(companionFailureMessage(code, CompanionAction.SEND, retryAfter))
                    return@launch
                }
                try {
                    val fresh = active.read()
                    if (channel !== active) return@launch
                    state = fresh
                    if (fresh.recent.any { it.id == turnId }) {
                        pending = null
                        pendingReferences = emptyList()
                        pendingTurnImage = null
                        pendingTurnRawQuestion = null
                        selectedReferences = emptyList()
                        issue = ""
                        retryCountdownSeconds = 0
                    } else if (code == "REFERENCE_STALE" || code == "REFERENCE_TOO_LARGE" || code == "MODEL_IMAGE_UNSUPPORTED" || code == "IMAGE_TOO_LARGE") {
                        if (draft.isBlank() && question != DEFAULT_IMAGE_PROMPT) draft = question
                        if ((code == "REFERENCE_STALE" || code == "REFERENCE_TOO_LARGE") && image != null && pendingImage == null) {
                            pendingImage = image
                        }
                        pending = null
                        pendingReferences = emptyList()
                        pendingTurnImage = null
                        pendingTurnRawQuestion = null
                        issue = companionFailureMessage(code, CompanionAction.SEND)
                    } else {
                        issue = companionFailureMessage(code, CompanionAction.SEND, retryAfter)
                        if (retryAfter != null) retryCountdownSeconds = retryAfter
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (readFailure: Exception) {
                    val readCode = (readFailure as? DialogueFailure)?.code
                    if (isHostUnavailableCode(readCode)) {
                        lost(companionFailureMessage(readCode, CompanionAction.READ))
                    } else {
                        lost()
                    }
                }
            } finally {
                if (!reconciling) busy = false
            }
        }
    }

    fun stopSending() {
        val active = channel ?: return
        val currentPending = pending ?: return
        if (!busy || reconciling) return
        lastReplyUsage = null
        reconciling = true
        val job = sending
        sending = scope.launch {
            try {
                job?.cancelAndJoin()
                val fresh = active.read()
                if (channel !== active) return@launch
                state = fresh
                if (fresh.recent.any { it.id == currentPending.id }) {
                    pending = null
                    issue = ""
                } else {
                    issue = "Stopped receiving. Any sent message may still be processed in the cloud; you can retry or edit it in the input box."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (readFailure: Exception) {
                val readCode = (readFailure as? DialogueFailure)?.code
                if (isHostUnavailableCode(readCode)) {
                    lost(companionFailureMessage(readCode, CompanionAction.READ))
                } else {
                    lost()
                }
            } finally {
                busy = false
                reconciling = false
            }
        }
    }

    fun saveSummary() {
        val active = channel ?: return
        val version = state?.revision ?: return
        if (busy || savingSummary || compressing || !validCompanionSummary(summaryDraft)) return
        val text = summaryDraft.trim()
        savingSummary = true
        summaryIssue = ""
        summaryNotice = ""
        summaryWork = scope.launch {
            try {
                val updated = active.updateSummary(version, text)
                if (channel !== active) return@launch
                state = updated
                editingSummary = false
                summaryDraft = ""
                summaryNotice = "Summary saved."
            } catch (e: CancellationException) {
                throw e
            } catch (failure: Exception) {
                val code = (failure as? DialogueFailure)?.code
                if (isHostUnavailableCode(code)) {
                    lost(companionFailureMessage(code, CompanionAction.UPDATE_SUMMARY))
                    return@launch
                }
                try {
                    val fresh = active.read()
                    if (channel !== active) return@launch
                    state = fresh
                    summaryIssue = companionFailureMessage(code, CompanionAction.UPDATE_SUMMARY)
                } catch (e: CancellationException) {
                    throw e
                } catch (readFailure: Exception) {
                    val readCode = (readFailure as? DialogueFailure)?.code
                    if (isHostUnavailableCode(readCode)) {
                        lost(companionFailureMessage(readCode, CompanionAction.READ))
                    } else {
                        lost()
                    }
                }
            } finally {
                savingSummary = false
                if (summaryWork === coroutineContext[Job]) summaryWork = null
            }
        }
    }

    fun compressSummary() {
        val active = channel ?: return
        val current = state ?: return
        if (busy || savingSummary || compressing || editingSummary || noteSaving || !current.enabled || current.recent.isEmpty()) return
        val beforeRevision = current.revision
        val beforeRecentCount = current.recent.size
        confirmingCompress = false
        compressing = true
        summaryIssue = ""
        summaryNotice = ""
        chatNotice = ""
        lastCompressUsage = null
        retryCountdownSeconds = 0
        summaryWork = scope.launch {
            try {
                val updated = active.compress(beforeRevision)
                require(updated.revision > beforeRevision && updated.recent.isEmpty() && updated.summary.isNotBlank())
                if (channel !== active) return@launch
                state = updated
                pending = null
                issue = ""
                retryCountdownSeconds = 0
                summaryNotice = "Recent chat compressed into Shared Memory."
                lastCompressUsage = updated.lastUsage
            } catch (e: CancellationException) {
                throw e
            } catch (failure: Exception) {
                val dialogueFailure = failure as? DialogueFailure
                val code = dialogueFailure?.code
                val retryAfter = dialogueFailure?.retryAfterSeconds?.coerceIn(1, 3_600)
                if (isHostUnavailableCode(code)) {
                    lost(companionFailureMessage(code, CompanionAction.COMPRESS, retryAfter))
                    return@launch
                }
                try {
                    val fresh = active.read()
                    if (channel !== active) return@launch
                    state = fresh
                    if (code == null && compressionCommittedDuringReconnect(beforeRevision, beforeRecentCount, fresh)) {
                        pending = null
                        issue = ""
                        retryCountdownSeconds = 0
                        summaryIssue = ""
                        summaryNotice = "Host completed compression and synced the latest summary."
                    } else {
                        summaryIssue = companionFailureMessage(code, CompanionAction.COMPRESS, retryAfter)
                        if (retryAfter != null) retryCountdownSeconds = retryAfter
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (readFailure: Exception) {
                    val readCode = (readFailure as? DialogueFailure)?.code
                    if (isHostUnavailableCode(readCode)) {
                        lost(companionFailureMessage(readCode, CompanionAction.READ))
                    } else {
                        lost()
                    }
                }
            } finally {
                compressing = false
                if (summaryWork === coroutineContext[Job]) summaryWork = null
            }
        }
    }

    fun saveNote() {
        val active = channel ?: return
        if (busy || savingSummary || compressing || noteSaving || taskCreating) return
        val text = noteSubmittedText ?: noteDraft.trim().takeIf { validCompanionNote(noteDraft) } ?: return
        noteSaving = true
        noteIssue = ""
        chatNotice = ""
        lastSavedNote = null
        lastSavedNotePreview = ""
        lastCreatedTaskId = null
        noteWork = scope.launch {
            try {
                val reqId = notePreparedId ?: active.prepareSaveNote().also {
                    notePreparedId = it
                    noteSubmittedText = text
                }
                val saved = active.commitSaveNote(reqId, text)
                if (channel !== active) return@launch
                lastSavedNote = CompanionNoteRef(saved.memoryId, saved.revision)
                lastSavedNotePreview = text.trim().take(120)
                lastCreatedTaskId = null
                chatNotice = "Saved as encrypted note (ID ${saved.memoryId.take(8)})."
                resetNoteDialogFields()
            } catch (e: CancellationException) {
                throw e
            } catch (failure: Exception) {
                val code = (failure as? DialogueFailure)?.code
                if (isHostUnavailableCode(code)) {
                    lost(companionFailureMessage(code, CompanionAction.SAVE_MEMORY))
                    return@launch
                }
                if (code in setOf("REQUEST_EXPIRED", "INVALID_REQUEST", "CONFLICT")) {
                    notePreparedId = null
                    noteSubmittedText = null
                }
                noteIssue = companionFailureMessage(code, CompanionAction.SAVE_MEMORY)
            } finally {
                noteSaving = false
                if (noteWork === coroutineContext[Job]) noteWork = null
            }
        }
    }

    fun submitCreateTask() {
        val active = channel ?: return
        val source = creatingTaskSource ?: return
        if (busy || savingSummary || compressing || noteSaving || taskCreating) return
        val pendingCreated = createdTaskPendingReminder
        val instruction = if (pendingCreated == null) {
            taskSubmittedInstruction ?: taskInstructionDraft.trim().takeIf { validCompanionTaskInstruction(taskInstructionDraft) } ?: return
        } else {
            taskSubmittedInstruction.orEmpty()
        }
        taskCreating = true
        taskIssue = ""
        chatNotice = ""
        taskWork = scope.launch {
            try {
                val created = pendingCreated ?: run {
                    val taskId = taskPendingId ?: UUID.randomUUID().also {
                        taskPendingId = it
                        taskSubmittedInstruction = instruction
                    }
                    active.createTaskFromNote(taskId, instruction, source).also { result ->
                        createdTaskPendingReminder = result
                    }
                }
                val minutes = taskReminderPreset.minutesFromNow
                val scheduledDueAt = if (minutes != null) {
                    val token = reminderPendingToken ?: UUID.randomUUID().also { reminderPendingToken = it }
                    val dueAt = reminderPendingDueAt ?: (System.currentTimeMillis() + minutes * 60_000L).also {
                        reminderPendingDueAt = it
                    }
                    active.setTaskReminder(created.taskId, created.instructionRevision, token, dueAt)
                } else {
                    null
                }
                if (channel !== active) return@launch
                lastSavedNote = null
                lastSavedNotePreview = ""
                lastCreatedTaskId = created.taskId
                chatNotice = if (scheduledDueAt != null) {
                    "Created task (ID ${created.taskId.take(8)}), review at ${formatCompanionReminderAt(scheduledDueAt)}."
                } else {
                    "Created task (ID ${created.taskId.take(8)})."
                }
                resetTaskCreateDialogFields()
            } catch (e: CancellationException) {
                throw e
            } catch (failure: Exception) {
                val code = (failure as? DialogueFailure)?.code
                val currentCreated = createdTaskPendingReminder
                val failedAction = if (currentCreated == null) CompanionAction.CREATE_TASK else CompanionAction.SET_REMINDER
                if (isHostUnavailableCode(code)) {
                    lost(companionFailureMessage(code, failedAction))
                    return@launch
                }
                if (currentCreated == null) {
                    if (code in setOf("CONFLICT", "NOT_FOUND", "INVALID_REQUEST")) {
                        taskPendingId = null
                        taskSubmittedInstruction = null
                    }
                    taskIssue = companionFailureMessage(code, CompanionAction.CREATE_TASK)
                } else {
                    if (code in setOf("CONFLICT", "INVALID_REQUEST")) {
                        reminderPendingToken = null
                        reminderPendingDueAt = null
                    }
                    taskIssue = "Task created (ID ${currentCreated.taskId.take(8)}), " +
                        companionFailureMessage(code, CompanionAction.SET_REMINDER)
                }
            } finally {
                taskCreating = false
                if (taskWork === coroutineContext[Job]) taskWork = null
            }
        }
    }

    LaunchedEffect(reload) {
        try {
            val active = channel ?: connect()
            val current = active.read()
            active.verify()
            val switched = modelSwitchedNotice(state?.providerLabel, current.providerLabel)
            channel = active
            state = current
            issue = ""
            if (switched != null) chatNotice = switched
            while (true) {
                delay(4_000)
                active.verify()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (failure: Exception) {
            sending?.cancel()
            summaryWork?.cancel()
            val code = (failure as? DialogueFailure)?.code
            if (isHostUnavailableCode(code)) {
                lost(companionFailureMessage(code, CompanionAction.READ))
            } else {
                lost()
            }
        }
    }

    LaunchedEffect(reloadSignal) {
        if (reloadSignal > 0 && !busy && !savingSummary && !compressing && !noteSaving && !taskCreating) {
            reload++
        }
    }

    LaunchedEffect(viewingSummary) { onViewingSummaryChanged(viewingSummary) }
    val closeSummary = {
        viewingSummary = false
        editingSummary = false
        confirmingCompress = false
        summaryDraft = ""
        summaryIssue = ""
        summaryNotice = ""
    }
    BackHandler(enabled = viewingSummary) { closeSummary() }

    val hostView = LocalView.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val readingStoppedNotice = norvelString(DesignR.string.norvel_chat_reading_stopped)
    val voiceStoppedNotice = norvelString(DesignR.string.norvel_chat_voice_stopped)
    SideEffect { dialogViewRef.set(hostView) }
    DisposableEffect(hostView) { onDispose { dialogViewRef.compareAndSet(hostView, null) } }
    LaunchedEffect(windowFocused) {
        if (!windowFocused) {
            if (speaker.state.active) speaker.stop(readingStoppedNotice)
            if (dictation?.state?.active == true) dictation.stop(voiceStoppedNotice)
        }
    }
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val hazeState = rememberHazeState()
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        topBar = {
            NorvelTopBar(
                title = if (viewingSummary) norvelString(DesignR.string.norvel_chat_shared_memory) else norvelString(DesignR.string.norvel_app_name),
                onBack = if (viewingSummary && onBack == null) closeSummary else null,
                hazeState = hazeState,
                actions = {
                    if (!viewingSummary) {
                        IconButton(
                            enabled = channel != null && state != null && !busy && !savingSummary && !compressing &&
                                !noteSaving && !taskCreating && dictationState?.active != true,
                            onClick = {
                                stopSpeechIfNeeded()
                                stopDictationIfNeeded()
                                viewingSummary = true
                                editingSummary = false
                                confirmingCompress = false
                                summaryDraft = ""
                                summaryIssue = ""
                                summaryNotice = ""
                            },
                        ) {
                            Icon(
                                painterResource(DesignR.drawable.ic_rs_history),
                                contentDescription = norvelString(DesignR.string.norvel_chat_shared_memory),
                            )
                        }
                    }
                    IconButton(
                        enabled = !busy && !savingSummary && !compressing && !noteSaving && !taskCreating,
                        onClick = {
                            stopSpeechIfNeeded()
                            summaryWork?.cancel()
                            summaryWork = null
                            channel = null
                            state = null
                            pending = null
                            issue = ""
                            chatNotice = ""
                            lastSavedNote = null
                            lastSavedNotePreview = ""
                            lastCreatedTaskId = null
                            lastReplyUsage = null
                            selectedReferences = emptyList()
                            pendingReferences = emptyList()
                            referencePickerOpen = false
                            retryCountdownSeconds = 0
                            clearNoteUi()
                            clearTaskCreateUi()
                            clearSummaryUi()
                            reload++
                        },
                    ) {
                        Icon(
                            painterResource(DesignR.drawable.ic_rs_refresh),
                            contentDescription = norvelString(DesignR.string.norvel_action_refresh),
                        )
                    }
                    if (!viewingSummary) {
                        topBarActions?.invoke(this)
                    }
                    if (onBack != null) {
                        TextButton(
                            onClick = onBack,
                            colors = RianDefaults.textButtonColors(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(norvelString(DesignR.string.norvel_nav_back)) }
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { scaffoldPadding ->
        Box(
            Modifier.fillMaxSize().padding(scaffoldPadding).consumeWindowInsets(scaffoldPadding).imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                Modifier.widthIn(max = 840.dp).fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                headerBanner?.invoke()
                val activeState = state
                if (!viewingSummary && activeState != null && activeState.dueReviewCount > 0 && onOpenDueReviews != null) {
                    NorvelCard(
                        Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        shape = ContinuousRoundedRectangle(18.dp),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Surface(
                                Modifier.size(34.dp),
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceContainer,
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        painterResource(DesignR.drawable.ic_rs_bell),
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = RianTheme.colors.signal,
                                    )
                                }
                            }
                            Text(
                                if (activeState.dueReviewCount == 1) {
                                    norvelString(DesignR.string.norvel_chat_due_review_one_fmt, activeState.dueReviewCount)
                                } else {
                                    norvelString(DesignR.string.norvel_chat_due_review_other_fmt, activeState.dueReviewCount)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = {
                                    stopSpeechIfNeeded()
                                    stopDictationIfNeeded()
                                    onOpenDueReviews()
                                },
                                colors = RianDefaults.textButtonColors(),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text(norvelString(DesignR.string.norvel_chat_review_now)) }
                        }
                    }
                }
                if (state == null && issue.isEmpty()) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = RianDefaults.progress,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                }
                if (viewingSummary && activeState != null) {
                    val recentBytes = remember(activeState.recent) { companionRecentBytes(activeState.recent) }
                    CompanionSummaryPanel(
                        modifier = Modifier.weight(1f).fillMaxWidth().hazeSource(hazeState),
                        summary = activeState.summary,
                        recentCount = activeState.recent.size,
                        recentBytes = recentBytes,
                        enabled = activeState.enabled,
                        providerLabel = activeState.providerLabel,
                        compressUsage = lastCompressUsage,
                        editing = editingSummary,
                        draft = summaryDraft,
                        busy = busy,
                        saving = savingSummary,
                        compressing = compressing,
                        confirmingCompress = confirmingCompress,
                        notice = summaryNotice,
                        issue = summaryIssue,
                        retryCountdownSeconds = retryCountdownSeconds,
                        onDraftChange = { summaryDraft = it },
                        onStartEdit = {
                            summaryDraft = activeState.summary
                            editingSummary = true
                            confirmingCompress = false
                            summaryIssue = ""
                            summaryNotice = ""
                        },
                        onCancelEdit = {
                            editingSummary = false
                            summaryDraft = ""
                            summaryIssue = ""
                        },
                        onSave = ::saveSummary,
                        onRequestCompress = {
                            summaryIssue = ""
                            summaryNotice = ""
                            confirmingCompress = true
                        },
                        onDismissCompress = { confirmingCompress = false },
                        onConfirmCompress = ::compressSummary,
                        onClose = closeSummary,
                    )
                } else {
                    val messages = activeState?.recent.orEmpty() + listOfNotNull(pending)
                    if (activeState != null && messages.isEmpty()) {
                        Box(
                            Modifier.weight(1f).fillMaxWidth().hazeSource(hazeState).padding(horizontal = 28.dp, vertical = 24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                Modifier.widthIn(max = 360.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                NorvelBrandMark(size = 64.dp, shape = ContinuousRoundedRectangle(20.dp))
                                Text(
                                    norvelString(DesignR.string.norvel_chat_greeting),
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    textAlign = TextAlign.Center,
                                )
                                Text(
                                    if (activeState.summary.isNotBlank()) {
                                        norvelString(DesignR.string.norvel_chat_empty_with_summary)
                                    } else {
                                        norvelString(DesignR.string.norvel_chat_empty_no_summary)
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    } else {
                        val userBubbleShape = ContinuousRoundedRectangle(
                            topStart = 20.dp,
                            topEnd = 20.dp,
                            bottomStart = 20.dp,
                            bottomEnd = 6.dp,
                        )
                        LazyColumn(
                            Modifier.weight(1f).fillMaxWidth().hazeSource(hazeState),
                            state = history,
                            reverseLayout = true,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.Bottom),
                        ) {
                            items(messages.size, key = { messages[messages.lastIndex - it].id }) { index ->
                                val turn = messages[messages.lastIndex - index]
                                val isPendingTurn = turn.id == pending?.id
                                val interrupted = isPendingTurn && !busy
                                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    if (!isPendingTurn) {
                                        formatExchangeTime(
                                            turn.at,
                                            todayLabel = norvelString(DesignR.string.norvel_chat_today),
                                            yesterdayLabel = norvelString(DesignR.string.norvel_chat_yesterday),
                                        )?.let { formattedTime ->
                                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                                Text(
                                                    formattedTime,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                    Surface(
                                        Modifier.align(Alignment.End).widthIn(max = 460.dp),
                                        shape = userBubbleShape,
                                        color = MaterialTheme.colorScheme.secondaryContainer,
                                    ) {
                                        SelectionContainer {
                                            Text(
                                                turn.question,
                                                Modifier.padding(horizontal = 16.dp, vertical = 11.dp),
                                                style = MaterialTheme.typography.bodyLarge,
                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            )
                                        }
                                    }
                                    if (turn.answer.isNotEmpty() || (isPendingTurn && busy)) {
                                        Column(
                                            Modifier.fillMaxWidth(),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                NorvelBrandMark(size = 24.dp, shape = CircleShape)
                                                    Text(
                                                    norvelString(DesignR.string.norvel_app_name),
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                            if (turn.answer.isNotEmpty()) {
                                                NorvelMarkdown(
                                                    turn.answer,
                                                    Modifier.fillMaxWidth().padding(start = 32.dp),
                                                )
                                            } else {
                                                Box(Modifier.widthIn(min = 120.dp).padding(start = 32.dp, top = 6.dp)) {
                                                    LinearProgressIndicator(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        color = RianDefaults.progress,
                                                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    val showStatus = isPendingTurn
                                    val showRead = !isPendingTurn && turn.answer.isNotBlank()
                                    val showSaveNote = !isPendingTurn && channel?.supportsSaveNote == true
                                    if (showStatus || showRead || showSaveNote) {
                                        FlowRow(
                                            Modifier.padding(start = 24.dp),
                                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                                            itemVerticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            if (showStatus) {
                                                Text(
                                                    if (busy) "Replying…" else "Interrupted",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (interrupted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.padding(horizontal = 8.dp),
                                                )
                                            }
                                            if (showRead) {
                                                val readingThis = speechState.active && speechState.turnId == turn.id
                                                TextButton(
                                                    enabled = readingThis ||
                                                        (!busy && !savingSummary && !compressing && !noteSaving && dictationState?.active != true),
                                                    onClick = {
                                                        if (readingThis) speaker.stop(readingStoppedNotice)
                                                        else speaker.speak(turn.id, turn.answer)
                                                    },
                                                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                                    modifier = Modifier.heightIn(min = 48.dp),
                                                ) {
                                                    Text(if (readingThis) norvelString(DesignR.string.norvel_chat_stop_reading) else norvelString(DesignR.string.norvel_chat_read_aloud))
                                                }
                                            }
                                            if (showSaveNote) {
                                                TextButton(
                                                    enabled = !busy && !savingSummary && !compressing && !noteSaving && dictationState?.active != true,
                                                    onClick = {
                                                        stopSpeechIfNeeded()
                                                        stopDictationIfNeeded()
                                                        savingTurn = turn
                                                        noteSourceIsAnswer = false
                                                        noteDraft = turn.question
                                                        notePreparedId = null
                                                        noteSubmittedText = null
                                                        noteIssue = ""
                                                    },
                                                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                                    modifier = Modifier.heightIn(min = 48.dp),
                                                ) {
                                                    Text(norvelString(DesignR.string.norvel_chat_save_as_note))
                                                }
                                            }
                                        }
                                    }
                                    if (interrupted) {
                                        Row(
                                            Modifier.padding(start = 32.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            OutlinedButton(
                                                enabled = channel != null && activeState?.enabled == true && !busy,
                                                onClick = {
                                                    submit(
                                                        UUID.fromString(turn.id),
                                                        pendingTurnRawQuestion ?: turn.question,
                                                        pendingReferences,
                                                        pendingTurnImage,
                                                    )
                                                },
                                                shape = ContinuousCapsule,
                                                colors = RianDefaults.outlinedButtonColors(),
                                                modifier = Modifier.heightIn(min = 48.dp),
                                            ) {
                                                Text(norvelString(DesignR.string.norvel_action_retry))
                                            }
                                            TextButton(
                                                enabled = !busy,
                                                onClick = {
                                                    val raw = pendingTurnRawQuestion ?: turn.question
                                                    if (raw != DEFAULT_IMAGE_PROMPT || pendingTurnImage == null) {
                                                        draft = raw
                                                    }
                                                    if (pendingTurnImage != null && pendingImage == null) {
                                                        pendingImage = pendingTurnImage
                                                    }
                                                    pending = null
                                                    pendingReferences = emptyList()
                                                    pendingTurnImage = null
                                                    pendingTurnRawQuestion = null
                                                    issue = ""
                                                },
                                                colors = RianDefaults.textButtonColors(),
                                                modifier = Modifier.heightIn(min = 48.dp),
                                            ) { Text(norvelString(DesignR.string.norvel_chat_restore_to_input)) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Surface(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .rianPaperShadow(width = 24.dp, shape = ContinuousRoundedRectangle(26.dp)),
                        shape = ContinuousRoundedRectangle(26.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = RianDefaults.hairlineBorder(),
                    ) {
                        Column(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (speechState.notice.isNotEmpty() || speechState.active) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        speechState.notice,
                                        color = if (speechState.isError) MaterialTheme.colorScheme.error
                                            else MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (speechState.active) {
                                        TextButton(
                                            onClick = { speaker.stop(readingStoppedNotice) },
                                            colors = RianDefaults.textButtonColors(),
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) { Text(norvelString(DesignR.string.norvel_chat_stop_reading)) }
                                    }
                                }
                            }
                            dictationState?.let { ds ->
                                if (ds.notice.isNotEmpty() || ds.preview.isNotEmpty()) {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        if (ds.notice.isNotEmpty()) {
                                            Text(
                                                ds.notice,
                                                color = if (ds.isError) MaterialTheme.colorScheme.error
                                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                                style = MaterialTheme.typography.bodySmall,
                                            )
                                        }
                                        if (ds.preview.isNotEmpty()) {
                                            Text(
                                                "Listening: ${ds.preview}",
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                style = MaterialTheme.typography.bodySmall,
                                                maxLines = 2,
                                            )
                                        }
                                    }
                                }
                            }
                            if (chatNotice.isNotEmpty()) {
                                FlowRow(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    itemVerticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        chatNotice,
                                        color = RianTheme.colors.success,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    val savedRef = lastSavedNote
                                    if (savedRef != null && channel?.supportsCreateTask == true) {
                                        TextButton(
                                            enabled = !busy && !savingSummary && !compressing && !noteSaving && !taskCreating && dictationState?.active != true,
                                            onClick = {
                                                stopSpeechIfNeeded()
                                                stopDictationIfNeeded()
                                                resetTaskCreateDialogFields()
                                                creatingTaskSource = savedRef
                                                creatingTaskSourcePreview = lastSavedNotePreview
                                                taskInstructionDraft = defaultCompanionTaskInstruction(lastSavedNotePreview)
                                                taskReminderPreset = CompanionReminderPreset.NONE
                                            },
                                            colors = RianDefaults.textButtonColors(),
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) { Text(norvelString(DesignR.string.norvel_chat_turn_into_task)) }
                                    }
                                    val createdId = lastCreatedTaskId
                                    if (createdId != null && onOpenTask != null) {
                                        TextButton(
                                            enabled = !busy && !savingSummary && !compressing && !noteSaving && !taskCreating,
                                            onClick = {
                                                stopSpeechIfNeeded()
                                                stopDictationIfNeeded()
                                                onOpenTask(createdId)
                                            },
                                            colors = RianDefaults.textButtonColors(),
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) { Text(norvelString(DesignR.string.norvel_chat_view_task)) }
                                    }
                                }
                            }
                            if (issue.isNotEmpty()) NorvelStatusBanner(issue, isError = true)
                            if (retryCountdownSeconds > 0) {
                                Text(
                                    norvelString(DesignR.string.norvel_summary_retry_after_fmt, formatRetryWaitSeconds(retryCountdownSeconds)),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (activeState?.enabled == false) {
                                Text(
                                    norvelString(DesignR.string.norvel_chat_cloud_disabled_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            val draftTooLong = companionDraftTooLong(draft)
                            if (draftTooLong) Text(norvelString(DesignR.string.norvel_chat_draft_too_long), color = MaterialTheme.colorScheme.error)
                            val dictating = dictationState?.active == true
                            val allowed = channel != null && activeState?.enabled == true && !busy && !dictating
                            if (selectedReferences.isNotEmpty()) {
                                Surface(
                                    Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                ) {
                                    Column(
                                        Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                if (selectedReferences.size == 1) {
                                                    norvelString(DesignR.string.norvel_chat_refs_attached_one_fmt, selectedReferences.size, companionReferenceBytes(selectedReferences))
                                                } else {
                                                    norvelString(DesignR.string.norvel_chat_refs_attached_other_fmt, selectedReferences.size, companionReferenceBytes(selectedReferences))
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.weight(1f),
                                            )
                                            TextButton(
                                                enabled = !busy && !savingSummary && !compressing && !noteSaving,
                                                onClick = { selectedReferences = emptyList() },
                                                colors = RianDefaults.textButtonColors(),
                                                modifier = Modifier.heightIn(min = 48.dp),
                                            ) { Text(norvelString(DesignR.string.norvel_action_clear)) }
                                        }
                                        for (ref in selectedReferences) {
                                            Row(
                                                Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Text(
                                                    "v${ref.revision} · ${ref.content.trim()}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    maxLines = 2,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                TextButton(
                                                    enabled = !busy && !savingSummary && !compressing && !noteSaving,
                                                    onClick = {
                                                        selectedReferences = selectedReferences.filterNot { it.memoryId == ref.memoryId }
                                                    },
                                                    colors = RianDefaults.textButtonColors(),
                                                    modifier = Modifier.heightIn(min = 48.dp),
                                                ) { Text(norvelString(DesignR.string.norvel_action_remove)) }
                                            }
                                        }
                                    }
                                }
                            }
                            pendingImage?.let { img ->
                                val thumbnail = remember(img) { decodeCompanionImageThumbnail(img) }
                                Surface(
                                    Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        if (thumbnail != null) {
                                            Image(
                                                bitmap = thumbnail,
                                                contentDescription = norvelString(DesignR.string.norvel_chat_image_preview_desc),
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier
                                                    .size(48.dp)
                                                    .clip(RoundedCornerShape(8.dp)),
                                            )
                                        }
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                norvelString(DesignR.string.norvel_chat_attached_image_fmt, formatKiB(img.rawBytes)),
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                            Text(
                                                norvelString(DesignR.string.norvel_chat_attached_image_dims_fmt, img.width, img.height),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        TextButton(
                                            enabled = !busy && !savingSummary && !compressing && !noteSaving,
                                            onClick = { pendingImage = null },
                                            colors = RianDefaults.textButtonColors(),
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) { Text(norvelString(DesignR.string.norvel_action_remove)) }
                                    }
                                }
                            }
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (dictation != null) {
                                    val phase = dictationState?.phase ?: CompanionDictationPhase.IDLE
                                    val listeningNow = phase == CompanionDictationPhase.LISTENING
                                    val micEnabled = listeningNow ||
                                        (allowed && !savingSummary && !compressing && !noteSaving)
                                    val voiceTooLongNotice = norvelString(DesignR.string.norvel_chat_voice_too_long)
                                    val micActionLabel = if (listeningNow) {
                                        norvelString(DesignR.string.norvel_chat_stop_speaking)
                                    } else {
                                        norvelString(DesignR.string.norvel_chat_voice_input)
                                    }
                                    Surface(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(CircleShape)
                                            .clickable(
                                                enabled = micEnabled,
                                                role = Role.Button,
                                                onClickLabel = micActionLabel,
                                            ) {
                                                stopSpeechIfNeeded()
                                                morePanelOpen = false
                                                issue = ""
                                                dictation.toggle { transcript ->
                                                    val (combined, exceeded) = appendCompanionTranscript(draft, transcript)
                                                    if (exceeded) {
                                                        issue = voiceTooLongNotice
                                                    } else {
                                                        draft = combined
                                                    }
                                                }
                                            },
                                        shape = CircleShape,
                                        color = if (listeningNow) {
                                            MaterialTheme.colorScheme.errorContainer
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainer
                                        },
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                painterResource(
                                                    if (listeningNow) DesignR.drawable.ic_rs_close
                                                    else DesignR.drawable.ic_rs_comment,
                                                ),
                                                contentDescription = micActionLabel,
                                                modifier = Modifier.size(20.dp),
                                                tint = when {
                                                    listeningNow -> MaterialTheme.colorScheme.onErrorContainer
                                                    micEnabled -> MaterialTheme.colorScheme.onSurface
                                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                            )
                                        }
                                    }
                                }
                                Box(
                                    Modifier.weight(1f).heightIn(min = 44.dp).padding(horizontal = 8.dp, vertical = 10.dp),
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    if (draft.isEmpty()) {
                                        Text(
                                            if (pendingImage != null) norvelString(DesignR.string.norvel_chat_placeholder_image) else norvelString(DesignR.string.norvel_chat_placeholder_default),
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    BasicTextField(
                                        value = draft,
                                        onValueChange = { draft = it },
                                        enabled = allowed,
                                        maxLines = 4,
                                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                                            color = if (allowed) MaterialTheme.colorScheme.onSurface
                                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                        ),
                                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                when {
                                    busy -> {
                                        OutlinedButton(
                                            enabled = !reconciling,
                                            onClick = ::stopSending,
                                            shape = ContinuousCapsule,
                                            colors = RianDefaults.outlinedButtonColors(),
                                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) { Text(norvelString(DesignR.string.norvel_chat_stop)) }
                                    }
                                    draft.isNotBlank() || pendingImage != null -> {
                                        Button(
                                            enabled = allowed &&
                                                (draft.isBlank() || validCompanionDraft(draft)) &&
                                                validCompanionReferences(selectedReferences) &&
                                                !loadingImage,
                                            shape = ContinuousCapsule,
                                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                                            modifier = Modifier.heightIn(min = 48.dp),
                                            onClick = {
                                                val text = draft.trim().ifEmpty { DEFAULT_IMAGE_PROMPT }
                                                val imageToSend = pendingImage
                                                draft = ""
                                                pendingImage = null
                                                morePanelOpen = false
                                                submit(UUID.randomUUID(), text, image = imageToSend)
                                            },
                                        ) { Text(norvelString(DesignR.string.norvel_chat_send)) }
                                    }
                                    else -> {
                                        val moreActionLabel = if (morePanelOpen) {
                                            norvelString(DesignR.string.norvel_chat_close_more)
                                        } else {
                                            norvelString(DesignR.string.norvel_chat_more_options)
                                        }
                                        Surface(
                                            modifier = Modifier
                                                .size(48.dp)
                                                .clip(CircleShape)
                                                .clickable(
                                                    role = Role.Button,
                                                    onClickLabel = moreActionLabel,
                                                ) { morePanelOpen = !morePanelOpen },
                                            shape = CircleShape,
                                            color = if (morePanelOpen) {
                                                MaterialTheme.colorScheme.secondaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.surfaceContainer
                                            },
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    painterResource(
                                                        if (morePanelOpen) DesignR.drawable.ic_rs_close
                                                        else DesignR.drawable.ic_rs_add,
                                                    ),
                                                    contentDescription = moreActionLabel,
                                                    modifier = Modifier.size(20.dp),
                                                    tint = if (morePanelOpen) {
                                                        MaterialTheme.colorScheme.onSecondaryContainer
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurface
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            if (morePanelOpen) {
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                )
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    WeChatMoreTile(
                                        label = if (loadingImage) norvelString(DesignR.string.norvel_chat_loading) else norvelString(DesignR.string.norvel_chat_attach_image),
                                        icon = DesignR.drawable.ic_rs_camera,
                                        enabled = channel?.supportsImageInput == true &&
                                            activeState?.supportsImages == true &&
                                            allowed && !savingSummary && !compressing && !noteSaving &&
                                            !dictating && !loadingImage,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            stopSpeechIfNeeded()
                                            stopDictationIfNeeded()
                                            morePanelOpen = false
                                            imagePicker.launch(
                                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                            )
                                        },
                                    )
                                    WeChatMoreTile(
                                        label = if (selectedReferences.isEmpty()) {
                                            norvelString(DesignR.string.norvel_chat_cite_notes)
                                        } else {
                                            norvelString(DesignR.string.norvel_chat_cited_count_fmt, selectedReferences.size)
                                        },
                                        icon = DesignR.drawable.ic_rs_file,
                                        enabled = channel?.supportsReferenceNotes == true &&
                                            activeState?.supportsReferences == true &&
                                            !busy && !savingSummary && !compressing && !noteSaving && !dictating,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            stopSpeechIfNeeded()
                                            stopDictationIfNeeded()
                                            morePanelOpen = false
                                            referencePickerOpen = true
                                        },
                                    )
                                    WeChatMoreTile(
                                        label = norvelString(DesignR.string.norvel_chat_shared_memory),
                                        icon = DesignR.drawable.ic_rs_history,
                                        enabled = activeState != null && !busy && !dictating,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            stopSpeechIfNeeded()
                                            stopDictationIfNeeded()
                                            morePanelOpen = false
                                            editingSummary = false
                                            summaryIssue = ""
                                            summaryNotice = ""
                                            confirmingCompress = false
                                            viewingSummary = true
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
                if (referencePickerOpen && channel != null) {
                    CompanionReferencePickerDialog(
                        channel = checkNotNull(channel),
                        initialSelection = selectedReferences,
                        onHostUnavailable = { message -> lost(message) },
                        onConfirm = { picked ->
                            selectedReferences = picked
                            referencePickerOpen = false
                            issue = ""
                        },
                        onDismiss = { referencePickerOpen = false },
                    )
                }
                savingTurn?.let { turn ->
                    CompanionSaveNoteDialog(
                        turn = turn,
                        sourceIsAnswer = noteSourceIsAnswer,
                        draft = noteDraft,
                        saving = noteSaving,
                        lockedForRetry = noteSubmittedText != null,
                        hasPrepared = notePreparedId != null,
                        issue = noteIssue,
                        onSelectSource = { useAnswer ->
                            noteSourceIsAnswer = useAnswer
                            noteDraft = if (useAnswer) turn.answer else turn.question
                            noteIssue = ""
                        },
                        onDraftChange = { noteDraft = it },
                        onConfirm = ::saveNote,
                        onDismiss = ::clearNoteUi,
                    )
                }
                creatingTaskSource?.let { source ->
                    CompanionCreateTaskDialog(
                        source = source,
                        sourcePreview = creatingTaskSourcePreview,
                        instructionDraft = taskInstructionDraft,
                        reminderPreset = taskReminderPreset,
                        creating = taskCreating,
                        lockedForRetry = taskSubmittedInstruction != null || createdTaskPendingReminder != null,
                        createdTask = createdTaskPendingReminder,
                        pendingDueAt = reminderPendingDueAt,
                        issue = taskIssue,
                        onInstructionChange = { taskInstructionDraft = it },
                        onSelectPreset = { preset ->
                            taskReminderPreset = preset
                            reminderPendingToken = null
                            reminderPendingDueAt = null
                            taskIssue = ""
                        },
                        onConfirm = ::submitCreateTask,
                        onDismiss = {
                            val partial = createdTaskPendingReminder
                            clearTaskCreateUi()
                            if (partial != null) {
                                lastSavedNote = null
                                lastSavedNotePreview = ""
                                lastCreatedTaskId = partial.taskId
                                chatNotice = "Created task (ID ${partial.taskId.take(8)}). Reminder not set yet — you can add one in task details."
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun CompanionCreateTaskDialog(
    source: CompanionNoteRef,
    sourcePreview: String,
    instructionDraft: String,
    reminderPreset: CompanionReminderPreset,
    creating: Boolean,
    lockedForRetry: Boolean,
    createdTask: CreatedCompanionTask?,
    pendingDueAt: Long?,
    issue: String,
    onInstructionChange: (String) -> Unit,
    onSelectPreset: (CompanionReminderPreset) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val instructionTooLong = companionTaskInstructionTooLong(instructionDraft)
    val editableInstruction = !creating && !lockedForRetry
    val editablePreset = !creating && reminderPendingCanEdit(pendingDueAt)
    val canConfirm = !creating && (createdTask != null || validCompanionTaskInstruction(instructionDraft))
    val previewDueAt = remember(reminderPreset, pendingDueAt) {
        pendingDueAt ?: reminderPreset.minutesFromNow?.let { System.currentTimeMillis() + it * 60_000L }
    }
    AlertDialog(
        onDismissRequest = { if (!creating) onDismiss() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("Turn into Task?") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "Linked encrypted note (ID ${source.memoryId.take(8)} · v${source.revision})",
                    style = RianType.mono,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (sourcePreview.isNotBlank()) {
                    Text(
                        sourcePreview,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                    )
                }
                Text(
                    "Creates a draft task and optional local review reminder only. Does not call cloud models or send email/calendar events.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = instructionDraft,
                    onValueChange = onInstructionChange,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = editableInstruction,
                    isError = instructionTooLong,
                    label = { Text("Instructions") },
                    minLines = 2,
                    maxLines = 6,
                    colors = RianDefaults.textFieldColors(),
                )
                if (instructionTooLong) {
                    Text("Instructions cannot exceed 4,096 bytes.", color = MaterialTheme.colorScheme.error)
                }
                Text("Review reminder (optional)", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CompanionReminderPreset.entries.forEach { preset ->
                        FilterChip(
                            selected = reminderPreset == preset,
                            enabled = editablePreset && (createdTask == null || preset != CompanionReminderPreset.NONE),
                            onClick = { onSelectPreset(preset) },
                            label = { Text(preset.label) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
                previewDueAt?.let { dueAt ->
                    Text(
                        "Scheduled review: ${formatCompanionReminderAt(dueAt)}",
                        style = RianType.mono,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (issue.isNotEmpty()) Text(issue, color = MaterialTheme.colorScheme.error)
                if (creating) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = RianDefaults.progress,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = canConfirm,
                onClick = onConfirm,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    when {
                        createdTask != null -> "Retry Reminder"
                        lockedForRetry -> "Retry Task Creation"
                        else -> "Create Task"
                    },
                )
            }
        },
        dismissButton = {
            TextButton(
                enabled = !creating,
                onClick = onDismiss,
                colors = RianDefaults.textButtonColors(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(if (createdTask != null) "Skip Reminder" else "Cancel") }
        },
    )
}

private fun reminderPendingCanEdit(pendingDueAt: Long?): Boolean = pendingDueAt == null

@Composable
private fun WeChatMoreTile(
    label: String,
    icon: Int,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Column(
        modifier = modifier
            .clip(ContinuousRoundedRectangle(18.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Surface(
            modifier = Modifier.size(56.dp),
            shape = ContinuousRoundedRectangle(18.dp),
            color = if (enabled) MaterialTheme.colorScheme.surfaceContainer
                else MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painterResource(icon),
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = if (enabled) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = if (enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CompanionSaveNoteDialog(
    turn: Exchange,
    sourceIsAnswer: Boolean,
    draft: String,
    saving: Boolean,
    lockedForRetry: Boolean,
    hasPrepared: Boolean,
    issue: String,
    onSelectSource: (Boolean) -> Unit,
    onDraftChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val noteTooLong = companionNoteTooLong(draft)
    val editable = !saving && !lockedForRetry
    val canConfirm = !saving && (lockedForRetry || validCompanionNote(draft))
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("Save as Encrypted Note?") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !sourceIsAnswer,
                        enabled = editable,
                        onClick = { onSelectSource(false) },
                        label = { Text("My message") },
                    )
                    if (turn.answer.isNotBlank()) {
                        FilterChip(
                            selected = sourceIsAnswer,
                            enabled = editable,
                            onClick = { onSelectSource(true) },
                            label = { Text("Norvel's reply") },
                        )
                    }
                }
                Text(
                    "Saves to your host's encrypted memory store for future task citations. Models never write to memory automatically.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = draft,
                    onValueChange = onDraftChange,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = editable,
                    isError = noteTooLong,
                    label = { Text("Note content") },
                    minLines = 3,
                    maxLines = 8,
                    colors = RianDefaults.textFieldColors(),
                )
                if (noteTooLong) Text("Note cannot exceed 4,096 bytes.", color = MaterialTheme.colorScheme.error)
                if (issue.isNotEmpty()) Text(issue, color = MaterialTheme.colorScheme.error)
                if (saving) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = RianDefaults.progress,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = canConfirm,
                onClick = onConfirm,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(if (hasPrepared) "Retry Save" else "Save") }
        },
        dismissButton = {
            TextButton(
                enabled = !saving,
                onClick = onDismiss,
                colors = RianDefaults.textButtonColors(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Cancel") }
        },
    )
}

@Composable
private fun CompanionReferencePickerDialog(
    channel: DialogueChannel,
    initialSelection: List<CompanionReferenceDetail>,
    onHostUnavailable: (String) -> Unit,
    onConfirm: (List<CompanionReferenceDetail>) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var searchNonce by remember { mutableIntStateOf(0) }
    var searching by remember { mutableStateOf(false) }
    var readingId by remember { mutableStateOf<String?>(null) }
    var candidates by remember { mutableStateOf<List<CompanionReferenceCandidate>>(emptyList()) }
    var picked by remember { mutableStateOf(initialSelection) }
    var pickerIssue by remember { mutableStateOf("") }

    LaunchedEffect(searchNonce) {
        searching = true
        pickerIssue = ""
        try {
            candidates = channel.searchReferences(query.trim())
        } catch (e: CancellationException) {
            throw e
        } catch (failure: Exception) {
            val code = (failure as? DialogueFailure)?.code
            if (isHostUnavailableCode(code)) {
                onHostUnavailable(companionFailureMessage(code, CompanionAction.READ))
                return@LaunchedEffect
            }
            pickerIssue = companionFailureMessage(code, CompanionAction.READ)
        } finally {
            searching = false
        }
    }

    fun toggleCandidate(candidate: CompanionReferenceCandidate) {
        if (searching || readingId != null) return
        val existing = picked.any { it.memoryId == candidate.memoryId }
        if (existing) {
            picked = picked.filterNot { it.memoryId == candidate.memoryId }
            pickerIssue = ""
            return
        }
        if (picked.size >= MAX_COMPANION_REFERENCES) {
            pickerIssue = "You can attach up to $MAX_COMPANION_REFERENCES encrypted notes per turn."
            return
        }
        readingId = candidate.memoryId
        pickerIssue = ""
        scope.launch {
            try {
                val detail = channel.readReference(candidate.memoryId)
                picked = picked.filterNot { it.memoryId == detail.memoryId } + detail
            } catch (e: CancellationException) {
                throw e
            } catch (failure: Exception) {
                val code = (failure as? DialogueFailure)?.code
                if (isHostUnavailableCode(code)) {
                    onHostUnavailable(companionFailureMessage(code, CompanionAction.READ))
                    return@launch
                }
                pickerIssue = companionFailureMessage(code, CompanionAction.READ)
            } finally {
                if (readingId == candidate.memoryId) readingId = null
            }
        }
    }

    val pickedBytes = companionReferenceBytes(picked)
    val overLimit = picked.size > MAX_COMPANION_REFERENCES || pickedBytes > MAX_COMPANION_REFERENCE_BYTES
    val validPicked = !overLimit && validCompanionReferences(picked)

    AlertDialog(
        onDismissRequest = { if (!searching && readingId == null) onDismiss() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(norvelString(DesignR.string.norvel_chat_cite_dialog_title)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    norvelString(DesignR.string.norvel_chat_cite_dialog_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.weight(1f),
                        enabled = !searching && readingId == null,
                        label = { Text(norvelString(DesignR.string.norvel_chat_search_notes_label)) },
                        singleLine = true,
                        colors = RianDefaults.textFieldColors(),
                    )
                    OutlinedButton(
                        enabled = !searching && readingId == null,
                        onClick = { searchNonce++ },
                        colors = RianDefaults.outlinedButtonColors(),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Search") }
                }
                if (searching || readingId != null) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = RianDefaults.progress,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                }
                if (pickerIssue.isNotEmpty()) {
                    Text(pickerIssue, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (!searching && candidates.isEmpty() && pickerIssue.isEmpty()) {
                    Text("No matching encrypted notes found.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    for (candidate in candidates) {
                        val checked = picked.any { it.memoryId == candidate.memoryId }
                        Surface(
                            Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                        ) {
                            Row(
                                Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Checkbox(
                                    checked = checked,
                                    enabled = !searching && (readingId == null || readingId == candidate.memoryId),
                                    onCheckedChange = { toggleCandidate(candidate) },
                                )
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        buildString {
                                            append("v${candidate.revision}")
                                            if (candidate.related) append(" · Related")
                                        },
                                        style = RianType.mono,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        candidate.excerpt,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 2,
                                    )
                                }
                            }
                        }
                    }
                }
                Text(
                    "Selected ${picked.size} / $MAX_COMPANION_REFERENCES · $pickedBytes / 6,144 bytes",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (overLimit) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (pickedBytes > MAX_COMPANION_REFERENCE_BYTES) {
                    Text(
                        "Selected notes exceed the 6,144-byte limit. Uncheck some notes.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                for (detail in picked) {
                    Text(
                        "Preview (v${detail.revision}): ${detail.content}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !searching && readingId == null && validPicked,
                onClick = { onConfirm(picked) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Attach Selected") }
        },
        dismissButton = {
            TextButton(
                enabled = !searching && readingId == null,
                onClick = onDismiss,
                colors = RianDefaults.textButtonColors(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Cancel") }
        },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CompanionSummaryPanel(
    modifier: Modifier,
    summary: String,
    recentCount: Int,
    recentBytes: Int,
    enabled: Boolean,
    providerLabel: String?,
    compressUsage: DialogueUsage?,
    editing: Boolean,
    draft: String,
    busy: Boolean,
    saving: Boolean,
    compressing: Boolean,
    confirmingCompress: Boolean,
    notice: String,
    issue: String,
    retryCountdownSeconds: Int,
    onDraftChange: (String) -> Unit,
    onStartEdit: () -> Unit,
    onCancelEdit: () -> Unit,
    onSave: () -> Unit,
    onRequestCompress: () -> Unit,
    onDismissCompress: () -> Unit,
    onConfirmCompress: () -> Unit,
    onClose: () -> Unit,
) {
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!editing) {
            NorvelCard(shape = ContinuousRoundedRectangle(20.dp)) {
                Row(
                    Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    NorvelBrandMark(size = 44.dp, shape = ContinuousRoundedRectangle(12.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Shared Memory Summary", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Stores Norvel's continuous persona and shared history (About You, Rapport, Shared Episodes & Emotions, Current Commitments). Preserved across cloud model switches; view, edit, or compress anytime.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            NorvelCard(shape = ContinuousRoundedRectangle(20.dp)) {
                Column(
                    Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "Short-term window: $recentCount / $COMPANION_AUTO_COMPRESS_TURNS turns · ${formatKiB(recentBytes)} / 12 KiB (auto-archives on next turn at limit)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    RianSegmentMeter(
                        lit = recentCount.coerceIn(0, COMPANION_AUTO_COMPRESS_TURNS),
                        cells = COMPANION_AUTO_COMPRESS_TURNS,
                        label = "Short-term window $recentCount / $COMPANION_AUTO_COMPRESS_TURNS turns",
                    )
                    val summaryByteCount = companionSummaryBytes(summary)
                    Text(
                        "Long-term profile: $summaryByteCount / 4,096 bytes",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    RianSegmentMeter(
                        fraction = (summaryByteCount.toFloat() / MAX_COMPANION_SUMMARY_BYTES).coerceIn(0f, 1f),
                        cells = 12,
                        label = "Long-term profile $summaryByteCount / 4,096 bytes",
                    )
                    RianRuler(top = 4f, step = 1f, start = "0 KiB", end = "4 KiB", major = 4)
                }
            }
        } else {
            Text("Shared Memory Summary", style = MaterialTheme.typography.titleMedium)
        }
        if (notice.isNotEmpty()) Text(notice, color = RianTheme.colors.success)
        if (issue.isNotEmpty()) Text(issue, color = MaterialTheme.colorScheme.error)
        if (retryCountdownSeconds > 0) {
            Text(
                "Try again in ${formatRetryWaitSeconds(retryCountdownSeconds)} (billable requests will not auto-retry).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!editing) {
            val profile = remember(summary) { parseCompanionProfile(summary) }
            if (summary.isBlank()) {
                NorvelEmptyStateCard(
                    title = "No compressed Shared Memory summary yet.",
                    description = "Tap \"Edit Summary\" to fill in About You and Rapport directly, or compress after chatting.",
                    icon = DesignR.drawable.ic_rs_history,
                )
            } else if (profile.structured) {
                val cards = buildList {
                    add(Triple("About You", DesignR.drawable.ic_rs_person, profile.aboutYou))
                    add(Triple("Rapport", DesignR.drawable.ic_rs_comment, profile.rapport))
                    add(Triple("Shared Episodes & Emotions", DesignR.drawable.ic_rs_history, profile.experiences))
                    add(Triple("Current Commitments", DesignR.drawable.ic_rs_bell, profile.commitments))
                    if (profile.extra.isNotBlank()) add(Triple("Additional Notes", DesignR.drawable.ic_rs_file, profile.extra))
                }
                for ((title, iconRes, body) in cards) {
                    NorvelCard(shape = ContinuousRoundedRectangle(20.dp)) {
                        Column(
                            Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Surface(
                                    Modifier.size(28.dp),
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            painterResource(iconRes),
                                            contentDescription = null,
                                            modifier = Modifier.size(14.dp),
                                            tint = RianTheme.colors.signal,
                                        )
                                    }
                                }
                                Text(title, style = MaterialTheme.typography.titleSmall)
                            }
                            if (body.isBlank()) {
                                Text("None yet", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else {
                                NorvelMarkdown(body, Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            } else {
                NorvelCard(shape = ContinuousRoundedRectangle(20.dp)) {
                    NorvelMarkdown(summary, Modifier.padding(18.dp))
                }
            }
            if (compressing) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = RianDefaults.progress,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
                Text(
                    "Compressing $recentCount recent turn${if (recentCount == 1) "" else "s"} into Shared Memory…",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    when {
                        recentCount == 0 -> "No recent chat turns to compress."
                        !enabled -> "Enable cloud chat on the host account page to compress $recentCount recent turn${if (recentCount == 1) "" else "s"} into Shared Memory."
                        else -> "$recentCount recent turn${if (recentCount == 1) "" else "s"} ready to merge into Shared Memory (uses cloud inference)."
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (enabled && !providerLabel.isNullOrBlank()) {
                Text(
                    "Active cloud model: $providerLabel",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            compressUsage?.takeIf { !compressing && issue.isEmpty() }?.let { usage ->
                Text(
                    usage.displayText(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        enabled = !busy && !saving && !compressing,
                        onClick = onStartEdit,
                        colors = RianDefaults.outlinedButtonColors(),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Edit Summary") }
                    OutlinedButton(
                        enabled = enabled && recentCount > 0 && !busy && !saving && !compressing,
                        onClick = onRequestCompress,
                        colors = RianDefaults.outlinedButtonColors(),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Compress Recent Chat") }
                }
                TextButton(
                    enabled = !saving && !compressing,
                    onClick = onClose,
                    colors = RianDefaults.textButtonColors(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Back to Chat") }
            }
            if (confirmingCompress) {
                AlertDialog(
                    onDismissRequest = onDismissCompress,
                    properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
                    title = { Text("Compress recent chat into Shared Memory?") },
                    text = {
                        Text("The host will send the current summary and $recentCount recent turn${if (recentCount == 1) "" else "s"} to ${providerLabel ?: "the active cloud model"} to merge into a new summary and clear those recent messages. Standard model usage applies.")
                    },
                    confirmButton = {
                        Button(
                            enabled = !compressing,
                            onClick = onConfirmCompress,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("Compress") }
                    },
                    dismissButton = {
                        TextButton(
                            enabled = !compressing,
                            onClick = onDismissCompress,
                            colors = RianDefaults.textButtonColors(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("Cancel") }
                    },
                )
            }
        } else {
            val summaryBytes = companionSummaryBytes(draft)
            val summaryTooLong = companionSummaryTooLong(draft)
            var rawEditMode by remember(editing) {
                mutableStateOf(editing && draft.isNotBlank() && !parseCompanionProfile(draft).structured)
            }
            var profileDraft by remember(editing, rawEditMode) {
                mutableStateOf(parseCompanionProfile(draft))
            }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                val modes = listOf("Sections", "Raw Markdown")
                modes.forEachIndexed { index, label ->
                    val selected = if (index == 0) !rawEditMode else rawEditMode
                    SegmentedButton(
                        selected = selected,
                        enabled = !saving,
                        onClick = { rawEditMode = index == 1 },
                        shape = SegmentedButtonDefaults.itemShape(index, modes.size),
                    ) { Text(label) }
                }
            }
            if (!rawEditMode) {
                val fields = listOf(
                    Triple("About You", "Name, long-term preferences, schedule, and background", profileDraft.aboutYou to { value: String ->
                        profileDraft.copy(aboutYou = value, structured = true)
                    }),
                    Triple("Rapport", "How you address each other, communication style, and boundaries", profileDraft.rapport to { value: String ->
                        profileDraft.copy(rapport = value, structured = true)
                    }),
                    Triple("Shared Episodes & Emotions", "Key shared moments, emotional context, and details", profileDraft.experiences to { value: String ->
                        profileDraft.copy(experiences = value, structured = true)
                    }),
                    Triple("Current Commitments", "Active plans, specific dates, and open follow-ups", profileDraft.commitments to { value: String ->
                        profileDraft.copy(commitments = value, structured = true)
                    }),
                )
                for ((label, hint, valueAndUpdate) in fields) {
                    val (fieldValue, updater) = valueAndUpdate
                    OutlinedTextField(
                        value = fieldValue,
                        onValueChange = { updatedValue ->
                            val next = updater(updatedValue)
                            profileDraft = next
                            onDraftChange(next.toMarkdown())
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !saving,
                        isError = summaryTooLong,
                        label = { Text(label) },
                        placeholder = { Text(hint) },
                        minLines = 2,
                        maxLines = 5,
                        colors = RianDefaults.textFieldColors(),
                    )
                }
                if (profileDraft.extra.isNotBlank()) {
                    OutlinedTextField(
                        value = profileDraft.extra,
                        onValueChange = { updatedValue ->
                            val next = profileDraft.copy(extra = updatedValue, structured = true)
                            profileDraft = next
                            onDraftChange(next.toMarkdown())
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !saving,
                        isError = summaryTooLong,
                        label = { Text("Additional Notes") },
                        minLines = 2,
                        maxLines = 5,
                        colors = RianDefaults.textFieldColors(),
                    )
                }
            } else {
                OutlinedTextField(
                    value = draft,
                    onValueChange = onDraftChange,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !saving,
                    isError = summaryTooLong,
                    label = { Text("Shared Memory Summary") },
                    minLines = 4,
                    maxLines = 10,
                    colors = RianDefaults.textFieldColors(),
                )
            }
            Text(
                "Size: $summaryBytes / 4,096 bytes",
                style = MaterialTheme.typography.labelSmall,
                color = if (summaryTooLong) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (summaryTooLong) Text("Summary cannot exceed 4,096 bytes.", color = MaterialTheme.colorScheme.error)
            if (saving) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = RianDefaults.progress,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !saving && validCompanionSummary(draft),
                    onClick = onSave,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Save Summary") }
                TextButton(
                    enabled = !saving,
                    onClick = onCancelEdit,
                    colors = RianDefaults.textButtonColors(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Cancel") }
            }
        }
    }
}
