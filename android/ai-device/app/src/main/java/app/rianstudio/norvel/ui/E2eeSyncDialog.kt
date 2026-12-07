package app.rianstudio.norvel.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousRoundedRectangle
import com.rianstudio.designsystem.theme.RianDefaults
import com.rianstudio.designsystem.theme.RianType
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.rianstudio.norvel.core.account.AccountApi
import app.rianstudio.norvel.core.account.AccountFailure
import app.rianstudio.norvel.core.account.SyncVaultStatus
import app.rianstudio.norvel.storage.AccountTaskOwner
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.sync.AccountApiSyncTransport
import app.rianstudio.norvel.sync.DeviceStoreSyncAdapter
import app.rianstudio.norvel.sync.E2eeSyncEngine
import app.rianstudio.norvel.sync.MIN_SYNC_PASSPHRASE_CHARS
import app.rianstudio.norvel.sync.SyncFailure
import app.rianstudio.norvel.sync.SyncIssue
import app.rianstudio.norvel.sync.SyncStatePersistence
import app.rianstudio.norvel.core.ui.NorvelCard
import app.rianstudio.norvel.core.ui.NorvelStatusBanner

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun E2eeSyncDialog(
    origin: String,
    username: String,
    deviceId: String,
    api: AccountApi,
    store: DeviceStore,
    persistence: SyncStatePersistence,
    onSyncStateChanged: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val engine = remember(origin, username, deviceId, api, store, persistence) {
        E2eeSyncEngine(
            origin = origin,
            username = username,
            sourceDeviceId = deviceId,
            transport = AccountApiSyncTransport(api),
            localStore = DeviceStoreSyncAdapter(store),
            persistence = persistence,
            activeOwner = AccountTaskOwner(origin, deviceId),
        )
    }

    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<SyncVaultStatus?>(null) }
    var localUnlocked by remember { mutableStateOf(false) }
    var lastSyncedVersion by remember { mutableLongStateOf(0L) }
    var lastSyncedAtMs by remember { mutableLongStateOf(0L) }
    val passphraseField = remember { TextFieldState() }
    val confirmPassphraseField = remember { TextFieldState() }
    var notice by remember { mutableStateOf("") }
    var noticeError by remember { mutableStateOf(false) }

    fun refreshLocalSnapshot() {
        val loaded = engine.loadLocalState()
        if (loaded != null) {
            localUnlocked = true
            lastSyncedVersion = loaded.lastSyncedVersion
            lastSyncedAtMs = loaded.lastSyncedAtMs
            loaded.wipeKey()
        } else {
            localUnlocked = false
            lastSyncedVersion = 0L
            lastSyncedAtMs = 0L
        }
    }

    LaunchedEffect(Unit) {
        loading = true
        runCatching {
            val remote = withContext(Dispatchers.IO) { api.syncVaultStatus() }
            status = remote
            withContext(Dispatchers.IO) { refreshLocalSnapshot() }
        }.onFailure { err ->
            notice = if (err is AccountFailure && err.status == 401) {
                "当前账号登录状态已失效，请重新登录后使用云同步。"
            } else {
                "无法连接账号服务获取同步状态，请检查网络后重试。"
            }
            noticeError = true
        }
        loading = false
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("E2EE 加密云同步") },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (loading || busy) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = RianDefaults.progress,
                    )
                }
                NorvelStatusBanner(
                    "恢复口令仅在本机派生加密密钥，服务端只存储密文与版本号；遗失口令无法由服务器找回。",
                    isError = false,
                )
                if (notice.isNotEmpty()) {
                    NorvelStatusBanner(notice, isError = noticeError)
                }

                val currentVault = status
                when {
                    currentVault == null -> Unit
                    !currentVault.initialized -> {
                        Text(
                            "为账号「$username」初始化端到端加密云同步库（至少 $MIN_SYNC_PASSPHRASE_CHARS 位口令）。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedSecureTextField(
                            state = passphraseField,
                            label = { Text("设置同步口令") },
                            textObfuscationMode = TextObfuscationMode.RevealLastTyped,
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.medium,
                            colors = RianDefaults.textFieldColors(),
                        )
                        OutlinedSecureTextField(
                            state = confirmPassphraseField,
                            label = { Text("确认同步口令") },
                            textObfuscationMode = TextObfuscationMode.RevealLastTyped,
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.medium,
                            colors = RianDefaults.textFieldColors(),
                        )
                    }

                    !localUnlocked -> {
                        Text(
                            "服务端已有加密同步库（版本 v${currentVault.latestVersion}），输入同步口令在本机解锁并拉取记忆。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedSecureTextField(
                            state = passphraseField,
                            label = { Text("输入同步口令") },
                            textObfuscationMode = TextObfuscationMode.RevealLastTyped,
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.medium,
                            colors = RianDefaults.textFieldColors(),
                        )
                    }

                    else -> {
                        NorvelCard(shape = ContinuousRoundedRectangle(16.dp)) {
                            Column(
                                Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text("本机同步库已解锁", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "本机版本 v$lastSyncedVersion · 云端版本 v${currentVault.latestVersion}",
                                    style = RianType.mono,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                val syncedText = if (lastSyncedAtMs > 0L) {
                                    "最近同步：" + DateFormat.getDateTimeInstance().format(Date(lastSyncedAtMs))
                                } else {
                                    "尚未完成首次全量同步"
                                }
                                Text(
                                    syncedText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    persistence.clear()
                                    localUnlocked = false
                                    passphraseField.clearText()
                                    confirmPassphraseField.clearText()
                                    notice = "已在本机清除同步密钥缓存，服务端密文保留不变。"
                                    noticeError = false
                                    onSyncStateChanged()
                                },
                                enabled = !busy,
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("锁定并清除本机缓存密钥")
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val currentVault = status
            when {
                currentVault == null -> TextButton(onClick = onDismiss) { Text("关闭") }
                !currentVault.initialized -> {
                    val pass = passphraseField.text.toString()
                    val confirm = confirmPassphraseField.text.toString()
                    Button(
                        enabled = !busy &&
                            pass.length in MIN_SYNC_PASSPHRASE_CHARS..128 &&
                            pass == confirm,
                        onClick = {
                            busy = true
                            notice = ""
                            scope.launch {
                                runCatching {
                                    withContext(Dispatchers.IO) { engine.setupAndSync(pass) }
                                }.onSuccess { summary ->
                                    passphraseField.clearText()
                                    confirmPassphraseField.clearText()
                                    status = withContext(Dispatchers.IO) { api.syncVaultStatus() }
                                    withContext(Dispatchers.IO) { refreshLocalSnapshot() }
                                    notice = "同步库已初始化：上传 ${summary.pushedCount} 项（v${summary.latestVersion}）。"
                                    noticeError = false
                                    onSyncStateChanged()
                                }.onFailure { err ->
                                    notice = formatSyncError(err)
                                    noticeError = true
                                }
                                busy = false
                            }
                        },
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text("初始化并同步")
                    }
                }

                !localUnlocked -> {
                    val pass = passphraseField.text.toString()
                    Button(
                        enabled = !busy && pass.length in MIN_SYNC_PASSPHRASE_CHARS..128,
                        onClick = {
                            busy = true
                            notice = ""
                            scope.launch {
                                runCatching {
                                    withContext(Dispatchers.IO) {
                                        engine.unlockAndSync(pass, currentVault)
                                    }
                                }.onSuccess { summary ->
                                    passphraseField.clearText()
                                    status = withContext(Dispatchers.IO) { api.syncVaultStatus() }
                                    withContext(Dispatchers.IO) { refreshLocalSnapshot() }
                                    notice = "已解锁并同步：拉取 ${summary.pulledCount} 项，上传 ${summary.pushedCount} 项（v${summary.latestVersion}）。"
                                    noticeError = false
                                    onSyncStateChanged()
                                }.onFailure { err ->
                                    notice = formatSyncError(err)
                                    noticeError = true
                                }
                                busy = false
                            }
                        },
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text("解锁并同步")
                    }
                }

                else -> {
                    Button(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            notice = ""
                            scope.launch {
                                runCatching {
                                    withContext(Dispatchers.IO) { engine.syncNow() }
                                }.onSuccess { summary ->
                                    status = withContext(Dispatchers.IO) { api.syncVaultStatus() }
                                    withContext(Dispatchers.IO) { refreshLocalSnapshot() }
                                    notice = "同步完成：拉取 ${summary.pulledCount} 项，上传 ${summary.pushedCount} 项，冲突处理 ${summary.conflictCount} 项（v${summary.latestVersion}）。"
                                    noticeError = false
                                    onSyncStateChanged()
                                }.onFailure { err ->
                                    notice = formatSyncError(err)
                                    noticeError = true
                                }
                                busy = false
                            }
                        },
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text("立即同步")
                    }
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !busy,
                colors = RianDefaults.textButtonColors(),
            ) {
                Text("关闭")
            }
        },
    )
}

private fun formatSyncError(err: Throwable): String = when (err) {
    is SyncFailure -> when (err.issue) {
        SyncIssue.PASSPHRASE_TOO_SHORT -> "同步口令至少需要 $MIN_SYNC_PASSPHRASE_CHARS 个字符。"
        SyncIssue.WRONG_PASSPHRASE -> "同步口令不正确，未修改本机任何记忆。"
        SyncIssue.VAULT_NOT_INITIALIZED -> "服务端同步库尚未初始化。"
        SyncIssue.VAULT_LOCKED_ON_DEVICE -> "本机同步密钥已锁定，请重新输入口令解锁。"
        SyncIssue.UNSUPPORTED_VAULT_FORMAT -> "云端同步库格式不受当前版本支持。"
    }

    is AccountFailure -> when (err.errorCode) {
        "VAULT_ALREADY_INITIALIZED" -> "云端同步库已存在，请刷新后使用原有口令解锁。"
        else -> "同步请求失败（HTTP ${err.status}），请稍后重试。"
    }

    else -> "同步过程中发生异常，请确认设备已解锁且网络可用。"
}
