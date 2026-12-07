package app.rianstudio.norvel.ui

import android.content.Context

import android.content.Intent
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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rianstudio.designsystem.theme.Product
import com.rianstudio.designsystem.theme.RianDefaults
import com.rianstudio.designsystem.theme.RianMargin
import com.rianstudio.designsystem.theme.RianTheme
import com.rianstudio.designsystem.theme.RianType
import app.rianstudio.norvel.core.ui.rememberThemeMode
import app.rianstudio.norvel.core.ui.withNorvelLocale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import app.rianstudio.norvel.R
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.storage.MAX_MEMORY_SEARCH_BYTES
import app.rianstudio.norvel.storage.Memory
import app.rianstudio.norvel.storage.MemoryCursor
import app.rianstudio.norvel.storage.MemoryReviewTicket
import app.rianstudio.norvel.storage.StoreFailure
import app.rianstudio.norvel.storage.StoreIssue
import app.rianstudio.norvel.storage.validMemorySearch
import java.text.DateFormat
import java.util.Date

private data class MemoryListRead(val cursor: MemoryCursor? = null, val query: String = "", val attempt: Long = 0)

class MemoryActivity : ComponentActivity() {
    private val store by lazy { DeviceStore(applicationContext) }
    private var foreground: CoroutineScope? = null
    private var records by mutableStateOf<List<Memory>>(emptyList())
    private var next by mutableStateOf<MemoryCursor?>(null)
    private var loading by mutableStateOf(false)
    private var issue by mutableStateOf<StoreIssue?>(null)
    private var selected by mutableStateOf<Memory?>(null)
    private var creatingTicket by mutableStateOf<MemoryReviewTicket?>(null)
    private var notice by mutableStateOf<Int?>(null)
    private val reads = MutableStateFlow(MemoryListRead())
    private val searchDraft = TextFieldState()
    private var appliedQuery by mutableStateOf("")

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
                MemoryList(
                    records, notice, next != null, loading, issue, searchDraft, appliedQuery,
                    openTasks = { startActivity(Intent(this, DraftTaskActivity::class.java)) },
                    back = ::finish,
                    create = { notice = null; creatingTicket = MemoryReviewTicket() },
                    refresh = { load(null) },
                    more = { next?.let(::load) },
                    search = ::applySearch, clearSearch = ::clearSearch,
                    edit = { notice = null; selected = it },
                )
                creatingTicket?.let { ticket ->
                    MemoryReviewDialog(
                        initialText = "",
                        originalRevision = null,
                        save = { store.confirmMemory(ticket, it) },
                        saved = {
                            creatingTicket = null
                            notice = R.string.memory_saved
                            load(null, keepCorrection = true)
                        },
                        dismiss = { creatingTicket = null },
                    )
                }
                selected?.let { record ->
                    MemoryReviewDialog(
                        initialText = record.content,
                        originalRevision = record.revision,
                        save = { store.correctMemory(record.memoryId, record.revision, it) },
                        saved = {
                            selected = null
                            notice = R.string.memory_corrected
                            load(null, keepCorrection = true)
                        },
                        dismiss = { selected = null },
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        foreground = scope
        loading = true
        scope.launch {
            var loadedVersion: Long? = null
            combine(reads, DeviceStore.memoryContentChanges, ::Pair).collectLatest { (request, revision) ->
                val cursor = request.cursor
                val append = cursor != null && loadedVersion == revision && records.lastOrNull()?.memoryId == cursor.id.toString()
                loading = true
                issue = null
                try {
                    val page = store.listLocalMemories(cursor, 20, request.query, includeEarlier = !append)
                    val editor = selected
                    val removed = editor != null && page.items.none { it.memoryId == editor.memoryId } &&
                        !store.localMemoryExists(editor.memoryId)
                    if (reads.value != request || DeviceStore.memoryContentChanges.value != revision) return@collectLatest
                    records = if (append) records + page.items else page.items
                    next = page.next
                    loadedVersion = revision
                    if (removed && selected === editor) {
                        selected = null
                        notice = R.string.memory_editor_deleted
                    }
                } catch (failure: StoreFailure) {
                    issue = failure.issue
                    selected = null
                    creatingTicket = null
                    records = emptyList()
                    next = null
                    loadedVersion = null
                } finally {
                    if (foreground === scope && reads.value == request && DeviceStore.memoryContentChanges.value == revision) loading = false
                }
            }
        }
    }

    override fun onStop() {
        foreground?.cancel()
        foreground = null
        selected = null
        creatingTicket = null
        records = emptyList()
        next = null
        loading = false
        issue = null
        notice = null
        reads.value = MemoryListRead()
        searchDraft.clearText()
        appliedQuery = ""
        super.onStop()
    }

    private fun applySearch(text: String) {
        val query = text.trim()
        if (loading || !validMemorySearch(query)) return
        appliedQuery = query
        load(null)
    }

    private fun clearSearch() {
        if (loading) return
        searchDraft.clearText()
        applySearch("")
    }

    private fun load(cursor: MemoryCursor?, keepCorrection: Boolean = false) {
        if (foreground == null) return
        loading = true
        issue = null
        if (cursor == null) {
            next = null
            records = emptyList()
            if (!keepCorrection) notice = null
        }
        reads.value = MemoryListRead(cursor, appliedQuery, reads.value.attempt + 1)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MemoryList(
    records: List<Memory>,
    notice: Int?,
    hasMore: Boolean,
    loading: Boolean,
    issue: StoreIssue?,
    searchDraft: TextFieldState,
    appliedQuery: String,
    openTasks: () -> Unit,
    back: () -> Unit,
    create: () -> Unit,
    refresh: () -> Unit,
    more: () -> Unit,
    search: (String) -> Unit,
    clearSearch: () -> Unit,
    edit: (Memory) -> Unit,
) {
    val position = rememberLazyListState()
    LaunchedEffect(appliedQuery, notice) { position.scrollToItem(0) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.manage_memories), Modifier.semantics { heading() }) },
                navigationIcon = {
                    TextButton(onClick = back, colors = RianDefaults.textButtonColors()) {
                        Text(stringResource(R.string.memory_back))
                    }
                },
                actions = { TextButton(onClick = openTasks) { Text(stringResource(R.string.draft_tasks)) } },
                colors = RianDefaults.topAppBarColors(),
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            LazyColumn(
                state = position,
                modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth(),
                contentPadding = PaddingValues(RianMargin),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item { MemorySearch(searchDraft, appliedQuery, loading, search, clearSearch) }
                if (notice != null) {
                    item {
                        Text(
                            stringResource(notice),
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            color = if (notice == R.string.memory_corrected || notice == R.string.memory_saved) {
                                RianTheme.colors.success
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        )
                    }
                }
                if (issue != null) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            StorageError(issue, refresh)
                        }
                    }
                } else {
                    item {
                        Button(
                            onClick = create,
                            enabled = !loading,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.memory_new))
                        }
                    }
                    item {
                        OutlinedButton(
                            onClick = refresh,
                            enabled = !loading,
                            colors = RianDefaults.outlinedButtonColors(),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.memory_refresh))
                        }
                    }
                    if (loading) {
                        item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
                    } else if (records.isEmpty()) {
                        item {
                            val message = if (appliedQuery.isEmpty()) R.string.no_memory else R.string.memory_no_matches
                            Text(
                                stringResource(message),
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                    }
                    items(records, key = { it.memoryId }) { record ->
                        MemoryCard(record, enabled = !loading) { edit(record) }
                    }
                    if (hasMore) {
                        item {
                            OutlinedButton(
                                onClick = more,
                                enabled = !loading,
                                colors = RianDefaults.outlinedButtonColors(),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.memory_load_more))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MemorySearch(
    draft: TextFieldState,
    appliedQuery: String,
    loading: Boolean,
    search: (String) -> Unit,
    clearSearch: () -> Unit,
) {
    val focus = LocalFocusManager.current
    val draftText = draft.text.toString().trim()
    val valid = validMemorySearch(draftText)
    val canSearch = !loading && valid && draftText.isNotEmpty()
    val submit = {
        val term = draft.text.toString().trim()
        if (!loading && term.isNotEmpty() && validMemorySearch(term)) {
            focus.clearFocus()
            search(term)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            state = draft,
            label = { Text(stringResource(R.string.memory_search_body)) },
            modifier = Modifier.fillMaxWidth(),
            colors = RianDefaults.textFieldColors(),
            lineLimits = TextFieldLineLimits.SingleLine,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
            onKeyboardAction = { submit() },
            inputTransformation = InputTransformation {
                if (length > MAX_MEMORY_SEARCH_BYTES) revertAllChanges()
            },
            isError = !valid,
            supportingText = if (valid) null else {
                { Text(stringResource(R.string.memory_search_invalid, MAX_MEMORY_SEARCH_BYTES)) }
            },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = submit, enabled = canSearch, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.memory_search))
            }
            if (draft.text.isNotEmpty() || appliedQuery.isNotEmpty()) {
                TextButton(
                    onClick = {
                        focus.clearFocus()
                        clearSearch()
                    },
                    enabled = !loading,
                    colors = RianDefaults.textButtonColors(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.memory_search_clear))
                }
            }
        }
        if (appliedQuery.isNotEmpty()) {
            Text(
                stringResource(R.string.memory_search_for, appliedQuery),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MemoryCard(record: Memory, enabled: Boolean, edit: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.large,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val source = stringResource(
                if (record.sourceKind == "device") R.string.memory_source_device else R.string.memory_source_client,
            )
            val updated = remember(record.updatedAt) {
                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(record.updatedAt))
            }
            Text(
                stringResource(R.string.memory_record_metadata, source, record.revision),
                style = RianType.mono,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SelectionContainer {
                Text(record.content, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
            Text(
                stringResource(R.string.memory_updated_time, updated),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = edit, enabled = enabled, colors = RianDefaults.textButtonColors()) {
                Text(stringResource(R.string.memory_correct))
            }
        }
    }
}
