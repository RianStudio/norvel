package app.rianstudio.norvel.ui

import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.rianstudio.norvel.storage.contentDigest
import app.rianstudio.norvel.storage.TaskDraft
import app.rianstudio.norvel.storage.MailHandoff
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.storage.StoreFailure
import app.rianstudio.norvel.core.reminders.reviewTime

private const val PAGE_SIZE = 8

@Composable
internal fun CalendarHistory(store: DeviceStore, taskId: String, close: () -> Unit) {
    HandoffHistory(taskId, "Calendar Handoff History", { before, limit -> store.calendarHistory(taskId, before, limit) },
        { it.position }, close) { row ->
        val receipt = row.receipt
        Text(receipt.outcomeText())
        Text("Approved: " + reviewTime(receipt.approvedAt))
        Text(receipt.component)
        Text(receipt.title)
        Text(calendarTimeRange(receipt.start, receipt.end))
    }
}

internal fun MailHandoff.outcomeText(): String = when (outcome) {
    "preview_expired" -> "Approval expired before opening"
    "opened" -> "Open request accepted by system"
    "unavailable" -> "Unable to open mail app"
    else -> "Approval recorded; open status unknown"
}

@Composable
internal fun MailHistory(store: DeviceStore, taskId: String, draft: TaskDraft?, close: () -> Unit) {
    val originalDigest = remember(draft?.draftId, draft?.content) { draft?.let { contentDigest(it.content) } }
    HandoffHistory(taskId, "Mail Handoff History", { before, limit -> store.mailHistory(taskId, before, limit) },
        { it.position }, close) { row ->
        val receipt = row.receipt
        Text(receipt.outcomeText())
        Text("Approved: " + reviewTime(receipt.approvedAt))
        Text(when {
            receipt.draftId != draft?.draftId -> "Original draft unavailable for comparison"
            receipt.bodyDigest == originalDigest -> "Approved body matches original draft"
            else -> "Approved body differs from original draft"
        })
        Text("To: " + receipt.address)
        Text("Subject: " + receipt.subject)
        Text(receipt.component)
    }
}

@Composable
private fun <T> HandoffHistory(
    taskId: String, title: String, load: suspend (Long?, Int) -> List<T>,
    position: (T) -> Long, close: () -> Unit, content: @Composable (T) -> Unit,
) {
    val cursors = remember(taskId) { mutableStateListOf<Long>() }
    val before = cursors.lastOrNull()
    var retry by remember { mutableIntStateOf(0) }
    var page by remember(taskId, before, retry) { mutableStateOf<List<T>?>(null) }
    var failed by remember(taskId, before, retry) { mutableStateOf(false) }
    LaunchedEffect(taskId, before, retry) {
        try { page = load(before, PAGE_SIZE + 1) }
        catch (_: StoreFailure) { failed = true }
    }
    AlertDialog(onDismissRequest = close, title = { Text(title) },
        text = {
            val rows = page
            when {
                failed -> Column {
                    Text("Unable to read local handoff history.")
                    TextButton(onClick = { retry++ }) { Text("Reload") }
                }
                rows == null -> Text("Loading…")
                rows.isEmpty() -> Text("No handoff records.")
                else -> key(before) {
                    LazyColumn(Modifier.heightIn(max = 420.dp)) {
                        items(rows.take(PAGE_SIZE), key = { position(it) }) { row ->
                            Column {
                                content(row)
                                HorizontalDivider()
                            }
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = close) { Text("Close") } },
        dismissButton = {
            FlowRow {
                if (before != null) TextButton(onClick = { cursors.removeLastOrNull() }) { Text("Newer") }
                page?.takeIf { it.size > PAGE_SIZE }?.let { rows ->
                    val next = position(rows[PAGE_SIZE - 1])
                    TextButton(onClick = { if (cursors.lastOrNull() != next) cursors.add(next) }) { Text("Older") }
                }
            }
        })
}
