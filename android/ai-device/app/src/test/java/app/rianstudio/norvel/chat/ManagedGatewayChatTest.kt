package app.rianstudio.norvel.chat

import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.Base64
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import app.rianstudio.norvel.core.account.parseManagedAiCatalog
import app.rianstudio.norvel.core.account.parseServiceConfig

class ManagedGatewayChatTest {
    private val sampleMessages = listOf(
        ModelMessage("system", "Persona"),
        ModelMessage("user", "Look at this image", listOf(ModelImage("image/png", Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3))))),
    )

    @Test
    fun streamsSseChunksUsageAndMultimodalContentThroughGateway() = withServer({ exchange ->
        val payload = JsonParser.parseString(exchange.requestBody.bufferedReader().use { it.readText() }).asJsonObject
        assertEquals("gemini/gemini-2.5-flash", payload["model"].asString)
        assertTrue(payload["stream"].asBoolean)
        assertEquals(4_096, payload["max_tokens"].asInt)

        val msgs = payload.getAsJsonArray("messages")
        val contentArr = msgs[1].asJsonObject.getAsJsonArray("content")
        assertEquals("text", contentArr[0].asJsonObject["type"].asString)
        assertEquals("Look at this image", contentArr[0].asJsonObject["text"].asString)
        assertEquals("image_url", contentArr[1].asJsonObject["type"].asString)

        val sse = "data: {\"choices\":[{\"delta\":{\"content\":\"Managed model received.\"},\"finish_reason\":null}]}\n\n" +
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":14,\"completion_tokens\":6,\"total_tokens\":20,\"prompt_tokens_details\":{\"cached_tokens\":2}}}\n\n" +
            "data: [DONE]\n\n"
        exchange.responseHeaders.set("Content-Type", "text/event-stream; charset=utf-8")
        val bytes = sse.toByteArray()
        exchange.sendResponseHeaders(200, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }) { url ->
        val model = ManagedGatewayChat(
            endpointUrl = url.toHttpUrl(),
            modelId = "gemini/gemini-2.5-flash",
            calls = localClient(),
        )
        val events = runBlocking { model.stream("managed-gateway", sampleMessages).toList() }
        assertEquals(listOf("Managed model received."), events.filterIsInstance<ModelEvent.Text>().map { it.value })
        val finish = events.last() as ModelEvent.Finish
        assertFalse(finish.limited)
        assertEquals(ModelUsage(14, 6, 2), finish.usage)
    }

    @Test
    fun mapsQuotaExceededRateLimitWithRetryAfterAndAuthErrors() {
        withServer({ exchange ->
            val body = """{"error":"QUOTA_EXCEEDED"}""".toByteArray()
            exchange.sendResponseHeaders(402, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }) { url ->
            val model = ManagedGatewayChat(url.toHttpUrl(), "deepseek/deepseek-chat", localClient())
            val failure = assertThrows(ChatFailure::class.java) {
                runBlocking { model.stream("managed-gateway", listOf(ModelMessage("user", "hi"))).toList() }
            }
            assertEquals(ChatIssue.BALANCE, failure.issue)
        }

        withServer({ exchange ->
            exchange.responseHeaders.set("Retry-After", "12")
            val body = """{"error":"RATE_LIMITED"}""".toByteArray()
            exchange.sendResponseHeaders(429, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }) { url ->
            val model = ManagedGatewayChat(url.toHttpUrl(), "deepseek/deepseek-chat", localClient())
            val failure = assertThrows(ChatFailure::class.java) {
                runBlocking { model.stream("managed-gateway", listOf(ModelMessage("user", "hi"))).toList() }
            }
            assertEquals(ChatIssue.RATE_LIMIT, failure.issue)
            assertEquals(12, failure.retryAfterSeconds)
        }

        withServer({ exchange ->
            val body = """{"error":"LOGIN_REQUIRED"}""".toByteArray()
            exchange.sendResponseHeaders(401, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }) { url ->
            val model = ManagedGatewayChat(url.toHttpUrl(), "deepseek/deepseek-chat", localClient())
            val failure = assertThrows(ChatFailure::class.java) {
                runBlocking { model.stream("managed-gateway", listOf(ModelMessage("user", "hi"))).toList() }
            }
            assertEquals(ChatIssue.AUTHENTICATION, failure.issue)
        }
    }

    @Test
    fun parsesManagedAiCatalogAndSessionFlags() {
        val catalogJson = JsonParser.parseString(
            """
            {
              "enabled": true,
              "default_model": "gemini/gemini-2.5-flash",
              "models": [
                {
                  "id": "gemini/gemini-2.5-flash",
                  "provider": "gemini",
                  "model": "gemini-2.5-flash",
                  "label": "Google AI Studio (gemini-2.5-flash)",
                  "supports_images": true
                }
              ],
              "quota": {
                "tier": "free",
                "daily_request_limit": 30,
                "daily_requests_used": 4,
                "monthly_token_limit": 150000,
                "monthly_tokens_used": 2400
              }
            }
            """.trimIndent(),
        ).asJsonObject
        val catalog = parseManagedAiCatalog(catalogJson)
        assertTrue(catalog.enabled)
        assertEquals("gemini/gemini-2.5-flash", catalog.defaultModelId)
        assertEquals(1, catalog.models.size)
        assertTrue(catalog.models.single().supportsImages)
        assertEquals(4L, catalog.quota?.dailyRequestsUsed)
        assertEquals(2400L, catalog.quota?.monthlyTokensUsed)

        val sessionJson = JsonParser.parseString(
            """{"signup_enabled":true,"invite_required":false,"ai_gateway_enabled":true}""",
        ).asJsonObject
        val svc = parseServiceConfig(sessionJson)
        assertTrue(svc.signupEnabled)
        assertFalse(svc.inviteRequired)
        assertTrue(svc.aiGatewayEnabled)
    }

    private fun localClient(): OkHttpClient = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()

    private fun withServer(serve: (HttpExchange) -> Unit, block: (String) -> Unit) {
        val pool = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = pool
        server.createContext("/v1/ai/chat/completions") { exchange -> serve(exchange) }
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}/v1/ai/chat/completions")
        } finally {
            server.stop(0)
            pool.shutdownNow()
        }
    }
}
