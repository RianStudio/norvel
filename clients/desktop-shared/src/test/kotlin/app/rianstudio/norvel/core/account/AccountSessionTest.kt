package app.rianstudio.norvel.core.account

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertThrows
import org.junit.Test

class AccountSessionTest {
    @Test fun closingForegroundSessionCancelsActiveAndFutureRequests() {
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
                    waitingForTls.get(3, TimeUnit.SECONDS)
                }
                val followUp = worker.submit {
                    assertThrows(IOException::class.java) { api.renewPresence() }
                }
                followUp.get(3, TimeUnit.SECONDS)
                listener.soTimeout = 200
                assertThrows(SocketTimeoutException::class.java) { listener.accept().use {} }
            } finally {
                api.close()
                worker.shutdownNow()
            }
        }
    }
}
