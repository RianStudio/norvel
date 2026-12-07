package app.rianstudio.norvel.client

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.DocumentsContract
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.inputText
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.rianstudio.designsystem.theme.Product
import com.rianstudio.designsystem.theme.RianDefaults
import com.rianstudio.designsystem.theme.RianMargin
import com.rianstudio.designsystem.theme.RianTheme
import com.rianstudio.designsystem.theme.RianType
import app.rianstudio.norvel.core.ui.rememberThemeMode
import app.rianstudio.norvel.core.ui.withNorvelLocale
import io.netty.channel.MultiThreadIoEventLoopGroup
import io.netty.channel.nio.NioIoHandler
import java.util.concurrent.TimeUnit
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface Screen {
    data class Setup(val issue: Int? = null) : Screen
    data object Connecting : Screen
    data class Waiting(val verification: String) : Screen
    data class Connected(val deviceId: String, val scopes: Set<String>) : Screen
}

private class ActiveSession(val connection: DeviceConnection, val grant: Grant)
private class PendingMutation(val session: ActiveSession, val requestId: String, val mutation: MemoryMutation)

class ClientActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val address = TextFieldState()
    private val pairingCode = TextFieldState()
    private var leaf by mutableStateOf<TrustedLeaf?>(null)
    private var fingerprintConfirmed by mutableStateOf(false)
    private var screen by mutableStateOf<Screen>(Screen.Setup())
    private var work: Job? = null
    private var active: ActiveSession? = null
    private var memoryWork: Job? = null
    private var memory by mutableStateOf<MemoryScreen?>(null)
    private var memoryCursor: String? = null
    private val memoryDraft = TextFieldState()
    private var pending: PendingMutation? = null
    private var reviewRequired by mutableStateOf(false)
    private val reviewPreferences by lazy { getSharedPreferences("memory_operation", MODE_PRIVATE) }
    private var relayProfile by mutableStateOf<RelayProfile?>(null)
    private var relayLoop: MultiThreadIoEventLoopGroup? = null
    private var central by mutableStateOf(true)
    private var selectingCertificate = false
    private val chooseCertificate = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        selectingCertificate = false
        val uri = result.data?.data
        if (result.resultCode == RESULT_OK && uri != null && uri.scheme == "content" &&
            DocumentsContract.isDocumentUri(this, uri)
        ) {
            work = scope.launch {
                try {
                    if (central) {
                        val profile = withContext(Dispatchers.IO) {
                            contentResolver.openInputStream(uri)?.use(RelayProfile::read) ?: throw IOException()
                        }
                        relayProfile = profile
                        leaf = profile.deviceLeaf
                    } else {
                        leaf = withContext(Dispatchers.IO) {
                            contentResolver.openInputStream(uri)?.use(TrustedLeaf::read) ?: throw IOException()
                        }
                    }
                    screen = Screen.Setup()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    screen = Screen.Setup(if (central) R.string.client_relay_profile_error else R.string.client_cert_error)
                }
            }
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase.withNorvelLocale())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        central = savedInstanceState?.getBoolean("central", true) ?: true
        reviewRequired = reviewPreferences.getBoolean("requires_review", false)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.decorView.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
        enableEdgeToEdge()
        setContent {
            val (themeMode, _) = rememberThemeMode()
            RianTheme(product = Product.Norvel, darkTheme = themeMode.isDark(isSystemInDarkTheme())) {
                ClientLayout(memory) {
                    when (val current = screen) {
                        is Screen.Setup -> {
                            if (reviewRequired) MemoryReview(retry = null, confirm = null)
                            SetupContent(
                                current.issue, address, pairingCode, leaf, fingerprintConfirmed,
                                central, relayProfile?.name, ::importCertificate, ::switchMode, { fingerprintConfirmed = true }, ::pair,
                            )
                        }
                        Screen.Connecting -> {
                            Text(stringResource(R.string.client_connecting), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            StopAction(::stop)
                        }
                        is Screen.Waiting -> {
                            Text(stringResource(R.string.client_waiting))
                            Text(current.verification, style = RianType.mono)
                            StopAction(::stop)
                        }
                        is Screen.Connected -> {
                            val shown = memory
                            if (shown != null) {
                                MemoryWorkspace(shown, current.scopes)
                            } else {
                                Text(stringResource(R.string.client_connected), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                    color = RianTheme.colors.success)
                                Text(stringResource(R.string.client_device_id), style = MaterialTheme.typography.labelMedium)
                                Text(current.deviceId, style = RianType.mono)
                                Text(stringResource(R.string.client_granted_scopes), style = MaterialTheme.typography.labelMedium)
                                Text(current.scopes.joinToString(" · "), style = RianType.mono)
                                if ("memory:read" in current.scopes) {
                                    Button(onClick = { listMemories(null) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                        Text(stringResource(R.string.client_memories))
                                    }
                                }
                                StopAction(::stop)
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("central", central)
    }

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        if (!isTopResumedActivity) {
            stop()
            clearRemote()
        }
    }

    override fun onPause() {
        stop()
        clearRemote()
        super.onPause()
    }

    override fun onStop() {
        stop()
        if (!selectingCertificate) {
            address.clearText()
            leaf = null
            fingerprintConfirmed = false
        }
        super.onStop()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun clearRemote() {
        if (relayProfile != null) {
            relayProfile = null
            leaf = null
            pairingCode.clearText()
            fingerprintConfirmed = false
        }
    }

    private fun switchMode() {
        if (selectingCertificate || work?.isActive == true) return
        clearRemote()
        address.clearText()
        leaf = null
        fingerprintConfirmed = false
        pairingCode.clearText()
        central = !central
        screen = Screen.Setup()
    }

    private fun importCertificate() {
        if (work?.isActive == true || selectingCertificate) return
        clearRemote()
        selectingCertificate = true
        leaf = null
        fingerprintConfirmed = false
        pairingCode.clearText()
        screen = Screen.Setup()
        try {
            chooseCertificate.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            })
        } catch (_: ActivityNotFoundException) {
            selectingCertificate = false
            screen = Screen.Setup(if (central) R.string.client_relay_profile_error else R.string.client_cert_error)
        }
    }

    private fun pair() {
        if (work?.isActive == true || !fingerprintConfirmed) return
        val trusted = leaf ?: return
        val profile = if (central) relayProfile ?: return else null
        val origin = if (profile != null) profile.origin else deviceOrigin(address.text.toString()) ?: return
        val code = pairingCode.text.toString().trim()
        if (!shortSecret.matches(code)) return
        pairingCode.clearText()
        screen = Screen.Connecting
        work = scope.launch {
            try {
                val connection = if (profile == null) {
                    withContext(Dispatchers.IO) { DeviceConnection(origin, trusted) }
                } else {
                    val loop = MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory())
                    relayLoop = loop
                    withContext(Dispatchers.IO) { DeviceConnection(RelayTransport(profile, loop)) }
                }
                val candidate = connection.request(code)
                screen = Screen.Waiting(candidate.verification)
                val deadline = SystemClock.elapsedRealtime() + 120_000
                var grant: Grant?
                do {
                    delay(2_000)
                    if (SystemClock.elapsedRealtime() >= deadline) throw ProtocolFailure("PAIRING_EXPIRED")
                    grant = connection.claim(candidate)
                } while (grant == null)
                val session = checkNotNull(grant)
                connection.check(candidate, session)
                active = ActiveSession(connection, session)
                screen = Screen.Connected(candidate.deviceId, session.scopes)
                while (true) {
                    delay(5_000)
                    try {
                        connection.check(candidate, session)
                    } catch (error: IOException) {
                        if (error is SSLException || pending == null) throw error
                    }
                }
            } catch (failure: ProtocolFailure) {
                leaveSession(failure.messageResource())
            } catch (failure: SSLException) {
                leaveSession(failure.messageResource())
            } catch (_: CertificateException) {
                leaveSession(R.string.client_tls_error)
            } catch (_: GeneralSecurityException) {
                leaveSession(R.string.client_secure_connection_error)
            } catch (_: IOException) {
                leaveSession(R.string.client_offline)
            }
        }
    }

    private fun listMemories(cursor: String?) {
        if (memoryWork?.isActive == true) return
        memoryCursor = cursor
        loadMemory { session -> MemoryScreen.Page(session.connection.list(session.grant, cursor)) }
    }

    private fun readMemory(id: String) {
        loadMemory { session -> MemoryScreen.Detail(session.connection.get(session.grant, id)) }
    }

    @Composable
    private fun MemoryWorkspace(shown: MemoryScreen, scopes: Set<String>) {
        MemoryHeader(::closeMemories)
        when (shown) {
            is MemoryScreen.Read -> {
                if (reviewRequired && shown is MemoryScreen.Page) {
                    MemoryReview(retry = null, confirm = ::confirmReview)
                }
                MemoryContent(
                    shown, memoryCursor != null, ::listMemories, ::readMemory,
                    { listMemories(memoryCursor) },
                    write = if (!reviewRequired && "memory:write" in scopes) ::openDraft else null,
                    delete = if (!reviewRequired && "memory:delete" in scopes) {
                        { id -> startMutation(MemoryMutation.Delete(id)) }
                    } else null,
                )
            }
            MemoryScreen.Draft -> MemoryDraft(
                memoryDraft, { startMutation(MemoryMutation.Create(it)) },
                {
                    memoryDraft.clearText()
                    listMemories(memoryCursor)
                },
            )
            MemoryScreen.Unconfirmed -> MemoryReview(retry = ::retryMutation, confirm = null)
            is MemoryScreen.Committed -> MemoryCommitted(shown) { listMemories(null) }
        }
    }

    private fun loadMemory(action: suspend (ActiveSession) -> MemoryScreen.Read) {
        if (memoryWork?.isActive == true) return
        val session = active?.takeIf { "memory:read" in it.grant.scopes } ?: return
        memory = MemoryScreen.Loading
        memoryWork = scope.launch {
            try {
                val shown = action(session)
                if (active === session) memory = shown
            } catch (failure: ProtocolFailure) {
                memoryFailure(failure)
            } catch (failure: SSLException) {
                leaveSession(failure.messageResource())
            } catch (_: IOException) {
                leaveSession(R.string.client_offline)
            }
        }
    }

    private fun openDraft() {
        if (memoryWork?.isActive == true || reviewRequired || active?.grant?.scopes?.contains("memory:write") != true) return
        memory = MemoryScreen.Draft
    }

    private fun startMutation(mutation: MemoryMutation) {
        if (memoryWork?.isActive == true || reviewRequired) return
        val session = active?.takeIf { mutation.scope in it.grant.scopes } ?: return
        memoryDraft.clearText()
        memory = MemoryScreen.Loading
        memoryWork = scope.launch {
            val id = try {
                session.connection.prepare(session.grant, mutation)
            } catch (failure: ProtocolFailure) {
                memoryFailure(failure)
                return@launch
            } catch (failure: SSLException) {
                leaveSession(failure.messageResource())
                return@launch
            } catch (_: IOException) {
                leaveSession(R.string.client_offline)
                return@launch
            }
            reviewRequired = true
            if (!storeReview(true)) {
                memory = MemoryScreen.Error(R.string.client_mutation_local_failure)
                return@launch
            }
            val request = PendingMutation(session, id, mutation)
            pending = request
            submitMutation(request)
        }
    }

    private fun retryMutation() {
        if (memoryWork?.isActive == true) return
        val request = pending?.takeIf { it.session === active } ?: return
        memory = MemoryScreen.Loading
        memoryWork = scope.launch { submitMutation(request) }
    }

    private suspend fun submitMutation(request: PendingMutation) {
        val session = request.session
        try {
            val receipt = session.connection.mutate(session.grant, request.requestId, request.mutation)
            if (storeReview(false)) reviewRequired = false
            pending = null
            memory = MemoryScreen.Committed(receipt, request.mutation is MemoryMutation.Delete)
        } catch (failure: ProtocolFailure) {
            when (failure.code) {
                "REVOKED", "SESSION_EXPIRED", "UNAUTHENTICATED", "SERVICE_STOPPED" -> leaveSession(failure.messageResource())
                "REQUEST_EXPIRED", "CONFLICT" -> {
                    pending = null
                    memory = MemoryScreen.Error(R.string.client_mutation_review_hint)
                }
                else -> memory = MemoryScreen.Unconfirmed
            }
        } catch (failure: SSLException) {
            leaveSession(failure.messageResource())
        } catch (_: IOException) {
            memory = MemoryScreen.Unconfirmed
        }
    }

    private fun confirmReview() {
        if (memoryWork?.isActive == true || !reviewRequired || pending != null || memory !is MemoryScreen.Page) return
        memoryWork = scope.launch {
            if (storeReview(false)) {
                reviewRequired = false
            } else {
                memory = MemoryScreen.Error(R.string.client_mutation_local_failure)
            }
        }
    }

    private suspend fun storeReview(required: Boolean): Boolean = withContext(Dispatchers.IO) {
        reviewPreferences.edit().putBoolean("requires_review", required).commit()
    }

    private fun memoryFailure(failure: ProtocolFailure) {
        when (failure.code) {
            "REVOKED", "SESSION_EXPIRED", "UNAUTHENTICATED", "SERVICE_STOPPED" -> leaveSession(failure.messageResource())
            "NOT_FOUND" -> memory = MemoryScreen.Error(R.string.client_memory_missing)
            "KEY_UNAVAILABLE", "DEVICE_LOCKED", "STORAGE_UNAVAILABLE" ->
                memory = MemoryScreen.Error(R.string.client_memory_storage_error)
            else -> memory = MemoryScreen.Error(failure.messageResource())
        }
    }

    private fun closeMemories() {
        memoryWork?.cancel()
        memoryWork = null
        memory = null
        memoryCursor = null
        memoryDraft.clearText()
        pending = null
    }

    private fun stop() = leaveSession()

    private fun leaveSession(issue: Int? = null) {
        work?.cancel()
        work = null
        active = null
        relayLoop?.shutdownGracefully(0, 2, TimeUnit.SECONDS)
        relayLoop = null
        closeMemories()
        pairingCode.clearText()
        screen = Screen.Setup(issue)
    }
}

internal fun SSLException.messageResource(): Int = when (kind()) {
    TlsFailure.CERTIFICATE -> R.string.client_tls_error
    TlsFailure.NETWORK -> R.string.client_offline
    TlsFailure.NEGOTIATION -> R.string.client_secure_connection_error
}

private fun ProtocolFailure.messageResource(): Int = when (code) {
    "REVOKED", "SESSION_EXPIRED" -> R.string.client_revoked
    "UNAUTHENTICATED" -> R.string.client_credential_error
    "PAIRING_EXPIRED" -> R.string.client_expired
    "FORBIDDEN" -> R.string.client_forbidden
    "SERVICE_STOPPED" -> R.string.client_offline
    "RELAY_DENIED" -> R.string.client_relay_denied
    "RATE_LIMITED" -> R.string.client_rate_limited
    else -> R.string.client_protocol_error
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ClientLayout(memory: MemoryScreen?, content: @Composable () -> Unit) {
    val scroll = rememberScrollState()
    LaunchedEffect(memory) { scroll.scrollTo(0) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.client_name), Modifier.semantics { heading() }) },
                colors = RianDefaults.topAppBarColors(),
            )
        },
    ) { insets ->
        Box(
            modifier = Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets).imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth()
                    .verticalScroll(scroll).padding(RianMargin),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) { content() }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SetupContent(
    issue: Int?,
    address: TextFieldState,
    code: TextFieldState,
    leaf: TrustedLeaf?,
    confirmed: Boolean,
    central: Boolean,
    remoteName: String?,
    import: () -> Unit,
    switchMode: () -> Unit,
    confirm: () -> Unit,
    pair: () -> Unit,
) {
    issue?.let {
        Text(
            stringResource(it),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error,
        )
    }
    if (central) {
        remoteName?.let {
            Text(stringResource(R.string.client_remote_device, it), style = MaterialTheme.typography.titleMedium)
        }
        Button(onClick = import, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(stringResource(R.string.client_import_remote))
        }
    } else {
        OutlinedTextField(
            state = address,
            label = { Text(stringResource(R.string.client_address)) },
            placeholder = { Text(stringResource(R.string.client_address_hint)) },
            modifier = Modifier.fillMaxWidth(),
            colors = RianDefaults.textFieldColors(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            lineLimits = TextFieldLineLimits.SingleLine,
            inputTransformation = InputTransformation { if (length > 96) revertAllChanges() },
        )
        OutlinedButton(
            onClick = import, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            colors = RianDefaults.outlinedButtonColors(),
        ) {
            Text(stringResource(if (leaf == null) R.string.client_import_cert else R.string.client_change_cert))
        }
    }
    if (leaf != null && !confirmed) {
        Text(stringResource(R.string.client_check_fingerprint))
        Text(leaf.fingerprint, style = RianType.mono)
        Button(onClick = confirm, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(stringResource(R.string.client_confirm_fingerprint))
        }
    }
    if (confirmed) {
        OutlinedSecureTextField(
            state = code,
            label = { Text(stringResource(R.string.client_pair_code)) },
            modifier = Modifier.fillMaxWidth().semantics {
                val masked = AnnotatedString("•".repeat(code.text.length))
                editableText = masked
                inputText = masked
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
            textObfuscationMode = TextObfuscationMode.Hidden,
            colors = RianDefaults.textFieldColors(),
            inputTransformation = InputTransformation { if (length > 64) revertAllChanges() },
        )
        Button(
            onClick = pair, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            enabled = (if (central) remoteName != null else deviceOrigin(address.text.toString()) != null) && shortSecret.matches(code.text.toString().trim()),
        ) { Text(stringResource(R.string.client_pair)) }
    }
    TextButton(onClick = switchMode) {
        Text(stringResource(if (central) R.string.client_use_lan else R.string.client_use_central))
    }
}

@Composable
private fun StopAction(stop: () -> Unit) {
    OutlinedButton(
        onClick = stop, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        colors = RianDefaults.outlinedButtonColors(),
    ) { Text(stringResource(R.string.client_disconnect)) }
}
