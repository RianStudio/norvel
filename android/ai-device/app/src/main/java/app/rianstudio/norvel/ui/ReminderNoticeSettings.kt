package app.rianstudio.norvel.ui

import android.Manifest
import android.os.Build
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.rianstudio.norvel.reminders.ReminderNotifications

@Composable
internal fun ReminderNoticeSettings() {
    val context = LocalContext.current
    val service = remember(context) { ReminderNotifications(context) }
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text("系统提醒设置") }
    if (!open) return
    val scope = rememberCoroutineScope()
    var policy by remember { mutableStateOf(service.policy()) }
    var permitted by remember { mutableStateOf(service.permitted()) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permitted = service.permitted() }
    AlertDialog(
        onDismissRequest = { if (!saving) open = false },
        title = { Text("系统复查提醒") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(Modifier.fillMaxWidth().toggleable(value = policy.enabled, enabled = !saving, role = Role.Switch,
                    onValueChange = { policy = policy.copy(enabled = it) }),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("启用设备系统通知")
                    Switch(checked = policy.enabled, onCheckedChange = null)
                }
                if (policy.enabled) {
                    Text("解锁后处理到期提醒，系统省电可能延后通知。")
                    if (!permitted) {
                        if (Build.VERSION.SDK_INT >= 33) TextButton(onClick = {
                            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }) { Text("请求通知权限") }
                        TextButton(onClick = {
                            context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                        }) { Text("打开系统通知设置") }
                    }
                    Text("安静时间")
                    for ((start, end) in listOf(22 to 8, 23 to 7, 0 to 0)) {
                        FilterChip(selected = policy.quietStart == start && policy.quietEnd == end,
                            onClick = { policy = policy.copy(quietStart = start, quietEnd = end) },
                            label = { Text(if (start == end) "关闭安静时段" else "${start}:00 至次日 ${end}:00") })
                    }
                    Text("最小通知间隔")
                    for (minutes in listOf(15, 60, 180)) {
                        FilterChip(selected = policy.gapMinutes == minutes,
                            onClick = { policy = policy.copy(gapMinutes = minutes) }, label = { Text("$minutes 分钟") })
                    }
                }
                if (error) Text("设置未保存，请重试。")
            }
        },
        confirmButton = { Button(enabled = !saving && (!policy.enabled || permitted), onClick = {
            if (!saving) {
                saving = true
                val selected = policy
                scope.launch {
                    val saved = withContext(Dispatchers.IO) { service.configure(selected) }
                    saving = false
                    if (saved) open = false else error = true
                }
            }
        }) { Text("保存设置") } },
        dismissButton = { TextButton(enabled = !saving, onClick = { open = false }) { Text("返回") } },
    )
}
