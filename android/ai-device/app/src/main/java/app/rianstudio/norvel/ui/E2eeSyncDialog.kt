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
import app.rianstudio.norvel.design.R as DesignR
import app.rianstudio.norvel.core.ui.NorvelCard
import app.rianstudio.norvel.core.ui.NorvelStatusBanner
import app.rianstudio.norvel.core.ui.norvelString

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
                "Your account session expired. Sign in again to use cloud sync."
            } else {
                "Could not reach the account service for sync status. Check your network and retry."
            }
            noticeError = true
        }
        loading = false
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(norvelString(DesignR.string.norvel_e2ee_title)) },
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
                    "Your sync passphrase derives encryption keys locally. The server stores only ciphertext and version numbers and cannot recover a lost passphrase.",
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
                            "Initialize an end-to-end encrypted sync vault for \"$username\" (at least $MIN_SYNC_PASSPHRASE_CHARS characters).",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedSecureTextField(
                            state = passphraseField,
                            label = { Text(norvelString(DesignR.string.norvel_e2ee_create_passphrase)) },
                            textObfuscationMode = TextObfuscationMode.RevealLastTyped,
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.medium,
                            colors = RianDefaults.textFieldColors(),
                        )
                        OutlinedSecureTextField(
                            state = confirmPassphraseField,
                            label = { Text(norvelString(DesignR.string.norvel_e2ee_confirm_passphrase)) },
                            textObfuscationMode = TextObfuscationMode.RevealLastTyped,
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.medium,
                            colors = RianDefaults.textFieldColors(),
                        )
                    }

                    !localUnlocked -> {
                        Text(
                            "An encrypted sync vault exists on the server (v${currentVault.latestVersion}). Enter your passphrase to unlock on this device and pull memories.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedSecureTextField(
                            state = passphraseField,
                            label = { Text(norvelString(DesignR.string.norvel_e2ee_enter_passphrase)) },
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
                                Text(norvelString(DesignR.string.norvel_e2ee_unlocked_title), style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Local v$lastSyncedVersion · Cloud v${currentVault.latestVersion}",
                                    style = RianType.mono,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                val syncedText = if (lastSyncedAtMs > 0L) {
                                    "Last synced: " + DateFormat.getDateTimeInstance().format(Date(lastSyncedAtMs))
                                } else {
                                    "Initial full sync not completed yet"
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
                                    notice = "Cleared cached sync key on this device. Cloud ciphertext remains untouched."
                                    noticeError = false
                                    onSyncStateChanged()
                                },
                                enabled = !busy,
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(norvelString(DesignR.string.norvel_e2ee_lock_clear))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val currentVault = status
            when {
                currentVault == null -> TextButton(onClick = onDismiss) { Text(norvelString(DesignR.string.norvel_action_close)) }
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
                                    notice = "Vault initialized: uploaded ${summary.pushedCount} items (v${summary.latestVersion})."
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
                        Text(norvelString(DesignR.string.norvel_e2ee_init_sync))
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
                                    notice = "Unlocked and synced: pulled ${summary.pulledCount}, uploaded ${summary.pushedCount} (v${summary.latestVersion})."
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
                        Text(norvelString(DesignR.string.norvel_e2ee_unlock_sync))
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
                                    notice = "Sync complete: pulled ${summary.pulledCount}, uploaded ${summary.pushedCount}, resolved ${summary.conflictCount} conflicts (v${summary.latestVersion})."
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
                        Text(norvelString(DesignR.string.norvel_e2ee_sync_now))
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
                Text(norvelString(DesignR.string.norvel_action_close))
            }
        },
    )
}

private fun formatSyncError(err: Throwable): String = when (err) {
    is SyncFailure -> when (err.issue) {
        SyncIssue.PASSPHRASE_TOO_SHORT -> "Sync passphrase must be at least $MIN_SYNC_PASSPHRASE_CHARS characters."
        SyncIssue.WRONG_PASSPHRASE -> "Incorrect sync passphrase. No local memories were modified."
        SyncIssue.VAULT_NOT_INITIALIZED -> "Cloud sync vault has not been initialized yet."
        SyncIssue.VAULT_LOCKED_ON_DEVICE -> "Local sync key is locked. Enter your passphrase to unlock."
        SyncIssue.UNSUPPORTED_VAULT_FORMAT -> "Cloud sync vault format is not supported by this version."
    }

    is AccountFailure -> when (err.errorCode) {
        "VAULT_ALREADY_INITIALIZED" -> "Cloud sync vault already exists. Refresh and unlock with your existing passphrase."
        else -> "Sync request failed (HTTP ${err.status}). Please try again later."
    }

    else -> "Sync failed. Ensure the device is unlocked and connected to the network."
}
