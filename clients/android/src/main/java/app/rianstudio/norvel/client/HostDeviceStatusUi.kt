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
                title = "宿主设备状态",
                onBack = onBack,
                actions = {
                    IconButton(onClick = onRefresh, enabled = !busy) {
                        Icon(painterResource(DesignR.drawable.ic_rs_refresh), contentDescription = "刷新设备状态")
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
                                    "采集时间：$formatted",
                                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        NorvelStatusPill(
                            text = if (online) "在线" else "离线",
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
                "当前宿主版本暂不支持硬件状态上报，升级宿主到最新版后即可查看电池、网络、存储与内存信息。",
                isError = false,
            )
        }
        if (error.isNotEmpty()) {
            NorvelStatusBanner(
                error,
                isError = true,
                actionLabel = if (online && !busy) "重试" else null,
                onAction = if (online && !busy) onRefresh else null,
            )
        }
        if (!online && status != null) {
            NorvelStatusBanner(
                "宿主当前离线，以下为上次在线时保存的本机加密缓存状态。",
                isError = false,
                actionLabel = if (!busy) "刷新状态" else null,
                onAction = if (!busy) onRefresh else null,
            )
        }

        if (status == null) {
            if (!busy && !unsupported && error.isEmpty()) {
                NorvelEmptyStateCard(
                    title = if (online) "正在读取宿主设备状态" else "暂无宿主设备状态缓存",
                    description = if (online) {
                        "将通过端到端加密通道采集宿主的电池、网络、存储、内存与温度信息。"
                    } else {
                        "宿主上线并解锁后刷新一次即可查看详细硬件状态并缓存在本机。"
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
                        "电池与电源",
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
                    label = "电池电量 $level%",
                )
            }
            TelemetryRow("健康状态", formatBatteryHealth(battery.health))
            battery.temperatureC?.let { temp ->
                TelemetryRow("电池温度", String.format(Locale.US, "%.1f °C", temp), mono = true)
            }
            battery.voltageMv?.let { mv ->
                TelemetryRow("电池电压", "$mv mV", mono = true)
            }
            battery.powerSaveMode?.let { save ->
                TelemetryRow("系统省电模式", if (save) "已开启" else "未开启")
            }
            battery.ignoringBatteryOptimizations?.let { ignored ->
                TelemetryRow("后台电池白名单", if (ignored) "已放行" else "受系统限制")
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
                        "网络与网速",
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
                        network.type == "none" -> "断开"
                        network.metered == true -> "计费网络"
                        network.metered == false -> "不计费"
                        else -> "已连接"
                    },
                    showDot = network.type != "none",
                )
            }
            if (network.rxBytesPerSec != null || network.txBytesPerSec != null) {
                val down = network.rxBytesPerSec?.let(::formatTransferRate) ?: "—"
                val up = network.txBytesPerSec?.let(::formatTransferRate) ?: "—"
                TelemetryRow("实时网速", "↓ $down   ↑ $up", mono = true)
            }
            if (network.wifiRxLinkSpeedMbps != null || network.wifiTxLinkSpeedMbps != null) {
                val rx = network.wifiRxLinkSpeedMbps?.let { "$it Mbps" } ?: "—"
                val tx = network.wifiTxLinkSpeedMbps?.let { "$it Mbps" } ?: "—"
                TelemetryRow("Wi-Fi 协商速率", "收 $rx / 发 $tx", mono = true)
            } else if (network.wifiLinkSpeedMbps != null) {
                TelemetryRow("Wi-Fi 链路速率", "${network.wifiLinkSpeedMbps} Mbps", mono = true)
            }
            if (network.downstreamKbps != null || network.upstreamKbps != null) {
                val down = network.downstreamKbps?.let(::formatBandwidthKbps) ?: "—"
                val up = network.upstreamKbps?.let(::formatBandwidthKbps) ?: "—"
                TelemetryRow("系统估计带宽", "下行 $down / 上行 $up", mono = true)
            }
            network.wifiRssiDbm?.let { rssi ->
                val band = formatWifiBand(network.wifiFrequencyMhz)
                val value = if (band != null) "$rssi dBm（$band · ${network.wifiFrequencyMhz} MHz）" else "$rssi dBm"
                TelemetryRow("Wi-Fi 信号强度", value, mono = true)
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
                        "本机存储空间",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val freeLabel = storage.availableBytes?.let(::formatBytes) ?: "—"
                    RianMetric(value = freeLabel, unit = "剩余", compact = true)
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
                    label = "存储已用 $pct%",
                )
                TelemetryRow("已用 / 总容量", "${formatBytes(used)} / ${formatBytes(total)}（$pct%）", mono = true)
            } else {
                storage.availableBytes?.let { TelemetryRow("剩余可用", formatBytes(it), mono = true) }
                storage.totalBytes?.let { TelemetryRow("总容量", formatBytes(it), mono = true) }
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
                        "运行内存占用",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val availLabel = memory.availableBytes?.let(::formatBytes) ?: "—"
                    RianMetric(value = availLabel, unit = "可用", compact = true)
                }
                memory.lowMemory?.let { low ->
                    NorvelStatusPill(
                        text = if (low) "内存吃紧" else "内存充裕",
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
                    label = "内存已用 $pct%",
                )
                TelemetryRow("系统已用 / 总内存", "${formatBytes(used)} / ${formatBytes(total)}（$pct%）", mono = true)
            }
            memory.thresholdBytes?.let { threshold ->
                TelemetryRow("低内存阈值", formatBytes(threshold), mono = true)
            }
            val heapUsed = memory.appHeapUsedBytes
            val heapMax = memory.appHeapMaxBytes
            if (heapUsed != null && heapMax != null) {
                TelemetryRow("Norvel 进程堆内存", "${formatBytes(heapUsed)} / ${formatBytes(heapMax)}", mono = true)
            }
        }
    }
}

@Composable
private fun ThermalAndRuntimeCard(thermal: HostThermalStatus, system: HostSystemStatus) {
    NorvelCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "温度与运行环境",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TelemetryRow("系统热状态", formatThermalStatus(thermal.status))
            thermal.batteryTempC?.let { temp ->
                TelemetryRow("机身 / 电池温度", String.format(Locale.US, "%.1f °C", temp), mono = true)
            }
            system.model?.let { TelemetryRow("设备型号", it) }
            val osVersion = buildString {
                system.androidVersion?.let { append("Android $it") }
                system.sdkInt?.let {
                    if (isNotEmpty()) append(" · ")
                    append("API $it")
                }
            }
            if (osVersion.isNotEmpty()) TelemetryRow("系统版本", osVersion, mono = true)
            system.cpuCores?.let { TelemetryRow("CPU 核心数", "$it 核", mono = true) }
            system.uptimeMs?.let { TelemetryRow("开机持续运行", formatUptimeDuration(it), mono = true) }
            val screenAndLock = buildString {
                system.screenOn?.let { append(if (it) "亮屏" else "息屏") }
                system.deviceLocked?.let {
                    if (isNotEmpty()) append(" · ")
                    append(if (it) "已锁屏" else "已解锁")
                }
            }
            if (screenAndLock.isNotEmpty()) TelemetryRow("屏幕与锁屏状态", screenAndLock)
            val guards = buildList {
                if (system.standbyActive) add("后台待命")
                if (system.chargingKeepAlive) add("插电常连")
                if (system.dockMode) add("底座模式")
                if (system.pushWakeReady) add("FCM 远程唤醒")
                if (system.wifiLockHeld) add("Wi-Fi 锁")
                if (system.wakeLockHeld) add("唤醒锁")
            }
            TelemetryRow("宿主运行守卫", if (guards.isEmpty()) "未开启后台待命" else guards.joinToString(" · "))
            system.cloudModel?.let { TelemetryRow("当前云端模型", it) }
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
