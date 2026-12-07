package app.rianstudio.norvel.ui

import android.content.Context

import java.util.UUID
import android.content.Intent
import android.content.res.Resources
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.inputText
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.rianstudio.designsystem.theme.Product
import com.rianstudio.designsystem.theme.RianDefaults
import com.rianstudio.designsystem.theme.RianMargin
import com.rianstudio.designsystem.theme.RianTheme
import app.rianstudio.norvel.core.ui.NorvelMarkdown
import app.rianstudio.norvel.core.ui.rememberThemeMode
import app.rianstudio.norvel.core.ui.withNorvelLocale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.rianstudio.norvel.R
import app.rianstudio.norvel.chat.ChatFailure
import app.rianstudio.norvel.chat.ChatIssue
import app.rianstudio.norvel.chat.ChatTurn
import app.rianstudio.norvel.chat.Conversation
import app.rianstudio.norvel.chat.ModelProvider
import app.rianstudio.norvel.chat.ModelUsage
import app.rianstudio.norvel.chat.MAX_PROMPT_BYTES
import app.rianstudio.norvel.chat.RemoteModelOption
import app.rianstudio.norvel.chat.TurnStatus
import app.rianstudio.norvel.chat.utf8Size
import app.rianstudio.norvel.chat.validKey
import app.rianstudio.norvel.chat.validModelId
import app.rianstudio.norvel.chat.validPrompt
import app.rianstudio.norvel.chat.verifyProviderKeyAndFetchModels
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.storage.Memory
import app.rianstudio.norvel.storage.MemoryReviewTicket

open class ChatActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val conversation = Conversation(scope) { provider, modelId -> provider.createModel(modelId) }
    private val store by lazy { DeviceStore(applicationContext) }
    private val key = TextFieldState()
    private val draft = TextFieldState()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase.withNorvelLocale())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.decorView.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
        enableEdgeToEdge()
        setContent {
            val (themeMode, _) = rememberThemeMode()
            RianTheme(product = Product.Norvel, darkTheme = themeMode.isDark(isSystemInDarkTheme())) {
                Content()
            }
        }
    }

    @Composable
    protected open fun Content() {
        ChatScreen(
            conversation, key, draft, ::finish, ::clearConversation,
            store = store,
            voiceBusy = voiceBusy,
            inputControls = { MessageVoiceControls() },
            voiceBar = { VoiceBar() },
            replyControls = { id, reply -> ReplyVoiceControls(id, reply) },
            saveMemory = { turn, text -> store.confirmMemory(MemoryReviewTicket(turn.id, turn.createdAt), text) },
        )
    }

    protected open val voiceBusy: Boolean get() = false
    @Composable protected open fun MessageVoiceControls() = Unit
    @Composable protected open fun VoiceBar() = Unit
    @Composable protected open fun ReplyVoiceControls(id: UUID, reply: String) = Unit
    protected fun messageDraft() = draft.text.toString()

    protected fun setMessageDraft(text: String) {
        draft.edit { replace(0, length, text) }
    }

    override fun onPause() {
        clearConversation()
        super.onPause()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    protected open fun clearConversation() {
        conversation.disable()
        key.clearText()
        draft.clearText()
    }
}

@Composable
internal fun ModelUsage.displayText(): String = cachedInputTokens?.let {
    stringResource(R.string.chat_usage_cached, inputTokens, it, outputTokens)
} ?: stringResource(R.string.chat_usage, inputTokens, outputTokens)

@Composable
internal fun DeviceChatEntry() {
    val context = LocalContext.current
    OutlinedButton(
        onClick = { context.startActivity(Intent(context, DeviceAccountActivity::class.java)) },
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        colors = RianDefaults.outlinedButtonColors(),
    ) { Text("Back to Norvel Account & Chat") }
    OutlinedButton(
        onClick = { context.startActivity(Intent(context, LocalVoiceActivity::class.java).setAction(LocalVoiceActivity.LOCAL_TOOLS)) },
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        colors = RianDefaults.outlinedButtonColors(),
    ) { Text(stringResource(R.string.voice_title)) }
    OutlinedButton(
        onClick = { context.startActivity(Intent(context, LocalVisionActivity::class.java)) },
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        colors = RianDefaults.outlinedButtonColors(),
    ) { Text(stringResource(R.string.vision_title)) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatScreen(
    conversation: Conversation,
    key: TextFieldState,
    draft: TextFieldState,
    back: () -> Unit,
    clear: () -> Unit,
    voiceBusy: Boolean,
    inputControls: @Composable () -> Unit,
    voiceBar: @Composable () -> Unit,
    replyControls: @Composable (UUID, String) -> Unit,
    store: DeviceStore,
    saveMemory: suspend (ChatTurn, String) -> Memory,
) {
    val view by conversation.view.collectAsState()
    var review by remember(view.enabled) { mutableStateOf<ChatTurn?>(null) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        bottomBar = voiceBar,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.chat_entry), modifier = Modifier.semantics { heading() }) },
                navigationIcon = {
                    TextButton(onClick = back, colors = RianDefaults.textButtonColors()) {
                        Text(stringResource(R.string.chat_back))
                    }
                },
                colors = RianDefaults.topAppBarColors(),
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).padding(RianMargin),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (view.enabled) {
                    val providerHeader = if (view.provider == ModelProvider.DEEPSEEK && view.modelId == ModelProvider.DEEPSEEK.defaultModelId) {
                        stringResource(R.string.chat_provider)
                    } else {
                        "${view.provider.label} · ${view.modelId} · This Session"
                    }
                    Text(providerHeader, style = MaterialTheme.typography.titleMedium)
                    ConversationInput(draft, view.generating, voiceBusy)
                    RecallSendControls(conversation, store, draft, voiceBusy)
                    if (!view.generating) inputControls()
                    OutlinedButton(
                        onClick = clear,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        colors = RianDefaults.outlinedButtonColors(),
                    ) {
                        Text(stringResource(R.string.chat_clear))
                    }
                    for (turn in view.turns.asReversed()) {
                        TurnCard(turn, view.provider, canReview = !view.generating, replyControls = replyControls) { review = turn }
                        if (turn.referencedMemories.isNotEmpty()) {
                            TurnReferences(store, turn.referencedMemories)
                        }
                    }
                } else {
                    Activation(conversation, key)
                }
            }
        }
    }
    review?.let { turn ->
        MemoryReviewDialog(
            initialText = turn.prompt,
            originalRevision = null,
            save = { saveMemory(turn, it) },
            saved = {
                conversation.markSavedAsMemory(turn.id)
                review = null
            },
            dismiss = { review = null },
        )
    }
}

@Composable
internal fun ProviderSelector(selected: ModelProvider, onSelect: (ModelProvider) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (provider in ModelProvider.entries) {
            FilterChip(
                selected = provider == selected,
                onClick = { onSelect(provider) },
                label = { Text(provider.label) },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Activation(conversation: Conversation, key: TextFieldState) {
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf(ModelProvider.DEEPSEEK) }
    var selectedModelId by remember { mutableStateOf(ModelProvider.DEEPSEEK.defaultModelId) }
    var verifying by remember { mutableStateOf(false) }
    var verifyError by remember { mutableStateOf("") }
    var verifyJob by remember { mutableStateOf<Job?>(null) }
    var verifiedKey by remember { mutableStateOf<String?>(null) }
    var verifiedOptions by remember { mutableStateOf<List<RemoteModelOption>>(emptyList()) }
    val searchInput = remember { TextFieldState() }

    DisposableEffect(Unit) {
        onDispose {
            verifyJob?.cancel()
            searchInput.clearText()
        }
    }

    val typedKey = key.text.toString().trim()
    val isVerified = typedKey.isNotEmpty() &&
        typedKey == verifiedKey &&
        verifiedOptions.isNotEmpty() &&
        validModelId(selectedModelId) &&
        verifiedOptions.any { it.id == selectedModelId }

    val providerHeader = if (selected == ModelProvider.DEEPSEEK && !isVerified) {
        stringResource(R.string.chat_provider)
    } else {
        "${selected.label} · $selectedModelId · This Session"
    }
    val consentText = if (selected == ModelProvider.DEEPSEEK && !isVerified) {
        stringResource(R.string.chat_consent)
    } else {
        "Once your API key is verified and a model is selected, tapping Send sends Norvel's persona, this message, and a limited window of recent completed turns to ${selected.label} ($selectedModelId). When recall is enabled, only the notes you select for this turn are included. Standard API charges apply. Keys and chat stay in memory on this page; long-term memories are stored in the device's encrypted database."
    }
    Text(providerHeader, style = MaterialTheme.typography.titleMedium)
    ProviderSelector(selected) {
        if (it != selected) {
            verifyJob?.cancel()
            verifyJob = null
            verifying = false
            verifyError = ""
            verifiedKey = null
            verifiedOptions = emptyList()
            key.clearText()
            searchInput.clearText()
            selected = it
            selectedModelId = it.defaultModelId
        }
    }
    Text(consentText, color = MaterialTheme.colorScheme.onSurfaceVariant)
    ProviderKeyField(key, selected.keyLabel)
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedButton(
            enabled = !verifying && validKey(typedKey),
            onClick = {
                val targetProvider = selected
                val targetKey = typedKey
                verifyJob?.cancel()
                verifying = true
                verifyError = ""
                verifyJob = scope.launch {
                    try {
                        val fetched = withContext(Dispatchers.IO) {
                            verifyProviderKeyAndFetchModels(targetProvider, targetKey)
                        }
                        val ids = fetched.map { it.id }
                        verifiedKey = targetKey
                        verifiedOptions = fetched
                        selectedModelId = targetProvider.defaultModelId.takeIf { it in ids } ?: ids.first()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: ChatFailure) {
                        verifyError = chatIssueMessage(resources, targetProvider, failure.issue) +
                            failure.retryAfterSeconds?.let { " " + resources.getString(R.string.chat_retry_after, it) }.orEmpty()
                    } catch (_: Exception) {
                        verifyError = "Failed to verify ${targetProvider.label} API key. Check your network and key."
                    } finally {
                        verifying = false
                    }
                }
            },
            colors = RianDefaults.outlinedButtonColors(),
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(
                when {
                    verifying -> "Verifying…"
                    isVerified -> "Re-verify"
                    else -> "Verify API Key"
                },
            )
        }
    }
    if (verifyError.isNotEmpty()) {
        Text(verifyError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    VerifiedModelListSection(
        provider = selected,
        verified = isVerified,
        options = verifiedOptions,
        selectedModelId = selectedModelId,
        searchInput = searchInput,
        onSelectModel = { selectedModelId = it },
    )
    Button(
        onClick = {
            if (conversation.enable(typedKey, selected, selectedModelId)) {
                key.clearText()
                searchInput.clearText()
            }
        },
        enabled = !verifying && isVerified,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) {
        Text(stringResource(R.string.chat_enable))
    }
}

@Composable
private fun ConversationInput(draft: TextFieldState, generating: Boolean, voiceBusy: Boolean) {
    val text = draft.text.toString()
    val tooLong = utf8Size(text.trim()) > MAX_PROMPT_BYTES
    OutlinedTextField(
        state = draft,
        enabled = !generating && !voiceBusy,
        isError = tooLong,
        label = { Text(stringResource(R.string.chat_prompt)) },
        supportingText = { Text(stringResource(R.string.chat_prompt_limit)) },
        modifier = Modifier.fillMaxWidth(),
        colors = RianDefaults.textFieldColors(),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 2, maxHeightInLines = 6),
        inputTransformation = InputTransformation {
            if (length > MAX_PROMPT_BYTES) revertAllChanges()
        },
    )
}

@Composable
internal fun ChatSendButton(
    conversation: Conversation, draft: TextFieldState, voiceBusy: Boolean,
    sendLabel: String? = null,
    send: () -> Unit,
) {
    val text = draft.text.toString()
    val view by conversation.view.collectAsState()
    if (view.generating) {
        OutlinedButton(
            onClick = conversation::stop,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            colors = RianDefaults.outlinedButtonColors(),
        ) {
            Text(stringResource(R.string.chat_stop))
        }
    } else {
        val label = sendLabel ?: if (view.provider == ModelProvider.DEEPSEEK) {
            stringResource(R.string.chat_send)
        } else {
            "Send to ${view.provider.label}"
        }
        Button(
            onClick = send,
            enabled = !voiceBusy && validPrompt(text.trim()),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Text(label)
        }
    }
}

internal fun chatIssueMessage(
    resources: Resources,
    provider: ModelProvider,
    issue: ChatIssue?,
    draft: Boolean = false,
): String {
    if (provider == ModelProvider.DEEPSEEK) {
        if (draft) {
            return when (issue) {
                ChatIssue.AUTHENTICATION -> "DeepSeek rejected your key. Disable and reconfigure."
                ChatIssue.BALANCE -> "Insufficient DeepSeek account balance."
                ChatIssue.INVALID_RESPONSE -> "Draft is incomplete or has invalid source citations."
                ChatIssue.PROVIDER_INTERRUPTED -> resources.getString(R.string.chat_error_provider_interrupted)
                ChatIssue.INSUFFICIENT_RESOURCES -> resources.getString(R.string.chat_error_insufficient_resources)
                ChatIssue.FILTERED -> resources.getString(R.string.draft_error_filtered)
                ChatIssue.RATE_LIMIT -> resources.getString(R.string.chat_error_rate)
                else -> "DeepSeek could not complete this generation. Please try again later."
            }
        }
        return resources.getString(
            when (issue) {
                ChatIssue.AUTHENTICATION -> R.string.chat_error_key
                ChatIssue.BALANCE -> R.string.chat_error_balance
                ChatIssue.RATE_LIMIT -> R.string.chat_error_rate
                ChatIssue.NETWORK -> R.string.chat_error_network
                ChatIssue.TIMEOUT -> R.string.chat_error_timeout
                ChatIssue.INVALID_RESPONSE -> R.string.chat_error_response
                ChatIssue.PROVIDER_INTERRUPTED -> R.string.chat_error_provider_interrupted
                ChatIssue.INSUFFICIENT_RESOURCES -> R.string.chat_error_insufficient_resources
                ChatIssue.FILTERED -> R.string.chat_error_filtered
                ChatIssue.PROVIDER, null -> R.string.chat_error_provider
            },
        )
    }
    return when (issue) {
        ChatIssue.AUTHENTICATION -> if (draft) "${provider.label} rejected your key. Disable and reconfigure."
        else "${provider.label} rejected your credentials. Disable and re-enter your API key."
        ChatIssue.BALANCE -> "Insufficient ${provider.label} balance or quota."
        ChatIssue.RATE_LIMIT -> resources.getString(R.string.chat_error_rate)
        ChatIssue.NETWORK -> "Failed to connect to ${provider.label}. Check your network connection."
        ChatIssue.TIMEOUT -> "${provider.label} response timed out."
        ChatIssue.INVALID_RESPONSE -> if (draft) "Draft is incomplete or has invalid source citations." else "${provider.label} returned an incomplete or invalid response."
        ChatIssue.PROVIDER_INTERRUPTED -> "${provider.label} interrupted this response."
        ChatIssue.INSUFFICIENT_RESOURCES -> "${provider.label} has insufficient inference capacity; generation ended."
        ChatIssue.FILTERED -> if (draft) "${provider.label} content filtering stopped this draft."
        else "${provider.label} content filtering stopped this reply."
        ChatIssue.PROVIDER, null -> if (draft) "${provider.label} could not complete this generation. Please try again later."
        else "${provider.label} could not complete this reply right now."
    }
}

@Composable
private fun TurnCard(
    turn: ChatTurn,
    provider: ModelProvider,
    canReview: Boolean,
    replyControls: @Composable (UUID, String) -> Unit,
    review: () -> Unit,
) {
    val resources = LocalResources.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.large,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.chat_user), style = MaterialTheme.typography.labelMedium)
            Text(turn.prompt)
            if (turn.savedAsMemory) {
                Text(
                    stringResource(R.string.chat_remembered),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = RianTheme.colors.success,
                )
            } else if (canReview) {
                TextButton(onClick = review, colors = RianDefaults.textButtonColors()) {
                    Text(stringResource(R.string.chat_remember_prompt))
                }
            }
            if (turn.reply.isNotEmpty()) {
                Text(stringResource(R.string.device_title), style = MaterialTheme.typography.labelMedium)
                NorvelMarkdown(turn.reply)
                if (turn.status == TurnStatus.COMPLETED) replyControls(turn.id, turn.reply)
            }
            turn.historyUse?.let {
                Text(stringResource(R.string.chat_history_use, it.included, it.omitted),
                    style = MaterialTheme.typography.bodySmall)
            }
            turn.usage?.let { Text(it.displayText(),
                style = MaterialTheme.typography.bodySmall) }
            val statusText = when (turn.status) {
                TurnStatus.COMPLETED -> null
                TurnStatus.STREAMING -> stringResource(R.string.chat_generating)
                TurnStatus.STOPPED -> stringResource(R.string.chat_stopped)
                TurnStatus.LIMITED -> stringResource(R.string.chat_limited)
                TurnStatus.FAILED -> chatIssueMessage(resources, provider, turn.issue) +
                    turn.retryAfterSeconds?.let { " " + stringResource(R.string.chat_retry_after, it) }.orEmpty()
            }
            if (statusText != null) {
                Text(
                    statusText,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (turn.status == TurnStatus.FAILED) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProviderKeyField(key: TextFieldState, label: String = stringResource(R.string.chat_key)) {
    val root = LocalView.current.rootView
    DisposableEffect(root) {
        val autofill = root.importantForAutofill
        val capture = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) root.importantForContentCapture else null
        root.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            root.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
        onDispose {
            root.importantForAutofill = autofill
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && capture != null) root.importantForContentCapture = capture
        }
    }
    OutlinedSecureTextField(
        state = key,
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth().semantics {
            // Compose's password transformation masks drawing separately from accessibility text.
            val masked = AnnotatedString("•".repeat(key.text.length))
            editableText = masked
            inputText = masked
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        textObfuscationMode = TextObfuscationMode.Hidden,
        colors = RianDefaults.textFieldColors(),
        inputTransformation = InputTransformation {
            if (length > 256) revertAllChanges()
        },
    )
}
