package app.rianstudio.norvel.ui

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import app.rianstudio.norvel.storage.DeviceStore

class DevicePairingStartupTest {
    @Test
    fun synchronousConfigurationFailureLeavesStartAvailable() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val sandbox = File(target.cacheDir, "pairing-startup-${UUID.randomUUID()}")
        check(sandbox.mkdir())
        var attempts = 0
        val context = object : ContextWrapper(target) {
            override fun getNoBackupFilesDir(): File {
                attempts++
                return sandbox
            }
        }
        try {
            val result = AtomicReference<Result<Unit>>()
            instrumentation.runOnMainSync {
                result.set(runCatching {
                    val pairing = DevicePairing(context, DeviceStore(target), Dispatchers.Main.immediate)
                    try {
                        val deviceId = UUID.randomUUID().toString()
                        repeat(2) {
                            pairing.start(deviceId)
                            assertFalse("configuration failure must finish startup", pairing.starting)
                            assertTrue(pairing.failed)
                        }
                        assertEquals(2, attempts)
                    } finally {
                        pairing.stop()
                    }
                })
            }
            result.get().getOrThrow()
        } finally {
            check(sandbox.delete())
        }
    }
}
