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
    TextButton(onClick = { open = true }) { Text("System Reminder Settings") }
    if (!open) return
    val scope = rememberCoroutineScope()
    var policy by remember { mutableStateOf(service.policy()) }
    var permitted by remember { mutableStateOf(service.permitted()) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permitted = service.permitted() }
    AlertDialog(
        onDismissRequest = { if (!saving) open = false },
        title = { Text("System Review Reminders") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(Modifier.fillMaxWidth().toggleable(value = policy.enabled, enabled = !saving, role = Role.Switch,
                    onValueChange = { policy = policy.copy(enabled = it) }),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Enable system notifications")
                    Switch(checked = policy.enabled, onCheckedChange = null)
                }
                if (policy.enabled) {
                    Text("Due reminders are processed after unlock; system battery policies may delay delivery.")
                    if (!permitted) {
                        if (Build.VERSION.SDK_INT >= 33) TextButton(onClick = {
                            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }) { Text("Request Notification Permission") }
                        TextButton(onClick = {
                            context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                        }) { Text("Open System Notification Settings") }
                    }
                    Text("Quiet hours")
                    for ((start, end) in listOf(22 to 8, 23 to 7, 0 to 0)) {
                        FilterChip(selected = policy.quietStart == start && policy.quietEnd == end,
                            onClick = { policy = policy.copy(quietStart = start, quietEnd = end) },
                            label = { Text(if (start == end) "Off" else "${start}:00 to ${end}:00") })
                    }
                    Text("Minimum interval")
                    for (minutes in listOf(15, 60, 180)) {
                        FilterChip(selected = policy.gapMinutes == minutes,
                            onClick = { policy = policy.copy(gapMinutes = minutes) }, label = { Text("$minutes min") })
                    }
                }
                if (error) Text("Settings not saved. Please try again.")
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
        }) { Text("Save Settings") } },
        dismissButton = { TextButton(enabled = !saving, onClick = { open = false }) { Text("Back") } },
    )
}
