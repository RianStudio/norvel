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
            Text(if (stale) "Re-verify Cited Notes" else "${current?.records?.size ?: 0} Cited · Review & Select")
        }
        if (stale) Text("Question or memories changed. Re-verify or turn off recall before sending.")
        TextButton(onClick = {
            if (view.generating && view.turns.last().referencedMemories.isNotEmpty()) conversation.stop()
            enabled = false
            approval = null
            selecting = false
            notice = "Recall turned off. Any already-sent context may have been received by the model."
        }) { Text("Turn Off Recall") }
    } else if (!view.generating) {
        TextButton(enabled = !voiceBusy && !checking, onClick = {
            enabled = true
            selecting = true
            notice = ""
        }) {
            Text("Recall Local Memories")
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
                        } else notice = "Selected references may exceed context capacity. Deselect some and retry."
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (enabled) notice = "Could not verify selected versions, so nothing was sent. Unlock or re-select."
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
    val words = BreakIterator.getWordInstance()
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
    AlertDialog(onDismissRequest = dismiss, properties = secureDialog, title = { Text("Select References") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Checked note content is sent only when you tap \"Send to $providerLabel\".")
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Local search query") },
                    colors = RianDefaults.textFieldColors(),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                )
                TextButton(onClick = { search = query }) { Text("Search Local Memories") }
                if (selected.isNotEmpty()) {
                    TextButton(onClick = { selected = emptyList() }) { Text("Clear Selection") }
                }
                when {
                    failed -> Text("Unable to read local memories. Unlock and retry.")
                    results == null -> Text("Searching…")
                    results.orEmpty().isEmpty() -> Text("No matching memories found. Try a single keyword or clear search to view recent notes.")
                }
                for (record in (selected + results.orEmpty()).distinctBy { it.memoryId }) {
                    val checked = record in selected
                    OutlinedButton(onClick = { selected = if (checked) selected - record else selected + record }) {
                        Column {
                            Text("${if (checked) "Selected" else "Not selected"} · ${record.sourceLabel()} · v${record.revision}")
                            Text(record.content)
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { approve(selected) }) { Text("Use Selected") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Back") } })
}

private fun Memory.sourceLabel() = if (sourceKind == "device") "Saved on device" else "Saved by client"

@Composable
internal fun TurnReferences(store: DeviceStore, references: List<SelectedVersion>) {
    var opened by remember(references) { mutableStateOf(false) }
    TextButton(onClick = { opened = true }) { Text("View Cited (${references.size})") }
    if (opened) {
        val epoch by DeviceStore.memoryContentChanges.collectAsState()
        key(epoch) {
            val context = LocalContext.current
            var details by remember { mutableStateOf<List<String>>(emptyList()) }
            LaunchedEffect(references) {
                details = references.mapIndexed { i, ref ->
                    val label = "Source ${i + 1} · v${ref.revision}"
                    try {
                        val record = store.getMemory(UUID.fromString(ref.memoryId)) { requireDeviceUnlocked(context) }
                        if (record.revision == ref.revision) {
                            "$label · ${record.sourceLabel()}\n${record.content}"
                        } else {
                            "$label · Source updated"
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) { "$label · Source deleted or unreadable" }
                }
            }
            AlertDialog(onDismissRequest = { opened = false }, properties = secureDialog,
                title = { Text("References Sent in This Turn") },
                text = { Column(Modifier.verticalScroll(rememberScrollState())) { details.forEach { Text(it) } } },
                confirmButton = { TextButton(onClick = { opened = false }) { Text("Back") } })
        }
    }
}
