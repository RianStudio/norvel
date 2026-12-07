package app.rianstudio.norvel.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rianstudio.designsystem.theme.RianMargin
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.storage.ReminderCursor
import app.rianstudio.norvel.storage.ReminderSummary
import app.rianstudio.norvel.storage.StoreFailure
import app.rianstudio.norvel.storage.StoreIssue
import app.rianstudio.norvel.core.reminders.reviewDue
import app.rianstudio.norvel.core.reminders.reviewTime

private const val PAGE_SIZE = 20

@Composable
internal fun ReviewQueue(store: DeviceStore, modifier: Modifier, after: ReminderCursor?, revision: Long,
                         earlier: () -> Unit, later: (ReminderCursor) -> Unit, open: (String) -> Unit) {
    var retry by remember { mutableIntStateOf(0) }
    var rows by remember(after, revision, retry) { mutableStateOf<List<ReminderSummary>?>(null) }
    var issue by remember(after, revision, retry) { mutableStateOf<StoreIssue?>(null) }
    LaunchedEffect(store, after, revision, retry) {
        try { rows = store.activeReminders(after, PAGE_SIZE + 1) }
        catch (failure: StoreFailure) { issue = failure.issue }
    }
    key(after) {
        LazyColumn(modifier, contentPadding = PaddingValues(RianMargin), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (after != null) item { TextButton(onClick = earlier) { Text("Previous Page") } }
            issue?.let { error -> item { StorageError(error) { retry++ } } }
            val page = rows
            if (page == null && issue == null) item { Text("Loading review reminders…") }
            if (page != null) {
                if (page.isEmpty()) item { Text("No tasks waiting for review.") }
                items(page.take(PAGE_SIZE), key = { it.taskId }) { row ->
                    OutlinedButton(onClick = { open(row.taskId) }, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth()) {
                            Text(row.instruction, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text((if (reviewDue(row.dueAt)) "Due · " else "Scheduled · ") + reviewTime(row.dueAt))
                        }
                    }
                }
                if (page.size > PAGE_SIZE) item {
                    TextButton(onClick = { later(page[PAGE_SIZE - 1].cursor) }) { Text("Next Page") }
                }
            }
        }
    }
}
