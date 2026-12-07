package app.rianstudio.norvel.client

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import app.rianstudio.norvel.core.reminders.ReminderDateTimePicker
import app.rianstudio.norvel.core.reminders.reviewDue
import app.rianstudio.norvel.core.reminders.reviewTime
import java.util.UUID

internal data class AccountReminder(val id: String, val due: Long, val closed: Long?)
internal fun JsonObject.accountReminder(): AccountReminder {
    val id = str("reminder_id")
    require(UUID.fromString(id).toString() == id)
    val due = integer("due_at").also { require(it > 0) }
    val closed = if (get("closed_at").isJsonNull) null else integer("closed_at").also { require(it > 0) }
    return AccountReminder(id, due, closed)
}

private data class ReminderRequest(val requestId: String = UUID.randomUUID().toString(), val due: Long? = null)

@Composable
internal fun AccountTaskReminder(
    commands: AccountMemoryCommands, taskId: String, instruction: String, revision: Int, reminder: AccountReminder?, refresh: () -> Unit,
) {
    var request by remember(taskId, revision, reminder) { mutableStateOf<ReminderRequest?>(null) }
    val active = reminder?.takeIf { it.closed == null }
    if (active != null) Text((if (reviewDue(active.due)) "Review due  " else "Review scheduled  ") + reviewTime(active.due))
    OutlinedButton(onClick = { request = ReminderRequest(due = System.currentTimeMillis() + 15 * 60_000) }) {
        Text(if (active == null) "Set Review Reminder" else "Change Review Time")
    }
    if (active != null) TextButton(onClick = { request = ReminderRequest() }) { Text("Clear Reminder") }
    val change = request ?: return
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var attempted by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val close = { request = null; if (attempted) refresh() }
    var picking by remember(taskId, revision, reminder) { mutableStateOf(false) }
    if (picking && change.due != null) {
        ReminderDateTimePicker(change.due, onSelect = { request = ReminderRequest(due = it); picking = false },
            onDismiss = { picking = false })
        return
    }
    AlertDialog(onDismissRequest = close, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(if (change.due == null) "Clear this reminder?" else "Set Host Review Time") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(instruction)
                Text(reviewTime(change.due ?: checkNotNull(active).due))
                if (change.due != null && !attempted) {
                    Text("System notifications follow your device reminder settings.")
                    TextButton(onClick = { picking = true }) { Text("Pick Date & Time") }
                    for (minutes in listOf(15, 60, 1440)) {
                        TextButton(onClick = { request = ReminderRequest(due = System.currentTimeMillis() + minutes * 60_000L) }) {
                            Text(when (minutes) { 15 -> "In 15 min"; 60 -> "In 1 hour"; else -> "In 24 hours" })
                        }
                    }
                }
                if (error.isNotEmpty()) Text(error)
            }
        },
        confirmButton = { Button(enabled = !busy, onClick = {
            if (!busy) {
                busy = true
                attempted = true
                scope.launch {
                    try {
                        val payload = JsonObject().apply {
                            addProperty("task_id", taskId)
                            addProperty("expected_revision", revision)
                            if (change.due == null) addProperty("reminder_id", checkNotNull(active).id) else {
                                addProperty("due_at", change.due)
                                reminder?.let {
                                    addProperty("previous_id", it.id)
                                    it.closed?.let { time -> addProperty("previous_closed_at", time) }
                                }
                            }
                        }
                        val op = if (change.due == null) "task.reminder.close" else "task.reminder.set"
                        val result = commands.call(op, payload, change.requestId).accountReminder()
                        if (change.due == null) require(result.id == active?.id && result.closed != null)
                        else require(result.id == change.requestId && result.due == change.due)
                        request = null
                        refresh()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: ProtocolFailure) {
                        error = if (failure.code in setOf("CONFLICT", "NOT_FOUND")) "Task or reminder changed. Go back and refresh."
                            else "Could not confirm device receipt. Retry with the original request."
                    } catch (_: Exception) {
                        error = "Could not confirm device receipt. Retry with the original request."
                    } finally {
                        busy = false
                    }
                }
            }
        }) { Text(if (attempted) "Verify Reminder" else if (change.due == null) "Confirm Clear" else "Confirm Time") } },
        dismissButton = { TextButton(onClick = close) { Text("Back to Details") } },
    )
}
