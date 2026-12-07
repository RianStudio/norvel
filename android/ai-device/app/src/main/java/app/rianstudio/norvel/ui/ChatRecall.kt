package app.rianstudio.norvel.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.rianstudio.designsystem.theme.RianDefaults
import java.text.BreakIterator
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import app.rianstudio.norvel.chat.Conversation
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.storage.Memory
import app.rianstudio.norvel.storage.SelectedVersion
import app.rianstudio.norvel.storage.requireDeviceUnlocked
import app.rianstudio.norvel.storage.validMemorySearch

private data class RecallApproval(val question: String, val records: List<Memory>, val epoch: Long)
private const val MAX_CANDIDATES = 8
private const val MAX_SEARCH_TERMS = 8
private val secureDialog = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)

@Composable
internal fun RecallSendControls(conversation: Conversation, store: DeviceStore, draft: TextFieldState, voiceBusy: Boolean) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val epoch by DeviceStore.memoryContentChanges.collectAsState()
    val view by conversation.view.collectAsState()
    val question = draft.text.toString()
    var enabled by remember { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    var approval by remember { mutableStateOf<RecallApproval?>(null) }
    var checking by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    val current = approval
    val stale = current != null && (current.question != question || current.epoch != epoch)
    if (enabled) {
        TextButton(enabled = !view.generating && !checking && !voiceBusy, onClick = { selecting = true }) {
            Text(if (stale) "重新核对本轮引用" else "本轮引用 ${current?.records?.size ?: 0} 条 · 查看与选择")
        }
        if (stale) Text("问题或记忆已变化，请重新核对，或关闭回想后发送。")
        TextButton(onClick = {
            if (view.generating && view.turns.last().referencedMemories.isNotEmpty()) conversation.stop()
            enabled = false
            approval = null
            selecting = false
            notice = "已关闭回想。已发出的资料可能已被模型接收。"
        }) { Text("关闭回想") }
    } else if (!view.generating) {
        TextButton(enabled = !voiceBusy && !checking, onClick = {
            enabled = true
            selecting = true
            notice = ""
        }) {
            Text("回想本机记忆")
        }
    }
    if (notice.isNotEmpty()) Text(notice)
    ChatSendButton(conversation, draft, voiceBusy || checking || stale) {
        if (current == null) {
            if (conversation.send(question)) {
                draft.clearText()
                notice = ""
            }
        } else if (!checking && !stale) {
            checking = true
            scope.launch {
                try {
                    for (record in current.records) {
                        val latest = store.getMemory(UUID.fromString(record.memoryId)) { requireDeviceUnlocked(context) }
                        check(latest == record)
                    }
                    requireDeviceUnlocked(context)
                    if (enabled && approval === current && draft.text.toString() == current.question &&
                        DeviceStore.memoryContentChanges.value == current.epoch) {
                        if (conversation.send(current.question, current.records)) {
                            approval = null
                            draft.clearText()
                            notice = ""
                        } else notice = "本轮引用可能超过上下文容量，请减少选择后重试。"
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (enabled) notice = "无法核对所选版本，本次未发送。请解锁或重新选择。"
                } finally {
                    checking = false
                }
            }
        }
    }
    if (selecting) key(epoch, question) {
        RecallPicker(store, question, if (stale) emptyList() else current?.records.orEmpty(), view.provider.label,
            dismiss = { selecting = false }, approve = { records ->
                if (epoch == DeviceStore.memoryContentChanges.value) {
                    approval = if (records.isEmpty()) null else RecallApproval(question, records, epoch)
                    notice = ""
                    selecting = false
                }
            })
    }
}

private suspend fun candidates(store: DeviceStore, query: String): List<Memory> {
    val exact = if (validMemorySearch(query)) store.listLocalMemories(null, MAX_CANDIDATES, query).items else emptyList()
    if (exact.isNotEmpty() || query.isBlank()) return exact
    val words = BreakIterator.getWordInstance(Locale.SIMPLIFIED_CHINESE)
    words.setText(query)
    val terms = mutableSetOf<String>()
    var start = words.first()
    var end = words.next()
    while (end != BreakIterator.DONE && terms.size < MAX_SEARCH_TERMS) {
        val word = query.substring(start, end)
        if (word.length >= 2 && word.all(Char::isLetterOrDigit) && validMemorySearch(word)) terms.add(word)
        start = end
        end = words.next()
    }
    val matches = terms.flatMap { store.listLocalMemories(null, MAX_CANDIDATES, it).items }
    return matches.groupBy { it.memoryId }.values
        .sortedWith(compareByDescending<List<Memory>> { it.size }.thenByDescending { it.first().createdAt })
        .take(MAX_CANDIDATES)
        .map { it.first() }
}

@Composable
private fun RecallPicker(store: DeviceStore, question: String, initial: List<Memory>, providerLabel: String,
                         dismiss: () -> Unit, approve: (List<Memory>) -> Unit) {
    var query by remember { mutableStateOf(question) }
    var search by remember { mutableStateOf(question) }
    var results by remember { mutableStateOf<List<Memory>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(initial) }
    LaunchedEffect(search) {
        results = null
        failed = false
        try {
            results = candidates(store, search.trim())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    AlertDialog(onDismissRequest = dismiss, properties = secureDialog, title = { Text("选择本轮引用") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("勾选的正文仅在点“发送给 $providerLabel”后发给模型。")
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("本机搜索词") },
                    colors = RianDefaults.textFieldColors(),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                )
                TextButton(onClick = { search = query }) { Text("搜索本机记忆") }
                if (selected.isNotEmpty()) {
                    TextButton(onClick = { selected = emptyList() }) { Text("清空选择") }
                }
                when {
                    failed -> Text("无法读取本机记忆，请解锁后重试。")
                    results == null -> Text("正在查找…")
                    results.orEmpty().isEmpty() -> Text("没有找到相关记忆。可改单个关键词，清空搜索可查看最近记忆。")
                }
                for (record in (selected + results.orEmpty()).distinctBy { it.memoryId }) {
                    val checked = record in selected
                    OutlinedButton(onClick = { selected = if (checked) selected - record else selected + record }) {
                        Column {
                            Text("${if (checked) "已选" else "未选"} · ${record.sourceLabel()} · 版本 ${record.revision}")
                            Text(record.content)
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { approve(selected) }) { Text("使用所选记忆") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("返回") } })
}

private fun Memory.sourceLabel() = if (sourceKind == "device") "设备保存" else "客户端保存"

@Composable
internal fun TurnReferences(store: DeviceStore, references: List<SelectedVersion>) {
    var opened by remember(references) { mutableStateOf(false) }
    TextButton(onClick = { opened = true }) { Text("查看本轮引用（${references.size}）") }
    if (opened) {
        val epoch by DeviceStore.memoryContentChanges.collectAsState()
        key(epoch) {
            val context = LocalContext.current
            var details by remember { mutableStateOf<List<String>>(emptyList()) }
            LaunchedEffect(references) {
                details = references.mapIndexed { i, ref ->
                    val label = "资料 ${i + 1} · 版本 ${ref.revision}"
                    try {
                        val record = store.getMemory(UUID.fromString(ref.memoryId)) { requireDeviceUnlocked(context) }
                        if (record.revision == ref.revision) {
                            "$label · ${record.sourceLabel()}\n${record.content}"
                        } else {
                            "$label · 来源已更正"
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) { "$label · 来源已删除或暂不可读" }
                }
            }
            AlertDialog(onDismissRequest = { opened = false }, properties = secureDialog,
                title = { Text("本轮尝试发送的引用") },
                text = { Column(Modifier.verticalScroll(rememberScrollState())) { details.forEach { Text(it) } } },
                confirmButton = { TextButton(onClick = { opened = false }) { Text("返回") } })
        }
    }
}
