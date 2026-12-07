package app.rianstudio.norvel.core.account

import java.util.UUID
import java.util.Date
import java.text.DateFormat
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.rianstudio.designsystem.theme.Product
import com.rianstudio.designsystem.theme.RianDefaults
import com.rianstudio.designsystem.theme.RianMargin
import com.rianstudio.designsystem.theme.RianTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.rianstudio.norvel.design.R as DesignR
import app.rianstudio.norvel.core.ui.NorvelBrandMark
import app.rianstudio.norvel.core.ui.NorvelLocalized
import app.rianstudio.norvel.core.ui.NorvelStatusBanner
import app.rianstudio.norvel.core.ui.NorvelTopBar
import app.rianstudio.norvel.core.ui.norvelString
import app.rianstudio.norvel.core.ui.rememberThemeMode
import app.rianstudio.norvel.core.ui.withNorvelLocale

internal class DeviceIdentityUnavailable(val messageResource: Int) : Exception()

internal data class AccountSessionState(
    val username: String,
    val api: AccountApi,
    val keys: AccountMemoryKeys?,
    val devices: List<AccountDevice>,
    val detail: DeviceDetail?,
    val registeredDevice: RegisteredDevice?,
    val busy: Boolean,
    val presenceIssue: Boolean,
    val message: String,
)

internal data class AccountSessionActions(
    val refreshDevices: () -> Unit,
    val selectDevice: (UUID, Boolean) -> Unit,
    val clearSelection: () -> Unit,
    val signOut: () -> Unit,
    val renameDevice: (String) -> Unit = {},
    val changePassword: (String, String, (String?) -> Unit) -> Unit = { _, _, done -> done(null) },
    val deleteAccount: (String, (String?) -> Unit) -> Unit = { _, done -> done(null) },
)

// Shared by account-page recreations inside this APK, never saved across process death.
private object AccountLoginState {
    var retained by mutableStateOf<RetainedLogin?>(null)
}

internal fun clearRetainedAccountLogin(context: Context) {
    AccountLoginState.retained = null
    AccountSessionStore.clear(context.applicationContext)
}

internal fun updateRetainedAccountLogin(context: Context, login: RetainedLogin) {
    AccountLoginState.retained = login
    AccountSessionStore.save(context.applicationContext, login)
}

internal data class AttachedHostSession(
    val api: AccountApi,
    val keys: AccountMemoryKeys,
    val registeredDevice: RegisteredDevice,
    val username: String,
)

abstract class AccountActivity : ComponentActivity() {
    protected abstract val accountOrigin: String
    protected open val isDevice: Boolean = false
    protected open suspend fun installationId(): String = error("Device identity unavailable")
    protected open fun openLocalDevice(registered: Boolean) = Unit
    protected open val workspaceVisible: Boolean get() = false
    internal open fun attachedHostSession(): AttachedHostSession? = null
    protected open fun keepHostForegroundAcrossStop(): Boolean = false
    protected open fun isHostManagedExternally(): Boolean = false
    internal open fun onHostDeviceRenamed(device: RegisteredDevice) = Unit

    @Composable
    internal open fun LoginExtraActions() = Unit
    @Composable
    internal open fun SignedInShell(state: AccountSessionState, actions: AccountSessionActions): Boolean = false
    @Composable
    internal open fun LocalTaskAssignment(api: AccountApi) = Unit
    @Composable
    internal open fun SelectedMemory(
        api: AccountApi, keys: AccountMemoryKeys, device: AccountDevice, responseCheck: @Composable () -> Unit,
    ) = responseCheck()
    internal open suspend fun handleMemory(api: AccountApi, keys: AccountMemoryKeys, delivery: MemoryDelivery) = Unit

    internal open suspend fun confirmReview(api: AccountApi, challenge: UUID) = Unit
    protected open fun requestedReviewDevice(): UUID? = null
    protected open fun onSessionCleared() = Unit
    @Composable internal open fun LocalNoticeSettings() = Unit
    @Composable internal open fun ReviewListenerSettings(api: AccountApi, device: AccountDevice) = Unit

    private var memoryKeys by mutableStateOf<AccountMemoryKeys?>(null)
    private var memoryWork: Job? = null
    private val username = TextFieldState()
    private val password = TextFieldState()
    private val confirmPassword = TextFieldState()
    private val inviteCode = TextFieldState()
    private var showPassword by mutableStateOf(false)
    private var creatingAccount by mutableStateOf(false)
    private var serviceConfig by mutableStateOf(AccountServiceConfig())
    private var session: AccountApi? = null
    private var operation: Job? = null
    private var signedIn by mutableStateOf(false)
    private var busy by mutableStateOf(false)
    private var devices by mutableStateOf(emptyList<AccountDevice>())
    private var detail by mutableStateOf<DeviceDetail?>(null)
    private var presenceWork: Job? = null
    private var presenceIssue by mutableStateOf(false)
    private var message by mutableStateOf("")
    private var registeredDevice by mutableStateOf<RegisteredDevice?>(null)
    private var nameDraft by mutableStateOf<String?>(null)
    private var checkingSavedSession by mutableStateOf(false)
    private var awaitingUnlock = false
    private val userPresent = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_USER_PRESENT) finishUnlock()
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase.withNorvelLocale())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        if (AccountLoginState.retained == null && accountOrigin.isNotBlank()) {
            checkingSavedSession = true
            lifecycleScope.launch {
                try {
                    val loaded = withContext(Dispatchers.IO) {
                        AccountSessionStore.load(applicationContext, accountOrigin)
                    }
                    if (AccountLoginState.retained == null && loaded != null) {
                        AccountLoginState.retained = loaded
                    }
                } finally {
                    checkingSavedSession = false
                    if (!signedIn && AccountLoginState.retained != null && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        restoreLogin()
                    }
                }
            }
        }
        setContent {
            val (themeMode, _) = rememberThemeMode()
            RianTheme(product = Product.Norvel, darkTheme = themeMode.isDark(isSystemInDarkTheme())) {
                NorvelLocalized {
                    AccountScreen()
                }
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun AccountScreen() {
        val activeApi = session
        if (signedIn && activeApi != null) {
            val state = AccountSessionState(
                username = username.text.toString(),
                api = activeApi,
                keys = memoryKeys,
                devices = devices,
                detail = detail,
                registeredDevice = registeredDevice,
                busy = busy,
                presenceIssue = presenceIssue,
                message = message,
            )
            val actions = remember {
                AccountSessionActions(
                    refreshDevices = ::loadDevices,
                    selectDevice = ::showDetail,
                    clearSelection = ::leaveDetail,
                    signOut = ::signOut,
                    renameDevice = ::renameRegisteredDevice,
                    changePassword = ::changeAccountPassword,
                    deleteAccount = ::deleteOwnAccount,
                )
            }
            if (SignedInShell(state, actions)) return
        }
        Scaffold(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            topBar = { NorvelTopBar(title = if (isDevice) norvelString(DesignR.string.norvel_device_app_name) else norvelString(DesignR.string.norvel_app_name)) },
        ) { insets ->
            Box(
                Modifier.fillMaxSize().padding(insets).imePadding(),
                contentAlignment = Alignment.TopCenter,
            ) {
                val maxWidth = if (signedIn) 840.dp else 520.dp
                Column(
                    Modifier.widthIn(max = maxWidth).fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = RianMargin, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (!signedIn && checkingSavedSession && AccountLoginState.retained == null) {
                        Text(norvelString(DesignR.string.norvel_account_restoring), style = MaterialTheme.typography.titleMedium)
                    } else if (!signedIn && AccountLoginState.retained != null) {
                        Text(
                            if (busy) norvelString(DesignR.string.norvel_account_restoring) else norvelString(DesignR.string.norvel_account_connect_resume),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        if (!busy) {
                            Button(
                                onClick = ::restoreLogin,
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                            ) { Text(norvelString(DesignR.string.norvel_account_retry_connection)) }
                            OutlinedButton(
                                onClick = ::signOut,
                                colors = RianDefaults.outlinedButtonColors(),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) { Text(norvelString(DesignR.string.norvel_sign_out)) }
                        }
                    } else if (!signedIn) {
                        if (accountOrigin.isNotBlank()) {
                            LaunchedEffect(accountOrigin) {
                                val probe = AccountApi(accountOrigin)
                                try {
                                    serviceConfig = withContext(Dispatchers.IO) { probe.serviceConfig() }
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    // Keep defaults if the server is offline or running an older build.
                                } finally {
                                    probe.close()
                                }
                            }
                        }
                        val signupMode = creatingAccount && serviceConfig.signupEnabled
                        Column(
                            Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            NorvelBrandMark(size = 64.dp, shape = RoundedCornerShape(18.dp))
                            Text(
                                when {
                                    signupMode && isDevice -> norvelString(DesignR.string.norvel_account_signup_host_title)
                                    signupMode -> norvelString(DesignR.string.norvel_account_signup_title)
                                    isDevice -> norvelString(DesignR.string.norvel_account_signin_host_title)
                                    else -> norvelString(DesignR.string.norvel_account_signin_title)
                                },
                                style = MaterialTheme.typography.headlineSmall,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                if (isDevice) {
                                    norvelString(DesignR.string.norvel_account_signin_host_desc)
                                } else {
                                    norvelString(DesignR.string.norvel_account_signin_desc)
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                        Surface(
                            Modifier.fillMaxWidth(),
                            shape = ContinuousRoundedRectangle(26.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = RianDefaults.hairlineBorder(),
                        ) {
                            Column(
                                Modifier.fillMaxWidth().padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                if (serviceConfig.signupEnabled) {
                                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                                        SegmentedButton(
                                            selected = !creatingAccount,
                                            onClick = {
                                                creatingAccount = false
                                                confirmPassword.clearText()
                                                inviteCode.clearText()
                                                message = ""
                                            },
                                            shape = SegmentedButtonDefaults.itemShape(0, 2),
                                            enabled = !busy,
                                        ) { Text(norvelString(DesignR.string.norvel_account_signin_tab)) }
                                        SegmentedButton(
                                            selected = creatingAccount,
                                            onClick = {
                                                creatingAccount = true
                                                message = ""
                                            },
                                            shape = SegmentedButtonDefaults.itemShape(1, 2),
                                            enabled = !busy,
                                        ) { Text(norvelString(DesignR.string.norvel_account_signup_tab)) }
                                    }
                                } else {
                                    Text(norvelString(DesignR.string.norvel_account_signin_heading), style = MaterialTheme.typography.titleMedium)
                                }
                                OutlinedTextField(
                                    state = username,
                                    label = { Text(norvelString(DesignR.string.norvel_account_username_label)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    enabled = !busy,
                                    lineLimits = TextFieldLineLimits.SingleLine,
                                    shape = ContinuousRoundedRectangle(16.dp),
                                    colors = RianDefaults.textFieldColors(),
                                )
                                OutlinedSecureTextField(
                                    state = password,
                                    label = { Text(if (signupMode) norvelString(DesignR.string.norvel_account_password_signup_label) else norvelString(DesignR.string.norvel_account_password_label)) },
                                    enabled = !busy,
                                    modifier = Modifier.fillMaxWidth(),
                                    textObfuscationMode = if (showPassword) {
                                        TextObfuscationMode.Visible
                                    } else {
                                        TextObfuscationMode.RevealLastTyped
                                    },
                                    trailingIcon = {
                                        TextButton(
                                            onClick = { showPassword = !showPassword },
                                            enabled = !busy,
                                            colors = RianDefaults.textButtonColors(),
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) {
                                            Text(if (showPassword) norvelString(DesignR.string.norvel_account_hide) else norvelString(DesignR.string.norvel_account_show))
                                        }
                                    },
                                    shape = ContinuousRoundedRectangle(16.dp),
                                    colors = RianDefaults.textFieldColors(),
                                )
                                if (signupMode) {
                                    OutlinedSecureTextField(
                                        state = confirmPassword,
                                        label = { Text(norvelString(DesignR.string.norvel_account_confirm_password_label)) },
                                        enabled = !busy,
                                        modifier = Modifier.fillMaxWidth(),
                                        textObfuscationMode = if (showPassword) {
                                            TextObfuscationMode.Visible
                                        } else {
                                            TextObfuscationMode.RevealLastTyped
                                        },
                                        shape = ContinuousRoundedRectangle(16.dp),
                                        colors = RianDefaults.textFieldColors(),
                                    )
                                    if (serviceConfig.inviteRequired) {
                                        OutlinedTextField(
                                            state = inviteCode,
                                            label = { Text(norvelString(DesignR.string.norvel_account_invite_code_label)) },
                                            modifier = Modifier.fillMaxWidth(),
                                            enabled = !busy,
                                            lineLimits = TextFieldLineLimits.SingleLine,
                                            shape = ContinuousRoundedRectangle(16.dp),
                                            colors = RianDefaults.textFieldColors(),
                                        )
                                    }
                                    Text(
                                        norvelString(DesignR.string.norvel_account_username_rule),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Button(
                                    onClick = if (signupMode) ::signUp else ::signIn,
                                    enabled = accountOrigin.isNotBlank() && !busy &&
                                        username.text.isNotBlank() && password.text.isNotEmpty() &&
                                        (!signupMode || confirmPassword.text.isNotEmpty()) &&
                                        (!signupMode || !serviceConfig.inviteRequired || inviteCode.text.isNotBlank()),
                                    shape = ContinuousCapsule,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                                ) {
                                    Text(
                                        when {
                                            signupMode && isDevice -> norvelString(DesignR.string.norvel_account_signup_register_btn)
                                            signupMode -> norvelString(DesignR.string.norvel_account_signup_tab)
                                            isDevice -> norvelString(DesignR.string.norvel_account_signin_register_btn)
                                            else -> norvelString(DesignR.string.norvel_account_signin_tab)
                                        },
                                    )
                                }
                                if (accountOrigin.isBlank()) {
                                    NorvelStatusBanner(norvelString(DesignR.string.norvel_account_unconfigured_banner), isError = false)
                                }
                            }
                        }
                        LoginExtraActions()
                    } else {
                        Text(username.text.toString(), style = MaterialTheme.typography.titleMedium)
                        if (isDevice) {
                            val device = registeredDevice
                            if (device != null) {
                                Text(norvelString(DesignR.string.norvel_device_registered_here))
                                DeviceName(device)
                                session?.let { api -> key(api) { LocalTaskAssignment(api) } }
                            } else {
                                if (!busy) Text(norvelString(DesignR.string.norvel_unregistered_desc))
                                Button(onClick = ::loadDevices, enabled = !busy) { Text(norvelString(DesignR.string.norvel_register_device)) }
                            }
                        } else {
                            DeviceDirectory()
                        }
                        TextButton(onClick = ::signOut, enabled = !busy) { Text(norvelString(DesignR.string.norvel_sign_out)) }
                    }
                    LocalNoticeSettings()
                    if (presenceIssue) Text(norvelString(DesignR.string.norvel_presence_retrying))
                    if (busy) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = RianDefaults.progress,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        )
                    }
                    if (message.isNotEmpty()) NorvelStatusBanner(message, isError = true)
                    if (isDevice) TextButton(onClick = { openLocalDevice(registeredDevice != null) }, enabled = !busy) { Text("Open Local Workspace") }
                }
            }
        }
    }

    @Composable
    private fun DeviceDirectory() {
        val selected = detail
        BackHandler(enabled = selected != null) { leaveDetail() }
        if (selected != null) {
            Text(selected.device.name, style = MaterialTheme.typography.headlineSmall)
            Text(if (selected.device.online) "Online" else "Offline")
            selected.lastSeen?.let {
                Text("Last seen " + DateFormat.getDateTimeInstance().format(Date.from(it)))
            }
            if (!selected.device.online) {
                Text("Keep the host device online, unlocked, and open on the same Norvel account. This page checks automatically.")
            }
            Text("Device ID", style = MaterialTheme.typography.labelMedium)
            Text(selected.device.id.toString())
            val api = session
            val keys = memoryKeys
            if (api != null) key(api, selected.device.id) { ReviewListenerSettings(api, selected.device) }
            if (api != null && keys != null && selected.device.online) {
                key(selected.device.id, api) {
                    SelectedMemory(api, keys, selected.device) { DeviceResponseCheck(selected) }
                }
            } else DeviceResponseCheck(selected)
            OutlinedButton(onClick = { showDetail(selected.device.id) }, enabled = !busy) { Text("Refresh Status") }
            TextButton(onClick = ::leaveDetail) { Text("Back to Devices") }
        } else {
            Text("My Devices", style = MaterialTheme.typography.headlineSmall)
            if (!busy && devices.isEmpty() && message.isEmpty()) Text("No devices registered to this account yet.")
            val nameCounts = remember(devices) { devices.groupingBy { it.name }.eachCount() }
            for (device in devices) {
                OutlinedButton(onClick = { showDetail(device.id) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text(device.name)
                        if (nameCounts.getValue(device.name) > 1) {
                            Text("Device ID: ${device.id}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Text(if (device.online) norvelString(DesignR.string.norvel_client_status_online) else norvelString(DesignR.string.norvel_client_status_offline))
                }
            }
            OutlinedButton(onClick = ::loadDevices, enabled = !busy) { Text(norvelString(DesignR.string.norvel_client_refresh_devices)) }
        }
    }

    private fun leaveDetail() {
        operation?.cancel()
        detail = null
        message = ""
    }

    @Composable
    private fun DeviceResponseCheck(selected: DeviceDetail) {
        selected.confirmation?.let { Text(it.description()) }
        val offline = !selected.device.online
        if ((offline || selected.confirmation == DeviceConfirmation.Pending) && message.isEmpty()) {
            AutoRefreshDeviceDetail(selected.device.id, offline, busy, message) { id -> showDetail(id) }
        }
        if (selected.canRequestConfirmation) {
            TextButton(onClick = { showDetail(selected.device.id, confirm = true) }, enabled = !busy) {
                Text(norvelString(DesignR.string.norvel_client_check_device_response))
            }
        }
    }

    private fun showDetail(id: UUID, confirm: Boolean = false) = runOperation {
        val api = checkNotNull(session)
        val updated = withContext(Dispatchers.IO) {
            if (confirm) api.requestConfirmation(id) else api.detail(id)
        }
        detail = updated
        devices = devices.map { if (it.id == id) updated.device else it }
    }

    private fun renameRegisteredDevice(newName: String) {
        val current = registeredDevice ?: return
        val trimmed = newName.trim().take(64)
        if (trimmed.isEmpty()) return
        runOperation {
            val api = checkNotNull(session)
            val updated = current.copy(name = withContext(Dispatchers.IO) { api.rename(trimmed) })
            registeredDevice = updated
            onHostDeviceRenamed(updated)
            nameDraft = null
        }
    }

    @Composable
    private fun DeviceName(device: RegisteredDevice) {
        var showId by remember(device.id) { mutableStateOf(false) }
        val draft = nameDraft
        if (draft == null) {
            Text(device.name, style = MaterialTheme.typography.titleMedium)
            if (showId) Text(norvelString(DesignR.string.norvel_device_id_label_fmt, device.id.toString()), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { showId = !showId }) { Text(if (showId) norvelString(DesignR.string.norvel_hide_device_id) else norvelString(DesignR.string.norvel_show_device_id)) }
            TextButton(onClick = { nameDraft = device.name }, enabled = !busy) { Text(norvelString(DesignR.string.norvel_rename_device)) }
        } else {
            OutlinedTextField(value = draft, onValueChange = { if (it.length <= 64) nameDraft = it },
                label = { Text(norvelString(DesignR.string.norvel_device_name_label)) }, singleLine = true, enabled = !busy)
            Row {
                Button(enabled = !busy && draft.isNotBlank(), onClick = {
                    val name = nameDraft?.takeIf { it.isNotBlank() } ?: return@Button
                    runOperation {
                        val api = checkNotNull(session)
                        registeredDevice = device.copy(name = withContext(Dispatchers.IO) { api.rename(name) })
                        nameDraft = null
                    }
                }) { Text(norvelString(DesignR.string.norvel_save_name)) }
                TextButton(onClick = { nameDraft = null }, enabled = !busy) { Text(norvelString(DesignR.string.norvel_action_cancel)) }
            }
        }
    }

    private fun signIn() {
        val name = username.text.toString().trim()
        val secret = password.text.toString()
        password.clearText()
        confirmPassword.clearText()
        inviteCode.clearText()
        showPassword = false
        runOperation {
            val api = AccountApi(accountOrigin)
            session = api
            withContext(Dispatchers.IO) { api.login(name, secret) }
            memoryKeys = withContext(Dispatchers.Default) { AccountMemoryKeys() }
            val retained = api.retain(name, checkNotNull(memoryKeys).publicKey)
            AccountLoginState.retained = retained
            withContext(Dispatchers.IO) { AccountSessionStore.save(applicationContext, retained) }
            signedIn = true
            load(api)
            openRequestedReview(api)
            autoSelectSoleDevice(api)
        }
    }

    private fun signUp() {
        val name = username.text.toString().trim()
        val secret = password.text.toString()
        val confirm = confirmPassword.text.toString()
        val invite = inviteCode.text.toString().trim()
        val invalid = validateSignUpInputs(name, secret, confirm, serviceConfig.inviteRequired, invite)
        if (invalid != null) {
            message = invalid
            return
        }
        password.clearText()
        confirmPassword.clearText()
        inviteCode.clearText()
        showPassword = false
        runOperation {
            val api = AccountApi(accountOrigin)
            session = api
            withContext(Dispatchers.IO) { api.signUp(name, secret, invite) }
            memoryKeys = withContext(Dispatchers.Default) { AccountMemoryKeys() }
            val retained = api.retain(name, checkNotNull(memoryKeys).publicKey)
            AccountLoginState.retained = retained
            withContext(Dispatchers.IO) { AccountSessionStore.save(applicationContext, retained) }
            creatingAccount = false
            signedIn = true
            load(api)
            openRequestedReview(api)
            autoSelectSoleDevice(api)
        }
    }

    private fun changeAccountPassword(current: String, next: String, onResult: (String?) -> Unit) {
        val active = session
        val keys = memoryKeys
        val name = username.text.toString().trim()
        if (active == null || keys == null || name.isEmpty()) {
            onResult("Not signed in.")
            return
        }
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    active.changePassword(current, next)
                    val refreshed = active.retain(name, keys.publicKey)
                    AccountLoginState.retained = refreshed
                    AccountSessionStore.save(applicationContext, refreshed)
                }
                onResult(null)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: AccountFailure) {
                if (failure.status == 401 && failure.errorCode != "INVALID_CREDENTIALS") {
                    clearSession()
                }
                val msg = if (failure.status == 401 && failure.errorCode == "INVALID_CREDENTIALS") {
                    "Current password is incorrect."
                } else {
                    accountErrorMessage(failure.status, failure.errorCode)
                }
                onResult(msg)
            } catch (_: Exception) {
                onResult("Failed to change password. Check your network connection and try again.")
            }
        }
    }

    private fun deleteOwnAccount(currentPassword: String, onResult: (String?) -> Unit) {
        val active = session
        if (active == null) {
            onResult("Not signed in.")
            return
        }
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    active.deleteAccount(currentPassword)
                }
                clearLocalLogin()
                active.close()
                onResult(null)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: AccountFailure) {
                if (failure.status == 401) {
                    clearSession()
                }
                val msg = if (failure.status == 403 && failure.errorCode == "INVALID_PASSWORD") {
                    "Current password is incorrect. Please try again."
                } else {
                    accountErrorMessage(failure.status, failure.errorCode)
                }
                onResult(msg)
            } catch (_: Exception) {
                onResult("Failed to delete account. Check your network connection and try again.")
            }
        }
    }

    private fun attachActiveHostSessionIfPresent(): Boolean {
        if (!isDevice || signedIn) return false
        val attached = attachedHostSession() ?: return false
        session = attached.api
        memoryKeys = attached.keys
        registeredDevice = attached.registeredDevice
        username.edit { replace(0, length, attached.username) }
        signedIn = true
        checkingSavedSession = false
        awaitingUnlock = false
        return true
    }

    private fun restoreLogin() {
        if (attachActiveHostSessionIfPresent()) return
        val saved = AccountLoginState.retained ?: return
        if (signedIn || busy) return
        awaitingUnlock = getSystemService(KeyguardManager::class.java).isDeviceLocked
        if (awaitingUnlock) return
        runOperation {
            val api = AccountApi(accountOrigin)
            session = api
            try {
                withContext(Dispatchers.IO) { api.verifyLogin(saved) }
                val keys = withContext(Dispatchers.Default) { AccountMemoryKeys() }
                if (!isDevice) withContext(Dispatchers.IO) { api.retireClientKey(saved.previousKey) }
                memoryKeys = keys
                load(api, resuming = true)
                username.edit { replace(0, length, saved.username) }
                val refreshed = api.retain(saved.username, keys.publicKey)
                AccountLoginState.retained = refreshed
                withContext(Dispatchers.IO) { AccountSessionStore.save(applicationContext, refreshed) }
                signedIn = true
                openRequestedReview(api)
                autoSelectSoleDevice(api)
            } finally {
                if (!signedIn && session === api) clearForeground()
            }
        }
    }

    private suspend fun openRequestedReview(api: AccountApi) {
        requestedReviewDevice()?.takeIf { id -> devices.any { it.id == id } }?.let { id ->
            detail = withContext(Dispatchers.IO) { api.detail(id) }
        }
    }

    private suspend fun autoSelectSoleDevice(api: AccountApi) {
        if (!isDevice && detail == null && devices.size == 1) {
            detail = withContext(Dispatchers.IO) { api.detail(devices.single().id) }
        }
    }

    private fun loadDevices() = runOperation {
        val api = checkNotNull(session)
        load(api)
        autoSelectSoleDevice(api)
    }

    private suspend fun load(api: AccountApi, resuming: Boolean = false) {
        if (isDevice) {
            val id = installationId()
            registeredDevice = withContext(Dispatchers.IO) { api.register(id, Build.MODEL.take(64)) }
            if (resuming) withContext(Dispatchers.IO) { api.renewDeviceKey(checkNotNull(memoryKeys).publicKey) }
            if (!isHostManagedExternally()) {
                monitorPresence(api)
                monitorMemory(api, checkNotNull(memoryKeys))
            }
        } else {
            devices = withContext(Dispatchers.IO) { api.devices() }
        }
    }

    protected fun suspendActivityHostLoops() {
        memoryWork?.cancel()
        memoryWork = null
        presenceWork?.cancel()
        presenceWork = null
        presenceIssue = false
    }

    protected fun resumeActivityHostLoops() {
        if (!isDevice || !signedIn || isHostManagedExternally()) return
        val activeApi = session ?: return
        val keys = memoryKeys ?: return
        monitorPresence(activeApi)
        monitorMemory(activeApi, keys)
    }

    private fun monitorMemory(api: AccountApi, keys: AccountMemoryKeys) {
        memoryWork?.cancel()
        memoryWork = lifecycleScope.launch(Dispatchers.IO) {
            var wakeups: ExchangeWakeups? = null
            try {
                var bound = false
                while (true) {
                    try {
                        if (!bound) {
                            if (api.bindMemoryDevice(keys.publicKey)) {
                                wakeups = ExchangeWakeups(this, "inbox", 15_000L, 3_000L, api::openInboxSocket)
                            }
                            bound = true
                        }
                        api.nextMemory()?.let { handleMemory(api, keys, it) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: AccountFailure) {
                        if (failure.status == 401 || (!bound && failure.status in listOf(404, 409))) return@launch
                    } catch (_: java.io.IOException) {
                        // The next poll rechecks the account and device lease.
                    } catch (_: IllegalArgumentException) {
                        // Ignore an invalid envelope. No memory operation has been authorized by it.
                    }
                    wakeups?.awaitNext() ?: delay(3_000)
                }
            } finally {
                wakeups?.close()
            }
        }
    }

    private fun monitorPresence(api: AccountApi) {
        presenceWork?.cancel()
        presenceIssue = false
        presenceWork = lifecycleScope.launch {
            while (true) {
                delay(20_000)
                try {
                    withContext(Dispatchers.IO) {
                        api.renewPresence()?.let { confirmReview(api, it) }
                    }
                    presenceIssue = false
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: AccountFailure) {
                    when (failure.status) {
                        401, 409 -> {
                            operation?.cancel()
                            clearSession()
                            message = if (failure.status == 409) DEVICE_SESSION_ENDED else "Session expired. Please sign in again."
                            return@launch
                        }
                        else -> presenceIssue = true
                    }
                } catch (_: java.io.IOException) {
                    presenceIssue = true
                }
            }
        }
    }

    private fun signOut() = runOperation {
        val saved = AccountLoginState.retained
        val active = session
        val api = active ?: AccountApi(accountOrigin)
        clearLocalLogin()
        try {
            withContext(Dispatchers.IO) {
                if (active == null && saved != null) api.verifyLogin(saved)
                api.logout()
            }
        } finally {
            api.close()
        }
    }

    private fun runOperation(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = ""
        operation = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: DeviceIdentityUnavailable) {
                message = getString(failure.messageResource)
            } catch (failure: AccountFailure) {
                val expired = (signedIn || AccountLoginState.retained != null) && failure.status == 401
                val replaced = isDevice && failure.status == 409
                if (failure.status == 401 || replaced) clearSession()
                if (failure.status == 404) {
                    detail = null
                    devices = emptyList()
                }
                message = accountErrorMessage(
                    status = failure.status,
                    errorCode = failure.errorCode,
                    expired = expired,
                    replaced = replaced,
                    hasDetail = detail != null,
                )
            } catch (_: Exception) {
                message = "Action could not be completed. Check your device status and account service, then try again."
            } finally {
                if (operation === coroutineContext[Job]) busy = false
            }
        }
        operation?.start()
    }

    private fun clearSession() {
        AccountLoginState.retained = null
        AccountSessionStore.clear(applicationContext)
        onSessionCleared()
        clearForeground()
    }

    private fun clearLocalLogin() {
        session = null // signOut owns and closes the detached transport.
        clearSession()
        username.clearText()
    }

    private fun clearForeground() {
        memoryWork?.cancel()
        memoryWork = null
        memoryKeys = null
        presenceWork?.cancel()
        presenceWork = null
        presenceIssue = false
        session?.close()
        session = null
        signedIn = false
        registeredDevice = null
        nameDraft = null
        detail = null
        devices = emptyList()
        password.clearText()
        confirmPassword.clearText()
        inviteCode.clearText()
        showPassword = false
    }

    protected fun leaveAccountForeground() {
        operation?.cancel()
        operation = null
        busy = false
        clearForeground()
        username.clearText()
        message = ""
    }

    protected fun clearDetachedHostSession(expiredNotice: String = "") {
        operation?.cancel()
        operation = null
        busy = false
        clearForeground()
        username.clearText()
        message = expiredNotice
        if (expiredNotice.isEmpty() && AccountLoginState.retained != null) {
            restoreLogin()
        }
    }

    private fun finishUnlock() {
        if (awaitingUnlock && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) restoreLogin()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) finishUnlock()
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(this, userPresent, IntentFilter(Intent.ACTION_USER_PRESENT),
            ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onResume() {
        super.onResume()
        if (!attachActiveHostSessionIfPresent()) {
            restoreLogin()
        }
    }

    override fun onStop() {
        unregisterReceiver(userPresent)
        awaitingUnlock = false
        if (!workspaceVisible && !keepHostForegroundAcrossStop()) leaveAccountForeground()
        super.onStop()
    }

    private companion object {
        const val DEVICE_SESSION_ENDED = "This device session has ended. Please sign in again."
    }
}

@Composable
internal fun AutoRefreshDeviceDetail(
    deviceId: UUID,
    offline: Boolean,
    busy: Boolean,
    message: String,
    refresh: (UUID) -> Unit,
) {
    if (message.isNotEmpty()) return
    LaunchedEffect(deviceId, offline) {
        var interval = 4_000L
        while (true) {
            delay(interval)
            if (!busy) {
                refresh(deviceId)
                if (offline) interval = (interval * 2).coerceAtMost(30_000L)
            }
        }
    }
}
