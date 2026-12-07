package app.rianstudio.norvel.account

import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.rianstudio.norvel.core.account.AccountApi
import app.rianstudio.norvel.core.account.AccountMemoryKeys
import app.rianstudio.norvel.core.account.RegisteredDevice
import app.rianstudio.norvel.chat.CompanionModel
import app.rianstudio.norvel.chat.ModelProvider
import app.rianstudio.norvel.storage.StandbySession

class HostStandbyStateTest {
    @After
    fun tearDown() {
        HostStandbyRuntime.stop(context = null, closeTransport = true)
    }

    @Test
    fun runtimeTracksActivationRenameFollowUpAndClearsOnStop() {
        val api = AccountApi("https://127.0.0.1")
        val keys = AccountMemoryKeys()
        val dbKey = byteArrayOf(9, 8, 7, 6)
        val dbSession = StandbySession(dbKey, "pub-1")
        val device = RegisteredDevice(UUID.randomUUID(), "Demo Tablet")
        val model = CompanionModel("sk-test-key", ModelProvider.DEEPSEEK.createModel(), providerLabel = "DeepSeek") {}
        var started = false
        var stopped = false

        HostStandbyRuntime.activate(
            hostSession = StandbyHostSession(api, keys, device, "tester"),
            dbSession = dbSession,
            followUpProvider = ModelProvider.DEEPSEEK,
            followUpModel = model,
            followUpModelId = "deepseek-chat",
            onStart = { started = true },
            onStop = { stopped = true },
        )

        assertTrue(started)
        assertTrue(HostStandbyRuntime.isActive())
        assertTrue(HostStandbyRuntime.state.value.active)
        assertEquals("Demo Tablet", HostStandbyRuntime.state.value.deviceName)
        assertNotNull(HostStandbyRuntime.attachedSession())
        assertEquals(ModelProvider.DEEPSEEK, HostStandbyRuntime.currentFollowUp().first)
        assertEquals("deepseek-chat", HostStandbyRuntime.currentFollowUpModelId())

        val renamed = device.copy(name = "My Tablet Host")
        HostStandbyRuntime.updateRegisteredDevice(renamed)
        assertEquals("My Tablet Host", HostStandbyRuntime.state.value.deviceName)
        assertEquals("My Tablet Host", HostStandbyRuntime.attachedSession()?.registeredDevice?.name)

        HostStandbyRuntime.updateFollowUp(null, null, null)
        assertNull(HostStandbyRuntime.currentFollowUp().first)
        assertNull(HostStandbyRuntime.currentFollowUp().second)
        assertNull(HostStandbyRuntime.currentFollowUpModelId())

        HostStandbyRuntime.updatePowerProfile(chargingKeepAlive = false, wifiLockHeld = true, wakeLockHeld = true)
        assertFalse(HostStandbyRuntime.state.value.chargingKeepAlive)
        assertTrue(HostStandbyRuntime.state.value.wifiLockHeld)
        assertTrue(HostStandbyRuntime.state.value.wakeLockHeld)

        HostStandbyRuntime.updatePushWakeReady(true)
        assertTrue(HostStandbyRuntime.state.value.pushWakeReady)

        HostStandbyRuntime.stop(context = null, closeTransport = false, expiredMessage = "Session expired")
        assertTrue(stopped)
        assertFalse(HostStandbyRuntime.isActive())
        assertFalse(HostStandbyRuntime.state.value.active)
        assertFalse(HostStandbyRuntime.state.value.chargingKeepAlive)
        assertFalse(HostStandbyRuntime.state.value.wifiLockHeld)
        assertFalse(HostStandbyRuntime.state.value.wakeLockHeld)
        assertFalse(HostStandbyRuntime.state.value.pushWakeReady)
        assertFalse(dbSession.isActive())
        assertEquals("Session expired", HostStandbyRuntime.state.value.sessionExpiredMessage)
        assertNull(HostStandbyRuntime.attachedSession())

        HostStandbyRuntime.clearNotice()
        assertEquals("", HostStandbyRuntime.state.value.sessionExpiredMessage)

        model.close()
        api.close()
    }

    @Test
    fun standbyOptInPreferencePersistsAndClearsCleanly() {
        val dir = java.nio.file.Files.createTempDirectory("standby-pref").toFile()
        try {
            val file = java.io.File(dir, "norvel_host_standby.optin")
            assertFalse(HostStandbyPreference.isEnabled(file))

            HostStandbyPreference.setEnabled(file, true)
            assertTrue(HostStandbyPreference.isEnabled(file))

            HostStandbyPreference.setEnabled(file, false)
            assertFalse(HostStandbyPreference.isEnabled(file))
            assertFalse(file.exists())

            file.writeText("corrupt")
            assertFalse(HostStandbyPreference.isEnabled(file))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun dockAutoStartPreferencePersistsAndClearsCleanly() {
        val dir = java.nio.file.Files.createTempDirectory("dock-pref").toFile()
        try {
            val file = java.io.File(dir, "norvel_host_dock.optin")
            assertFalse(app.rianstudio.norvel.ui.HostDockPreference.isAutoDockOnCharge(file))

            app.rianstudio.norvel.ui.HostDockPreference.setAutoDockOnCharge(file, true)
            assertTrue(app.rianstudio.norvel.ui.HostDockPreference.isAutoDockOnCharge(file))

            app.rianstudio.norvel.ui.HostDockPreference.setAutoDockOnCharge(file, false)
            assertFalse(app.rianstudio.norvel.ui.HostDockPreference.isAutoDockOnCharge(file))
            assertFalse(file.exists())

            file.writeText("corrupt")
            assertFalse(app.rianstudio.norvel.ui.HostDockPreference.isAutoDockOnCharge(file))
        } finally {
            dir.deleteRecursively()
        }
    }
}
