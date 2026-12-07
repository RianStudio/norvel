package app.rianstudio.norvel.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.rianstudio.norvel.account.HostDockSummary

class HostDockModeTest {
    @Test
    fun resolveDockDisplayModeHandlesIdleDarkHysteresisManualAndUrgentAlerts() {
        assertEquals(
            DockDisplayMode.AWAKE,
            resolveDockDisplayMode(
                nowMs = 20_000L,
                lastInteractionMs = 5_000L,
                manualBright = false,
                ambientLux = 1f,
                currentlyNight = false,
                hasUrgentAlert = false,
            ),
        )
        assertEquals(
            DockDisplayMode.DIM,
            resolveDockDisplayMode(
                nowMs = 50_000L,
                lastInteractionMs = 5_000L,
                manualBright = false,
                ambientLux = 120f,
                currentlyNight = false,
                hasUrgentAlert = false,
            ),
        )
        assertEquals(
            DockDisplayMode.NIGHT_CLOCK,
            resolveDockDisplayMode(
                nowMs = 50_000L,
                lastInteractionMs = 5_000L,
                manualBright = false,
                ambientLux = 3f,
                currentlyNight = false,
                hasUrgentAlert = false,
            ),
        )
        assertEquals(
            DockDisplayMode.NIGHT_CLOCK,
            resolveDockDisplayMode(
                nowMs = 50_000L,
                lastInteractionMs = 5_000L,
                manualBright = false,
                ambientLux = 10f,
                currentlyNight = true,
                hasUrgentAlert = false,
            ),
        )
        assertEquals(
            DockDisplayMode.DIM,
            resolveDockDisplayMode(
                nowMs = 50_000L,
                lastInteractionMs = 5_000L,
                manualBright = false,
                ambientLux = 2f,
                currentlyNight = true,
                hasUrgentAlert = true,
            ),
        )
        assertEquals(
            DockDisplayMode.AWAKE,
            resolveDockDisplayMode(
                nowMs = 90_000L,
                lastInteractionMs = 5_000L,
                manualBright = true,
                ambientLux = 0f,
                currentlyNight = true,
                hasUrgentAlert = false,
            ),
        )
    }

    @Test
    fun isProximityNearRespectsBoundsAndShortThreshold() {
        assertTrue(isProximityNear(distanceCm = 0f, maxRangeCm = 5f))
        assertTrue(isProximityNear(distanceCm = 3.2f, maxRangeCm = 8f))
        assertFalse(isProximityNear(distanceCm = 5f, maxRangeCm = 5f))
        assertFalse(isProximityNear(distanceCm = 6f, maxRangeCm = 10f))
        assertFalse(isProximityNear(distanceCm = -1f, maxRangeCm = 5f))
        assertFalse(isProximityNear(distanceCm = 0f, maxRangeCm = 0f))
    }

    @Test
    fun evaluateDockAlertPrioritizesOverheatNetworkStandbyPresenceAndLowBattery() {
        val healthy = HostDockSummary(
            batteryLevel = 80,
            charging = true,
            batteryTempC = 31.2,
            networkLabel = "Wi-Fi 6",
            storageAvailableBytes = 64L * 1024L * 1024L * 1024L,
            memoryUsedPercent = 54,
            thermalStatus = "none",
        )
        assertNull(evaluateDockAlert(standbyActive = true, presenceIssue = false, health = healthy))

        val overheat = evaluateDockAlert(
            standbyActive = true,
            presenceIssue = false,
            health = healthy.copy(batteryTempC = 44.5),
        )
        assertTrue(overheat?.isError == true)
        assertTrue(overheat?.message?.contains("44.5 °C") == true)

        val offline = evaluateDockAlert(
            standbyActive = true,
            presenceIssue = false,
            health = healthy.copy(networkLabel = "No network"),
        )
        assertTrue(offline?.isError == true)

        val noStandby = evaluateDockAlert(standbyActive = false, presenceIssue = false, health = healthy)
        assertTrue(noStandby?.isError == true)

        val reconnecting = evaluateDockAlert(standbyActive = true, presenceIssue = true, health = healthy)
        assertEquals(false, reconnecting?.isError)

        val lowBattery = evaluateDockAlert(
            standbyActive = true,
            presenceIssue = false,
            health = healthy.copy(charging = false, batteryLevel = 15),
        )
        assertTrue(lowBattery?.isError == true)
    }

    @Test
    fun formatDockHealthLineFormatsOnlyPresentMetrics() {
        val line = formatDockHealthLine(
            HostDockSummary(
                batteryLevel = 80,
                charging = true,
                batteryTempC = 32.1,
                networkLabel = "Wi-Fi 6",
                storageAvailableBytes = 64L * 1024L * 1024L * 1024L,
                memoryUsedPercent = 58,
            ),
        )
        assertEquals("32.1 °C · Wi-Fi 6 · 64.0 GB free · RAM 58%", line)
        assertEquals("", formatDockHealthLine(HostDockSummary()))
    }
}
