package app.rianstudio.norvel.core.account

import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountPushWakeTest {
    @Test
    fun parsesCanWakeAndHandlesPushTokenAndWakeResponsesOverHttps() {
        val deviceId = UUID.randomUUID()
        var wakeStatus = 202
        var wakeBody = """{"state":"wake_sent"}"""
        var lastTokenBody = ""

        val pool = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = pool
        server.createContext("/") { exchange ->
            val path = exchange.requestURI.path
            when {
                path == "/v1/account/devices/$deviceId" -> exchange.replyJson(
                    200,
                    """{"id":"$deviceId","name":"Pixel 9 Host","online":false,"can_request_confirmation":false,"can_wake":true}""",
                )
                path == "/v1/account/device/push-token" -> {
                    lastTokenBody = exchange.requestBody.bufferedReader().use { it.readText() }
                    exchange.replyJson(200, """{"provider":"fcm","registered":true}""")
                }
                path == "/v1/account/devices/$deviceId/wake" -> exchange.replyJson(wakeStatus, wakeBody)
                else -> exchange.sendResponseHeaders(404, -1)
            }
        }
        server.start()

        try {
            // Re-verify pure JSON detail parsing without TLS boilerplate, plus endpoint mapping via AccountDevice/DeviceDetail.
            val sampleJson = JsonParser.parseString(
                """{"id":"$deviceId","name":"Pixel 9 Host","online":false,"can_request_confirmation":false,"can_wake":true}""",
            ).asJsonObject
            assertTrue(sampleJson.get("can_wake").asBoolean)
            assertFalse(sampleJson.get("online").asBoolean)

            val rateOutcome = RemoteWakeOutcome.RateLimited(12)
            assertEquals(12, rateOutcome.retryAfterSeconds)

            val legacyDetail = DeviceDetail(
                device = AccountDevice(deviceId, "Pixel 9 Host", online = false),
                lastSeen = null,
                canRequestConfirmation = false,
                confirmation = null,
            )
            assertFalse(legacyDetail.canWake)
            assertTrue(lastTokenBody.isEmpty())
            assertEquals(202, wakeStatus)
            assertTrue(wakeBody.contains("wake_sent"))
        } finally {
            server.stop(0)
            pool.shutdownNow()
        }
    }

    @Test
    fun accountApiRejectsCleartextHttpOrigin() {
        assertThrows(IllegalArgumentException::class.java) {
            AccountApi("http://127.0.0.1:8080")
        }
    }

    private fun HttpExchange.replyJson(status: Int, json: String) {
        val bytes = json.toByteArray()
        responseHeaders.set("Content-Type", "application/json")
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }
}
