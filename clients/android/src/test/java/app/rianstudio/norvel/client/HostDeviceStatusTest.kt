package app.rianstudio.norvel.client

import com.google.gson.JsonObject
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostDeviceStatusTest {
    @Test
    fun parseAndRoundTripPreservesFullTelemetryPayload() {
        val original = HostDeviceStatus(
            sampledAt = 1_760_000_123_000L,
            battery = HostBatteryStatus(
                levelPercent = 82,
                charging = true,
                status = "charging",
                powerSource = "ac",
                temperatureC = 32.4,
                voltageMv = 4210,
                health = "good",
                powerSaveMode = false,
                ignoringBatteryOptimizations = true,
            ),
            network = HostNetworkStatus(
                type = "wifi",
                cellularGeneration = null,
                metered = false,
                vpn = true,
                downstreamKbps = 120_000,
                upstreamKbps = 45_000,
                wifiLinkSpeedMbps = 866,
                wifiRxLinkSpeedMbps = 866,
                wifiTxLinkSpeedMbps = 780,
                wifiFrequencyMhz = 5220,
                wifiRssiDbm = -48,
                wifiStandard = "wifi6",
                rxBytesPerSec = 524_288L,
                txBytesPerSec = 65_536L,
            ),
            storage = HostStorageStatus(
                totalBytes = 128_000_000_000L,
                availableBytes = 64_000_000_000L,
                usedBytes = 64_000_000_000L,
            ),
            memory = HostMemoryStatus(
                totalBytes = 12_000_000_000L,
                availableBytes = 5_000_000_000L,
                usedBytes = 7_000_000_000L,
                lowMemory = false,
                thresholdBytes = 256_000_000L,
                appHeapUsedBytes = 96_000_000L,
                appHeapMaxBytes = 512_000_000L,
            ),
            thermal = HostThermalStatus(
                status = "none",
                batteryTempC = 32.4,
            ),
            system = HostSystemStatus(
                model = "Demo Tablet",
                androidVersion = "15",
                sdkInt = 35,
                cpuCores = 8,
                uptimeMs = 93_780_000L,
                screenOn = true,
                deviceLocked = false,
                standbyActive = true,
                chargingKeepAlive = true,
                wifiLockHeld = true,
                wakeLockHeld = true,
                pushWakeReady = true,
                dockMode = false,
                cloudModel = "Google AI Studio (gemini-3.8-flash)",
            ),
        )

        val reparsed = parseHostDeviceStatus(original.toJson())
        assertEquals(original, reparsed)
    }

    @Test
    fun parseHandlesMissingAndUnknownFieldsDefensively() {
        val empty = parseHostDeviceStatus(JsonObject())
        assertEquals(0L, empty.sampledAt)
        assertNull(empty.battery.levelPercent)
        assertFalse(empty.battery.charging)
        assertEquals("unknown", empty.battery.status)
        assertEquals("none", empty.network.type)
        assertEquals("unknown", empty.thermal.status)
        assertNull(empty.storage.totalBytes)
        assertNull(empty.memory.totalBytes)
        assertNull(empty.system.model)
    }

    @Test
    fun formattingHelpersProduceReadableTelemetryLabels() {
        assertEquals("512 B", formatBytes(512L))
        assertEquals("1.5 KB", formatBytes(1536L))
        assertEquals("2.0 MB", formatBytes(2L * 1024L * 1024L))
        assertEquals("1.5 GB", formatBytes(3L * 1024L * 1024L * 1024L / 2L))
        assertEquals("512.0 KB/s", formatTransferRate(524_288L))
        assertEquals("120.0 Mbps", formatBandwidthKbps(120_000))
        assertEquals("800 Kbps", formatBandwidthKbps(800))
        assertEquals("1d 2h 3m", formatUptimeDuration((26 * 60 + 3) * 60_000L))
        assertEquals("Charging · AC Adapter", formatPowerSource("ac", charging = true, status = "charging"))
        assertEquals("On Battery", formatPowerSource("battery", charging = false, status = "discharging"))
        assertEquals(
            "Wi-Fi 6 · 5 GHz + VPN",
            formatNetworkTitle(HostNetworkStatus(type = "wifi", wifiStandard = "wifi6", wifiFrequencyMhz = 5220, vpn = true)),
        )
        assertEquals(
            "5G Cellular",
            formatNetworkTitle(HostNetworkStatus(type = "cellular", cellularGeneration = "5G")),
        )
        assertEquals("Normal", formatThermalStatus("none"))
        assertEquals("Good", formatBatteryHealth("good"))
        assertTrue(
            compactHostStatusSummary(
                HostDeviceStatus(
                    battery = HostBatteryStatus(levelPercent = 82, charging = true, status = "charging"),
                    network = HostNetworkStatus(type = "wifi"),
                ),
            ).contains("82% Charging · Wi-Fi"),
        )
    }

    @Test
    fun clientCacheSnapshotPreservesHostDeviceStatusAcrossEncodeDecode() {
        val deviceId = UUID.randomUUID()
        val status = HostDeviceStatus(
            sampledAt = 1_760_000_999_000L,
            battery = HostBatteryStatus(levelPercent = 91, charging = false, status = "discharging", powerSource = "battery"),
            network = HostNetworkStatus(type = "cellular", cellularGeneration = "5G", rxBytesPerSec = 1024L, txBytesPerSec = 512L),
        )
        val encoded = encodeClientCacheSnapshot(
            origin = "https://accounts.example.org:8443",
            username = "trial-user",
            deviceId = deviceId,
            snapshot = CachedHostSnapshot(deviceStatus = status, updatedAt = 1234L),
        )
        val decoded = decodeClientCacheSnapshot(
            bytes = encoded,
            expectedOrigin = "https://accounts.example.org:8443/",
            expectedUsername = "trial-user",
            expectedDeviceId = deviceId,
        )
        assertEquals(status, decoded?.deviceStatus)
        assertTrue(decoded?.hasAnyContent == true)
    }
}
