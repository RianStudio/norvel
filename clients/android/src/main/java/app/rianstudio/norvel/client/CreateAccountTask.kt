package app.rianstudio.norvel.client

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.rianstudio.designsystem.theme.RianDefaults
import com.rianstudio.designsystem.theme.rianSegmentShape
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import app.rianstudio.norvel.core.search.TextSearchField
import app.rianstudio.norvel.core.tasks.SelectedSourceText
import app.rianstudio.norvel.core.tasks.SelectedTaskSources

internal data class SourceRef(val id: String, val revision: Int)
private data class NewTask(val id: String, val instruction: String, val refs: List<SourceRef>)
private data class CandidateRow(val id: String, val revision: Int, val text: String, val related: Boolean)
private data class CandidatePage(val rows: List<CandidateRow>, val nextCursor: String?, val nextOffset: Int?)

internal interface AccountTaskCreationGateway {
    suspend fun listMemories(cursor: String?, query: String): MemoryPage
    suspend fun searchSources(query: String, offset: Int): TaskSourcePage
    suspend fun getMemory(id: String): MemoryRecord
    suspend fun createTask(taskId: String, instruction: String, refs: List<SourceRef>)
}

internal fun AccountMemoryCommands.asTaskCreationGateway(): AccountTaskCreationGateway =
    object : AccountTaskCreationGateway {
        override suspend fun listMemories(cursor: String?, query: String) = list(cursor, query)

        override suspend fun searchSources(query: String, offset: Int) = taskSources(query, offset)

        override suspend fun getMemory(id: String) = get(id)

        override suspend fun createTask(taskId: String, instruction: String, refs: List<SourceRef>) {
            val result = call("task.create", JsonObject().apply {
                addProperty("task_id", taskId)
                addProperty("instruction", instruction)
                add("sources", JsonArray().apply {
                    refs.forEach { ref ->
                        add(JsonObject().apply {
                            addProperty("memory_id", ref.id)
                            addProperty("revision", ref.revision)
                        })
                    }
                })
            })
            require(result.str("task_id") == taskId)
        }
    }

@Composable
internal fun CreateAccountTask(commands: AccountMemoryCommands, dismiss: () -> Unit, created: (String) -> Unit) {
    val gateway = remember(commands) { commands.asTaskCreationGateway() }
    CreateAccountTask(gateway = gateway, dismiss = dismiss, created = created)
}

@Composable
internal fun CreateAccountTask(
    gateway: AccountTaskCreationGateway,
    dismiss: () -> Unit,
    created: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val instruction = remember { TextFieldState() }
    val searchDraft = remember { TextFieldState() }
    var query by remember { mutableStateOf("") }
    var supportsSearch by remember { mutableStateOf(false) }
    var supportsSourceSearch by remember { mutableStateOf(false) }
    val selected = remember { mutableStateMapOf<String, Int>() }
    var checking by remember { mutableStateOf<Map<String, Int>?>(null) }
    val id = remember { UUID.randomUUID().toString() }
    val pages = remember { mutableStateListOf<String>() }
    val offsets = remember { mutableStateListOf<Int>() }
    val cursor = pages.lastOrNull()
    val offset = offsets.lastOrNull() ?: 0
    val usingSourceSearch = query.isNotEmpty() && supportsSourceSearch
    var page by remember { mutableStateOf<CandidatePage?>(null) }
    var busy by remember { mutableStateOf(true) }
    var pending by remember { mutableStateOf<NewTask?>(null) }
    var error by remember { mutableStateOf("") }
    var reload by remember { mutableIntStateOf(0) }

    fun MemoryPage.toCandidatePage() = CandidatePage(
        rows = records.map { CandidateRow(it.id, it.revision, it.content, related = false) },
        nextCursor = next,
        nextOffset = null,
    )

    fun TaskSourcePage.toCandidatePage() = CandidatePage(
        rows = items.map { CandidateRow(it.id, it.revision, it.excerpt, it.related) },
        nextCursor = null,
        nextOffset = nextOffset,
    )

    LaunchedEffect(gateway, cursor, offset, query, reload) {
        var retrigger = false
        try {
            if (query.isNotEmpty() && supportsSourceSearch) {
                try {
                    page = gateway.searchSources(query, offset).toCandidatePage()
                } catch (failure: ProtocolFailure) {
                    if (failure.code == "UNKNOWN_OPERATION") {
                        supportsSourceSearch = false
                        if (offsets.isNotEmpty()) {
                            retrigger = true
                            offsets.clear()
                            return@LaunchedEffect
                        }
                        val fallback = gateway.listMemories(null, query)
                        supportsSearch = fallback.supportsSearch
                        page = fallback.toCandidatePage()
                    } else {
                        throw failure
                    }
                }
            } else {
                val result = gateway.listMemories(cursor, query)
                if (query.isEmpty()) {
                    supportsSearch = result.supportsSearch
                    supportsSourceSearch = result.supportsSourceSearch
                } else {
                    supportsSearch = result.supportsSearch
                }
                page = result.toCandidatePage()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ProtocolFailure) {
            error = if (failure.code == "DEVICE_LOCKED") "请先解锁设备，再重新加载笔记。" else "无法读取笔记，请重新加载。"
        } catch (_: Exception) {
            error = "无法读取笔记，请重新加载。"
        } finally {
            if (!retrigger) busy = false
        }
    }

    fun applyQuery(value: String) {
        busy = true
        page = null
        pages.clear()
        offsets.clear()
        query = value
    }

    checking?.let { snapshot ->
        key(gateway) {
            SelectedTaskSources(snapshot, error, read = { memoryId ->
                try {
                    gateway.getMemory(memoryId).let { SelectedSourceText(it.revision, it.content) }
                } catch (failure: ProtocolFailure) {
                    if (failure.code != "NOT_FOUND") throw failure
                    null
                }
            }, apply = { updated ->
                selected.clear()
                selected.putAll(updated)
                checking = null
                error = ""
                applyQuery(query)
                reload++
            }, close = { error = ""; checking = null })
        }
        return
    }

    val text = instruction.text.toString().trim()
    val editing = !busy && pending == null && error.isEmpty()
    val rows = page?.rows.orEmpty()
    val onLaterPage = if (usingSourceSearch) offsets.isNotEmpty() else cursor != null
    val canStepBack = if (usingSourceSearch) offsets.size > 1 else pages.size > 1

    AlertDialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("从笔记创建整理任务") },
        text = {
            Column(
                Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    state = instruction,
                    enabled = pending == null,
                    label = { Text("整理要求") },
                    colors = RianDefaults.textFieldColors(),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    inputTransformation = InputTransformation { if (length > 4096) revertAllChanges() },
                )
                Text("已选 ${selected.size} / 16 条笔记")
                if (selected.isNotEmpty()) {
                    TextButton(
                        enabled = editing,
                        colors = RianDefaults.textButtonColors(),
                        onClick = { checking = selected.toMap() },
                    ) { Text("核对已选笔记") }
                }
                if (supportsSearch || supportsSourceSearch) {
                    TextSearchField(searchDraft, query, editing, "搜索笔记正文", "搜索笔记", ::applyQuery)
                }
                if (busy) Text("正在与设备通信…")
                if (rows.isNotEmpty()) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        rows.forEachIndexed { index, row ->
                            val selectedRevision = selected[row.id]
                            val checked = selectedRevision != null
                            val shape = rianSegmentShape(index, rows.size)
                            Surface(
                                modifier = Modifier.fillMaxWidth().clip(shape),
                                shape = shape,
                                color = if (checked) MaterialTheme.colorScheme.secondaryContainer
                                    else MaterialTheme.colorScheme.surfaceContainerLow,
                            ) {
                                Column(
                                    Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .toggleable(
                                                value = checked,
                                                role = Role.Checkbox,
                                                enabled = editing && (checked || selected.size < 16),
                                                onValueChange = { isChecked ->
                                                    if (isChecked) selected[row.id] = row.revision
                                                    else selected.remove(row.id)
                                                },
                                            )
                                            .heightIn(min = 48.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Checkbox(checked = checked, onCheckedChange = null)
                                        Column(
                                            Modifier.padding(start = 12.dp),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            if (row.related) {
                                                Text(
                                                    "相关笔记",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.primary,
                                                )
                                            }
                                            Text(row.text, maxLines = 4, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                    if (selectedRevision != null && selectedRevision != row.revision) {
                                        Text(
                                            "已选版本 $selectedRevision，当前版本 ${row.revision}",
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                        TextButton(
                                            enabled = editing,
                                            colors = RianDefaults.textButtonColors(),
                                            onClick = { selected[row.id] = row.revision },
                                        ) { Text("采用版本 ${row.revision}") }
                                    }
                                }
                            }
                        }
                    }
                }
                if (page != null && rows.isEmpty()) Text(if (query.isEmpty()) "暂无可选笔记" else "没有匹配的笔记")
                page?.nextOffset?.let { next ->
                    TextButton(enabled = editing, colors = RianDefaults.textButtonColors(), onClick = {
                        if (offsets.lastOrNull() != next) {
                            busy = true
                            page = null
                            offsets.add(next)
                        }
                    }) { Text("下一页笔记") }
                }
                page?.nextCursor?.let { next ->
                    TextButton(enabled = editing, colors = RianDefaults.textButtonColors(), onClick = {
                        if (pages.lastOrNull() != next) {
                            busy = true
                            page = null
                            pages.add(next)
                        }
                    }) { Text("下一页笔记") }
                }
                if (canStepBack) {
                    TextButton(enabled = editing, colors = RianDefaults.textButtonColors(), onClick = {
                        busy = true
                        page = null
                        if (usingSourceSearch) offsets.removeLastOrNull() else pages.removeLastOrNull()
                    }) { Text("上一页笔记") }
                }
                if (onLaterPage) {
                    TextButton(enabled = editing, colors = RianDefaults.textButtonColors(), onClick = {
                        applyQuery(query)
                    }) { Text("返回笔记首页") }
                }
                if (error.isNotEmpty()) {
                    Text(error, color = MaterialTheme.colorScheme.error)
                    if (pending == null) {
                        TextButton(colors = RianDefaults.textButtonColors(), onClick = {
                            error = ""; applyQuery(query); reload++
                        }) { Text("重新加载笔记") }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy && (pending != null || (editing && selected.isNotEmpty() &&
                    text.isNotBlank() && text.encodeToByteArray().size <= 4096)),
                onClick = {
                    if (!busy) {
                        busy = true
                        error = ""
                        val task = pending ?: NewTask(id, text, selected.map { SourceRef(it.key, it.value) })
                        pending = task
                        scope.launch {
                            try {
                                gateway.createTask(task.id, task.instruction, task.refs)
                                created(task.id)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: ProtocolFailure) {
                                when (failure.code) {
                                    "CONFLICT", "NOT_FOUND" -> {
                                        pending = null
                                        error = "设备未确认此次创建，请核对来源或返回列表查看任务。"
                                        checking = selected.toMap()
                                    }
                                    "UNKNOWN_OPERATION" -> {
                                        pending = null
                                        error = "请更新设备端后创建任务。"
                                    }
                                    else -> error = "设备未能确认创建结果，可用原任务编号重试。"
                                }
                            } catch (_: Exception) {
                                error = "未收到创建回执，可用原任务编号重试或返回列表查看。"
                            } finally {
                                busy = false
                            }
                        }
                    }
                },
            ) { Text(if (pending == null) "创建任务" else "核对创建结果") }
        },
        dismissButton = {
            TextButton(onClick = dismiss, colors = RianDefaults.textButtonColors()) { Text("返回列表") }
        },
    )
}
