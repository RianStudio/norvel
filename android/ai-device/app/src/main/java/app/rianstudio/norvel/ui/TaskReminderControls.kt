package app.rianstudio.norvel.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.storage.DraftTask
import app.rianstudio.norvel.storage.MemoryFailure
import app.rianstudio.norvel.storage.ReminderSummary
import app.rianstudio.norvel.storage.StoreFailure
import app.rianstudio.norvel.storage.TaskReminder
import app.rianstudio.norvel.storage.currentInstruction
import app.rianstudio.norvel.core.reminders.ReminderDateTimePicker
import app.rianstudio.norvel.core.reminders.reviewDue
import app.rianstudio.norvel.core.reminders.reviewTime
import java.util.UUID

@Composable
internal fun NextTaskReminder(store: DeviceStore, open: (String) -> Unit, all: () -> Unit) {
    var reminder by remember { mutableStateOf<ReminderSummary?>(null) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val revision by DeviceStore.reminderChanges.collectAsState()
    LaunchedEffect(store, retry, revision) {
        try {
            reminder = store.nextReminder()
            failed = false
        } catch (_: StoreFailure) {
            reminder = null
            failed = true
        }
    }
    if (failed) TextButton(onClick = { retry++ }) { Text("重新读取复查提醒") }
    reminder?.let { next ->
        Column {
            OutlinedButton(onClick = { open(next.taskId) }) {
                Column {
                    Text(if (reviewDue(next.dueAt)) "已到复查时间" else "下次复查")
                    Text(next.instruction)
                    Text(reviewTime(next.dueAt))
                }
            }
            TextButton(onClick = all) { Text("全部复查提醒") }
        }
    }
}

private data class ProposedReminder(val token: UUID, val dueAt: Long, val expected: TaskReminder?)

@Composable
internal fun TaskReminderControls(store: DeviceStore, task: DraftTask, refreshTask: () -> Unit) {
    val scope = rememberCoroutineScope()
    var reminder by remember(task) { mutableStateOf<TaskReminder?>(null) }
    var proposal by remember(task) { mutableStateOf<ProposedReminder?>(null) }
    var loaded by remember(task) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    val revision by DeviceStore.reminderChanges.collectAsState()
    LaunchedEffect(task, retry, revision) {
        loaded = false
        try {
            reminder = store.taskReminder(task.taskId)
            loaded = true
            error = ""
        } catch (_: StoreFailure) {
            reminder = null
            error = "无法读取复查提醒。"
        }
    }
    fun change(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                action()
                retry++
            } catch (_: MemoryFailure) {
                error = "任务或提醒已改变，请重新读取。"
                loaded = false
            } catch (_: StoreFailure) {
                error = "未能确认更改，请重新读取。"
                loaded = false
            } finally {
                busy = false
                proposal = null
            }
        }
    }
    Column {
        val active = reminder?.takeIf { it.closedAt == null }
        val reached = loaded && active != null && reviewDue(active.dueAt)
        if (loaded && active != null) {
            Text((if (reached) "已到复查时间  " else "复查时间  ") + reviewTime(active.dueAt))
            TextButton(enabled = !busy, onClick = { change { store.closeReminder(active) } }) {
                Text(if (reached) "标记已查看" else "撤销提醒")
            }
        }
        if (loaded) OutlinedButton(enabled = !busy, onClick = {
            proposal = ProposedReminder(UUID.randomUUID(), System.currentTimeMillis() + 15 * 60_000, reminder)
        }) { Text(if (active == null) "设置复查提醒" else "修改复查时间") }
        if (loaded) CalendarReviewControls(store, task, active?.takeUnless { reached })
        if (error.isNotEmpty()) {
            Text(error, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { retry++; refreshTask() }) { Text("重新读取") }
        }
    }
    proposal?.let { selected ->
        var picking by remember(task) { mutableStateOf(false) }
        if (picking) {
            ReminderDateTimePicker(selected.dueAt, onSelect = {
                proposal = selected.copy(token = UUID.randomUUID(), dueAt = it)
                picking = false
            }, onDismiss = { picking = false })
            return@let
        }
        AlertDialog(onDismissRequest = { if (!busy) proposal = null },
            title = { Text("设置任务复查时间") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(task.currentInstruction)
                    Text("届时可在设备的整理任务列表查看。")
                    Text(reviewTime(selected.dueAt))
                    TextButton(enabled = !busy, onClick = { picking = true }) { Text("指定日期和时间") }
                    for (minutes in listOf(15, 60, 1440)) {
                        TextButton(enabled = !busy, onClick = {
                            proposal = selected.copy(token = UUID.randomUUID(), dueAt = System.currentTimeMillis() + minutes * 60_000L)
                        }) { Text(when (minutes) { 15 -> "15 分钟后"; 60 -> "1 小时后"; else -> "24 小时后" }) }
                    }
                }
            },
            confirmButton = { Button(enabled = !busy, onClick = {
                change { store.setReminder(task, selected.expected, selected.token, selected.dueAt) }
            }) { Text("确认提醒时间") } },
            dismissButton = { TextButton(enabled = !busy, onClick = { proposal = null }) { Text("返回") } },
        )
    }
}
