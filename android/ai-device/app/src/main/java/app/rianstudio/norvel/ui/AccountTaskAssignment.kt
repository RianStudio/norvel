package app.rianstudio.norvel.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.rianstudio.norvel.core.account.AccountApi
import app.rianstudio.norvel.core.account.DeviceRegistration
import app.rianstudio.norvel.storage.currentInstruction
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.storage.DraftTask
import app.rianstudio.norvel.storage.MemoryFailure
import app.rianstudio.norvel.storage.SourceDetail
import app.rianstudio.norvel.storage.StoreFailure
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

private class RegistrationUnavailable : Exception()

@Composable
internal fun AccountTaskAssignment(store: DeviceStore, api: AccountApi) {
    var open by remember { mutableStateOf(false) }
    var assigned by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val visible = remember { AtomicBoolean(false) }
    DisposableEffect(lifecycle) {
        visible.set(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) visible.set(true)
            if (event == Lifecycle.Event.ON_PAUSE) {
                visible.set(false)
                open = false
                assigned = false
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            visible.set(false)
            lifecycle.removeObserver(observer)
        }
    }
    TextButton(onClick = { assigned = false; open = true }) { Text("归入本机整理任务") }
    if (assigned) Text("所选任务已归入当前账号")
    if (open) AssignmentDialog(store, api, visible, dismiss = { open = false }, complete = {
        assigned = true
        open = false
    })
}

@Composable
private fun AssignmentDialog(
    store: DeviceStore, api: AccountApi, visible: AtomicBoolean, dismiss: () -> Unit, complete: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val resources = LocalContext.current.resources
    var owner by remember { mutableStateOf<DeviceRegistration?>(null) }
    var rows by remember { mutableStateOf(emptyList<DraftTask>()) }
    var cursor by remember { mutableStateOf<DraftTask?>(null) }
    var more by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<DraftTask?>(null) }
    var generation by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(cursor, generation) {
        busy = true
        error = ""
        try {
            val current = withContext(Dispatchers.IO) { api.activeRegistration() }
            if (owner != null && owner != current) throw RegistrationUnavailable()
            if (store.installationId() != current.installation.toString()) throw RegistrationUnavailable()
            val next = store.unassignedLocalTasks(cursor, 11)
            rows = if (cursor == null) next.take(10) else rows + next.take(10)
            more = next.size > 10
            owner = current
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            rows = emptyList()
            chosen = null
            owner = null
            error = "无法核对当前设备登记或读取本机任务。请检查登录与连接后重试。"
        } finally {
            busy = false
        }
    }
    val target = owner
    val task = chosen
    AlertDialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(if (task == null) "选择本机任务" else "将此任务归入账号？") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (target != null) {
                    Text("账号  " + target.username)
                    Text(target.origin, style = MaterialTheme.typography.bodySmall)
                }
                if (task == null) {
                    if (busy) Text("正在核对…")
                    if (!busy && rows.isEmpty() && error.isEmpty()) Text("没有待归入的本机任务")
                    rows.forEach { item ->
                        TextButton(onClick = { chosen = item }, enabled = !busy) {
                            Text(item.currentInstruction, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (more && rows.isNotEmpty()) {
                        TextButton(onClick = { cursor = rows.last() }, enabled = !busy) { Text("加载更多") }
                    }
                } else {
                    Text(task.currentInstruction)
                    Text("整理要求版本 " + task.instructionRevision, style = MaterialTheme.typography.bodySmall)
                    if (task.cancelledAt != null) Text("任务已取消")
                    Text("任务编号 " + task.taskId, style = MaterialTheme.typography.bodySmall)
                    Text("确认后，此账号将拥有这项任务及其选定来源的跨端访问权。")
                    AssignmentSources(store, task)
                }
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            if (error.isNotEmpty()) {
                TextButton(onClick = {
                    chosen = null
                    cursor = null
                    rows = emptyList()
                    more = false
                    generation++
                }) { Text("重新核对") }
            } else if (task != null && target != null) {
                Button(enabled = !busy, onClick = {
                    if (!busy) {
                        busy = true
                        scope.launch {
                            try {
                                val context = currentCoroutineContext()
                                store.assignLocalTask(task, target.origin, target.id, target.installation) {
                                    context.ensureActive()
                                    val live = try { api.activeRegistration() } catch (_: IOException) {
                                        throw RegistrationUnavailable()
                                    }
                                    if (!visible.get() || live != target) throw RegistrationUnavailable()
                                    context.ensureActive()
                                }
                                complete()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: MemoryFailure) {
                                error = "任务或归属已变化，请重新核对。"
                            } catch (_: RegistrationUnavailable) {
                                error = "无法确认原账号和设备登记，请重新核对。"
                            } catch (failure: StoreFailure) {
                                error = resources.getString(failure.issue.messageResource())
                            } catch (_: IllegalArgumentException) {
                                error = "账号服务返回的登记信息无效。"
                            } finally {
                                busy = false
                            }
                        }
                    }
                }) { Text("确认归入") }
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("关闭") } },
    )
}

@Composable
private fun AssignmentSources(store: DeviceStore, task: DraftTask) {
    var expanded by remember(task) { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起选定来源" else "查看选定来源") }
    if (!expanded) return
    val revision by DeviceStore.taskContentChanges.collectAsState()
    var sources by remember(task, revision) { mutableStateOf<List<SourceDetail>?>(null) }
    var issue by remember(task, revision) { mutableStateOf("") }
    LaunchedEffect(task, revision) {
        try {
            val fresh = store.localTaskDetail(task.taskId)
            if (fresh.task == task) sources = fresh.sources else issue = "任务已变化，请重新核对。"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: StoreFailure) {
            issue = "无法读取选定来源。"
        } catch (_: MemoryFailure) {
            issue = "找不到这项本机任务。"
        }
    }
    when {
        issue.isNotEmpty() -> Text(issue, color = MaterialTheme.colorScheme.error)
        sources == null -> Text("正在读取选定来源…")
        else -> sources.orEmpty().forEachIndexed { index, source -> TaskSourceText(index, source) }
    }
}
