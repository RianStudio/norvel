package app.rianstudio.norvel.core.account

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountApiCloseTest {
    @Test
    fun closeClearsSessionWithoutBlockingCallingThreadAndCancelsInFlightWork() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { listener ->
            listener.soTimeout = 3_000
            val api = AccountApi("https://127.0.0.1:" + listener.localPort)
            val worker = Executors.newSingleThreadExecutor()
            try {
                val waitingForTls = worker.submit {
                    assertThrows(IOException::class.java) { api.devices() }
                }
                listener.accept().use {
                    api.close()
                    // Second close must stay safely idempotent.
                    api.close()
                    waitingForTls.get(3, TimeUnit.SECONDS)
                }
                val failure = worker.submit<IOException> {
                    assertThrows(IOException::class.java) { api.renewPresence() }
                }.get(3, TimeUnit.SECONDS)
                assertTrue(failure.message?.contains("closed") == true)
            } finally {
                api.close()
                worker.shutdownNow()
            }
        }
    }
}
