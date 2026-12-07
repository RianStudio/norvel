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
    Text("已保存的记忆编号 $memoryId")
    if (!deleted) TextButton(onClick = { open = true }) { Text("查看已保存的记忆") }
    if (!open) return

    var attempt by remember { mutableIntStateOf(0) }
    var record by remember(attempt, contentRevision, deleted) { mutableStateOf<SavedMemoryText?>(null) }
    var status by remember(attempt, contentRevision, deleted) { mutableStateOf("正在读取设备记忆…") }
    LaunchedEffect(draftId, memoryId, attempt, contentRevision, deleted) {
        if (deleted) return@LaunchedEffect
        try {
            record = read()
            if (record == null) status = "当前任务已无法找到这条记忆。"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            status = "无法读取设备记忆，请确认设备已解锁且可用后重试。"
        }
    }
    AlertDialog(
        onDismissRequest = { open = false },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("已保存的记忆") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                record?.let {
                    Text("当前版本 ${it.revision}", style = MaterialTheme.typography.titleSmall)
                    Text(it.content)
                } ?: Text(if (deleted) "当前任务已无法找到这条记忆。" else status)
            }
        },
        confirmButton = { if (!deleted) TextButton(onClick = { attempt++ }) { Text("刷新记忆") } },
        dismissButton = { TextButton(onClick = { open = false }) { Text("关闭") } },
    )
}
