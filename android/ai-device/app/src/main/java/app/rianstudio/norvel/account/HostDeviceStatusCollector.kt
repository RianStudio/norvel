package app.rianstudio.norvel.account

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.net.wifi.ScanResult
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.telephony.TelephonyManager
import com.google.gson.JsonObject
import kotlinx.coroutines.delay

internal data class HostTrafficSample(
    val timestampMs: Long,
    val rxBytes: Long,
    val txBytes: Long,
)

internal data class HostBatteryTelemetry(
    val levelPercent: Int? = null,
    val charging: Boolean = false,
    val status: String = "unknown",
    val powerSource: String = "battery",
    val temperatureC: Double? = null,
    val voltageMv: Int? = null,
    val health: String = "unknown",
    val powerSaveMode: Boolean? = null,
    val ignoringBatteryOptimizations: Boolean? = null,
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("level_percent", levelPercent)
        addProperty("charging", charging)
        addProperty("status", status)
        addProperty("power_source", powerSource)
        addProperty("temperature_c", temperatureC)
        addProperty("voltage_mv", voltageMv)
        addProperty("health", health)
        addProperty("power_save_mode", powerSaveMode)
        addProperty("ignoring_battery_optimizations", ignoringBatteryOptimizations)
    }
}

internal data class HostNetworkTelemetry(
    val type: String = "none",
    val cellularGeneration: String? = null,
    val metered: Boolean? = null,
    val vpn: Boolean = false,
    val downstreamKbps: Int? = null,
    val upstreamKbps: Int? = null,
    val wifiLinkSpeedMbps: Int? = null,
    val wifiRxLinkSpeedMbps: Int? = null,
    val wifiTxLinkSpeedMbps: Int? = null,
    val wifiFrequencyMhz: Int? = null,
    val wifiRssiDbm: Int? = null,
    val wifiStandard: String? = null,
    val rxBytesPerSec: Long? = null,
    val txBytesPerSec: Long? = null,
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("type", type)
        addProperty("cellular_generation", cellularGeneration)
        addProperty("metered", metered)
        addProperty("vpn", vpn)
        addProperty("downstream_kbps", downstreamKbps)
        addProperty("upstream_kbps", upstreamKbps)
        addProperty("wifi_link_speed_mbps", wifiLinkSpeedMbps)
        addProperty("wifi_rx_link_speed_mbps", wifiRxLinkSpeedMbps)
        addProperty("wifi_tx_link_speed_mbps", wifiTxLinkSpeedMbps)
        addProperty("wifi_frequency_mhz", wifiFrequencyMhz)
        addProperty("wifi_rssi_dbm", wifiRssiDbm)
        addProperty("wifi_standard", wifiStandard)
        addProperty("rx_bytes_per_sec", rxBytesPerSec)
        addProperty("tx_bytes_per_sec", txBytesPerSec)
    }
}

internal data class HostStorageTelemetry(
    val totalBytes: Long? = null,
    val availableBytes: Long? = null,
    val usedBytes: Long? = null,
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("total_bytes", totalBytes)
        addProperty("available_bytes", availableBytes)
        addProperty("used_bytes", usedBytes)
    }
}

internal data class HostMemoryTelemetry(
    val totalBytes: Long? = null,
    val availableBytes: Long? = null,
    val usedBytes: Long? = null,
    val lowMemory: Boolean? = null,
    val thresholdBytes: Long? = null,
    val appHeapUsedBytes: Long? = null,
    val appHeapMaxBytes: Long? = null,
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("total_bytes", totalBytes)
        addProperty("available_bytes", availableBytes)
        addProperty("used_bytes", usedBytes)
        addProperty("low_memory", lowMemory)
        addProperty("threshold_bytes", thresholdBytes)
        addProperty("app_heap_used_bytes", appHeapUsedBytes)
        addProperty("app_heap_max_bytes", appHeapMaxBytes)
    }
}

internal data class HostThermalTelemetry(
    val status: String = "unknown",
    val batteryTempC: Double? = null,
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("status", status)
        addProperty("battery_temp_c", batteryTempC)
    }
}

internal data class HostSystemTelemetry(
    val model: String? = null,
    val androidVersion: String? = null,
    val sdkInt: Int? = null,
    val cpuCores: Int? = null,
    val uptimeMs: Long? = null,
    val screenOn: Boolean? = null,
    val deviceLocked: Boolean? = null,
    val standbyActive: Boolean = false,
    val chargingKeepAlive: Boolean = false,
    val wifiLockHeld: Boolean = false,
    val wakeLockHeld: Boolean = false,
    val pushWakeReady: Boolean = false,
    val dockMode: Boolean = false,
    val cloudModel: String? = null,
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("model", model)
        addProperty("android_version", androidVersion)
        addProperty("sdk_int", sdkInt)
        addProperty("cpu_cores", cpuCores)
        addProperty("uptime_ms", uptimeMs)
        addProperty("screen_on", screenOn)
        addProperty("device_locked", deviceLocked)
        addProperty("standby_active", standbyActive)
        addProperty("charging_keep_alive", chargingKeepAlive)
        addProperty("wifi_lock_held", wifiLockHeld)
        addProperty("wake_lock_held", wakeLockHeld)
        addProperty("push_wake_ready", pushWakeReady)
        addProperty("dock_mode", dockMode)
        addProperty("cloud_model", cloudModel)
    }
}

internal data class HostDeviceTelemetrySnapshot(
    val sampledAt: Long,
    val battery: HostBatteryTelemetry = HostBatteryTelemetry(),
    val network: HostNetworkTelemetry = HostNetworkTelemetry(),
    val storage: HostStorageTelemetry = HostStorageTelemetry(),
    val memory: HostMemoryTelemetry = HostMemoryTelemetry(),
    val thermal: HostThermalTelemetry = HostThermalTelemetry(),
    val system: HostSystemTelemetry = HostSystemTelemetry(),
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("sampled_at", sampledAt)
        add("battery", battery.toJson())
        add("network", network.toJson())
        add("storage", storage.toJson())
        add("memory", memory.toJson())
        add("thermal", thermal.toJson())
        add("system", system.toJson())
    }
}

/** Computes rx/tx throughput in bytes/s from two cumulative byte-counter samples. */
internal fun computeTrafficRate(prev: HostTrafficSample, now: HostTrafficSample): Pair<Long, Long>? {
    val elapsedMs = now.timestampMs - prev.timestampMs
    if (elapsedMs <= 0L) return null
    if (prev.rxBytes < 0L || prev.txBytes < 0L || now.rxBytes < 0L || now.txBytes < 0L) return null
    val rxDelta = now.rxBytes - prev.rxBytes
    val txDelta = now.txBytes - prev.txBytes
    if (rxDelta < 0L || txDelta < 0L) return null
    val rxRate = (rxDelta * 1000.0 / elapsedMs).toLong().coerceAtLeast(0L)
    val txRate = (txDelta * 1000.0 / elapsedMs).toLong().coerceAtLeast(0L)
    return rxRate to txRate
}

private const val MAX_CACHED_SAMPLE_AGE_MS = 15_000L
private const val MIN_SAMPLE_WINDOW_MS = 200L
private const val SHORT_SAMPLE_DELAY_MS = 250L

private object HostTrafficSampler {
    private var previous: HostTrafficSample? = null

    fun current(): HostTrafficSample = HostTrafficSample(
        timestampMs = SystemClock.elapsedRealtime(),
        rxBytes = TrafficStats.getTotalRxBytes(),
        txBytes = TrafficStats.getTotalTxBytes(),
    )

    @Synchronized
    fun swapAndComputeIfReady(now: HostTrafficSample): Pair<Long, Long>? {
        val prev = previous
        previous = now
        if (prev == null) return null
        val elapsed = now.timestampMs - prev.timestampMs
        if (elapsed !in MIN_SAMPLE_WINDOW_MS..MAX_CACHED_SAMPLE_AGE_MS) return null
        return computeTrafficRate(prev, now)
    }

    @Synchronized
    fun record(sample: HostTrafficSample) {
        previous = sample
    }
}

internal suspend fun collectHostDeviceStatus(
    context: Context,
    cloudModelLabel: String? = null,
    clock: () -> Long = { System.currentTimeMillis() },
): JsonObject {
    val app = context.applicationContext
    val sampledAt = clock()
    val battery = collectBatteryTelemetry(app)
    val network = collectNetworkTelemetry(app)
    val storage = collectStorageTelemetry()
    val memory = collectMemoryTelemetry(app)
    val thermal = collectThermalTelemetry(app, battery.temperatureC)
    val system = collectSystemTelemetry(app, cloudModelLabel)
    return HostDeviceTelemetrySnapshot(
        sampledAt = sampledAt,
        battery = battery,
        network = network,
        storage = storage,
        memory = memory,
        thermal = thermal,
        system = system,
    ).toJson()
}

internal data class HostDockSummary(
    val batteryLevel: Int? = null,
    val charging: Boolean = false,
    val batteryTempC: Double? = null,
    val networkLabel: String = "Unknown",
    val storageAvailableBytes: Long? = null,
    val memoryUsedPercent: Int? = null,
    val thermalStatus: String = "unknown",
)

/** Collects lightweight hardware health indicators for the charging dock view without blocking on rate sampling. */
internal fun collectHostDockSummary(context: Context): HostDockSummary {
    val app = context.applicationContext
    val battery = collectBatteryTelemetry(app)
    val storage = collectStorageTelemetry()
    val memory = collectMemoryTelemetry(app)
    val thermal = collectThermalTelemetry(app, battery.temperatureC)
    val memPct = if (memory.totalBytes != null && memory.totalBytes > 0L && memory.usedBytes != null) {
        ((memory.usedBytes * 100L) / memory.totalBytes).toInt().coerceIn(0, 100)
    } else {
        null
    }
    return HostDockSummary(
        batteryLevel = battery.levelPercent,
        charging = battery.charging,
        batteryTempC = battery.temperatureC,
        networkLabel = collectNetworkLabel(app),
        storageAvailableBytes = storage.availableBytes,
        memoryUsedPercent = memPct,
        thermalStatus = thermal.status,
    )
}

private fun collectNetworkLabel(context: Context): String {
    val cm = runCatching { context.getSystemService(ConnectivityManager::class.java) }.getOrNull()
    val caps = runCatching {
        cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
    }.getOrNull() ?: return "No network"
    return when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> {
            val std = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                extractWifiInfo(context, caps)?.let { mapWifiStandard(it.wifiStandard) }
            } else null
            when (std) {
                "wifi7" -> "Wi-Fi 7"
                "wifi6" -> "Wi-Fi 6"
                "wifi5" -> "Wi-Fi 5"
                "wifi4" -> "Wi-Fi 4"
                else -> "Wi-Fi"
            }
        }
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> readCellularGeneration(context) ?: "Cellular"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
        else -> "Connected"
    }
}

private fun collectBatteryTelemetry(context: Context): HostBatteryTelemetry {
    val batteryIntent = runCatching {
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    }.getOrNull()
    val batteryManager = runCatching {
        context.getSystemService(BatteryManager::class.java)
    }.getOrNull()
    val powerManager = runCatching {
        context.getSystemService(PowerManager::class.java)
    }.getOrNull()

    val levelFromIntent = batteryIntent?.let { intent ->
        val raw = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (raw >= 0 && scale > 0) (raw * 100 / scale).coerceIn(0, 100) else null
    }
    val level = levelFromIntent ?: runCatching {
        batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
    }.getOrNull()

    val rawStatus = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
    val status = when (rawStatus) {
        BatteryManager.BATTERY_STATUS_CHARGING -> "charging"
        BatteryManager.BATTERY_STATUS_FULL -> "full"
        BatteryManager.BATTERY_STATUS_DISCHARGING -> "discharging"
        BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "not_charging"
        else -> "unknown"
    }

    val plugged = batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
    val isDockPlugged = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        (plugged and BatteryManager.BATTERY_PLUGGED_DOCK) != 0
    val powerSource = when {
        (plugged and BatteryManager.BATTERY_PLUGGED_AC) != 0 -> "ac"
        (plugged and BatteryManager.BATTERY_PLUGGED_USB) != 0 -> "usb"
        (plugged and BatteryManager.BATTERY_PLUGGED_WIRELESS) != 0 -> "wireless"
        isDockPlugged -> "dock"
        else -> "battery"
    }
    val charging = plugged != 0 ||
        rawStatus == BatteryManager.BATTERY_STATUS_CHARGING ||
        rawStatus == BatteryManager.BATTERY_STATUS_FULL ||
        runCatching { batteryManager?.isCharging == true }.getOrDefault(false)

    val tempTenths = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        ?: Int.MIN_VALUE
    val temperatureC = if (tempTenths != Int.MIN_VALUE && tempTenths in -500..1500) {
        tempTenths / 10.0
    } else {
        null
    }

    val voltageRaw = batteryIntent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1) ?: -1
    val voltageMv = voltageRaw.takeIf { it > 0 }

    val rawHealth = batteryIntent?.getIntExtra(BatteryManager.EXTRA_HEALTH, -1) ?: -1
    val health = when (rawHealth) {
        BatteryManager.BATTERY_HEALTH_GOOD -> "good"
        BatteryManager.BATTERY_HEALTH_OVERHEAT -> "overheat"
        BatteryManager.BATTERY_HEALTH_DEAD -> "dead"
        BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "over_voltage"
        BatteryManager.BATTERY_HEALTH_COLD -> "cold"
        else -> "unknown"
    }

    val powerSave = runCatching { powerManager?.isPowerSaveMode }.getOrNull()
    val ignoringBatteryOptimizations = runCatching {
        powerManager?.isIgnoringBatteryOptimizations(context.packageName)
    }.getOrNull()

    return HostBatteryTelemetry(
        levelPercent = level,
        charging = charging,
        status = status,
        powerSource = powerSource,
        temperatureC = temperatureC,
        voltageMv = voltageMv,
        health = health,
        powerSaveMode = powerSave,
        ignoringBatteryOptimizations = ignoringBatteryOptimizations,
    )
}

private suspend fun collectNetworkTelemetry(context: Context): HostNetworkTelemetry {
    val cm = runCatching { context.getSystemService(ConnectivityManager::class.java) }.getOrNull()
    val caps = runCatching {
        cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
    }.getOrNull()

    val hasWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    val hasCellular = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
    val hasEthernet = caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
    val hasVpn = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true

    val type = when {
        caps == null -> "none"
        hasWifi -> "wifi"
        hasCellular -> "cellular"
        hasEthernet -> "ethernet"
        hasVpn -> "vpn"
        else -> "other"
    }

    val cellularGeneration = if (hasCellular) readCellularGeneration(context) else null
    val metered = caps?.let { !it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) }
    val downstreamKbps = caps?.linkDownstreamBandwidthKbps?.takeIf { it > 0 }
    val upstreamKbps = caps?.linkUpstreamBandwidthKbps?.takeIf { it > 0 }

    val wifiInfo = if (hasWifi) extractWifiInfo(context, caps) else null
    val wifiLinkSpeedMbps = wifiInfo?.linkSpeed?.takeIf { it > 0 }
    val wifiRxLinkSpeedMbps = if (wifiInfo != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        wifiInfo.rxLinkSpeedMbps.takeIf { it > 0 }
    } else null
    val wifiTxLinkSpeedMbps = if (wifiInfo != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        wifiInfo.txLinkSpeedMbps.takeIf { it > 0 }
    } else null
    val wifiFrequencyMhz = wifiInfo?.frequency?.takeIf { it > 0 }
    val wifiRssiDbm = wifiInfo?.rssi?.takeIf { it in -126..-1 }
    val wifiStandard = if (wifiInfo != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        mapWifiStandard(wifiInfo.wifiStandard)
    } else null

    val rate = sampleTransferRate(connected = type != "none")

    return HostNetworkTelemetry(
        type = type,
        cellularGeneration = cellularGeneration,
        metered = metered,
        vpn = hasVpn,
        downstreamKbps = downstreamKbps,
        upstreamKbps = upstreamKbps,
        wifiLinkSpeedMbps = wifiLinkSpeedMbps,
        wifiRxLinkSpeedMbps = wifiRxLinkSpeedMbps,
        wifiTxLinkSpeedMbps = wifiTxLinkSpeedMbps,
        wifiFrequencyMhz = wifiFrequencyMhz,
        wifiRssiDbm = wifiRssiDbm,
        wifiStandard = wifiStandard,
        rxBytesPerSec = rate?.first,
        txBytesPerSec = rate?.second,
    )
}

private suspend fun sampleTransferRate(connected: Boolean): Pair<Long, Long>? {
    if (!connected) return null
    val first = HostTrafficSampler.current()
    HostTrafficSampler.swapAndComputeIfReady(first)?.let { return it }
    delay(SHORT_SAMPLE_DELAY_MS)
    val second = HostTrafficSampler.current()
    HostTrafficSampler.record(second)
    return computeTrafficRate(first, second)
}

@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
private fun readCellularGeneration(context: Context): String? {
    val tm = runCatching { context.getSystemService(TelephonyManager::class.java) }.getOrNull() ?: return null
    val networkType = runCatching { tm.dataNetworkType }.getOrNull() ?: return null
    return when (networkType) {
        TelephonyManager.NETWORK_TYPE_NR -> "5G"
        TelephonyManager.NETWORK_TYPE_LTE,
        TelephonyManager.NETWORK_TYPE_IWLAN -> "4G"
        TelephonyManager.NETWORK_TYPE_UMTS,
        TelephonyManager.NETWORK_TYPE_EVDO_0,
        TelephonyManager.NETWORK_TYPE_EVDO_A,
        TelephonyManager.NETWORK_TYPE_HSDPA,
        TelephonyManager.NETWORK_TYPE_HSUPA,
        TelephonyManager.NETWORK_TYPE_HSPA,
        TelephonyManager.NETWORK_TYPE_EVDO_B,
        TelephonyManager.NETWORK_TYPE_EHRPD,
        TelephonyManager.NETWORK_TYPE_HSPAP,
        TelephonyManager.NETWORK_TYPE_TD_SCDMA -> "3G"
        TelephonyManager.NETWORK_TYPE_GPRS,
        TelephonyManager.NETWORK_TYPE_EDGE,
        TelephonyManager.NETWORK_TYPE_CDMA,
        TelephonyManager.NETWORK_TYPE_1xRTT,
        TelephonyManager.NETWORK_TYPE_IDEN,
        TelephonyManager.NETWORK_TYPE_GSM -> "2G"
        else -> null
    }
}

@Suppress("DEPRECATION")
private fun extractWifiInfo(context: Context, caps: NetworkCapabilities?): WifiInfo? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val fromCaps = runCatching { caps?.transportInfo as? WifiInfo }.getOrNull()
        if (fromCaps != null) return fromCaps
    }
    return runCatching {
        context.getSystemService(WifiManager::class.java)?.connectionInfo
    }.getOrNull()
}

private fun mapWifiStandard(standard: Int): String? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && standard == ScanResult.WIFI_STANDARD_11BE) {
        return "wifi7"
    }
    return when (standard) {
        ScanResult.WIFI_STANDARD_11AX -> "wifi6"
        ScanResult.WIFI_STANDARD_11AC -> "wifi5"
        ScanResult.WIFI_STANDARD_11N -> "wifi4"
        ScanResult.WIFI_STANDARD_LEGACY -> "legacy"
        else -> null
    }
}

private fun collectStorageTelemetry(): HostStorageTelemetry = runCatching {
    val stat = StatFs(Environment.getDataDirectory().path)
    val total = stat.totalBytes.coerceAtLeast(0L)
    val available = stat.availableBytes.coerceIn(0L, total)
    val used = (total - available).coerceAtLeast(0L)
    HostStorageTelemetry(totalBytes = total, availableBytes = available, usedBytes = used)
}.getOrDefault(HostStorageTelemetry())

private fun collectMemoryTelemetry(context: Context): HostMemoryTelemetry = runCatching {
    val am = context.getSystemService(ActivityManager::class.java)
    val info = ActivityManager.MemoryInfo()
    am?.getMemoryInfo(info)
    val runtime = Runtime.getRuntime()
    val total = info.totalMem.takeIf { it > 0L }
    val available = info.availMem.takeIf { total != null && it >= 0L }?.coerceAtMost(total ?: Long.MAX_VALUE)
    val used = if (total != null && available != null) (total - available).coerceAtLeast(0L) else null
    val heapUsed = (runtime.totalMemory() - runtime.freeMemory()).coerceAtLeast(0L)
    val heapMax = runtime.maxMemory().takeIf { it > 0L }
    HostMemoryTelemetry(
        totalBytes = total,
        availableBytes = available,
        usedBytes = used,
        lowMemory = if (am != null) info.lowMemory else null,
        thresholdBytes = if (am != null && info.threshold > 0L) info.threshold else null,
        appHeapUsedBytes = heapUsed,
        appHeapMaxBytes = heapMax,
    )
}.getOrDefault(HostMemoryTelemetry())

private fun collectThermalTelemetry(context: Context, batteryTempC: Double?): HostThermalTelemetry {
    val status = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        runCatching {
            when (context.getSystemService(PowerManager::class.java)?.currentThermalStatus) {
                PowerManager.THERMAL_STATUS_NONE -> "none"
                PowerManager.THERMAL_STATUS_LIGHT -> "light"
                PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
                PowerManager.THERMAL_STATUS_SEVERE -> "severe"
                PowerManager.THERMAL_STATUS_CRITICAL -> "critical"
                PowerManager.THERMAL_STATUS_EMERGENCY -> "emergency"
                PowerManager.THERMAL_STATUS_SHUTDOWN -> "shutdown"
                else -> "unknown"
            }
        }.getOrDefault("unknown")
    } else {
        "unknown"
    }
    return HostThermalTelemetry(status = status, batteryTempC = batteryTempC)
}

private fun collectSystemTelemetry(context: Context, cloudModelLabel: String?): HostSystemTelemetry {
    val manufacturer = Build.MANUFACTURER.trim()
    val modelRaw = Build.MODEL.trim()
    val model = when {
        modelRaw.isEmpty() -> manufacturer.takeIf { it.isNotEmpty() }
        manufacturer.isEmpty() || modelRaw.startsWith(manufacturer, ignoreCase = true) -> modelRaw
        else -> "$manufacturer $modelRaw"
    }
    val powerManager = runCatching { context.getSystemService(PowerManager::class.java) }.getOrNull()
    val keyguardManager = runCatching { context.getSystemService(KeyguardManager::class.java) }.getOrNull()
    val standby = HostStandbyRuntime.state.value
    return HostSystemTelemetry(
        model = model,
        androidVersion = Build.VERSION.RELEASE?.takeIf { it.isNotBlank() },
        sdkInt = Build.VERSION.SDK_INT,
        cpuCores = Runtime.getRuntime().availableProcessors().takeIf { it > 0 },
        uptimeMs = SystemClock.elapsedRealtime().takeIf { it >= 0L },
        screenOn = runCatching { powerManager?.isInteractive }.getOrNull(),
        deviceLocked = runCatching { keyguardManager?.isDeviceLocked }.getOrNull(),
        standbyActive = standby.active,
        chargingKeepAlive = standby.chargingKeepAlive,
        wifiLockHeld = standby.wifiLockHeld,
        wakeLockHeld = standby.wakeLockHeld,
        pushWakeReady = standby.pushWakeReady,
        dockMode = app.rianstudio.norvel.ui.HostDockPreference.isActive,
        cloudModel = cloudModelLabel?.takeIf { it.isNotBlank() },
    )
}
