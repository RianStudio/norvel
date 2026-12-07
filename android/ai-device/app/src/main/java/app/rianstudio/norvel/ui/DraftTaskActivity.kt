package app.rianstudio.norvel.ui

import android.content.Context

import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rianstudio.designsystem.theme.Product
import com.rianstudio.designsystem.theme.RianDefaults
import com.rianstudio.designsystem.theme.RianMargin
import com.rianstudio.designsystem.theme.RianTheme
import app.rianstudio.norvel.core.ui.rememberThemeMode
import app.rianstudio.norvel.core.ui.withNorvelLocale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import app.rianstudio.norvel.reminders.ReminderNotifications
import app.rianstudio.norvel.R
import app.rianstudio.norvel.storage.pageCursor
import app.rianstudio.norvel.storage.currentInstruction
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.storage.DraftTask
import app.rianstudio.norvel.storage.MAX_MEMORY_BYTES
import app.rianstudio.norvel.storage.MAX_TASK_SOURCES
import app.rianstudio.norvel.storage.TaskSourceCandidate
import app.rianstudio.norvel.storage.MemoryCursor
import app.rianstudio.norvel.storage.requireDeviceUnlocked
import app.rianstudio.norvel.storage.MemoryIssue
import app.rianstudio.norvel.storage.MemoryFailure
import app.rianstudio.norvel.storage.ReminderCursor
import app.rianstudio.norvel.storage.SourceDetail
import app.rianstudio.norvel.storage.SelectedVersion
import app.rianstudio.norvel.storage.StoreFailure
import app.rianstudio.norvel.storage.StoreIssue
import app.rianstudio.norvel.storage.TaskChange
import app.rianstudio.norvel.storage.TaskSummary
import app.rianstudio.norvel.storage.TaskSnapshot
import app.rianstudio.norvel.core.tasks.CitedDraftText
import app.rianstudio.norvel.core.tasks.SelectedSourceText
import app.rianstudio.norvel.core.tasks.SelectedTaskSources
import app.rianstudio.norvel.core.tasks.ConfirmTaskCancellation
import app.rianstudio.norvel.core.tasks.EditTaskInstructionDialog
import app.rianstudio.norvel.core.tasks.SavedTaskMemory
import app.rianstudio.norvel.core.tasks.SAVED_MEMORY_DELETED
import app.rianstudio.norvel.core.tasks.taskSummaryLabel
import app.rianstudio.norvel.core.tasks.SavedMemoryText
import app.rianstudio.norvel.core.search.TextSearchField
import app.rianstudio.norvel.core.tasks.CitedNote
import java.util.UUID

class DraftTaskActivity : ComponentActivity() {
    internal companion object {
        const val OPEN_REVIEWS = "app.rianstudio.norvel.OPEN_TASK_REVIEWS"
        const val EXTRA_TASK_ID = "app.rianstudio.norvel.TASK_ID"
    }
    private val store by lazy { DeviceStore(applicationContext) }
    private var resumed by mutableStateOf(false)
    private var top by mutableStateOf(Build.VERSION.SDK_INT < 29)

    internal var session by mutableIntStateOf(0)
        private set

    internal fun ownsForegroundSession(issuedIn: Int) = resumed && top && session == issuedIn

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
                if (resumed && top) key(session) {
                    TaskWorkspace(store, intent.action == OPEN_REVIEWS, intent.getStringExtra(EXTRA_TASK_ID), ::finish)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        ReminderNotifications(this).requestRefresh()
    }

    override fun onPause() {
        resumed = false
        session++
        super.onPause()
    }

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        if (top && !isTopResumedActivity) session++
        top = isTopResumedActivity
    }
}

private class TaskListPosition {
    var cursor by mutableStateOf<MemoryCursor?>(null)
    val scroll = LazyListState()
}

private enum class TaskPage { LIST, REVIEWS, CREATE, DETAIL }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TaskWorkspace(store: DeviceStore, reviewsFirst: Boolean, initialTaskId: String?, finish: () -> Unit) {
    val first = when {
        initialTaskId != null -> TaskPage.DETAIL
        reviewsFirst -> TaskPage.REVIEWS
        else -> TaskPage.LIST
    }
    var page by remember { mutableStateOf(first) }
    val taskSearchDraft = remember { TextFieldState() }
    var taskQuery by remember { mutableStateOf("") }
    val listPosition = remember(taskQuery) { TaskListPosition() }
    var detailId by remember { mutableStateOf(initialTaskId.orEmpty()) }
    var detailOrigin by remember { mutableStateOf(TaskPage.LIST) }
    val revision by DeviceStore.reminderChanges.collectAsState()
    val cursors = remember(revision) { mutableStateListOf<ReminderCursor>() }
    fun open(id: String, from: TaskPage) {
        detailId = id
        detailOrigin = from
        page = TaskPage.DETAIL
    }
    val hasEarlierReviews = page == TaskPage.REVIEWS && cursors.isNotEmpty()
    val back: () -> Unit = {
        when {
            hasEarlierReviews -> cursors.removeLastOrNull()
            page == first -> finish()
            page == TaskPage.DETAIL -> page = detailOrigin
            else -> page = TaskPage.LIST
        }
    }
    BackHandler(enabled = page != first || hasEarlierReviews, onBack = back)
    Scaffold(topBar = {
        TopAppBar(
            title = {
                Text(when (page) {
                    TaskPage.CREATE -> stringResource(R.string.task_new)
                    TaskPage.REVIEWS -> "Review Queue"
                    else -> stringResource(R.string.draft_tasks)
                })
            },
            navigationIcon = { TextButton(onClick = back) { Text(stringResource(R.string.memory_back)) } },
            colors = RianDefaults.topAppBarColors(),
        )
    }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(), contentAlignment = Alignment.TopCenter) {
            val modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth()
            when (page) {
                TaskPage.LIST -> TaskList(store, modifier, listPosition, taskSearchDraft, taskQuery, { taskQuery = it }, create = { page = TaskPage.CREATE },
                    reviews = { page = TaskPage.REVIEWS }) { open(it, TaskPage.LIST) }
                TaskPage.REVIEWS -> ReviewQueue(store, modifier, cursors.lastOrNull(), revision,
                    earlier = { cursors.removeLastOrNull() }, later = { if (cursors.lastOrNull() != it) cursors.add(it) }
                ) { open(it, TaskPage.REVIEWS) }
                TaskPage.CREATE -> CreateTask(store, modifier) { open(it.taskId, TaskPage.LIST) }
                TaskPage.DETAIL -> TaskDetails(store, detailId, modifier)
            }
        }
    }
}

@Composable
private fun TaskList(
    store: DeviceStore, modifier: Modifier, position: TaskListPosition, searchDraft: TextFieldState, query: String, search: (String) -> Unit,
    create: () -> Unit, reviews: () -> Unit, open: (String) -> Unit,
) {
    var rows by remember(query) { mutableStateOf(emptyList<TaskSummary>()) }
    val cursor = position.cursor
    var requestedPage by remember(query) { mutableStateOf<MemoryCursor?>(null) }
    var retry by remember(query) { mutableIntStateOf(0) }
    var more by remember(query) { mutableStateOf(false) }
    var loaded by remember(query) { mutableStateOf(false) }
    var issue by remember(query) { mutableStateOf<StoreIssue?>(null) }
    val revision = DeviceStore.taskContentChanges.collectAsState().value
    var loadedRevision by remember(query) { mutableStateOf<Long?>(null) }
    LaunchedEffect(query, cursor, retry, revision) {
        issue = null
        try {
            val boundary = cursor
            val append = boundary != null && loadedRevision == revision && rows.lastOrNull()?.task?.pageCursor == boundary
            val result = store.localTaskSummaries(boundary, 21, query, includeEarlier = !append)
            if (DeviceStore.taskContentChanges.value != revision) return@LaunchedEffect
            val earlier = if (append) rows else result.earlier
            if (requestedPage != null && requestedPage == boundary) {
                // The old footer becomes the first new row. Keep that row in view after layout.
                val footer = position.scroll.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "load_more" }
                if (footer != null && result.page.isNotEmpty()) {
                    val headerCount = footer.index - rows.size
                    position.scroll.requestScrollToItem(headerCount + earlier.size)
                }
                requestedPage = null
            }
            rows = earlier + result.page.take(20)
            loadedRevision = revision
            more = result.page.size > 20
            loaded = true
        } catch (failure: StoreFailure) {
            rows = emptyList()
            loaded = false
            more = false
            loadedRevision = null
            issue = failure.issue
        }
    }
    if (!loaded && issue == null) {
        Text(stringResource(R.string.task_loading), modifier.padding(RianMargin))
        return
    }
    LazyColumn(modifier, state = position.scroll, contentPadding = PaddingValues(RianMargin), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { NextTaskReminder(store, open, reviews) }
        item { ReminderNoticeSettings() }
        item { Button(onClick = create) { Text(stringResource(R.string.task_new)) } }
        item { TextSearchField(searchDraft, query, issue == null, "Search instructions or full task ID", "Search Tasks", search) }
        if (loaded && rows.isEmpty()) item { Text(if (query.isEmpty()) stringResource(R.string.task_empty) else "No matching tasks") }
        items(rows, key = { it.task.taskId }) { row ->
            val task = row.task
            OutlinedButton(onClick = { open(task.taskId) }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(4.dp)) {
                    Text(task.currentInstruction, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    taskSummaryLabel(row.summaryStatus)?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
                }
            }
        }
        issue?.let { item { StorageError(it) { retry++ } } }
        if (more && issue == null) item(key = "load_more") {
            TextButton(onClick = {
                requestedPage = rows.last().task.pageCursor
                position.cursor = requestedPage
            }) { Text(stringResource(R.string.memory_load_more)) }
        }
    }
}

@Composable
private fun TaskStatus(task: DraftTask) {
    Text(stringResource(if (task.cancelledAt == null) R.string.task_pending else R.string.task_cancelled),
        style = MaterialTheme.typography.labelMedium)
}

@Composable
private fun CreateTask(store: DeviceStore, modifier: Modifier, created: (DraftTask) -> Unit) {
    val instruction = remember { TextFieldState() }
    val chosen = remember { mutableStateMapOf<String, Int>() }
    var checking by remember { mutableStateOf<Map<String, Int>?>(null) }
    val activity = LocalActivity.current as DraftTaskActivity
    val searchDraft = remember { TextFieldState() }
    var query by remember { mutableStateOf("") }
    val requestId = remember { UUID.randomUUID() }
    val scope = rememberCoroutineScope()
    var records by remember { mutableStateOf(emptyList<TaskSourceCandidate>()) }
    var pageStart by remember { mutableIntStateOf(0) }
    var hasMore by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var loaded by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<Int?>(null) }
    fun filter(term: String) {
        query = term
        records = emptyList()
        pageStart = 0
        hasMore = false
        loaded = false
        message = null
        reload++
    }
    val revision = DeviceStore.memoryContentChanges.collectAsState().value
    var loadedRevision by remember(query) { mutableStateOf<Long?>(null) }
    LaunchedEffect(pageStart, query, reload, revision) {
        try {
            val offset = if (loadedRevision == revision && records.size == pageStart) pageStart else 0
            val count = pageStart - offset + 20
            val result = store.localTaskSources(query, offset, count + 1)
            if (DeviceStore.memoryContentChanges.value != revision) return@LaunchedEffect
            val page = result.take(count)
            records = if (offset == 0) page else records + page
            hasMore = result.size > count
            loadedRevision = revision
            loaded = true
        } catch (failure: StoreFailure) {
            records = emptyList()
            hasMore = false
            loaded = false
            loadedRevision = null
            message = failure.issue.messageResource()
        }
    }
    checking?.let { snapshot ->
        SelectedTaskSources(snapshot, message?.let { stringResource(it) }.orEmpty(), contentRevision = revision, read = { id ->
            try {
                store.getMemory(UUID.fromString(id)) { requireDeviceUnlocked(activity) }
                    .let { SelectedSourceText(it.revision, it.content) }
            } catch (failure: MemoryFailure) {
                if (failure.issue != MemoryIssue.NOT_FOUND) throw failure
                null
            }
        }, apply = { updated ->
            chosen.clear()
            chosen.putAll(updated)
            checking = null
            filter(query)
        }, close = { checking = null; message = null })
    }
    val text = instruction.text.toString().trim()
    val tooLong = text.toByteArray().size > MAX_MEMORY_BYTES
    LazyColumn(modifier, contentPadding = PaddingValues(RianMargin), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            OutlinedTextField(state = instruction, label = { Text(stringResource(R.string.task_requirement)) },
                modifier = Modifier.fillMaxWidth(), enabled = !saving, isError = tooLong,
                colors = RianDefaults.textFieldColors(), keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                inputTransformation = InputTransformation { if (length > MAX_MEMORY_BYTES) revertAllChanges() })
        }
        if (tooLong) item { Text(stringResource(R.string.memory_invalid), color = MaterialTheme.colorScheme.error) }
        item {
            MemorySearch(searchDraft, query, saving || !loaded || message != null, ::filter) {
                searchDraft.clearText()
                filter("")
            }
        }
        item {
            Text(stringResource(R.string.task_sources, chosen.size, MAX_TASK_SOURCES))
            if (chosen.isNotEmpty()) TextButton(enabled = !saving, onClick = { checking = chosen.toMap() }) {
                Text("Verify Selected Notes")
            }
        }
        item {
            Button(enabled = !saving && chosen.isNotEmpty() && text.isNotEmpty() && !tooLong && message == null, onClick = {
                if (!saving) {
                    saving = true
                    val selection = chosen.map { (id, revision) -> SelectedVersion(id, revision) }
                    scope.launch {
                        try {
                            created(store.createLocalTask(requestId, text, selection))
                        } catch (failure: StoreFailure) {
                            message = failure.issue.messageResource()
                        } catch (_: MemoryFailure) {
                            message = R.string.task_changed
                            checking = chosen.toMap()
                        } finally {
                            saving = false
                        }
                    }
                }
            }) { Text(stringResource(R.string.task_create)) }
        }
        message?.let {
            item {
                Text(stringResource(it), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { filter(query) }) { Text("Reload Notes") }
            }
        }
        if (loaded && records.isEmpty()) item {
            Text(stringResource(if (query.isEmpty()) R.string.no_memory else R.string.memory_no_matches))
        }
        items(records, key = { it.memoryId }) { record ->
            val selectedRevision = chosen[record.memoryId]
            val checked = selectedRevision != null
            Column {
                Row(Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Checkbox,
                    enabled = !saving && (checked || chosen.size < MAX_TASK_SOURCES),
                    onValueChange = { if (it) chosen[record.memoryId] = record.revision else chosen.remove(record.memoryId) }
                ).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked, onCheckedChange = null)
                    Column(Modifier.padding(start = 12.dp)) {
                        if (record.related) Text("Related note", style = MaterialTheme.typography.labelMedium)
                        Text(record.excerpt, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (selectedRevision != null && selectedRevision != record.revision) {
                    Text(stringResource(R.string.task_reselect_version, selectedRevision, record.revision),
                        style = MaterialTheme.typography.bodySmall)
                    TextButton(enabled = !saving, onClick = { chosen[record.memoryId] = record.revision }) {
                        Text(stringResource(R.string.task_use_current_version))
                    }
                }
            }
        }
        if (hasMore) {
            item {
                TextButton(enabled = loaded && !saving && message == null, onClick = {
                    loaded = false
                    pageStart = records.size
                }) { Text(stringResource(R.string.memory_load_more)) }
            }
        }
    }
}

private data class TaskDraftReview(val id: String, val content: String, val session: Int)

@Composable
private fun TaskDetails(store: DeviceStore, id: String, modifier: Modifier) {
    var snapshot by remember(id) { mutableStateOf<TaskSnapshot?>(null) }
    val detail = snapshot?.detail
    var retry by remember { mutableIntStateOf(0) }
    var issue by remember { mutableStateOf<StoreIssue?>(null) }
    val activity = LocalActivity.current as DraftTaskActivity
    var reviewing by remember(id) { mutableStateOf<TaskDraftReview?>(null) }
    var editing by remember(id) { mutableStateOf<DraftTask?>(null) }
    var cancelling by remember(id) { mutableStateOf<DraftTask?>(null) }
    var revisionConflict by remember(id) { mutableStateOf(false) }
    var draftChanged by remember(id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val revision by DeviceStore.reminderChanges.collectAsState()
    val contentRevision by DeviceStore.taskContentChanges.collectAsState()
    LaunchedEffect(id, retry, revision, contentRevision) {
        issue = null
        try {
            val updated = store.localTaskSnapshot(id)
            val fresh = updated.detail
            if (reviewing?.let { it.id != fresh.draft?.draftId } == true) {
                reviewing = null
                draftChanged = true
            }
            snapshot = updated
        } catch (failure: StoreFailure) {
            snapshot = null
            reviewing = null
            editing = null
            cancelling = null
            issue = failure.issue
        }
    }
    fun submit(original: DraftTask, change: TaskChange) {
        val session = activity.session
        scope.launch {
            try {
                val context = currentCoroutineContext()
                store.changeLocalTask(UUID.fromString(original.taskId), original.instructionRevision, change) {
                    context.ensureActive()
                    if (!activity.ownsForegroundSession(session)) throw MemoryFailure(MemoryIssue.CONFLICT)
                }
                retry++
            } catch (_: MemoryFailure) {
                revisionConflict = true
                retry++
            } catch (failure: StoreFailure) {
                snapshot = null
                issue = failure.issue
            }
        }
    }
    editing?.let { original ->
        EditTaskInstructionDialog(original.currentInstruction, dismiss = { editing = null }) { value ->
            editing = null
            submit(original, TaskChange.Revise(value))
        }
    }
    cancelling?.let { original ->
        ConfirmTaskCancellation(original.currentInstruction, dismiss = { cancelling = null }) {
            cancelling = null
            submit(original, TaskChange.Cancel)
        }
    }
    reviewing?.let { preview ->
        val saved = snapshot?.detail?.draft?.takeIf { it.draftId == preview.id }?.savedMemoryId
        MemoryReviewDialog(initialText = preview.content, originalRevision = null, savedMemoryId = saved, save = { edited ->
            val context = currentCoroutineContext()
            store.saveLocalDraft(UUID.fromString(id), UUID.fromString(preview.id), edited) {
                context.ensureActive()
                if (!activity.ownsForegroundSession(preview.session)) throw MemoryFailure(MemoryIssue.CONFLICT)
            }
        }, saved = { reviewing = null; retry++ }, dismiss = { reviewing = null }, invalidated = {
            reviewing = null
            draftChanged = true
            retry++
        })
    }
    LazyColumn(modifier, contentPadding = PaddingValues(RianMargin), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        issue?.let { item { StorageError(it) { retry++ } } }
        detail?.let { current ->
            item {
                Text(current.task.currentInstruction, style = MaterialTheme.typography.titleMedium)
                when {
                    current.task.cancelledAt != null -> TaskStatus(current.task)
                    current.sources.any { it.content == null } -> Text("Selected sources changed")
                    snapshot?.savedMemoryDeleted == true -> Text(SAVED_MEMORY_DELETED)
                    current.draft?.savedMemoryId != null -> Text("Draft saved as memory")
                    current.draft != null -> Text("Draft ready for review")
                    else -> TaskStatus(current.task)
                }
                Text(stringResource(R.string.task_id, id), style = MaterialTheme.typography.bodySmall)
                if (revisionConflict) Text("Instructions or task status changed. Review the current task.")
                if (current.task.cancelledAt == null) OutlinedButton(onClick = {
                    revisionConflict = false
                    editing = current.task
                }) { Text("Edit Instructions") }
            }
            item {
                if (current.task.cancelledAt == null) TaskReminderControls(store, current.task) { retry++ }
                else CalendarReviewControls(store, current.task, null)
            }
            if (draftChanged) item { Text("Draft status changed. Review the current task.") }
            current.draft?.let { draft -> item {
                Text("Generated Draft", style = MaterialTheme.typography.titleSmall)
                CitedDraftText(draft.draftId, draft.content, current.sources.size, readSources = {
                    val fresh = store.localTaskDetail(id)
                    fresh.sources.takeIf { fresh.draft?.draftId == draft.draftId }?.map {
                        CitedNote(it.memoryId, it.revision.toLong(), it.content)
                    }
                }, refresh = { retry++ })
                if (draft.savedMemoryId != null) SavedTaskMemory(draft.draftId, draft.savedMemoryId, snapshot?.savedMemoryDeleted == true, contentRevision) {
                    val currentDraft = store.localTaskDetail(id).draft
                    if (currentDraft?.draftId != draft.draftId || currentDraft.savedMemoryId != draft.savedMemoryId) null
                    else try {
                        val record = store.getMemory(UUID.fromString(draft.savedMemoryId)) { requireDeviceUnlocked(activity) }
                        SavedMemoryText(record.revision, record.content)
                    } catch (failure: MemoryFailure) {
                        if (failure.issue != MemoryIssue.NOT_FOUND) throw failure
                        null
                    }
                }
                else OutlinedButton(onClick = {
                    draftChanged = false
                    reviewing = TaskDraftReview(draft.draftId, draft.content, activity.session)
                }) { Text("Review & Save as Memory") }
            } }
            item { MailDraftControls(store, current) { retry++ } }
            itemsIndexed(current.sources, key = { _, source -> source.memoryId }) { index, source ->
                TaskSourceText(index, source)
            }
            if (current.task.cancelledAt == null) item {
                OutlinedButton(onClick = {
                    revisionConflict = false
                    cancelling = current.task
                }) { Text(stringResource(R.string.task_cancel)) }
            }
        }
    }
}

@Composable
internal fun TaskSourceText(index: Int, source: SourceDetail) {
    Column {
        Text("[${index + 1}] " + stringResource(R.string.task_source, source.memoryId, source.revision),
            style = MaterialTheme.typography.labelMedium)
        Text(source.content ?: source.currentRevision?.let { stringResource(R.string.task_source_changed, it) }
            ?: stringResource(R.string.task_source_deleted))
    }
}
