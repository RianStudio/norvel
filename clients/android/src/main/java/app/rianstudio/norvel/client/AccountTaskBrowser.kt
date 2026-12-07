package app.rianstudio.norvel.client

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.google.gson.JsonObject
import com.rianstudio.designsystem.theme.RianDefaults
import com.rianstudio.designsystem.theme.RianMargin
import com.rianstudio.designsystem.theme.RianType
import com.rianstudio.designsystem.theme.rianSegmentShape
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.rianstudio.norvel.core.account.AccountApi
import app.rianstudio.norvel.core.account.AccountMemoryKeys
import app.rianstudio.norvel.core.reminders.reviewDue
import app.rianstudio.norvel.core.reminders.reviewTime
import app.rianstudio.norvel.core.search.TextSearchField
import app.rianstudio.norvel.core.tasks.CitedDraftText
import app.rianstudio.norvel.core.tasks.CitedNote
import app.rianstudio.norvel.core.tasks.ConfirmTaskCancellation
import app.rianstudio.norvel.core.tasks.EditTaskInstructionDialog
import app.rianstudio.norvel.core.tasks.SAVED_MEMORY_DELETED
import app.rianstudio.norvel.core.tasks.SavedMemoryText
import app.rianstudio.norvel.core.tasks.SavedTaskMemory
import app.rianstudio.norvel.core.tasks.taskSummaryLabel
import app.rianstudio.norvel.core.ui.NorvelHeroCard
import app.rianstudio.norvel.core.ui.NorvelListDetailPane
import app.rianstudio.norvel.core.ui.NorvelStatusBanner
import app.rianstudio.norvel.core.ui.NorvelWindowClass

private data class TaskRow(val id: String, val instruction: String, val state: String, val revision: Int?, val summaryStatus: String?, val generating: Boolean)
internal data class TaskSource(val id: String, val revision: Long, val current: Long?, val content: String?)
private data class ReviewRow(val id: String, val instruction: String, val due: Long)
private data class GeneratedDraft(val id: String, val content: String, val canSave: Boolean, val savedId: String?, val savedMemoryDeleted: Boolean)
private sealed interface TaskListView {
    data object Loading : TaskListView
    data class Failed(val message: String) : TaskListView
    data class Page(val items: List<TaskRow>, val next: String?, val supportsReviews: Boolean, val supportsSearch: Boolean,
        val supportsIdSearch: Boolean) : TaskListView
    data class Reviews(val items: List<ReviewRow>, val next: String?) : TaskListView
}

private sealed interface TaskDetailView {
    data object Loading : TaskDetailView
    data class Failed(val message: String) : TaskDetailView
    data class Detail(val row: TaskRow, val sources: List<TaskSource>, val draft: GeneratedDraft?, val progress: String?,
        val supportsReminder: Boolean, val reminder: AccountReminder?, val runId: String?) : TaskDetailView
}

private fun TaskListView.hasRunningGeneration() = this is TaskListView.Page && items.any { it.generating }
private fun TaskDetailView.hasRunningGeneration() = this is TaskDetailView.Detail && progress == "generating"

private fun JsonObject.id(field: String) = str(field).also { require(UUID.fromString(it).toString() == it) }

private fun JsonObject.boundedText(field: String) = str(field).also {
    require(it.isNotBlank() && it.encodeToByteArray().size <= 4096)
}

private fun JsonObject.savedMemoryDeleted() = get("saved_memory_deleted")?.let {
    it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && it.asBoolean
} == true

private fun JsonObject.taskRow() = TaskRow(id("task_id"), boundedText("instruction"),
    str("state").also { require(it == "pending" || it == "cancelled") },
    if (has("instruction_revision")) integer("instruction_revision").also { require(it in 1..Int.MAX_VALUE) }.toInt() else null,
    get("summary_status")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.let {
        if (it == "saved" && savedMemoryDeleted()) "saved_deleted" else it
    }, get("generating")?.let { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && it.asBoolean } == true)

private suspend fun AccountMemoryCommands.tasks(cursor: String?, query: String): TaskListView.Page {
    val result = call("task.list", JsonObject().apply {
        cursor?.let { addProperty("cursor", it) }
        if (query.isNotEmpty()) addProperty("query", query)
    })
    val rows = result.getAsJsonArray("items").map { it.asJsonObject.taskRow() }
    require(rows.size <= 10 && rows.distinctBy { it.id }.size == rows.size)
    val next = if (result.get("next_cursor").isJsonNull) null else result.str("next_cursor").also {
        require(rows.size == 10 && it.isNotBlank() && it != cursor && it.length <= 64)
    }
    val supportsReviews = result.get("supports_reminder_list")?.let { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && it.asBoolean } == true
    val supportsSearch = result.get("supports_search")?.let { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && it.asBoolean } == true
    require(query.isEmpty() || supportsSearch)
    val supportsIdSearch = result.get("supports_task_id_search")?.let { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && it.asBoolean } == true
    return TaskListView.Page(rows, next, supportsReviews, supportsSearch, supportsIdSearch)
}

private suspend fun AccountMemoryCommands.reviews(cursor: String?): TaskListView.Reviews {
    val result = call("task.reminder.list", JsonObject().apply { cursor?.let { addProperty("cursor", it) } })
    val rows = result.getAsJsonArray("items").map { element ->
        val row = element.asJsonObject
        ReviewRow(row.id("task_id"), row.boundedText("instruction"), row.integer("due_at").also { require(it > 0) })
    }
    require(rows.size <= 10 && rows.distinctBy { it.id }.size == rows.size)
    require(rows.zipWithNext().all { (a, b) -> a.due < b.due || (a.due == b.due && a.id < b.id) })
    if (cursor != null && rows.isNotEmpty()) {
        val due = cursor.substringBefore(':').toLong()
        val first = rows.first()
        require(first.due > due || (first.due == due && first.id > cursor.substringAfter(':')))
    }
    val next = if (result.get("next_cursor").isJsonNull) null else result.str("next_cursor").also {
        require(rows.size == 10 && it != cursor && it == "${rows.last().due}:${rows.last().id}")
    }
    return TaskListView.Reviews(rows, next)
}

private suspend fun AccountMemoryCommands.task(id: String): TaskDetailView.Detail {
    val result = call("task.get", JsonObject().apply { addProperty("task_id", id) })
    val row = result.taskRow()
    require(row.id == id)
    val sources = result.getAsJsonArray("sources").map { element ->
        val item = element.asJsonObject
        val revision = item.integer("revision")
        val current = if (item.get("current_revision").isJsonNull) null else item.integer("current_revision")
        require(revision in 1..Int.MAX_VALUE && (current == null || current in revision..Int.MAX_VALUE.toLong()))
        val content = if (item.get("content").isJsonNull) null else item.boundedText("content")
        require((content != null) == (current == revision))
        TaskSource(item.id("memory_id"), revision, current, content)
    }
    require(sources.size in 1..16 && sources.distinctBy { it.id }.size == sources.size)
    val draft = result.get("draft")?.takeUnless { it.isJsonNull }?.asJsonObject?.let {
        val draftId = it.id("draft_id")
        require(row.state == "pending" && sources.all { source -> source.content != null })
        val savedId = if (it.get("saved_memory_id")?.isJsonNull == false) it.id("saved_memory_id") else null
        GeneratedDraft(draftId, it.boundedText("content"), it.has("saved_memory_id"), savedId, savedId != null && it.savedMemoryDeleted())
    }
    val progress = result.get("progress")?.let { result.str("progress") }
    val reminder = result.get("reminder")?.takeUnless { it.isJsonNull }?.asJsonObject?.accountReminder()
    val runId = if (result.has("run_id")) result.id("run_id").also {
        require(row.state == "pending" && progress == "generating")
    } else null
    return TaskDetailView.Detail(row, sources, draft, progress, result.has("reminder"), reminder, runId)
}

private enum class TaskAction(val operation: String) { REVISE("task.revise"), CANCEL("task.cancel") }
private data class ConfirmedChange(val action: TaskAction, val row: TaskRow, val text: String)

private suspend fun AccountMemoryCommands.applyChange(change: ConfirmedChange) {
    val result = call(change.action.operation, JsonObject().apply {
        addProperty("task_id", change.row.id)
        addProperty("expected_revision", checkNotNull(change.row.revision))
        if (change.action == TaskAction.REVISE) addProperty("instruction", change.text)
    }).taskRow()
    require(result.id == change.row.id)
    when (change.action) {
        TaskAction.CANCEL -> require(result.state == "cancelled")
        TaskAction.REVISE -> require(result.state == "pending" && result.instruction == change.text)
    }
}

@Composable
private fun TaskActions(row: TaskRow, submit: (ConfirmedChange) -> Unit) {
    var action by remember(row) { mutableStateOf<TaskAction?>(null) }
    OutlinedButton(onClick = { action = TaskAction.REVISE }) { Text("修改整理要求") }
    TextButton(onClick = { action = TaskAction.CANCEL }) { Text("取消此任务") }
    val selected = action ?: return
    val dismiss = { action = null }
    if (selected == TaskAction.REVISE) {
        EditTaskInstructionDialog(row.instruction, dismiss) { value ->
            dismiss()
            submit(ConfirmedChange(selected, row, value))
        }
    } else ConfirmTaskCancellation(row.instruction, dismiss) {
        dismiss()
        submit(ConfirmedChange(selected, row, row.instruction))
    }
}

@Composable
internal fun AccountTaskBrowser(
    api: AccountApi,
    keys: AccountMemoryKeys,
    device: UUID,
    windowClass: NorvelWindowClass = NorvelWindowClass.COMPACT,
    reviewsOnly: Boolean = false,
    sectionControls: @Composable () -> Unit = {},
    emptyDetail: @Composable () -> Unit = {},
    initialTaskId: String? = null,
    initialTaskGeneration: Int = 0,
    initialTasks: List<CachedTaskItem>? = null,
    initialReviews: List<CachedReviewItem>? = null,
    onTasksLoaded: (List<CachedTaskItem>) -> Unit = {},
    onReviewsLoaded: (List<CachedReviewItem>) -> Unit = {},
    onStateChanged: (hasDetail: Boolean, onBack: (() -> Unit)?, onRefresh: () -> Unit) -> Unit = { _, _, _ -> },
    close: () -> Unit = {},
) {
    val searchDraft = remember { TextFieldState() }
    var query by remember { mutableStateOf("") }
    val taskPages = remember { mutableStateListOf<String>() }
    val cursor = taskPages.lastOrNull()
    var taskId by remember { mutableStateOf(initialTaskId) }
    val reviewPages = remember { mutableStateListOf<String>() }
    val reviewCursor = reviewPages.lastOrNull()
    var creating by remember { mutableStateOf(false) }
    var activeCommands by remember(api, keys, device) { mutableStateOf<AccountMemoryCommands?>(null) }
    var queued by remember { mutableStateOf<ConfirmedChange?>(null) }
    var listRetry by remember { mutableIntStateOf(0) }
    var detailRetry by remember { mutableIntStateOf(0) }
    LaunchedEffect(initialTaskId, initialTaskGeneration) {
        if (initialTaskId != null && initialTaskGeneration > 0) {
            taskId = initialTaskId
            listRetry++
            detailRetry++
        }
    }
    var listView by remember(api, keys, device, cursor, reviewsOnly, reviewCursor, query, listRetry) {
        mutableStateOf<TaskListView>(TaskListView.Loading)
    }
    var detailView by remember(api, keys, device, taskId, detailRetry) {
        mutableStateOf<TaskDetailView>(TaskDetailView.Loading)
    }

    val back: () -> Unit = {
        when {
            taskId != null -> taskId = null
            reviewsOnly && reviewCursor != null -> reviewPages.removeLastOrNull()
            !reviewsOnly && cursor != null -> taskPages.removeLastOrNull()
            else -> close()
        }
    }
    val refreshAll: () -> Unit = {
        if (reviewsOnly) reviewPages.clear()
        if (listView is TaskListView.Failed && !reviewsOnly && query.isEmpty()) taskPages.clear()
        listRetry++
        if (taskId != null) detailRetry++
    }
    BackHandler(enabled = taskId != null || reviewCursor != null || cursor != null) { back() }
    LaunchedEffect(taskId, reviewCursor, cursor, reviewsOnly) {
        val backAction: (() -> Unit)? = when {
            taskId != null -> ({ taskId = null })
            reviewsOnly && reviewCursor != null -> ({ reviewPages.removeLastOrNull() })
            !reviewsOnly && cursor != null -> ({ taskPages.removeLastOrNull() })
            else -> null
        }
        onStateChanged(taskId != null, backAction, refreshAll)
    }

    LaunchedEffect(api, keys, device, cursor, reviewsOnly, reviewCursor, query, listRetry) {
        try {
            val grant = withContext(Dispatchers.IO) { api.openMemory(device, keys.publicKey) }
            val commands = AccountMemoryCommands(api, keys, grant)
            suspend fun readList(): TaskListView = if (reviewsOnly) commands.reviews(reviewCursor) else commands.tasks(cursor, query)
            suspend fun checkGrant() {
                check(withContext(Dispatchers.IO) { api.currentMemory(grant.id) } == grant)
            }
            val loaded = readList()
            checkGrant()
            activeCommands = commands
            listView = loaded
            if (!reviewsOnly && cursor == null && query.isEmpty() && loaded is TaskListView.Page) {
                onTasksLoaded(
                    loaded.items.map {
                        CachedTaskItem(it.id, it.instruction, it.state, it.revision, it.summaryStatus, it.generating)
                    },
                )
            } else if (reviewsOnly && reviewCursor == null && loaded is TaskListView.Reviews) {
                onReviewsLoaded(loaded.items.map { CachedReviewItem(it.id, it.instruction, it.due) })
            }
            coroutineScope {
                if (loaded.hasRunningGeneration()) launch {
                    var latest = loaded
                    while (latest.hasRunningGeneration()) {
                        delay(4_000)
                        if (creating) continue
                        latest = readList()
                        checkGrant()
                        listView = latest
                    }
                }
                while (true) {
                    delay(4_000)
                    checkGrant()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ProtocolFailure) {
            if (failure.code !in setOf("CONFLICT", "NOT_FOUND")) {
                searchDraft.clearText()
                query = ""
            }
            creating = false
            activeCommands = null
            listView = TaskListView.Failed(when (failure.code) {
                "NOT_FOUND" -> "当前账号中找不到这项任务。"
                "CONFLICT" -> "整理要求或任务状态已改变，请刷新后再操作。"
                "DEVICE_LOCKED" -> "请先解锁设备，再刷新任务。"
                else -> "设备未能返回任务，请刷新重试。"
            })
        } catch (_: Exception) {
            searchDraft.clearText()
            query = ""
            creating = false
            activeCommands = null
            listView = TaskListView.Failed("等待设备。请确认设备在线并已登录后刷新。")
        }
    }

    LaunchedEffect(api, keys, device, taskId, detailRetry) {
        val id = taskId ?: return@LaunchedEffect
        val submission = queued
        queued = null
        try {
            val grant = withContext(Dispatchers.IO) { api.openMemory(device, keys.publicKey) }
            val commands = AccountMemoryCommands(api, keys, grant)
            if (submission != null) {
                commands.applyChange(submission)
                listRetry++
            }
            suspend fun checkGrant() {
                check(withContext(Dispatchers.IO) { api.currentMemory(grant.id) } == grant)
            }
            val loaded = commands.task(id)
            checkGrant()
            activeCommands = commands
            detailView = loaded
            coroutineScope {
                if (loaded.hasRunningGeneration()) launch {
                    var latest = loaded
                    while (latest.hasRunningGeneration()) {
                        delay(4_000)
                        if (creating) continue
                        latest = commands.task(id)
                        checkGrant()
                        detailView = latest
                    }
                }
                while (true) {
                    delay(4_000)
                    checkGrant()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ProtocolFailure) {
            detailView = TaskDetailView.Failed(when (failure.code) {
                "NOT_FOUND" -> "当前账号中找不到这项任务。"
                "CONFLICT" -> "整理要求或任务状态已改变，请刷新后再操作。"
                "DEVICE_LOCKED" -> "请先解锁设备，再刷新任务。"
                else -> "设备未能返回任务，请刷新重试。"
            })
        } catch (_: Exception) {
            detailView = TaskDetailView.Failed(if (submission == null) "等待设备。请确认设备在线并已登录后刷新。"
                else "未能核对设备上的任务状态。请刷新查看结果。")
        }
    }

    val commands = activeCommands
    if (creating && commands != null) {
        CreateAccountTask(
            commands = commands,
            dismiss = { creating = false; listRetry++ },
            created = { id ->
                creating = false
                taskId = id
                listRetry++
                detailRetry++
            },
        )
    }

    NorvelListDetailPane(
        windowClass = windowClass,
        hasSelection = taskId != null,
        listPane = {
            val horizontal = if (windowClass == NorvelWindowClass.COMPACT) RianMargin else 16.dp
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = horizontal, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                sectionControls()
                val heroCount = when (val lv = listView) {
                    is TaskListView.Page -> lv.items.size.toString()
                    is TaskListView.Reviews -> lv.items.size.toString()
                    else -> "—"
                }
                val heroTitle = if (reviewsOnly) "待复查任务" else "整理任务"
                val heroSupporting = when (val lv = listView) {
                    is TaskListView.Reviews -> {
                        val dueCount = lv.items.count { reviewDue(it.due) }
                        "当前页有 $dueCount 项已到复查时间；打开可设置时间或审阅草稿。"
                    }
                    else -> "勾选已保存的加密笔记，整理草稿并设置复查提醒。"
                }
                NorvelHeroCard(
                    title = heroTitle,
                    metricValue = heroCount,
                    metricUnit = if (heroCount == "—") null else "项",
                    supporting = heroSupporting,
                    actionLabel = "从笔记创建整理任务",
                    actionEnabled = commands != null,
                    onAction = { creating = true },
                )
                when (val current = listView) {
                    TaskListView.Loading -> {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = RianDefaults.progress)
                        if (reviewsOnly && reviewCursor == null && initialReviews?.isNotEmpty() == true) {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                initialReviews.forEachIndexed { index, row ->
                                    val shape = rianSegmentShape(index, initialReviews.size)
                                    Surface(
                                        modifier = Modifier.fillMaxWidth().clip(shape).clickable(role = Role.Button) { taskId = row.id },
                                        shape = shape,
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    ) {
                                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(row.instruction, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                            Text(
                                                (if (reviewDue(row.due)) "已到期 · " else "待复查 · ") + reviewTime(row.due),
                                                style = MaterialTheme.typography.labelMedium,
                                                color = if (reviewDue(row.due)) MaterialTheme.colorScheme.error
                                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        } else if (!reviewsOnly && cursor == null && query.isEmpty() && initialTasks?.isNotEmpty() == true) {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                initialTasks.forEachIndexed { index, task ->
                                    val shape = rianSegmentShape(index, initialTasks.size)
                                    Surface(
                                        modifier = Modifier.fillMaxWidth().clip(shape).clickable(role = Role.Button) { taskId = task.id },
                                        shape = shape,
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    ) {
                                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(task.instruction, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                            taskSummaryLabel(if (task.state == "cancelled") "cancelled" else task.summaryStatus)?.let {
                                                Text(
                                                    it,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    is TaskListView.Failed -> NorvelStatusBanner(
                        current.message,
                        isError = true,
                        actionLabel = "刷新",
                        onAction = refreshAll,
                    )
                    is TaskListView.Reviews -> {
                        if (reviewCursor != null) {
                            TextButton(onClick = { reviewPages.removeLastOrNull() }, colors = RianDefaults.textButtonColors()) {
                                Text("上一页复查")
                            }
                        }
                        if (current.items.isEmpty()) {
                            NorvelStatusBanner(
                                if (reviewCursor == null) "此账号没有待复查的任务。" else "本页已没有待复查的任务。",
                                isError = false,
                            )
                        } else {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                current.items.forEachIndexed { index, row ->
                                    val shape = rianSegmentShape(index, current.items.size)
                                    val selected = windowClass != NorvelWindowClass.COMPACT && taskId == row.id
                                    Surface(
                                        modifier = Modifier.fillMaxWidth().clip(shape).clickable(role = Role.Button) { taskId = row.id },
                                        shape = shape,
                                        color = if (selected) MaterialTheme.colorScheme.secondaryContainer
                                            else MaterialTheme.colorScheme.surfaceContainerLow,
                                    ) {
                                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(row.instruction, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                            Text(
                                                (if (reviewDue(row.due)) "已到期 · " else "待复查 · ") + reviewTime(row.due),
                                                style = MaterialTheme.typography.labelMedium,
                                                color = if (reviewDue(row.due)) MaterialTheme.colorScheme.error
                                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        current.next?.let { next ->
                            OutlinedButton(
                                onClick = { if (reviewPages.lastOrNull() != next) reviewPages.add(next) },
                                colors = RianDefaults.outlinedButtonColors(),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) { Text("下一页复查") }
                        }
                    }
                    is TaskListView.Page -> {
                        if (taskPages.size > 1) {
                            TextButton(onClick = { taskPages.clear() }, colors = RianDefaults.textButtonColors()) {
                                Text("返回任务首页")
                            }
                        }
                        if (current.supportsSearch) {
                            TextSearchField(
                                searchDraft, query, true,
                                if (current.supportsIdSearch) "搜索整理要求或完整任务编号" else "搜索整理要求", "搜索任务",
                            ) {
                                query = it
                                taskPages.clear()
                                listRetry++
                            }
                        }
                        if (current.items.isEmpty()) {
                            NorvelStatusBanner(
                                when {
                                    cursor != null -> "本页已没有整理任务"
                                    query.isEmpty() -> "此账号还没有已归入的任务"
                                    else -> "没有匹配的任务"
                                },
                                isError = false,
                            )
                        } else {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                current.items.forEachIndexed { index, task ->
                                    val shape = rianSegmentShape(index, current.items.size)
                                    val selected = windowClass != NorvelWindowClass.COMPACT && taskId == task.id
                                    Surface(
                                        modifier = Modifier.fillMaxWidth().clip(shape).clickable(role = Role.Button) { taskId = task.id },
                                        shape = shape,
                                        color = if (selected) MaterialTheme.colorScheme.secondaryContainer
                                            else MaterialTheme.colorScheme.surfaceContainerLow,
                                    ) {
                                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(task.instruction, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                            if (task.generating) {
                                                Text(
                                                    "读取时正在生成草稿",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = RianDefaults.progress,
                                                )
                                            }
                                            taskSummaryLabel(if (task.state == "cancelled") "cancelled" else task.summaryStatus)?.let {
                                                Text(
                                                    it,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        current.next?.let { next ->
                            OutlinedButton(
                                onClick = { if (taskPages.lastOrNull() != next) taskPages.add(next) },
                                colors = RianDefaults.outlinedButtonColors(),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) { Text("下一页任务") }
                        }
                    }
                }
            }
        },
        detailPane = {
            val horizontal = if (windowClass == NorvelWindowClass.COMPACT) RianMargin else 24.dp
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = horizontal, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (val current = detailView) {
                    TaskDetailView.Loading -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = RianDefaults.progress)
                    is TaskDetailView.Failed -> NorvelStatusBanner(
                        current.message,
                        isError = true,
                        actionLabel = "刷新任务",
                        onAction = { detailRetry++ },
                    )
                    is TaskDetailView.Detail -> {
                        Surface(
                            Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                        ) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                SelectionContainer {
                                    Text(current.row.instruction, style = MaterialTheme.typography.titleMedium)
                                }
                                Text(
                                    when {
                                        current.row.state == "cancelled" -> "已取消"
                                        current.progress == "source_changed" -> "所选来源已变化"
                                        current.progress == "generating" -> "设备正在生成草稿"
                                        current.draft?.savedMemoryDeleted == true -> SAVED_MEMORY_DELETED
                                        current.draft?.savedId != null -> "草稿已存为记忆"
                                        current.draft != null -> "草稿待审阅"
                                        else -> "待整理"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (current.progress == "generating") RianDefaults.progress
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                SelectionContainer {
                                    Text("任务编号 ${current.row.id}", style = RianType.mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        current.runId?.let { run ->
                            commands?.let { cmd ->
                                StopTaskGeneration(cmd, current.row.id, current.row.instruction, run) {
                                    listRetry++
                                    detailRetry++
                                }
                            }
                        }
                        if (current.row.state == "pending" && current.row.revision != null) {
                            if (current.supportsReminder) commands?.let { cmd ->
                                AccountTaskReminder(cmd, current.row.id, current.row.instruction, current.row.revision, current.reminder) {
                                    reviewPages.clear()
                                    listRetry++
                                    detailRetry++
                                }
                            }
                            TaskActions(current.row) { change ->
                                reviewPages.clear()
                                queued = change
                                detailRetry++
                            }
                        }
                        current.draft?.let { draft ->
                            Surface(
                                Modifier.fillMaxWidth(),
                                shape = MaterialTheme.shapes.large,
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                            ) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text("生成的草稿", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    if (commands == null) {
                                        SelectionContainer { Text(draft.content) }
                                    } else {
                                        CitedDraftText(
                                            draft.id,
                                            draft.content,
                                            current.sources.size,
                                            readSources = {
                                                val fresh = commands.task(current.row.id)
                                                fresh.sources.takeIf { fresh.draft?.id == draft.id }?.map { CitedNote(it.id, it.revision, it.content) }
                                            },
                                            refresh = { detailRetry++ },
                                        )
                                    }
                                    if (commands != null && draft.savedId != null) {
                                        SavedTaskMemory(draft.id, draft.savedId, draft.savedMemoryDeleted) {
                                            try {
                                                val currentDraft = commands.task(current.row.id).draft
                                                if (currentDraft?.id != draft.id || currentDraft.savedId != draft.savedId || currentDraft.savedMemoryDeleted) null
                                                else commands.get(draft.savedId).let { SavedMemoryText(it.revision, it.content) }
                                            } catch (failure: ProtocolFailure) {
                                                if (failure.code != "NOT_FOUND") throw failure
                                                null
                                            }
                                        }
                                    } else if (commands != null && draft.canSave && draft.savedId == null) {
                                        ReviewAccountDraft(current.row.id, draft, commands) {
                                            listRetry++
                                            detailRetry++
                                        }
                                    }
                                }
                            }
                        }
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            current.sources.forEachIndexed { index, source ->
                                val shape = rianSegmentShape(index, current.sources.size)
                                Surface(
                                    Modifier.fillMaxWidth(),
                                    shape = shape,
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                ) {
                                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(
                                            "[${index + 1}] 来源 ${source.id} · 版本 ${source.revision}",
                                            style = RianType.mono,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        SelectionContainer {
                                            Text(source.content ?: source.current?.let { "来源已改为版本 $it" } ?: "来源已删除")
                                        }
                                    }
                                }
                            }
                        }
                        OutlinedButton(
                            onClick = { detailRetry++ },
                            colors = RianDefaults.outlinedButtonColors(),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) { Text("刷新任务") }
                    }
                }
            }
        },
        emptyDetail = emptyDetail,
    )
}

@Composable
private fun ReviewAccountDraft(taskId: String, draft: GeneratedDraft, commands: AccountMemoryCommands, refresh: () -> Unit) {
    var reviewing by remember(draft.id) { mutableStateOf(false) }
    OutlinedButton(onClick = { reviewing = true }) { Text("审阅并保存为记忆") }
    if (!reviewing) return
    val scope = rememberCoroutineScope()
    val field = remember(draft.id) { TextFieldState(draft.content) }
    var sending by remember { mutableStateOf(false) }
    var submitted by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf("") }
    var needsRefresh by remember { mutableStateOf(false) }
    val close = { reviewing = false; if (submitted != null || needsRefresh) refresh() }
    AlertDialog(
        onDismissRequest = close,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("保存为设备长期记忆") },
        text = {
            Column {
                if (!needsRefresh) OutlinedTextField(state = field, enabled = submitted == null, label = { Text("最终正文") },
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    inputTransformation = InputTransformation { if (length > 4096) revertAllChanges() })
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            if (!needsRefresh) Button(enabled = !sending && (submitted != null || validMemoryDraft(field.text) != null), onClick = {
                if (!sending && !needsRefresh) {
                    val finalText = submitted ?: validMemoryDraft(field.text) ?: return@Button
                    submitted = finalText
                    sending = true
                    error = ""
                    scope.launch {
                        try {
                            val result = commands.call("task.save", JsonObject().apply {
                                addProperty("task_id", taskId)
                                addProperty("content", finalText)
                            }, draft.id)
                            mutationReceipt(result, MemoryMutation.Create(finalText))
                            reviewing = false
                            refresh()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: ProtocolFailure) {
                            val reason = when (failure.code) {
                                "CONFLICT" -> "此次保存与设备上的记录冲突。"
                                "NOT_FOUND" -> "设备已找不到此次保存对应的记录。"
                                "REQUEST_EXPIRED" -> "此次保存的回执已过期。"
                                else -> null
                            }
                            if (reason != null) {
                                needsRefresh = true
                                submitted = null
                                field.clearText()
                            }
                            error = reason ?: "未能核对保存结果，可用原请求重试。"
                        } catch (_: Exception) {
                            error = "未收到保存回执，可用原请求重试。"
                        } finally {
                            sending = false
                        }
                    }
                }
            }) { Text(if (submitted == null) "确认写入记忆" else "核对保存结果") }
        },
        dismissButton = { TextButton(onClick = close) { Text(if (needsRefresh) "返回详情核对" else "返回详情") } },
    )
}
