package app.rianstudio.norvel.client

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.util.Locale

internal data class HostBatteryStatus(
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

internal data class HostNetworkStatus(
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

internal data class HostStorageStatus(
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

internal data class HostMemoryStatus(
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

internal data class HostThermalStatus(
    val status: String = "unknown",
    val batteryTempC: Double? = null,
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("status", status)
        addProperty("battery_temp_c", batteryTempC)
    }
}

internal data class HostSystemStatus(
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

internal data class HostDeviceStatus(
    val sampledAt: Long = 0L,
    val battery: HostBatteryStatus = HostBatteryStatus(),
    val network: HostNetworkStatus = HostNetworkStatus(),
    val storage: HostStorageStatus = HostStorageStatus(),
    val memory: HostMemoryStatus = HostMemoryStatus(),
    val thermal: HostThermalStatus = HostThermalStatus(),
    val system: HostSystemStatus = HostSystemStatus(),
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

/** Parses `device.status` response JSON defensively while preserving missing values as null. */
internal fun parseHostDeviceStatus(json: JsonObject): HostDeviceStatus {
    val b = json.obj("battery")
    val n = json.obj("network")
    val s = json.obj("storage")
    val m = json.obj("memory")
    val t = json.obj("thermal")
    val sys = json.obj("system")
    val batteryTemp = b.optDouble("temperature_c")
    return HostDeviceStatus(
        sampledAt = json.optLong("sampled_at") ?: 0L,
        battery = HostBatteryStatus(
            levelPercent = b.optInt("level_percent")?.coerceIn(0, 100),
            charging = b.optBool("charging") ?: false,
            status = b.optString("status") ?: "unknown",
            powerSource = b.optString("power_source") ?: "battery",
            temperatureC = batteryTemp,
            voltageMv = b.optInt("voltage_mv"),
            health = b.optString("health") ?: "unknown",
            powerSaveMode = b.optBool("power_save_mode"),
            ignoringBatteryOptimizations = b.optBool("ignoring_battery_optimizations"),
        ),
        network = HostNetworkStatus(
            type = n.optString("type") ?: "none",
            cellularGeneration = n.optString("cellular_generation"),
            metered = n.optBool("metered"),
            vpn = n.optBool("vpn") ?: false,
            downstreamKbps = n.optInt("downstream_kbps"),
            upstreamKbps = n.optInt("upstream_kbps"),
            wifiLinkSpeedMbps = n.optInt("wifi_link_speed_mbps"),
            wifiRxLinkSpeedMbps = n.optInt("wifi_rx_link_speed_mbps"),
            wifiTxLinkSpeedMbps = n.optInt("wifi_tx_link_speed_mbps"),
            wifiFrequencyMhz = n.optInt("wifi_frequency_mhz"),
            wifiRssiDbm = n.optInt("wifi_rssi_dbm"),
            wifiStandard = n.optString("wifi_standard"),
            rxBytesPerSec = n.optLong("rx_bytes_per_sec"),
            txBytesPerSec = n.optLong("tx_bytes_per_sec"),
        ),
        storage = HostStorageStatus(
            totalBytes = s.optLong("total_bytes"),
            availableBytes = s.optLong("available_bytes"),
            usedBytes = s.optLong("used_bytes"),
        ),
        memory = HostMemoryStatus(
            totalBytes = m.optLong("total_bytes"),
            availableBytes = m.optLong("available_bytes"),
            usedBytes = m.optLong("used_bytes"),
            lowMemory = m.optBool("low_memory"),
            thresholdBytes = m.optLong("threshold_bytes"),
            appHeapUsedBytes = m.optLong("app_heap_used_bytes"),
            appHeapMaxBytes = m.optLong("app_heap_max_bytes"),
        ),
        thermal = HostThermalStatus(
            status = t.optString("status") ?: "unknown",
            batteryTempC = t.optDouble("battery_temp_c") ?: batteryTemp,
        ),
        system = HostSystemStatus(
            model = sys.optString("model"),
            androidVersion = sys.optString("android_version"),
            sdkInt = sys.optInt("sdk_int"),
            cpuCores = sys.optInt("cpu_cores"),
            uptimeMs = sys.optLong("uptime_ms"),
            screenOn = sys.optBool("screen_on"),
            deviceLocked = sys.optBool("device_locked"),
            standbyActive = sys.optBool("standby_active") ?: false,
            chargingKeepAlive = sys.optBool("charging_keep_alive") ?: false,
            wifiLockHeld = sys.optBool("wifi_lock_held") ?: false,
            wakeLockHeld = sys.optBool("wake_lock_held") ?: false,
            pushWakeReady = sys.optBool("push_wake_ready") ?: false,
            dockMode = sys.optBool("dock_mode") ?: false,
            cloudModel = sys.optString("cloud_model"),
        ),
    )
}

private fun JsonObject?.obj(name: String): JsonObject? =
    this?.get(name)?.takeIf { it.isJsonObject }?.asJsonObject

private fun JsonElement.asPrimitiveOrNull() = takeIf { it.isJsonPrimitive }?.asJsonPrimitive

private fun JsonObject?.optString(name: String): String? =
    this?.get(name)?.asPrimitiveOrNull()?.takeIf { it.isString }?.asString?.takeIf { it.isNotBlank() }

private fun JsonObject?.optBool(name: String): Boolean? =
    this?.get(name)?.asPrimitiveOrNull()?.takeIf { it.isBoolean }?.asBoolean

private fun JsonObject?.optInt(name: String): Int? =
    this?.get(name)?.asPrimitiveOrNull()?.takeIf { it.isNumber }?.asInt

private fun JsonObject?.optLong(name: String): Long? =
    this?.get(name)?.asPrimitiveOrNull()?.takeIf { it.isNumber }?.asLong

private fun JsonObject?.optDouble(name: String): Double? =
    this?.get(name)?.asPrimitiveOrNull()?.takeIf { it.isNumber }?.asDouble

internal fun formatBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    if (safe < 1024L) return "$safe B"
    val kb = safe / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
    val gb = mb / 1024.0
    if (gb < 1024.0) return String.format(Locale.US, "%.1f GB", gb)
    val tb = gb / 1024.0
    return String.format(Locale.US, "%.2f TB", tb)
}

internal fun formatTransferRate(bytesPerSec: Long): String = "${formatBytes(bytesPerSec)}/s"

internal fun formatBandwidthKbps(kbps: Int): String {
    val safe = kbps.coerceAtLeast(0)
    return if (safe >= 1000) {
        String.format(Locale.US, "%.1f Mbps", safe / 1000.0)
    } else {
        "$safe Kbps"
    }
}

internal fun formatUptimeDuration(uptimeMs: Long): String {
    val totalMinutes = (uptimeMs.coerceAtLeast(0L) / 60_000L)
    val days = totalMinutes / (24 * 60)
    val hours = (totalMinutes % (24 * 60)) / 60
    val minutes = totalMinutes % 60
    return when {
        days > 0 -> "${days}d ${hours}h ${minutes}m"
        hours > 0 -> "${hours}h ${minutes}m"
        else -> "${minutes}m"
    }
}

internal fun formatPowerSource(source: String?, charging: Boolean, status: String?): String {
    val sourceLabel = when (source) {
        "ac" -> "AC Adapter"
        "usb" -> "USB Power"
        "wireless" -> "Wireless"
        "dock" -> "Charging Dock"
        else -> "Battery"
    }
    val stateLabel = when (status) {
        "full" -> "Fully Charged"
        "charging" -> "Charging"
        "not_charging" -> if (charging) "Plugged In (Not Charging)" else "On Battery"
        "discharging" -> "On Battery"
        else -> if (charging) "Charging" else "On Battery"
    }
    return if (charging || source in setOf("ac", "usb", "wireless", "dock")) {
        "$stateLabel · $sourceLabel"
    } else {
        stateLabel
    }
}

internal fun formatWifiBand(frequencyMhz: Int?): String? = when {
    frequencyMhz == null || frequencyMhz <= 0 -> null
    frequencyMhz >= 5925 -> "6 GHz"
    frequencyMhz >= 4900 -> "5 GHz"
    frequencyMhz >= 2400 -> "2.4 GHz"
    else -> "${frequencyMhz} MHz"
}

internal fun formatWifiStandard(standard: String?): String? = when (standard) {
    "wifi7" -> "Wi-Fi 7"
    "wifi6" -> "Wi-Fi 6"
    "wifi5" -> "Wi-Fi 5"
    "wifi4" -> "Wi-Fi 4"
    "legacy" -> "Wi-Fi"
    else -> null
}

internal fun formatNetworkTitle(network: HostNetworkStatus): String {
    val base = when (network.type) {
        "wifi" -> listOfNotNull(
            formatWifiStandard(network.wifiStandard) ?: "Wi-Fi",
            formatWifiBand(network.wifiFrequencyMhz),
        ).joinToString(" · ")
        "cellular" -> network.cellularGeneration?.let { "$it Cellular" } ?: "Cellular"
        "ethernet" -> "Ethernet"
        "vpn" -> "VPN"
        "none" -> "No Network"
        else -> "Connected"
    }
    return if (network.vpn && network.type != "vpn" && network.type != "none") "$base + VPN" else base
}

internal fun formatThermalStatus(status: String?): String = when (status) {
    "none" -> "Normal"
    "light" -> "Warm"
    "moderate" -> "Moderate Heat"
    "severe" -> "High Heat"
    "critical" -> "Critical Heat"
    "emergency" -> "Severe Overheat"
    "shutdown" -> "Thermal Shutdown Imminent"
    else -> "Unknown"
}

internal fun formatBatteryHealth(health: String?): String = when (health) {
    "good" -> "Good"
    "overheat" -> "Overheating"
    "dead" -> "Dead"
    "over_voltage" -> "Over Voltage"
    "cold" -> "Too Cold"
    else -> "Unknown"
}

internal fun compactHostStatusSummary(status: HostDeviceStatus): String {
    val batteryPart = buildString {
        status.battery.levelPercent?.let { append("$it%") }
        if (status.battery.charging) {
            if (isNotEmpty()) append(" ")
            append(if (status.battery.status == "full") "Full" else "Charging")
        }
    }
    val networkPart = when (status.network.type) {
        "wifi" -> "Wi-Fi"
        "cellular" -> status.network.cellularGeneration ?: "Cellular"
        "ethernet" -> "Ethernet"
        "none" -> "Offline"
        else -> ""
    }
    return listOf(batteryPart, networkPart).filter { it.isNotEmpty() }.joinToString(" · ")
}
