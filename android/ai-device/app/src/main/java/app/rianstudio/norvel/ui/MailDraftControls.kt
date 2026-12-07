package app.rianstudio.norvel.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import app.rianstudio.norvel.editors.SignedEditor
import app.rianstudio.norvel.mail.mailEditors
import app.rianstudio.norvel.mail.openApprovedMail
import app.rianstudio.norvel.storage.EditorPreviewTime
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.storage.MAX_MEMORY_BYTES
import app.rianstudio.norvel.storage.MAIL_SUBJECT
import app.rianstudio.norvel.storage.MailHandoff
import app.rianstudio.norvel.storage.MemoryFailure
import app.rianstudio.norvel.storage.StoreFailure
import app.rianstudio.norvel.storage.TaskDetail
import app.rianstudio.norvel.storage.validMailBody
import app.rianstudio.norvel.storage.validMailRecipient
import java.text.DateFormat
import java.util.Date
import java.util.UUID

private data class MailPreview(
    val id: UUID, val editor: SignedEditor, val address: String, val body: String, val at: EditorPreviewTime, val session: Int,
)

@Composable
internal fun MailDraftControls(store: DeviceStore, detail: TaskDetail, refresh: () -> Unit) {
    val activity = LocalActivity.current as DraftTaskActivity
    var choices by remember(detail) { mutableStateOf<List<SignedEditor>?>(null) }
    var preview by remember(detail) { mutableStateOf<MailPreview?>(null) }
    var showHistory by remember(detail.task.taskId) { mutableStateOf(false) }
    var opening by remember { mutableStateOf(false) }
    var last by remember(detail.task.taskId) { mutableStateOf<MailHandoff?>(null) }
    var message by remember(detail) { mutableStateOf("") }
    var visible by remember(detail) { mutableStateOf(true) }
    DisposableEffect(detail) { onDispose { visible = false } }
    LaunchedEffect(detail) {
        try { last = store.lastMailHandoff(detail.task.taskId) }
        catch (_: StoreFailure) { message = "Could not read mail handoff records." }
    }
    val draft = detail.draft
    if (draft != null && detail.task.cancelledAt == null) {
        OutlinedButton(enabled = !opening, onClick = { message = ""; choices = activity.mailEditors() }) {
            Text("Open Draft in Mail")
        }
    }
    last?.let { receipt ->
        Text("Last mail handoff · " + receipt.outcomeText())
        Text(receipt.address + " · " + DateFormat.getDateTimeInstance().format(Date(receipt.approvedAt)))
        Text(receipt.component, style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { showHistory = true }) { Text("View Mail History") }
    }
    if (showHistory) MailHistory(store, detail.task.taskId, draft) { showHistory = false }
    if (message.isNotEmpty()) Text(message)
    val editors = choices ?: return
    if (draft == null) return
    val close = { choices = null; preview = null }
    val secure = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)
    val address = remember(draft.draftId) { TextFieldState() }
    var edited by remember(draft.draftId) { mutableStateOf<TextFieldState?>(null) }
    val selected = preview
    if (selected == null) {
        fun currentBody() = edited?.text?.toString() ?: draft.content
        fun currentRecipient() = address.text.toString().trim()
        val validBody = validMailBody(currentBody())
        val canPreview = validBody && validMailRecipient(currentRecipient())
        AlertDialog(onDismissRequest = close, properties = secure, title = { Text("Choose Mail App") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (editors.isEmpty()) Text("No mail apps available on this device.")
                    else {
                        OutlinedTextField(state = address, label = { Text("Recipient email") },
                            lineLimits = TextFieldLineLimits.SingleLine,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false),
                            inputTransformation = InputTransformation { if (length > 254) revertAllChanges() })
                        val field = edited
                        if (field == null) {
                            TextButton(onClick = { edited = TextFieldState(draft.content) }) { Text("Edit Email Body") }
                        } else {
                            OutlinedTextField(state = field, label = { Text("Email body") },
                                lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 5),
                                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                                inputTransformation = InputTransformation { if (length > MAX_MEMORY_BYTES) revertAllChanges() },
                                isError = !validBody)
                            TextButton(onClick = { edited = null }) { Text("Restore Original Draft") }
                        }
                        if (!validBody) Text("Enter valid body text up to 4096 UTF-8 bytes.")
                        editors.forEach { editor ->
                            TextButton(enabled = canPreview, onClick = {
                                val recipient = currentRecipient()
                                val body = currentBody()
                                if (validMailRecipient(recipient) && validMailBody(body)) {
                                    preview = MailPreview(UUID.randomUUID(), editor, recipient, body, EditorPreviewTime(), activity.session)
                                }
                            }) { Column { Text(editor.label); Text(editor.component.flattenToShortString()) } }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = close) { Text("Back") } },
        )
        return
    }
    val edit = {
        choices = activity.mailEditors()
        preview = null
    }
    AlertDialog(onDismissRequest = close, properties = secure, title = { Text("Open draft in mail app?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(selected.editor.label)
                Text(selected.editor.component.flattenToShortString(), style = MaterialTheme.typography.bodySmall)
                Text("To: " + selected.address)
                Text("Subject: " + MAIL_SUBJECT)
                Text("Email Body", style = MaterialTheme.typography.titleSmall)
                Text(selected.body)
                Text("Confirming opens this draft in the selected mail app. You decide there whether to send it.")
                TextButton(onClick = edit) { Text("Back to Edit") }
            }
        },
        confirmButton = {
            EditorApprovalButton(selected.at, !opening, "Open Mail Composer", reselect = edit) {
                if (opening) return@EditorApprovalButton
                opening = true
                close()
                activity.lifecycleScope.launch {
                    try {
                        last = store.openMailDraft(selected.id, detail, selected.address, selected.editor.component.flattenToString(),
                            selected.editor.signer, selected.at, selected.body) { address, body ->
                            visible && activity.ownsForegroundSession(selected.session) &&
                                activity.openApprovedMail(selected.editor, address, body)
                        }
                    } catch (_: MemoryFailure) {
                        message = "Draft or approval changed. Please check again."
                        refresh()
                    }
                      catch (_: StoreFailure) { message = "Could not verify mail handoff result. Check task history." }
                    finally { opening = false }
                }
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}
