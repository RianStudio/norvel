package app.rianstudio.norvel.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import app.rianstudio.norvel.editors.SignedEditor
import app.rianstudio.norvel.calendar.calendarEditors
import app.rianstudio.norvel.calendar.openApprovedCalendar
import app.rianstudio.norvel.storage.CalendarHandoff
import app.rianstudio.norvel.storage.EditorPreviewTime
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.storage.DraftTask
import app.rianstudio.norvel.storage.MemoryFailure
import app.rianstudio.norvel.storage.REVIEW_EVENT_DURATION
import app.rianstudio.norvel.storage.REVIEW_EVENT_TITLE
import app.rianstudio.norvel.storage.StoreFailure
import app.rianstudio.norvel.storage.TaskReminder
import java.text.DateFormat
import java.util.Date
import java.util.UUID

private data class CalendarPreview(val id: UUID, val recipient: SignedEditor, val at: EditorPreviewTime, val session: Int)

internal fun calendarTimeRange(start: Long, end: Long): String {
    val format = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.LONG)
    return format.format(Date(start)) + " — " + format.format(Date(end))
}

internal fun CalendarHandoff.outcomeText() = when (outcome) {
    "preview_expired" -> "Approval expired before opening"
    "reminder_due" -> "Review time already reached before opening"
    "opened" -> "Open request accepted by system"
    "unavailable" -> "Unable to open calendar app"
    else -> "Authorization recorded; open status unknown"
}

@Composable
internal fun CalendarReviewControls(store: DeviceStore, task: DraftTask, reminder: TaskReminder?) {
    val activity = LocalActivity.current as DraftTaskActivity
    var recipients by remember(task, reminder) { mutableStateOf<List<SignedEditor>?>(null) }
    var preview by remember(task, reminder) { mutableStateOf<CalendarPreview?>(null) }
    var history by remember(task.taskId) { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var message by remember(task) { mutableStateOf("") }
    var last by remember(task) { mutableStateOf<CalendarHandoff?>(null) }
    var visible by remember(task, reminder) { mutableStateOf(true) }
    DisposableEffect(task, reminder) { onDispose { visible = false } }
    LaunchedEffect(task) {
        try { last = store.lastCalendarHandoff(task.taskId) }
        catch (_: StoreFailure) { message = "Could not read last calendar handoff record." }
    }
    val start = reminder?.dueAt
    if (reminder?.closedAt == null && start != null && start in (System.currentTimeMillis() + 1)..(Long.MAX_VALUE - REVIEW_EVENT_DURATION)) {
        OutlinedButton(enabled = !sending, onClick = {
            recipients = activity.calendarEditors()
            message = ""
        }) { Text("Schedule Review in Calendar") }
    }
    last?.let { receipt ->
        Column {
            Text("Last calendar handoff · ${receipt.outcomeText()}")
            Text(receipt.component.substringBefore('/'))
            Text(calendarTimeRange(receipt.start, receipt.end))
            TextButton(onClick = { history = true }) { Text("View Calendar History") }
        }
    }
    if (history) CalendarHistory(store, task.taskId) { history = false }
    if (message.isNotEmpty()) Text(message)
    val choices = recipients ?: return
    val selected = preview
    if (selected == null) {
        AlertDialog(onDismissRequest = { recipients = null }, title = { Text("Choose Calendar App") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (choices.isEmpty()) Text("No calendar apps available on this device.")
                choices.forEach { candidate ->
                    TextButton(onClick = { preview = CalendarPreview(UUID.randomUUID(), candidate, EditorPreviewTime(), activity.session) }) {
                        Column { Text(candidate.label); Text(candidate.component.flattenToShortString()) }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { recipients = null }) { Text("Back") } })
    } else if (start != null) {
        AlertDialog(onDismissRequest = { if (!sending) { preview = null; recipients = null } },
            title = { Text("Send review time to calendar?") }, text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(selected.recipient.label)
                    Text(selected.recipient.component.flattenToShortString())
                    Text("Title: " + REVIEW_EVENT_TITLE)
                    Text(calendarTimeRange(start, start + REVIEW_EVENT_DURATION))
                    Text("Once opened, you can edit or cancel the event in that app.")
                }
            }, confirmButton = {
                EditorApprovalButton(selected.at, !sending, "Open Calendar Editor", reselect = {
                    recipients = activity.calendarEditors()
                    preview = null
                }) {
                    if (sending) return@EditorApprovalButton
                    sending = true
                    preview = null
                    recipients = null
                    activity.lifecycleScope.launch {
                        try {
                            last = store.openCalendarReview(selected.id, task, reminder, selected.recipient.component.flattenToString(),
                                selected.recipient.signer, selected.at) {
                                visible && activity.ownsForegroundSession(selected.session) &&
                                    activity.openApprovedCalendar(selected.recipient, start)
                            }
                        } catch (_: MemoryFailure) { message = "Approval expired. Check task and review time again." }
                          catch (_: StoreFailure) { message = "Could not verify calendar handoff result. Check task history." }
                        finally { sending = false }
                    }
                }
            }, dismissButton = {
                TextButton(enabled = !sending, onClick = { preview = null; recipients = null }) { Text("Cancel") }
            })
    }
}
