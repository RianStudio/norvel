package app.rianstudio.norvel.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import androidx.compose.ui.platform.LocalResources
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.rianstudio.norvel.core.account.AccountApi
import app.rianstudio.norvel.core.account.DeviceRegistration
import app.rianstudio.norvel.R
import app.rianstudio.norvel.chat.ChatFailure
import app.rianstudio.norvel.chat.CloudKeyStore
import app.rianstudio.norvel.chat.GenerationStopped
import app.rianstudio.norvel.chat.ModelProvider
import app.rianstudio.norvel.chat.ModelUsage
import app.rianstudio.norvel.chat.RemoteModelOption
import app.rianstudio.norvel.chat.SavedCloudConfig
import app.rianstudio.norvel.chat.TaskDraftRuns
import app.rianstudio.norvel.chat.draftPreview
import app.rianstudio.norvel.chat.generateTaskDraft
import app.rianstudio.norvel.chat.validKey
import app.rianstudio.norvel.chat.validModelId
import app.rianstudio.norvel.chat.verifyProviderKeyAndFetchModels
import app.rianstudio.norvel.storage.AccountTaskOwner
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.storage.GenerationChoice
import app.rianstudio.norvel.storage.MemoryFailure
import app.rianstudio.norvel.storage.MemoryIssue
import app.rianstudio.norvel.storage.MemoryCursor
import app.rianstudio.norvel.storage.currentInstruction
import app.rianstudio.norvel.core.search.TextSearchField
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

@Composable
internal fun AccountDraftGeneration(store: DeviceStore, api: AccountApi, openTask: (String) -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var selectedProvider by remember { mutableStateOf(ModelProvider.DEEPSEEK) }
    var selectedModelId by remember { mutableStateOf(ModelProvider.DEEPSEEK.defaultModelId) }
    var sessionKey by remember { mutableStateOf<String?>(null) }
    var sessionProvider by remember { mutableStateOf<ModelProvider?>(null) }
    var sessionModelId by remember { mutableStateOf<String?>(null) }
    var usage by remember { mutableStateOf<ModelUsage?>(null) }
    var savedTask by remember { mutableStateOf<String?>(null) }
    var savedConfig by remember { mutableStateOf(SavedCloudConfig()) }
    var verifying by remember { mutableStateOf(false) }
    var verifyError by remember { mutableStateOf("") }
    var verifyJob by remember { mutableStateOf<Job?>(null) }
    var verifiedKey by remember { mutableStateOf<String?>(null) }
    var verifiedOptions by remember { mutableStateOf<List<RemoteModelOption>>(emptyList()) }
    val input = remember { TextFieldState() }
    val searchInput = remember { TextFieldState() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val visible = remember { AtomicBoolean(false) }

    fun applySavedFor(provider: ModelProvider, config: SavedCloudConfig) {
        val savedKey = config.keys[provider]
        val savedModels = config.verifiedModelsFor(provider)
        if (savedKey != null && savedModels.isNotEmpty()) {
            verifiedKey = savedKey
            verifiedOptions = savedModels.map { RemoteModelOption(it, supportsImages = provider.supportsImagesFor(it)) }
            selectedModelId = config.selectedModelFor(provider).takeIf { it in savedModels } ?: savedModels.first()
        } else {
            verifiedKey = null
            verifiedOptions = emptyList()
            selectedModelId = provider.defaultModelId
        }
    }

    DisposableEffect(lifecycle) {
        fun stop() {
            visible.set(false)
            verifyJob?.cancel()
            verifyJob = null
            verifying = false
            verifyError = ""
            verifiedKey = null
            verifiedOptions = emptyList()
            sessionKey = null
            sessionProvider = null
            sessionModelId = null
            selectedProvider = ModelProvider.DEEPSEEK
            selectedModelId = ModelProvider.DEEPSEEK.defaultModelId
            input.clearText()
            searchInput.clearText()
            open = false
            savedTask = null
            usage = null
        }
        visible.set(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) visible.set(true)
            if (event == Lifecycle.Event.ON_PAUSE) stop()
        }
        lifecycle.addObserver(observer)
        onDispose { stop(); lifecycle.removeObserver(observer) }
    }
    TextButton(onClick = {
        savedTask = null
        usage = null
        verifyError = ""
        open = true
        scope.launch {
            val loaded = withContext(Dispatchers.IO) { CloudKeyStore.load(context.applicationContext) }
            savedConfig = loaded
            val initial = loaded.activeProvider ?: loaded.keys.keys.firstOrNull() ?: ModelProvider.DEEPSEEK
            selectedProvider = initial
            applySavedFor(initial, loaded)
        }
    }) { Text("Generate Draft") }
    savedTask?.let { id ->
        Text("Draft saved. View it in task details.")
        TextButton(onClick = { openTask(id) }) { Text("View Draft") }
        usage?.let { Text(it.displayText()) }
    }
    val secret = sessionKey
    val activeProvider = sessionProvider ?: ModelProvider.DEEPSEEK
    val activeModelId = sessionModelId ?: activeProvider.defaultModelId
    if (secret != null) {
        sessionProvider?.let { Text("Draft cloud inference enabled: ${it.label} ($activeModelId)") }
        TextButton(onClick = { sessionKey = null; sessionProvider = null; sessionModelId = null; open = false }) { Text("Disable Draft Cloud Inference") }
    }
    if (!open) return
    if (secret == null) {
        val savedKeyForSelected = savedConfig.keys[selectedProvider]
        val typed = input.text.toString().trim()
        val effectiveKey = typed.ifEmpty { savedKeyForSelected.orEmpty() }
        val isVerified = effectiveKey.isNotEmpty() &&
            effectiveKey == verifiedKey &&
            verifiedOptions.isNotEmpty() &&
            validModelId(selectedModelId) &&
            verifiedOptions.any { it.id == selectedModelId }
        val dismiss = {
            verifyJob?.cancel()
            verifyJob = null
            verifying = false
            verifyError = ""
            input.clearText()
            searchInput.clearText()
            selectedProvider = ModelProvider.DEEPSEEK
            selectedModelId = ModelProvider.DEEPSEEK.defaultModelId
            open = false
        }
        AlertDialog(
            onDismissRequest = dismiss,
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            title = { Text("Enable ${selectedProvider.label} Draft Generation") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProviderSelector(selectedProvider) { target ->
                        if (target != selectedProvider) {
                            verifyJob?.cancel()
                            verifyJob = null
                            verifying = false
                            verifyError = ""
                            input.clearText()
                            searchInput.clearText()
                            selectedProvider = target
                            applySavedFor(target, savedConfig)
                        }
                    }
                    Text("After you pick a task, the device sends the instructions and selected note text to ${selectedProvider.label} ($selectedModelId). Standard API charges apply. Verify your API key to choose a model; the key stays in this foreground session only.")
                    if (savedKeyForSelected != null) {
                        Text(
                            "A ${selectedProvider.label} key is saved locally. Tap \"Verify\" or enter a new key.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    ProviderKeyField(input, selectedProvider.keyLabel)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(
                            enabled = !verifying && validKey(effectiveKey),
                            onClick = {
                                val targetProvider = selectedProvider
                                val targetKey = effectiveKey
                                verifyJob?.cancel()
                                verifying = true
                                verifyError = ""
                                verifyJob = scope.launch {
                                    try {
                                        val fetched = withContext(Dispatchers.IO) {
                                            verifyProviderKeyAndFetchModels(targetProvider, targetKey)
                                        }
                                        val ids = fetched.map { it.id }
                                        val chosen = savedConfig.selectedModels[targetProvider]?.takeIf { it in ids }
                                            ?: targetProvider.defaultModelId.takeIf { it in ids }
                                            ?: ids.first()
                                        verifiedKey = targetKey
                                        verifiedOptions = fetched
                                        selectedModelId = chosen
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
                        provider = selectedProvider,
                        verified = isVerified,
                        options = verifiedOptions,
                        selectedModelId = selectedModelId,
                        searchInput = searchInput,
                        onSelectModel = { selectedModelId = it },
                    )
                }
            },
            confirmButton = {
                Button(enabled = !verifying && isVerified, onClick = {
                    sessionProvider = selectedProvider
                    sessionModelId = selectedModelId
                    sessionKey = effectiveKey
                    input.clearText()
                    searchInput.clearText()
                }) { Text("Enable Session") }
            },
            dismissButton = { TextButton(onClick = dismiss) { Text("Close") } },
        )
    } else {
        var reload by remember { mutableIntStateOf(0) }
        val searchDraft = remember { TextFieldState() }
        var query by remember { mutableStateOf("") }
        key(reload, query) {
            DraftTaskPicker(store, api, secret, activeProvider, activeModelId, visible, searchDraft, query, search = { query = it }, refresh = { reload++ }, dismiss = { open = false }, complete = { id, reported ->
                open = false
                usage = reported
                savedTask = id
            })
        }
    }
}

@Composable
private fun DraftTaskPicker(
    store: DeviceStore, api: AccountApi, secret: String, provider: ModelProvider, modelId: String, visible: AtomicBoolean,
    searchDraft: TextFieldState, query: String, search: (String) -> Unit,
    refresh: () -> Unit, dismiss: () -> Unit, complete: (String, ModelUsage?) -> Unit,
) {
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val active = remember { AtomicBoolean(true) }
    val close = { active.set(false); dismiss() }
    DisposableEffect(Unit) { onDispose { active.set(false) } }
    var registration by remember { mutableStateOf<DeviceRegistration?>(null) }
    var rows by remember { mutableStateOf(emptyList<GenerationChoice>()) }
    var cursor by remember { mutableStateOf<MemoryCursor?>(null) }
    var nextCursor by remember { mutableStateOf<MemoryCursor?>(null) }
    var generating by remember { mutableStateOf(false) }
    var stoppedByClient by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(cursor) {
        try {
            val live = withContext(Dispatchers.IO) { api.activeRegistration() }
            check(visible.get() && active.get() && (registration == null || registration == live))
            check(store.installationId() == live.installation.toString())
            val page = store.generationChoices(live.taskOwner(), cursor, 11, query) { check(visible.get() && active.get()) }
            rows += page.take(10)
            nextCursor = if (page.size > 10) page[9].task.let { MemoryCursor(it.createdAt, UUID.fromString(it.taskId)) } else null
            registration = live
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            rows = emptyList()
            error = "Could not verify tasks for this account. Reload to try again."
        } finally {
            loading = false
        }
    }
    val target = registration
    AlertDialog(
        onDismissRequest = close,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("Select Task for Draft") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    error.isNotEmpty() -> {
                        Text(error, color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = refresh) { Text("Reload Tasks") }
                    }
                    generating -> Text("${provider.label} is generating draft…")
                    else -> {
                        TextSearchField(searchDraft, query, !loading, "Search instructions or full task ID", "Search Tasks", search)
                        if (stoppedByClient) Text("Generation stopped by client.")
                        if (loading) Text("Loading…")
                        if (!loading && rows.isEmpty() && nextCursor == null) Text(if (query.isEmpty()) "No tasks ready for draft generation" else "No matching tasks")
                        if (target != null) rows.forEach { choice ->
                            TextButton(enabled = !loading, onClick = {
                                if (!generating && active.get()) {
                                    generating = true
                                    stoppedByClient = false
                                    scope.launch {
                                        try {
                                            val reported = generateAssignedDraft(store, api, target, choice, secret, provider, modelId) {
                                                visible.get() && active.get()
                                            }
                                            complete(choice.task.taskId, reported)
                                        } catch (_: GenerationStopped) {
                                            stoppedByClient = true
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (failure: ChatFailure) {
                                            error = chatIssueMessage(resources, provider, failure.issue, draft = true) +
                                                failure.retryAfterSeconds?.let { " " + resources.getString(R.string.chat_retry_after, it) }.orEmpty()
                                        } catch (_: MemoryFailure) {
                                            error = "Task, sources, or draft changed. Reload tasks."
                                        } catch (_: Exception) {
                                            error = "Check your account connection, task, and source versions, then try again."
                                        } finally {
                                            generating = false
                                        }
                                    }
                                }
                            }) {
                                Column {
                                    Text(choice.task.currentInstruction)
                                    Text(stringResource(R.string.task_id, choice.task.taskId), style = MaterialTheme.typography.bodySmall)
                                    Text("${choice.sourceCount} source${if (choice.sourceCount == 1) "" else "s"} selected", style = MaterialTheme.typography.bodySmall)
                                    Text(when {
                                        choice.savedMemoryId != null -> "Regenerate · Previous draft saved as memory"
                                        choice.draftId != null -> "Regenerate · Replaces draft pending review"
                                        else -> "First generation"
                                    }, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        if (nextCursor != null) TextButton(enabled = !loading, onClick = {
                            loading = true
                            cursor = nextCursor
                        }) { Text("Load More") }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = close) { Text(if (generating) "Stop" else "Close") } },
    )
}

private fun DeviceRegistration.taskOwner() = AccountTaskOwner(origin, id.toString())

private suspend fun generateAssignedDraft(
    store: DeviceStore, api: AccountApi, registration: DeviceRegistration, choice: GenerationChoice,
    secret: String, provider: ModelProvider, modelId: String, isVisible: () -> Boolean,
): ModelUsage? {
    val context = currentCoroutineContext()
    val verify = {
        context.ensureActive()
        check(isVisible() && api.activeRegistration() == registration && isVisible())
        context.ensureActive()
    }
    val id = UUID.fromString(choice.task.taskId)
    val owner = registration.taskOwner()
    val detail = store.accountTask(owner, id, verify)
    if (!choice.matches(detail)) throw MemoryFailure(MemoryIssue.CONFLICT)
    val request = draftPreview(detail)
    return TaskDraftRuns.run(owner, detail) {
        val attempt = currentCoroutineContext()
        val verifyAttempt = { attempt.ensureActive(); verify(); attempt.ensureActive() }
        val result = generateTaskDraft(provider.createModel(modelId), secret, request) {
            check(store.accountTask(owner, id, verifyAttempt) == detail)
        }
        store.storeGeneratedDraft(owner, detail, result.content, verifyAttempt)
        result.usage
    }
}
