package app.rianstudio.norvel.core.tasks

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.CancellationException

internal data class SelectedSourceText(val revision: Int, val content: String)
private data class ReviewedSource(val id: String, val selectedRevision: Int, val current: SelectedSourceText?) {
    val changed get() = selectedRevision != current?.revision
}
private enum class SourceChoice { CURRENT, REMOVE }
private data class VersionedChoice(val revision: Int?, val action: SourceChoice)

@Composable
internal fun SelectedTaskSources(
    selected: Map<String, Int>, message: String, contentRevision: Long = 0L, read: suspend (String) -> SelectedSourceText?,
    apply: (Map<String, Int>) -> Unit, close: () -> Unit,
) {
    var attempt by remember { mutableIntStateOf(0) }
    var reviewed by remember(selected, attempt, contentRevision) { mutableStateOf<List<ReviewedSource>?>(null) }
    var showUnchanged by remember(selected, attempt) { mutableStateOf(false) }
    var failed by remember(selected, attempt, contentRevision) { mutableStateOf(false) }
    val choices = remember(selected, attempt) { mutableStateMapOf<String, VersionedChoice>() }
    fun choice(row: ReviewedSource) = choices[row.id]?.takeIf { it.revision == row.current?.revision }?.action
    fun choose(row: ReviewedSource, action: SourceChoice) {
        choices[row.id] = VersionedChoice(row.current?.revision, action)
    }
    LaunchedEffect(selected, attempt, contentRevision) {
        try {
            reviewed = selected.map { (id, version) -> ReviewedSource(id, version, read(id)) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    val rows = reviewed
    AlertDialog(onDismissRequest = close, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("Verify Selected Notes") }, text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (message.isNotEmpty()) Text(message)
                when {
                    failed -> {
                        Text("Could not verify all notes from the device. Please try again.")
                        TextButton(onClick = { attempt++ }) { Text("Retry") }
                    }
                    rows == null -> Text("Verifying ${selected.size} notes with device…")
                    else -> {
                        val (changed, unchanged) = rows.partition { it.changed }
                        val removed = unchanged.count { choice(it) == SourceChoice.REMOVE }
                        when {
                            removed > 0 -> Text("$removed of ${unchanged.size} unchanged notes marked for removal.")
                            changed.isEmpty() -> Text("All ${unchanged.size} notes are unchanged.")
                            unchanged.isNotEmpty() -> Text("The remaining ${unchanged.size} selected notes will be kept.")
                        }
                        for (row in changed) {
                            val current = row.current
                            Text(if (current == null) "Deleted · Previously selected v${row.selectedRevision}"
                                else "Selected v${row.selectedRevision}, current v${current.revision}")
                            Text(row.id)
                            if (current != null) Text(current.content)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (current != null) FilterChip(selected = choice(row) == SourceChoice.CURRENT,
                                    onClick = { choose(row, SourceChoice.CURRENT) },
                                    label = { Text("Use v${current.revision}") })
                                FilterChip(selected = choice(row) == SourceChoice.REMOVE,
                                    onClick = { choose(row, SourceChoice.REMOVE) },
                                    label = { Text(if (current == null) "Remove deleted note" else "Remove source") })
                            }
                            HorizontalDivider()
                        }
                        if (unchanged.isNotEmpty()) {
                            TextButton(onClick = { showUnchanged = !showUnchanged }) {
                                Text(if (showUnchanged) "Hide unchanged notes" else "Show unchanged notes (${unchanged.size})")
                            }
                            if (showUnchanged) for (row in unchanged) {
                                Text("Selected v${row.selectedRevision}")
                                Text(row.id)
                                Text(checkNotNull(row.current).content)
                                val remove = choice(row) == SourceChoice.REMOVE
                                FilterChip(selected = remove, onClick = {
                                    if (remove) choices.remove(row.id) else choose(row, SourceChoice.REMOVE)
                                }, label = { Text(if (remove) "Undo removal" else "Remove note") })
                                HorizontalDivider()
                            }
                        }
                    }
                }
            }
        }, confirmButton = {
            Button(enabled = rows != null && rows.all { !it.changed || choice(it) != null }, onClick = {
                if (rows == null) return@Button
                val updated = selected.toMutableMap()
                for (row in rows) {
                    when (choice(row)) {
                        SourceChoice.CURRENT -> updated[row.id] = checkNotNull(row.current).revision
                        SourceChoice.REMOVE -> updated.remove(row.id)
                        null -> Unit
                    }
                }
                apply(updated)
            }) { Text("Apply") }
        }, dismissButton = { TextButton(onClick = close) { Text("Back") } })
}
