package app.rianstudio.norvel.core.tasks

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy

@Composable
internal fun ConfirmTaskCancellation(instruction: String, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("Cancel this task?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(instruction)
                Text("Cancelling clears the task draft and stops review reminders. Already saved memories remain accessible.")
            }
        },
        confirmButton = { Button(onClick = confirm) { Text("Confirm Cancel") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Back") } })
}
