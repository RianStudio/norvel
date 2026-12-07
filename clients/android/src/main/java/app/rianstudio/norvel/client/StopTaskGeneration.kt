package app.rianstudio.norvel.client

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun StopTaskGeneration(commands: AccountMemoryCommands, taskId: String, instruction: String,
                                runId: String, refresh: () -> Unit) {
    var confirm by remember(taskId, runId) { mutableStateOf(false) }
    var busy by remember(taskId, runId) { mutableStateOf(false) }
    var failed by remember(taskId, runId) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    TextButton(onClick = { confirm = true; failed = false }) { Text("Stop Generation") }
    if (!confirm) return
    AlertDialog(onDismissRequest = { if (!busy) confirm = false },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("Stop generating this draft?") },
        text = {
            Text(instruction + "\n\n" + if (failed) "Could not verify whether generation stopped. Retry this request."
                 else "The task, sources, and any saved content will be kept.",
                Modifier.verticalScroll(rememberScrollState()))
        }, confirmButton = { Button(enabled = !busy, onClick = {
            if (busy) return@Button
            busy = true
            scope.launch {
                try {
                    val result = commands.call("task.generation.stop", JsonObject().apply {
                        addProperty("task_id", taskId)
                        addProperty("run_id", runId)
                    })
                    require(result.str("run_id") == runId && result.str("status") in setOf("stop_requested", "inactive"))
                    confirm = false
                    refresh()
                } catch (cancelled: CancellationException) { throw cancelled }
                  catch (_: Exception) { failed = true }
                finally { busy = false }
            }
        }) { Text(if (failed) "Verify Stop Result" else "Confirm Stop") } },
        dismissButton = { TextButton(enabled = !busy, onClick = { confirm = false }) { Text("Continue Generating") } })
}
