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
    TextButton(onClick = { assigned = false; open = true }) { Text("Assign Local Task") }
    if (assigned) Text("Selected task assigned to this account")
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
            error = "Could not verify device registration or load local tasks. Check your sign-in and connection, then retry."
        } finally {
            busy = false
        }
    }
    val target = owner
    val task = chosen
    AlertDialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(if (task == null) "Select Local Task" else "Assign this task to account?") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (target != null) {
                    Text("Account: " + target.username)
                    Text(target.origin, style = MaterialTheme.typography.bodySmall)
                }
                if (task == null) {
                    if (busy) Text("Checking…")
                    if (!busy && rows.isEmpty() && error.isEmpty()) Text("No unassigned local tasks")
                    rows.forEach { item ->
                        TextButton(onClick = { chosen = item }, enabled = !busy) {
                            Text(item.currentInstruction, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (more && rows.isNotEmpty()) {
                        TextButton(onClick = { cursor = rows.last() }, enabled = !busy) { Text("Load More") }
                    }
                } else {
                    Text(task.currentInstruction)
                    Text("Instructions v" + task.instructionRevision, style = MaterialTheme.typography.bodySmall)
                    if (task.cancelledAt != null) Text("Task cancelled")
                    Text("Task ID: " + task.taskId, style = MaterialTheme.typography.bodySmall)
                    Text("Confirming grants this account cross-device access to this task and its selected sources.")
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
                }) { Text("Re-check") }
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
                                error = "Task or ownership changed. Please check again."
                            } catch (_: RegistrationUnavailable) {
                                error = "Could not verify the original account and device registration. Please check again."
                            } catch (failure: StoreFailure) {
                                error = resources.getString(failure.issue.messageResource())
                            } catch (_: IllegalArgumentException) {
                                error = "Invalid registration returned by the account service."
                            } finally {
                                busy = false
                            }
                        }
                    }
                }) { Text("Assign") }
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Close") } },
    )
}

@Composable
private fun AssignmentSources(store: DeviceStore, task: DraftTask) {
    var expanded by remember(task) { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide Selected Sources" else "View Selected Sources") }
    if (!expanded) return
    val revision by DeviceStore.taskContentChanges.collectAsState()
    var sources by remember(task, revision) { mutableStateOf<List<SourceDetail>?>(null) }
    var issue by remember(task, revision) { mutableStateOf("") }
    LaunchedEffect(task, revision) {
        try {
            val fresh = store.localTaskDetail(task.taskId)
            if (fresh.task == task) sources = fresh.sources else issue = "Task changed. Please check again."
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: StoreFailure) {
            issue = "Unable to read selected sources."
        } catch (_: MemoryFailure) {
            issue = "Local task not found."
        }
    }
    when {
        issue.isNotEmpty() -> Text(issue, color = MaterialTheme.colorScheme.error)
        sources == null -> Text("Loading selected sources…")
        else -> sources.orEmpty().forEachIndexed { index, source -> TaskSourceText(index, source) }
    }
}
