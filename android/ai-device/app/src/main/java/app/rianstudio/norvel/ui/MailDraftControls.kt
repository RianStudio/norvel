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
        catch (_: StoreFailure) { message = "无法读取邮件交接记录。" }
    }
    val draft = detail.draft
    if (draft != null && detail.task.cancelledAt == null) {
        OutlinedButton(enabled = !opening, onClick = { message = ""; choices = activity.mailEditors() }) {
            Text("用邮件打开草稿")
        }
    }
    last?.let { receipt ->
        Text("上次邮件交接 · " + receipt.outcomeText())
        Text(receipt.address + " · " + DateFormat.getDateTimeInstance().format(Date(receipt.approvedAt)))
        Text(receipt.component, style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { showHistory = true }) { Text("查看邮件交接记录") }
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
        AlertDialog(onDismissRequest = close, properties = secure, title = { Text("选择邮件应用") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (editors.isEmpty()) Text("这台设备上没有可写邮件的应用。")
                    else {
                        OutlinedTextField(state = address, label = { Text("收件人邮箱") },
                            lineLimits = TextFieldLineLimits.SingleLine,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false),
                            inputTransformation = InputTransformation { if (length > 254) revertAllChanges() })
                        val field = edited
                        if (field == null) {
                            TextButton(onClick = { edited = TextFieldState(draft.content) }) { Text("编辑此次邮件正文") }
                        } else {
                            OutlinedTextField(state = field, label = { Text("此次邮件正文") },
                                lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 5),
                                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                                inputTransformation = InputTransformation { if (length > MAX_MEMORY_BYTES) revertAllChanges() },
                                isError = !validBody)
                            TextButton(onClick = { edited = null }) { Text("恢复任务原稿") }
                        }
                        if (!validBody) Text("请输入有效正文，最多 4096 个 UTF-8 字节。")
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
            confirmButton = { TextButton(onClick = close) { Text("返回") } },
        )
        return
    }
    val edit = {
        choices = activity.mailEditors()
        preview = null
    }
    AlertDialog(onDismissRequest = close, properties = secure, title = { Text("将这份草稿交给邮件应用？") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(selected.editor.label)
                Text(selected.editor.component.flattenToShortString(), style = MaterialTheme.typography.bodySmall)
                Text("收件人 · " + selected.address)
                Text("主题 · " + MAIL_SUBJECT)
                Text("邮件正文", style = MaterialTheme.typography.titleSmall)
                Text(selected.body)
                Text("确认后将请求系统用所选应用打开这封草稿。你可以在邮件应用中决定是否发送。")
                TextButton(onClick = edit) { Text("返回修改") }
            }
        },
        confirmButton = {
            EditorApprovalButton(selected.at, !opening, "确认打开邮件编辑器", reselect = edit) {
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
                        message = "草稿或批准已变化，请重新核对。"
                        refresh()
                    }
                      catch (_: StoreFailure) { message = "无法核对邮件交接结果，请重新查看任务记录。" }
                    finally { opening = false }
                }
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}
