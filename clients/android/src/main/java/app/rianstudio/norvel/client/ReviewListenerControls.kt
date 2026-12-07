package app.rianstudio.norvel.client

import android.Manifest
import android.content.SharedPreferences
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.rianstudio.norvel.core.account.AccountApi
import app.rianstudio.norvel.core.account.AccountDevice

@Composable
private fun noticeSettings(): ReviewNotices {
    val app = LocalContext.current.applicationContext
    val service = remember(app) { ReviewNotices(app) }
    var revision by remember { mutableIntStateOf(0) }
    DisposableEffect(service) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> revision++ }
        service.prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { service.prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return remember(revision) { ReviewNotices(app) }
}

@Composable
internal fun LocalReviewNoticeControl() {
    val service = noticeSettings()
    if (service.device == null) return
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    if (service.stopping) Text("Local reminders turned off. Notification access will be revoked once online.")
    TextButton(onClick = { scope.launch {
        try {
            withContext(Dispatchers.IO) { service.stop() }
            failed = false
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    } }) { Text(if (service.stopping) "Retry Revoking Notification Access" else "Turn Off Local Review Notices") }
    if (failed) Text("Did not finish turning off. Please retry.")
}

@Composable
internal fun ReviewListenerControls(api: AccountApi, device: AccountDevice) {
    val service = noticeSettings()
    var open by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val grant = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        message = if (allowed) "Notifications allowed. Tap Enable to subscribe to this host." else "You can allow notifications in system settings. The review queue remains available."
    }
    TextButton(onClick = { open = true }) { Text("Phone Review Notices") }
    if (!open) return
    AlertDialog(onDismissRequest = { if (!busy) open = false }, title = { Text("Phone Review Notices") },
        text = { androidx.compose.foundation.layout.Column {
            Text("Your phone checks online roughly every 15 minutes and displays a generic notice when the host is online and confirms a due review. Battery optimization may delay delivery. Sign in is required after tapping.")
            if (service.device == null) {
                Button(enabled = !busy && device.online, onClick = {
                    if (!service.permitted()) {
                        if (Build.VERSION.SDK_INT >= 33) grant.launch(Manifest.permission.POST_NOTIFICATIONS)
                        else message = "Allow notifications in system settings."
                    } else {
                        busy = true
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { service.enable(api, device.id) }
                                message = "Review notices enabled for this host."
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { message = "Could not enable. Check network and notification permissions, then retry." }
                            finally { busy = false }
                        }
                    }
                }) { Text("Enable Review Notices on This Device") }
            } else Text(if (service.device == device.id.toString() && !service.stopping) "This device is subscribed to this host" else "Turn off existing notification access on this device first.")
            var confirm by remember { mutableStateOf(false) }
            TextButton(enabled = !busy, onClick = {
                if (!confirm) confirm = true else {
                    busy = true
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                api.revokeReviewListeners(device.id)
                                if (service.device == device.id.toString()) service.stop()
                            }
                            message = "Revoked all phone notification access for this host."
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { message = "Revocation unconfirmed. Reconnect and verify." }
                        finally { confirm = false; busy = false }
                    }
                }
            }) { Text(if (confirm) "Confirm Revoking All Phone Notifications" else "Revoke All Phone Notifications for Host") }
            if (message.isNotEmpty()) Text(message)
        } },
        confirmButton = { TextButton(enabled = !busy, onClick = { open = false }) { Text("Close") } })
}
