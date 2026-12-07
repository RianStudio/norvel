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
    return "已切换至 $next，继续同一段对话并继承全部记忆。"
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
    seconds < 60 -> "$seconds 秒"
    seconds % 60 == 0 -> "${seconds / 60} 分钟"
    else -> "${seconds / 60} 分 ${seconds % 60} 秒"
}

internal fun companionFailureMessage(
    code: String?,
    action: CompanionAction,
    retryAfterSeconds: Int? = null,
): String {
    val waitHint = retryAfterSeconds?.takeIf { it > 0 }?.let { "建议约 ${formatRetryWaitSeconds(it)}后再试。" }
    return when (code) {
        "DEVICE_LOCKED" -> "宿主已锁屏。请先解锁宿主，再点刷新。"
        "KEY_UNAVAILABLE", "STORAGE_UNAVAILABLE" -> "宿主暂时无法打开加密存储，请回到宿主检查后刷新。"
        "UNAUTHENTICATED", "SESSION_EXPIRED", "REVOKED", "FORBIDDEN" -> "当前账号或记忆授权已失效，请重新连接后重试。"
        "FOLLOWUP_DISABLED" -> "宿主未启用云端对话，请在宿主账号页启用后再试。"
        "CONVERSATION_BUSY" -> "宿主正在处理这段对话，请稍后再试。"
        "NOTHING_TO_COMPRESS" -> "当前没有待压缩的近期对话。"
        "SUMMARY_TOO_LONG" -> "压缩后的概述超过 4,096 字节上限，请先精简或编辑现有概述后再试。"
        "MODEL_AUTHENTICATION" -> "宿主的云端模型 API Key 无效，请在宿主重新启用并输入有效密钥。"
        "MODEL_BALANCE" -> "宿主的云端模型账户余额不足，请检查后再试。"
        "MODEL_RATE_LIMIT" -> waitHint?.let { "云端模型请求过于频繁，$it" } ?: "云端模型请求过于频繁，请稍后再试。"
        "MODEL_PROVIDER_INTERRUPTED" -> waitHint?.let { "云端模型服务中断了本次生成，$it" } ?: "云端模型服务中断了本次生成，请稍后重试。"
        "MODEL_INSUFFICIENT_RESOURCES" -> waitHint?.let { "云端模型当前推理资源不足，$it" } ?: "云端模型当前推理资源不足，请稍后再试。"
        "MODEL_TIMEOUT" -> "等待云端模型回复超时，可重试或稍后再试。"
        "MODEL_INCOMPLETE" -> "云端模型未返回完整结果，请稍后重试。"
        "MODEL_FILTERED" -> "本次内容未通过模型安全过滤，请调整表达后再试。"
        "MODEL_IMAGE_UNSUPPORTED" -> "当前云端模型暂不支持图片，请在宿主切换至 Google AI Studio (Gemini) 后再发送图片。"
        "MODEL_NETWORK" -> "宿主连接云端模型网络异常，请检查宿主网络后重试。"
        "MODEL_PROVIDER", "MODEL_INVALID_RESPONSE" -> waitHint?.let { "云端模型暂时未能完成响应，$it" }
            ?: "云端模型暂时未能完成响应，请稍后重试。"
    "UNKNOWN_OPERATION" -> "当前宿主版本不支持这项操作，请升级宿主后再试。"
    "REFERENCE_STALE" -> "所选加密笔记已被修改或删除，本次未发送。请重新打开「引用笔记」核对或清空后再试。"
    "REFERENCE_TOO_LARGE" -> "本轮勾选的加密笔记合计超过 6,144 字节上限，请减少选择后再试。"
    "IMAGE_TOO_LARGE" -> "所选图片压缩后仍超出传输上限，请换一张图片重试。"
    "REQUEST_EXPIRED" -> "保存凭据已过期，请重新确认后再保存。"
    "RECEIPT_LIMIT" -> "宿主待核对回执过多，请稍后再试。"
    "NOT_FOUND" -> when (action) {
        CompanionAction.CREATE_TASK -> "来源笔记不存在或已删除，无法创建整理任务。"
        CompanionAction.SET_REMINDER -> "整理任务已变化或不存在，请到任务页核对。"
        else -> "目标记录不存在，请刷新后核对。"
    }
    "CONFLICT" -> when (action) {
        CompanionAction.UPDATE_SUMMARY -> "宿主上的概述或对话版本已更新，请核对最新内容后重试。"
        CompanionAction.COMPRESS -> "宿主上的对话已变化，已同步最新状态，请核对后再试。"
        CompanionAction.SAVE_MEMORY -> "该保存请求的内容已变化，请取消后重新打开再保存。"
        CompanionAction.CREATE_TASK -> "来源笔记已变更或该任务请求冲突，请取消后重新核对再试。"
        CompanionAction.SET_REMINDER -> "复查时间已过期或任务版本已变化，请调整时间或到任务页重设。"
        CompanionAction.SEND, CompanionAction.READ -> "对话状态已更新，请核对后重试。"
    }
    "INVALID_REQUEST" -> when (action) {
        CompanionAction.UPDATE_SUMMARY -> "概述内容无效或超过 4,096 字节，请修改后再保存。"
        CompanionAction.SEND -> "发送内容无效或超出长度限制，请修改后再试。"
        CompanionAction.SAVE_MEMORY -> "笔记内容无效或超过 4,096 字节，请修改后再保存。"
        CompanionAction.CREATE_TASK -> "整理要求无效或超过 4,096 字节，请修改后再试。"
        CompanionAction.SET_REMINDER -> "复查时间无效，请重新选择后再试。"
        CompanionAction.COMPRESS, CompanionAction.READ -> "请求无效，请刷新后核对当前对话。"
    }
    else -> when (action) {
        CompanionAction.SEND -> "本轮未收到完整回答。已重新核对宿主会话。"
        CompanionAction.UPDATE_SUMMARY -> "概述未保存，已同步宿主最新状态。请核对后重试。"
        CompanionAction.COMPRESS -> "未收到压缩结果，已同步宿主最新状态。请核对后决定是否重试。"
        CompanionAction.SAVE_MEMORY -> "保存未收到明确回执，请点重试保存以核对，避免重复写入。"
        CompanionAction.CREATE_TASK -> "创建任务未收到明确回执，请点重试创建任务以按原编号核对，避免重复创建。"
        CompanionAction.SET_REMINDER -> "复查提醒未收到明确回执，整理任务已保留，可点重试设置提醒或稍后在任务详情设置。"
        CompanionAction.READ -> "无法读取这段对话。请确认宿主在线、已解锁，再点刷新。"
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
    Button(onClick = { open = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text("和 Norvel 聊天") }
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
        issue = reason ?: if (interrupted) "回答中断。重新连接后点刷新，核对宿主是否已保存完整回答。"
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
                    issue = "已停止接收。已送出的内容可能仍由云端处理，可重试本轮或放回输入框。"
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
                summaryNotice = "概述已保存。"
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
                summaryNotice = "近期对话已压缩到共同经历。"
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
                        summaryNotice = "宿主已完成压缩并同步最新概述。"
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
                chatNotice = "已存为加密笔记（编号 ${saved.memoryId.take(8)}）。"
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
                    "已创建整理任务（编号 ${created.taskId.take(8)}），复查时间 ${formatCompanionReminderAt(scheduledDueAt)}。"
                } else {
                    "已创建整理任务（编号 ${created.taskId.take(8)}）。"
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
                    taskIssue = "整理任务已创建（编号 ${currentCreated.taskId.take(8)}），" +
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
    SideEffect { dialogViewRef.set(hostView) }
    DisposableEffect(hostView) { onDispose { dialogViewRef.compareAndSet(hostView, null) } }
    LaunchedEffect(windowFocused) {
        if (!windowFocused) {
            if (speaker.state.active) speaker.stop("已停止朗读。")
            if (dictation?.state?.active == true) dictation.stop("语音输入已停止。")
        }
    }
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val hazeState = rememberHazeState()
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        topBar = {
            NorvelTopBar(
                title = if (viewingSummary) "共同经历" else "Norvel",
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
                                contentDescription = "共同经历",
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
                            contentDescription = "刷新",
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
                        ) { Text("返回") }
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
                                "有 ${activeState.dueReviewCount} 项复查提醒已到期",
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
                            ) { Text("查看复查清单") }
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
                                    "你好，我是 Norvel",
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    textAlign = TextAlign.Center,
                                )
                                Text(
                                    if (activeState.summary.isNotBlank()) {
                                        "较早的对话已压缩保存在「共同经历」中。直接发消息，Norvel 会接着聊。"
                                    } else {
                                        "还没有近期对话。直接发消息，Norvel 会在这台宿主上接着聊。"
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
                                        formatExchangeTime(turn.at)?.let { formattedTime ->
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
                                                    "Norvel",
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
                                                    if (busy) "正在回答…" else "回答中断",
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
                                                        if (readingThis) speaker.stop("已停止朗读。")
                                                        else speaker.speak(turn.id, turn.answer)
                                                    },
                                                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                                    modifier = Modifier.heightIn(min = 48.dp),
                                                ) {
                                                    Text(if (readingThis) "停止朗读" else "朗读")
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
                                                    Text("存为笔记")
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
                                                Text("重试本轮")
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
                                            ) { Text("放回输入框") }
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
                                            onClick = { speaker.stop("已停止朗读。") },
                                            colors = RianDefaults.textButtonColors(),
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) { Text("停止播报") }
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
                                                "正在识别：${ds.preview}",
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
                                        ) { Text("转为整理任务") }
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
                                        ) { Text("查看任务详情") }
                                    }
                                }
                            }
                            if (issue.isNotEmpty()) NorvelStatusBanner(issue, isError = true)
                            if (retryCountdownSeconds > 0) {
                                Text(
                                    "建议等待 ${formatRetryWaitSeconds(retryCountdownSeconds)}后再重试（不会自动重发计费请求）。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (activeState?.enabled == false) {
                                Text(
                                    "在宿主账号页启用云端对话后即可发送。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            val draftTooLong = companionDraftTooLong(draft)
                            if (draftTooLong) Text("单条消息不能超过 2,048 字节。", color = MaterialTheme.colorScheme.error)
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
                                                "本轮附带 ${selectedReferences.size} 条加密笔记（${companionReferenceBytes(selectedReferences)} / 6,144 字节，仅本轮有效）",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.weight(1f),
                                            )
                                            TextButton(
                                                enabled = !busy && !savingSummary && !compressing && !noteSaving,
                                                onClick = { selectedReferences = emptyList() },
                                                colors = RianDefaults.textButtonColors(),
                                                modifier = Modifier.heightIn(min = 48.dp),
                                            ) { Text("清空引用") }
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
                                                ) { Text("移除") }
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
                                                contentDescription = "已选图片预览",
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier
                                                    .size(48.dp)
                                                    .clip(RoundedCornerShape(8.dp)),
                                            )
                                        }
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                "已选图片 · ${formatKiB(img.rawBytes)}",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                            Text(
                                                "仅本轮发送（${img.width}×${img.height}），可附带文字一起发送",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        TextButton(
                                            enabled = !busy && !savingSummary && !compressing && !noteSaving,
                                            onClick = { pendingImage = null },
                                            colors = RianDefaults.textButtonColors(),
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) { Text("移除") }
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
                                    Surface(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(CircleShape)
                                            .clickable(
                                                enabled = micEnabled,
                                                role = Role.Button,
                                                onClickLabel = if (listeningNow) "结束说话" else "语音输入",
                                            ) {
                                                stopSpeechIfNeeded()
                                                morePanelOpen = false
                                                issue = ""
                                                dictation.toggle { transcript ->
                                                    val (combined, exceeded) = appendCompanionTranscript(draft, transcript)
                                                    if (exceeded) {
                                                        issue = "语音内容追加后超过 2,048 字节上限，请精简后再试。"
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
                                                contentDescription = if (listeningNow) "结束说话" else "语音输入",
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
                                            if (pendingImage != null) "说点什么，或直接发送图片…" else "给 Norvel 发消息…",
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
                                        ) { Text("停止") }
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
                                        ) { Text("发送") }
                                    }
                                    else -> {
                                        Surface(
                                            modifier = Modifier
                                                .size(48.dp)
                                                .clip(CircleShape)
                                                .clickable(
                                                    role = Role.Button,
                                                    onClickLabel = if (morePanelOpen) "收起更多" else "更多功能",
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
                                                    contentDescription = if (morePanelOpen) "收起更多" else "更多功能",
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
                                        label = if (loadingImage) "读取中…" else "图片",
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
                                        label = if (selectedReferences.isEmpty()) "引用笔记" else "引用 (${selectedReferences.size})",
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
                                        label = "共同经历",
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
                                chatNotice = "已创建整理任务（编号 ${partial.taskId.take(8)}），复查提醒尚未设置，可在任务详情补充。"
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
        title = { Text("转为整理任务？") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "已绑定加密笔记（编号 ${source.memoryId.take(8)} · 第 ${source.revision} 版）",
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
                    "仅创建待整理任务及可选本地复查时间，不会自动调用云模型或外发邮件、日历。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = instructionDraft,
                    onValueChange = onInstructionChange,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = editableInstruction,
                    isError = instructionTooLong,
                    label = { Text("整理要求") },
                    minLines = 2,
                    maxLines = 6,
                    colors = RianDefaults.textFieldColors(),
                )
                if (instructionTooLong) {
                    Text("整理要求不能超过 4,096 字节。", color = MaterialTheme.colorScheme.error)
                }
                Text("复查提醒（可选）", style = MaterialTheme.typography.labelMedium)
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
                        "预计复查时间：${formatCompanionReminderAt(dueAt)}",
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
                        createdTask != null -> "重试设置提醒"
                        lockedForRetry -> "重试创建任务"
                        else -> "确认创建任务"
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
            ) { Text(if (createdTask != null) "跳过提醒" else "取消") }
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
        title = { Text("保存这段内容为加密笔记？") },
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
                        label = { Text("我的原话") },
                    )
                    if (turn.answer.isNotBlank()) {
                        FilterChip(
                            selected = sourceIsAnswer,
                            enabled = editable,
                            onClick = { onSelectSource(true) },
                            label = { Text("Norvel 的回复") },
                        )
                    }
                }
                Text(
                    "确认后会写入宿主加密记忆库，后续可在整理任务中引用。模型不会自动写入记忆。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = draft,
                    onValueChange = onDraftChange,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = editable,
                    isError = noteTooLong,
                    label = { Text("笔记内容") },
                    minLines = 3,
                    maxLines = 8,
                    colors = RianDefaults.textFieldColors(),
                )
                if (noteTooLong) Text("笔记不能超过 4,096 字节。", color = MaterialTheme.colorScheme.error)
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
            ) { Text(if (hasPrepared) "重试保存" else "确认保存") }
        },
        dismissButton = {
            TextButton(
                enabled = !saving,
                onClick = onDismiss,
                colors = RianDefaults.textButtonColors(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("取消") }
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
            pickerIssue = "单轮最多勾选 $MAX_COMPANION_REFERENCES 条加密笔记。"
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
        title = { Text("勾选本轮引用的加密笔记") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "仅勾选的笔记正文会随本轮发送给当前云端模型，不自动延续到后续对话，也不授予模型写入或工具权限。",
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
                        label = { Text("搜索加密笔记") },
                        singleLine = true,
                        colors = RianDefaults.textFieldColors(),
                    )
                    OutlinedButton(
                        enabled = !searching && readingId == null,
                        onClick = { searchNonce++ },
                        colors = RianDefaults.outlinedButtonColors(),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("搜索") }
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
                    Text("没有找到匹配的加密笔记。", color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                                            if (candidate.related) append(" · 相关笔记")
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
                    "已选 ${picked.size} / $MAX_COMPANION_REFERENCES 条 · $pickedBytes / 6,144 字节",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (overLimit) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (pickedBytes > MAX_COMPANION_REFERENCE_BYTES) {
                    Text(
                        "所选笔记正文超过 6,144 字节上限，请取消部分选择。",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                for (detail in picked) {
                    Text(
                        "预览（v${detail.revision}）：${detail.content}",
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
            ) { Text("确认本轮引用") }
        },
        dismissButton = {
            TextButton(
                enabled = !searching && readingId == null,
                onClick = onDismiss,
                colors = RianDefaults.textButtonColors(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("取消") }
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
                        Text("共同经历概述", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "此处保存 Norvel 唯一持续继承的完整人物与共同经历记忆（关于你、相处默契、重要经历与情绪、当前约定与未决事项）；即使切换云端模型也会完整保留，可随时查看、纠正或按需压缩。",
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
                        "短期记忆窗口：$recentCount / $COMPANION_AUTO_COMPRESS_TURNS 轮 · ${formatKiB(recentBytes)} / 12 KiB（达上限后下次对话自动归档）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    RianSegmentMeter(
                        lit = recentCount.coerceIn(0, COMPANION_AUTO_COMPRESS_TURNS),
                        cells = COMPANION_AUTO_COMPRESS_TURNS,
                        label = "短期记忆窗口 $recentCount / $COMPANION_AUTO_COMPRESS_TURNS 轮",
                    )
                    val summaryByteCount = companionSummaryBytes(summary)
                    Text(
                        "长期人物档案：$summaryByteCount / 4,096 字节",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    RianSegmentMeter(
                        fraction = (summaryByteCount.toFloat() / MAX_COMPANION_SUMMARY_BYTES).coerceIn(0f, 1f),
                        cells = 12,
                        label = "长期人物档案 $summaryByteCount / 4,096 字节",
                    )
                    RianRuler(top = 4f, step = 1f, start = "0 KiB", end = "4 KiB", major = 4)
                }
            }
        } else {
            Text("共同经历概述", style = MaterialTheme.typography.titleMedium)
        }
        if (notice.isNotEmpty()) Text(notice, color = RianTheme.colors.success)
        if (issue.isNotEmpty()) Text(issue, color = MaterialTheme.colorScheme.error)
        if (retryCountdownSeconds > 0) {
            Text(
                "建议等待 ${formatRetryWaitSeconds(retryCountdownSeconds)}后再重试（不会自动重发计费请求）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!editing) {
            val profile = remember(summary) { parseCompanionProfile(summary) }
            if (summary.isBlank()) {
                NorvelEmptyStateCard(
                    title = "当前还没有压缩后的共同经历概述。",
                    description = "可点击「编辑概述」直接填写关于你与相处默契，或等待对话后压缩生成。",
                    icon = DesignR.drawable.ic_rs_history,
                )
            } else if (profile.structured) {
                val cards = buildList {
                    add(Triple("关于你", DesignR.drawable.ic_rs_person, profile.aboutYou))
                    add(Triple("相处默契", DesignR.drawable.ic_rs_comment, profile.rapport))
                    add(Triple("重要经历与情绪", DesignR.drawable.ic_rs_history, profile.experiences))
                    add(Triple("当前约定与未决事项", DesignR.drawable.ic_rs_bell, profile.commitments))
                    if (profile.extra.isNotBlank()) add(Triple("补充记录", DesignR.drawable.ic_rs_file, profile.extra))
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
                                Text("暂无", color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                    "正在将当前 $recentCount 轮近期对话压缩到共同经历…",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    when {
                        recentCount == 0 -> "当前没有待压缩的近期对话。"
                        !enabled -> "在宿主账号页启用云端对话后，可将当前 $recentCount 轮近期对话压缩到共同经历。"
                        else -> "当前有 $recentCount 轮近期对话，可按需合并到共同经历概述（需要云端推理）。"
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (enabled && !providerLabel.isNullOrBlank()) {
                Text(
                    "当前云端模型：$providerLabel",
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
                    ) { Text("编辑概述") }
                    OutlinedButton(
                        enabled = enabled && recentCount > 0 && !busy && !saving && !compressing,
                        onClick = onRequestCompress,
                        colors = RianDefaults.outlinedButtonColors(),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("压缩近期对话") }
                }
                TextButton(
                    enabled = !saving && !compressing,
                    onClick = onClose,
                    colors = RianDefaults.textButtonColors(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("返回对话") }
            }
            if (confirmingCompress) {
                AlertDialog(
                    onDismissRequest = onDismissCompress,
                    properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
                    title = { Text("将近期对话压缩到共同经历？") },
                    text = {
                        Text("宿主会将当前概述和 $recentCount 轮近期对话交给${providerLabel ?: "当前云端模型"}合并为新概述，并清空这些近期原话。可能额外计费。")
                    },
                    confirmButton = {
                        Button(
                            enabled = !compressing,
                            onClick = onConfirmCompress,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("确认压缩") }
                    },
                    dismissButton = {
                        TextButton(
                            enabled = !compressing,
                            onClick = onDismissCompress,
                            colors = RianDefaults.textButtonColors(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("取消") }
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
                val modes = listOf("分区编辑", "原文编辑")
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
                    Triple("关于你", "称呼、长期偏好、作息与生活背景", profileDraft.aboutYou to { value: String ->
                        profileDraft.copy(aboutYou = value, structured = true)
                    }),
                    Triple("相处默契", "彼此称呼、沟通风格与偏好边界", profileDraft.rapport to { value: String ->
                        profileDraft.copy(rapport = value, structured = true)
                    }),
                    Triple("重要经历与情绪", "关键共同经历、情绪变化与细节", profileDraft.experiences to { value: String ->
                        profileDraft.copy(experiences = value, structured = true)
                    }),
                    Triple("当前约定与未决事项", "仍有效的计划、明确日期与待办", profileDraft.commitments to { value: String ->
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
                        label = { Text("补充记录") },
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
                    label = { Text("共同经历概述") },
                    minLines = 4,
                    maxLines = 10,
                    colors = RianDefaults.textFieldColors(),
                )
            }
            Text(
                "当前大小：$summaryBytes / 4,096 字节",
                style = MaterialTheme.typography.labelSmall,
                color = if (summaryTooLong) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (summaryTooLong) Text("概述不能超过 4,096 字节。", color = MaterialTheme.colorScheme.error)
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
                ) { Text("保存概述") }
                TextButton(
                    enabled = !saving,
                    onClick = onCancelEdit,
                    colors = RianDefaults.textButtonColors(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("取消") }
            }
        }
    }
}
