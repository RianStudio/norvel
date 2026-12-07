package app.rianstudio.norvel.core.tasks

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.CancellationException

internal data class SavedMemoryText(val revision: Int, val content: String)

@Composable
internal fun SavedTaskMemory(draftId: String, memoryId: String, deleted: Boolean, contentRevision: Long = 0L, read: suspend () -> SavedMemoryText?) {
    var open by remember(draftId, memoryId) { mutableStateOf(false) }
    Text("Saved memory ID: $memoryId")
    if (!deleted) TextButton(onClick = { open = true }) { Text("View Saved Memory") }
    if (!open) return

    var attempt by remember { mutableIntStateOf(0) }
    var record by remember(attempt, contentRevision, deleted) { mutableStateOf<SavedMemoryText?>(null) }
    var status by remember(attempt, contentRevision, deleted) { mutableStateOf("Loading device memory…") }
    LaunchedEffect(draftId, memoryId, attempt, contentRevision, deleted) {
        if (deleted) return@LaunchedEffect
        try {
            record = read()
            if (record == null) status = "This memory can no longer be found for this task."
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            status = "Unable to read device memory. Make sure the device is unlocked and available, then try again."
        }
    }
    AlertDialog(
        onDismissRequest = { open = false },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("Saved Memory") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                record?.let {
                    Text("Version ${it.revision}", style = MaterialTheme.typography.titleSmall)
                    Text(it.content)
                } ?: Text(if (deleted) "This memory can no longer be found for this task." else status)
            }
        },
        confirmButton = { if (!deleted) TextButton(onClick = { attempt++ }) { Text("Refresh") } },
        dismissButton = { TextButton(onClick = { open = false }) { Text("Close") } },
    )
}
