package app.rianstudio.norvel.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostDeviceStatusCollectorTest {
    @Test
    fun computeTrafficRateComputesBytesPerSecondAndRejectsInvalidInputs() {
        val t0 = HostTrafficSample(timestampMs = 10_000L, rxBytes = 1_000_000L, txBytes = 200_000L)
        val t1 = HostTrafficSample(timestampMs = 10_500L, rxBytes = 1_512_000L, txBytes = 328_000L)
        assertEquals(1_024_000L to 256_000L, computeTrafficRate(t0, t1))

        assertNull(computeTrafficRate(t0, t0))
        assertNull(computeTrafficRate(t1, t0))
        assertNull(computeTrafficRate(t0, HostTrafficSample(10_500L, rxBytes = -1L, txBytes = 300_000L)))
        assertNull(computeTrafficRate(HostTrafficSample(10_000L, rxBytes = -1L, txBytes = 200_000L), t1))
        assertNull(computeTrafficRate(t0, HostTrafficSample(10_500L, rxBytes = 900_000L, txBytes = 300_000L)))
    }

    @Test
    fun snapshotToJsonSerializesAllSubsystemsCleanly() {
        val snapshot = HostDeviceTelemetrySnapshot(
            sampledAt = 1_760_000_123_000L,
            battery = HostBatteryTelemetry(
                levelPercent = 85,
                charging = true,
                status = "charging",
                powerSource = "ac",
                temperatureC = 31.5,
                voltageMv = 4250,
                health = "good",
                powerSaveMode = false,
                ignoringBatteryOptimizations = true,
            ),
            network = HostNetworkTelemetry(
                type = "wifi",
                cellularGeneration = null,
                metered = false,
                vpn = false,
                downstreamKbps = 150_000,
                upstreamKbps = 50_000,
                wifiLinkSpeedMbps = 866,
                wifiRxLinkSpeedMbps = 866,
                wifiTxLinkSpeedMbps = 780,
                wifiFrequencyMhz = 5220,
                wifiRssiDbm = -45,
                wifiStandard = "wifi6",
                rxBytesPerSec = 1_048_576L,
                txBytesPerSec = 131_072L,
            ),
            storage = HostStorageTelemetry(
                totalBytes = 128_000_000_000L,
                availableBytes = 90_000_000_000L,
                usedBytes = 38_000_000_000L,
            ),
            memory = HostMemoryTelemetry(
                totalBytes = 12_000_000_000L,
                availableBytes = 6_000_000_000L,
                usedBytes = 6_000_000_000L,
                lowMemory = false,
                thresholdBytes = 256_000_000L,
                appHeapUsedBytes = 64_000_000L,
                appHeapMaxBytes = 512_000_000L,
            ),
            thermal = HostThermalTelemetry(status = "none", batteryTempC = 31.5),
            system = HostSystemTelemetry(
                model = "Demo Tablet",
                androidVersion = "15",
                sdkInt = 35,
                cpuCores = 8,
                uptimeMs = 3_600_000L,
                screenOn = false,
                deviceLocked = true,
                standbyActive = true,
                chargingKeepAlive = true,
                wifiLockHeld = true,
                wakeLockHeld = true,
                pushWakeReady = true,
                dockMode = false,
                cloudModel = "DeepSeek",
            ),
        )

        val json = snapshot.toJson()
        assertEquals(1_760_000_123_000L, json.get("sampled_at").asLong)
        val battery = json.getAsJsonObject("battery")
        assertEquals(85, battery.get("level_percent").asInt)
        assertTrue(battery.get("charging").asBoolean)
        assertEquals("ac", battery.get("power_source").asString)
        assertEquals(31.5, battery.get("temperature_c").asDouble, 0.01)

        val network = json.getAsJsonObject("network")
        assertEquals("wifi", network.get("type").asString)
        assertEquals("wifi6", network.get("wifi_standard").asString)
        assertEquals(1_048_576L, network.get("rx_bytes_per_sec").asLong)

        val storage = json.getAsJsonObject("storage")
        assertEquals(90_000_000_000L, storage.get("available_bytes").asLong)

        val memory = json.getAsJsonObject("memory")
        assertEquals(6_000_000_000L, memory.get("used_bytes").asLong)

        val thermal = json.getAsJsonObject("thermal")
        assertEquals("none", thermal.get("status").asString)

        val system = json.getAsJsonObject("system")
        assertEquals("Demo Tablet", system.get("model").asString)
        assertTrue(system.get("standby_active").asBoolean)
        assertEquals("DeepSeek", system.get("cloud_model").asString)
    }
}
