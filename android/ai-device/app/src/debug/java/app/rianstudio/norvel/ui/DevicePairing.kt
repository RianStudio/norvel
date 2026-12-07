package app.rianstudio.norvel.ui

import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.rianstudio.designsystem.theme.RianDefaults
import com.rianstudio.designsystem.theme.RianType
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.rianstudio.norvel.R
import app.rianstudio.norvel.pairing.AccessFailure
import app.rianstudio.norvel.pairing.LanSettings
import app.rianstudio.norvel.pairing.MemoryApi
import app.rianstudio.norvel.pairing.OwnerState
import app.rianstudio.norvel.pairing.PairingAccess
import app.rianstudio.norvel.pairing.PairingAsset
import app.rianstudio.norvel.pairing.RelaySettings
import app.rianstudio.norvel.pairing.RelayState
import app.rianstudio.norvel.pairing.PairingServer
import app.rianstudio.norvel.storage.DeviceStore

internal class DevicePairing(
    private val context: Context,
    private val store: DeviceStore,
    private val startupDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var startup by mutableStateOf<Job?>(null)
    val starting get() = startup != null
    var failed by mutableStateOf(false)
        private set
    private var server by mutableStateOf<PairingServer?>(null)

    private var relaySetup by mutableStateOf<Job?>(null)
    private var relayFailed by mutableStateOf(false)

    fun stop() {
        relaySetup?.cancel()
        relaySetup = null
        relayFailed = false
        val attempt = startup
        startup = null
        attempt?.cancel()
        server?.close()
        server = null
        failed = false
    }

    fun start(deviceId: String, remoteOnly: Boolean = false) {
        if (starting || server != null) return
        failed = false
        relayFailed = false
        startup = scope.launch(start = CoroutineStart.LAZY) {
            val attempt = checkNotNull(coroutineContext[Job])
            var pending: PairingServer? = null
            try {
                withContext(startupDispatcher) {
                    val directory = File(context.noBackupFilesDir, "pairing")
                    val config = LanSettings.load(directory)
                    val relay = if (remoteOnly) RelaySettings.load(directory) else null
                    val clock = SystemClock::elapsedRealtime
                    val assets = mapOf(
                        "/" to asset("index.html", "text/html"),
                        "/app.js" to asset("app.js", "text/javascript"),
                        "/api.js" to asset("api.js", "text/javascript"),
                        "/themes.css" to asset("themes.css", "text/css"),
                        "/styles.css" to asset("styles.css", "text/css"),
                    )
                    ensureActive()
                    val candidate = PairingServer(
                        PairingAccess(UUID.fromString(deviceId), clock), config, assets, clock, MemoryApi(store),
                    )
                    pending = candidate
                    candidate.start(remoteOnly = relay)
                }
                if (startup !== attempt) return@launch
                val ready = checkNotNull(pending)
                ready.access.open()
                server = ready
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (startup === attempt) {
                    failed = true
                    relayFailed = remoteOnly
                }
            } finally {
                if (startup === attempt) startup = null
                if (server !== pending) pending?.close()
            }
        }
        startup?.start()
    }

    private fun asset(name: String, type: String) =
        PairingAsset(type, context.assets.open("web/$name").use { it.readBytes() })

    @Composable
    fun Controls(deviceId: String) {
        val active = server
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HorizontalDivider()
            Text(
                stringResource(R.string.pairing_title),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.semantics { heading() },
            )
            if (active == null) {
                if (starting || failed) {
                    PairingStatus(when {
                        starting -> R.string.pairing_starting
                        relayFailed -> R.string.relay_start_failed
                        else -> R.string.pairing_start_failed
                    })
                }
                Button(
                    onClick = { start(deviceId, remoteOnly = true) }, enabled = !starting,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.relay_open_only)) }
                PairingButton(R.string.pairing_lan, enabled = !starting) { start(deviceId, remoteOnly = false) }
            } else {
                ActiveControls(active)
                RemoteControls(active)
                PairingButton(if (active.hasLanListener) R.string.pairing_stop else R.string.relay_stop, action = ::stop)
            }
        }
    }

    @Composable
    private fun RemoteControls(active: PairingServer) {
        val state by active.relayState.collectAsState()
        when (state) {
            RelayState.Disabled -> {
                if (relayFailed) PairingStatus(R.string.relay_config_failed)
                PairingButton(R.string.relay_enable, relaySetup == null) {
                    relaySetup = scope.launch {
                        try {
                            val config = withContext(Dispatchers.IO) {
                                RelaySettings.load(File(context.noBackupFilesDir, "pairing"))
                            }
                            if (server === active) active.enableRelay(config)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            if (server === active) relayFailed = true
                        } finally {
                            if (server === active) relaySetup = null
                        }
                    }
                }
            }
            RelayState.Connecting -> PairingStatus(R.string.relay_connecting)
            RelayState.Waiting -> PairingStatus(R.string.relay_waiting)
            RelayState.Reconnecting -> PairingStatus(R.string.relay_reconnecting)
            RelayState.CertificateError -> PairingStatus(R.string.relay_certificate_error)
            RelayState.Denied -> PairingStatus(R.string.relay_denied)
        }
    }

    @Composable
    private fun ActiveControls(active: PairingServer) {
        val state by active.access.ownerState.collectAsState()
        LaunchedEffect(active) {
            while (true) {
                delay(500)
                active.access.expire()
            }
        }
        when (val current = state) {
            OwnerState.Ready -> {
                PairingStatus(R.string.pairing_closed)
                PairingButton(R.string.pairing_open) { active.access.open() }
            }
            is OwnerState.Open -> {
                if (active.hasLanListener) {
                    Text(stringResource(R.string.pairing_instructions), style = MaterialTheme.typography.bodyMedium)
                    Text(active.origin, style = RianType.mono)
                    PairingQrCard(active.origin)
                } else {
                    Text(stringResource(R.string.relay_instructions), style = MaterialTheme.typography.bodyMedium)
                }
                Text(stringResource(R.string.pairing_fingerprint), style = MaterialTheme.typography.labelMedium)
                Text(active.fingerprint, style = RianType.mono)
                Text(current.code, style = RianType.mono)
                PairingButton(R.string.pairing_cancel) { active.revoke() }
            }
            is OwnerState.Pending -> {
                PairingStatus(R.string.pairing_review)
                Text(current.verification, style = RianType.mono)
                PairingButton(R.string.pairing_approve) { approve(active, current.clientId, allowMemory = false) }
                PairingButton(R.string.pairing_approve_memory) { approve(active, current.clientId, allowMemory = true) }
                PairingButton(R.string.pairing_deny) { active.revoke() }
            }
            OwnerState.Approved -> {
                PairingStatus(R.string.pairing_approved)
                PairingButton(R.string.pairing_revoke) { active.revoke() }
            }
            OwnerState.Connected -> {
                PairingStatus(R.string.pairing_connected)
                PairingButton(R.string.pairing_revoke) { active.revoke() }
            }
            OwnerState.Stopped -> Unit
        }
    }

    private fun approve(active: PairingServer, clientId: UUID, allowMemory: Boolean) {
        try {
            active.access.approve(clientId, allowMemory)
        } catch (_: AccessFailure) {
            // The window can expire between composition and the tap.
        }
    }
}

@Composable
private fun PairingStatus(message: Int) {
    Text(
        stringResource(message),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun PairingButton(label: Int, enabled: Boolean = true, action: () -> Unit) {
    OutlinedButton(
        onClick = action,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        colors = RianDefaults.outlinedButtonColors(),
    ) {
        Text(stringResource(label))
    }
}
