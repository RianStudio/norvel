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
    if (service.stopping) Text("本机提醒已关闭，联网后撤销通知授权。")
    TextButton(onClick = { scope.launch {
        try {
            withContext(Dispatchers.IO) { service.stop() }
            failed = false
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    } }) { Text(if (service.stopping) "重试撤销通知授权" else "关闭本机复查通知") }
    if (failed) Text("关闭未完成，请重试。")
}

@Composable
internal fun ReviewListenerControls(api: AccountApi, device: AccountDevice) {
    val service = noticeSettings()
    var open by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val grant = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        message = if (allowed) "通知权限已允许。点启用以订阅这台宿主。" else "可在系统设置中允许通知，复查清单仍可使用。"
    }
    TextButton(onClick = { open = true }) { Text("手机复查通知") }
    if (!open) return
    AlertDialog(onDismissRequest = { if (!busy) open = false }, title = { Text("手机复查通知") },
        text = { androidx.compose.foundation.layout.Column {
            Text("手机约每 15 分钟联网核对，宿主在线并确认到期后显示通用通知。系统省电可能延迟投递。点击后需登录查看。")
            if (service.device == null) {
                Button(enabled = !busy && device.online, onClick = {
                    if (!service.permitted()) {
                        if (Build.VERSION.SDK_INT >= 33) grant.launch(Manifest.permission.POST_NOTIFICATIONS)
                        else message = "请在系统设置允许通知。"
                    } else {
                        busy = true
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { service.enable(api, device.id) }
                                message = "已启用这台宿主的复查通知。"
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { message = "启用失败，请核对网络和通知权限后重试。" }
                            finally { busy = false }
                        }
                    }
                }) { Text("在本机启用复查通知") }
            } else Text(if (service.device == device.id.toString() && !service.stopping) "本机已订阅此宿主" else "请先关闭本机已有的通知授权。")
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
                            message = "已撤销此宿主的全部手机通知授权。"
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { message = "撤销未确认，请重新联网核对。" }
                        finally { confirm = false; busy = false }
                    }
                }
            }) { Text(if (confirm) "确认撤销所有手机的通知授权" else "撤销此宿主的全部通知授权") }
            if (message.isNotEmpty()) Text(message)
        } },
        confirmButton = { TextButton(enabled = !busy, onClick = { open = false }) { Text("关闭") } })
}
