package app.rianstudio.norvel.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.rianstudio.designsystem.theme.RianDefaults
import kotlinx.coroutines.launch
import app.rianstudio.norvel.R
import app.rianstudio.norvel.storage.MAX_MEMORY_BYTES
import app.rianstudio.norvel.storage.MemoryFailure
import app.rianstudio.norvel.storage.MemoryIssue
import app.rianstudio.norvel.storage.StoreFailure

@Composable
internal fun MemoryReviewDialog(
    initialText: String,
    originalRevision: Int?,
    save: suspend (String) -> Unit,
    saved: () -> Unit,
    dismiss: () -> Unit,
    invalidated: (() -> Unit)? = null,
    savedMemoryId: String? = null,
) {
    val draft = remember { TextFieldState(initialText) }
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var failureMessage by remember { mutableStateOf<Int?>(null) }
    val text = draft.text.toString().trim()
    if (savedMemoryId != null) {
        AlertDialog(onDismissRequest = dismiss, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            title = { Text("This draft has already been saved") }, text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Saved memory ID: $savedMemoryId")
                    if (draft.text.toString() != initialText) {
                        Text("Edited text")
                        Text(draft.text.toString())
                    }
                }
            }, confirmButton = { TextButton(onClick = dismiss) { Text("Back to Details") } })
        return
    }
    val tooLong = text.toByteArray().size > MAX_MEMORY_BYTES
    val hasChange = originalRevision == null || text != initialText.trim()
    val ready = !saving && text.isNotEmpty() && !tooLong && hasChange
    val title = if (originalRevision == null) R.string.memory_review else R.string.memory_correct

    AlertDialog(
        onDismissRequest = { if (!saving) dismiss() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(stringResource(title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    if (originalRevision == null) stringResource(R.string.memory_review_notice)
                    else stringResource(R.string.memory_original_version, originalRevision),
                )
                OutlinedTextField(
                    state = draft,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !saving,
                    label = { Text(stringResource(R.string.memory_label)) },
                    isError = tooLong,
                    colors = RianDefaults.textFieldColors(),
                    lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 2, maxHeightInLines = 5),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    inputTransformation = InputTransformation {
                        if (length > MAX_MEMORY_BYTES) revertAllChanges()
                    },
                )
                val message = if (tooLong) R.string.memory_invalid else failureMessage
                if (message != null) {
                    Text(
                        stringResource(message),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = ready,
                onClick = {
                    if (!saving) {
                        saving = true
                        failureMessage = null
                        scope.launch {
                            try {
                                save(text)
                                saved()
                            } catch (failure: StoreFailure) {
                                failureMessage = failure.issue.messageResource()
                            } catch (failure: MemoryFailure) {
                                if (invalidated != null && failure.issue != MemoryIssue.RECEIPT_LIMIT) invalidated()
                                else failureMessage = failure.issue.reviewMessage(originalRevision != null)
                            } finally {
                                saving = false
                            }
                        }
                    }
                },
            ) {
                Text(stringResource(R.string.memory_confirm_save))
            }
        },
        dismissButton = {
            TextButton(onClick = dismiss, enabled = !saving, colors = RianDefaults.textButtonColors()) {
                Text(stringResource(R.string.memory_cancel))
            }
        },
    )
}

private fun MemoryIssue.reviewMessage(correcting: Boolean): Int = when (this) {
    MemoryIssue.NOT_FOUND -> R.string.memory_missing
    MemoryIssue.CONFLICT -> if (correcting) R.string.memory_conflict else R.string.memory_create_conflict
    MemoryIssue.REQUEST_EXPIRED -> R.string.memory_review_expired
    MemoryIssue.RECEIPT_LIMIT -> R.string.memory_receipt_limit
}
