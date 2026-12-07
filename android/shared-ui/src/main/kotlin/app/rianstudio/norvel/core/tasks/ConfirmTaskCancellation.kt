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
        title = { Text("取消这项任务？") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(instruction)
                Text("取消后，任务草稿会被清除，复查提醒会结束。已保存的记忆仍可查看。")
            }
        },
        confirmButton = { Button(onClick = confirm) { Text("确认取消任务") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("返回") } })
}
