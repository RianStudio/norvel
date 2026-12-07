package app.rianstudio.norvel.client

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.rianstudio.designsystem.theme.RianDefaults
import com.rianstudio.designsystem.theme.RianMargin
import com.rianstudio.designsystem.theme.RianMetric
import com.rianstudio.designsystem.theme.RianSegmentMeter
import com.rianstudio.designsystem.theme.RianStatusDot
import com.rianstudio.designsystem.theme.RianType
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import app.rianstudio.norvel.design.R as DesignR
import app.rianstudio.norvel.core.ui.NorvelCard
import app.rianstudio.norvel.core.ui.NorvelEmptyStateCard
import app.rianstudio.norvel.core.ui.NorvelStatusBanner
import app.rianstudio.norvel.core.ui.NorvelStatusPill
import app.rianstudio.norvel.core.ui.NorvelTopBar

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HostDeviceStatusScreen(
    deviceName: String,
    online: Boolean,
    status: HostDeviceStatus?,
    busy: Boolean,
    unsupported: Boolean,
    error: String,
    onRefresh: () -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        topBar = {
            NorvelTopBar(
                title = "Host Device Status",
                onBack = onBack,
                actions = {
                    IconButton(onClick = onRefresh, enabled = !busy) {
                        Icon(painterResource(DesignR.drawable.ic_rs_refresh), contentDescription = "Refresh device status")
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 840.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = RianMargin, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                NorvelCard(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (online) {
                            RianStatusDot()
                        } else {
                            Icon(
                                painterResource(DesignR.drawable.ic_rs_link),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                deviceName,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            status?.sampledAt?.takeIf { it > 0L }?.let { ts ->
                                val formatted = remember(ts) { DateFormat.getDateTimeInstance().format(Date(ts)) }
                                Text(
                                    "Collected: $formatted",
                                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        NorvelStatusPill(
                            text = if (online) "Online" else "Offline",
                            showDot = online,
                        )
                    }
                }
                HostDeviceStatusCards(
                    status = status,
                    online = online,
                    busy = busy,
                    unsupported = unsupported,
                    error = error,
                    onRefresh = onRefresh,
                )
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
internal fun HostDeviceStatusCards(
    status: HostDeviceStatus?,
    online: Boolean,
    busy: Boolean,
    unsupported: Boolean,
    error: String,
    onRefresh: () -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (busy) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = RianDefaults.progress,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
        }
        if (unsupported) {
            NorvelStatusBanner(
                "This host version does not report hardware telemetry yet. Update the host app to view battery, network, storage, and memory metrics.",
                isError = false,
            )
        }
        if (error.isNotEmpty()) {
            NorvelStatusBanner(
                error,
                isError = true,
                actionLabel = if (online && !busy) "Retry" else null,
                onAction = if (online && !busy) onRefresh else null,
            )
        }
        if (!online && status != null) {
            NorvelStatusBanner(
                "Host is currently offline. Showing the last cached hardware status encrypted on this device.",
                isError = false,
                actionLabel = if (!busy) "Refresh Status" else null,
                onAction = if (!busy) onRefresh else null,
            )
        }

        if (status == null) {
            if (!busy && !unsupported && error.isEmpty()) {
                NorvelEmptyStateCard(
                    title = if (online) "Loading host device status" else "No cached host status yet",
                    description = if (online) {
                        "Collecting battery, network, storage, memory, and thermal metrics over an end-to-end encrypted channel."
                    } else {
                        "Refresh once after the host is online and unlocked to view and cache detailed hardware metrics locally."
                    },
                    icon = DesignR.drawable.ic_rs_info,
                )
            }
            return
        }

        BatteryStatusCard(status.battery)
        NetworkStatusCard(status.network)
        StorageStatusCard(status.storage)
        MemoryStatusCard(status.memory)
        ThermalAndRuntimeCard(status.thermal, status.system)
    }
}

@Composable
private fun BatteryStatusCard(battery: HostBatteryStatus) {
    NorvelCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "Battery & Power",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val metric = battery.levelPercent?.toString() ?: "—"
                    RianMetric(value = metric, unit = if (battery.levelPercent != null) "%" else null, compact = true)
                }
                NorvelStatusPill(
                    text = formatPowerSource(battery.powerSource, battery.charging, battery.status),
                    showDot = battery.charging,
                )
            }
            battery.levelPercent?.let { level ->
                RianSegmentMeter(
                    fraction = level / 100f,
                    cells = 10,
                    label = "Battery Level $level%",
                )
            }
            TelemetryRow("Health", formatBatteryHealth(battery.health))
            battery.temperatureC?.let { temp ->
                TelemetryRow("Battery Temp", String.format(Locale.US, "%.1f °C", temp), mono = true)
            }
            battery.voltageMv?.let { mv ->
                TelemetryRow("Battery Voltage", "$mv mV", mono = true)
            }
            battery.powerSaveMode?.let { save ->
                TelemetryRow("Battery Saver", if (save) "On" else "Off")
            }
            battery.ignoringBatteryOptimizations?.let { ignored ->
                TelemetryRow("Battery Exemption", if (ignored) "Allowed" else "Restricted")
            }
        }
    }
}

@Composable
private fun NetworkStatusCard(network: HostNetworkStatus) {
    NorvelCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "Network & Speed",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        formatNetworkTitle(network),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                NorvelStatusPill(
                    text = when {
                        network.type == "none" -> "Disconnected"
                        network.metered == true -> "Metered"
                        network.metered == false -> "Unmetered"
                        else -> "Connected"
                    },
                    showDot = network.type != "none",
                )
            }
            if (network.rxBytesPerSec != null || network.txBytesPerSec != null) {
                val down = network.rxBytesPerSec?.let(::formatTransferRate) ?: "—"
                val up = network.txBytesPerSec?.let(::formatTransferRate) ?: "—"
                TelemetryRow("Live Throughput", "↓ $down   ↑ $up", mono = true)
            }
            if (network.wifiRxLinkSpeedMbps != null || network.wifiTxLinkSpeedMbps != null) {
                val rx = network.wifiRxLinkSpeedMbps?.let { "$it Mbps" } ?: "—"
                val tx = network.wifiTxLinkSpeedMbps?.let { "$it Mbps" } ?: "—"
                TelemetryRow("Wi-Fi Link Rx / Tx", "$rx / $tx", mono = true)
            } else if (network.wifiLinkSpeedMbps != null) {
                TelemetryRow("Wi-Fi Link Speed", "${network.wifiLinkSpeedMbps} Mbps", mono = true)
            }
            if (network.downstreamKbps != null || network.upstreamKbps != null) {
                val down = network.downstreamKbps?.let(::formatBandwidthKbps) ?: "—"
                val up = network.upstreamKbps?.let(::formatBandwidthKbps) ?: "—"
                TelemetryRow("Estimated Bandwidth", "Down $down / Up $up", mono = true)
            }
            network.wifiRssiDbm?.let { rssi ->
                val band = formatWifiBand(network.wifiFrequencyMhz)
                val value = if (band != null) "$rssi dBm ($band · ${network.wifiFrequencyMhz} MHz)" else "$rssi dBm"
                TelemetryRow("Wi-Fi Signal", value, mono = true)
            }
        }
    }
}

@Composable
private fun StorageStatusCard(storage: HostStorageStatus) {
    NorvelCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "Device Storage",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val freeLabel = storage.availableBytes?.let(::formatBytes) ?: "—"
                    RianMetric(value = freeLabel, unit = "Free", compact = true)
                }
            }
            val total = storage.totalBytes
            val used = storage.usedBytes
            if (total != null && total > 0L && used != null) {
                val fraction = (used.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                val pct = (fraction * 100f).toInt()
                RianSegmentMeter(
                    fraction = fraction,
                    cells = 10,
                    label = "Storage Used $pct%",
                )
                TelemetryRow("Used / Total", "${formatBytes(used)} / ${formatBytes(total)} ($pct%)", mono = true)
            } else {
                storage.availableBytes?.let { TelemetryRow("Available", formatBytes(it), mono = true) }
                storage.totalBytes?.let { TelemetryRow("Total Capacity", formatBytes(it), mono = true) }
            }
        }
    }
}

@Composable
private fun MemoryStatusCard(memory: HostMemoryStatus) {
    NorvelCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "Memory (RAM)",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val availLabel = memory.availableBytes?.let(::formatBytes) ?: "—"
                    RianMetric(value = availLabel, unit = "Available", compact = true)
                }
                memory.lowMemory?.let { low ->
                    NorvelStatusPill(
                        text = if (low) "Low Memory" else "Healthy",
                        icon = if (low) DesignR.drawable.ic_rs_warning else DesignR.drawable.ic_rs_check,
                        accentIcon = low,
                    )
                }
            }
            val total = memory.totalBytes
            val used = memory.usedBytes
            if (total != null && total > 0L && used != null) {
                val fraction = (used.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                val pct = (fraction * 100f).toInt()
                RianSegmentMeter(
                    fraction = fraction,
                    cells = 10,
                    label = "RAM Used $pct%",
                )
                TelemetryRow("System Used / Total", "${formatBytes(used)} / ${formatBytes(total)} ($pct%)", mono = true)
            }
            memory.thresholdBytes?.let { threshold ->
                TelemetryRow("Low Memory Threshold", formatBytes(threshold), mono = true)
            }
            val heapUsed = memory.appHeapUsedBytes
            val heapMax = memory.appHeapMaxBytes
            if (heapUsed != null && heapMax != null) {
                TelemetryRow("Norvel Heap", "${formatBytes(heapUsed)} / ${formatBytes(heapMax)}", mono = true)
            }
        }
    }
}

@Composable
private fun ThermalAndRuntimeCard(thermal: HostThermalStatus, system: HostSystemStatus) {
    NorvelCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "Thermal & Runtime",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TelemetryRow("Thermal State", formatThermalStatus(thermal.status))
            thermal.batteryTempC?.let { temp ->
                TelemetryRow("Device / Battery Temp", String.format(Locale.US, "%.1f °C", temp), mono = true)
            }
            system.model?.let { TelemetryRow("Model", it) }
            val osVersion = buildString {
                system.androidVersion?.let { append("Android $it") }
                system.sdkInt?.let {
                    if (isNotEmpty()) append(" · ")
                    append("API $it")
                }
            }
            if (osVersion.isNotEmpty()) TelemetryRow("OS Version", osVersion, mono = true)
            system.cpuCores?.let { TelemetryRow("CPU Cores", "$it cores", mono = true) }
            system.uptimeMs?.let { TelemetryRow("Uptime", formatUptimeDuration(it), mono = true) }
            val screenAndLock = buildString {
                system.screenOn?.let { append(if (it) "Screen On" else "Screen Off") }
                system.deviceLocked?.let {
                    if (isNotEmpty()) append(" · ")
                    append(if (it) "Locked" else "Unlocked")
                }
            }
            if (screenAndLock.isNotEmpty()) TelemetryRow("Screen & Lock", screenAndLock)
            val guards = buildList {
                if (system.standbyActive) add("Standby")
                if (system.chargingKeepAlive) add("Charging Keep-Alive")
                if (system.dockMode) add("Dock Mode")
                if (system.pushWakeReady) add("FCM Wake Ready")
                if (system.wifiLockHeld) add("Wi-Fi Lock")
                if (system.wakeLockHeld) add("Wake Lock")
            }
            TelemetryRow("Host Guards", if (guards.isEmpty()) "Standby Disabled" else guards.joinToString(" · "))
            system.cloudModel?.let { TelemetryRow("Active Cloud Model", it) }
        }
    }
}

@Composable
private fun TelemetryRow(label: String, value: String, mono: Boolean = false) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 12.dp),
        )
        Text(
            value,
            style = if (mono) RianType.mono else MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
