package app.rianstudio.norvel.core.tasks

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy

@Composable
internal fun EditTaskInstructionDialog(initial: String, dismiss: () -> Unit, submit: (String) -> Unit) {
    val field = remember(initial) { TextFieldState(initial) }
    val value = field.text.toString().trim()
    AlertDialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("Edit Instructions") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(state = field, label = { Text("Instructions") },
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    inputTransformation = InputTransformation { if (length > 4096) revertAllChanges() })
                Text("Saving will clear the draft generated under the previous instructions. Content already saved as a memory remains available in your memory list.")
            }
        },
        confirmButton = {
            Button(onClick = { submit(value) }, enabled = value.isNotBlank() && value != initial &&
                Charsets.UTF_8.newEncoder().canEncode(value) && value.encodeToByteArray().size <= 4096) { Text("Save Instructions") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Back") } },
    )
}
