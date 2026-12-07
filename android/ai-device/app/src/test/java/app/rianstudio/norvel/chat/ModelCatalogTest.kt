package app.rianstudio.norvel.chat

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.Executors
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {
    @Test
    fun openAiCompatibleProvidersVerifyHeadersAndFilterNonChatModels() {
        for (provider in listOf(
            ModelProvider.DEEPSEEK,
            ModelProvider.OPENAI,
            ModelProvider.XAI,
            ModelProvider.QWEN,
            ModelProvider.MOONSHOT,
            ModelProvider.ZHIPU,
        )) {
            withServer { exchange ->
                assertEquals("GET", exchange.requestMethod)
                assertEquals("Bearer key-${provider.name}", exchange.requestHeaders.getFirst("Authorization"))
                val json = """
                    {
                      "data": [
                        {"id": "text-embedding-3-small"},
                        {"id": "whisper-1"},
                        {"id": "${provider.defaultModelId}"},
                        {"id": "custom-chat-v2"},
                        {"id": "../bad-id"}
                      ]
                    }
                """.trimIndent()
                exchange.replyJson(200, json)
            }.use { server ->
                val result = runBlocking {
                    verifyProviderKeyAndFetchModels(provider, "key-${provider.name}", server.factory)
                }
                val ids = result.map { it.id }
                assertTrue(provider.defaultModelId in ids)
                assertTrue("custom-chat-v2" in ids)
                assertFalse("text-embedding-3-small" in ids)
                assertFalse("whisper-1" in ids)
                assertFalse("../bad-id" in ids)
                assertEquals(provider.defaultModelId, ids.first())
            }
        }
    }

    @Test
    fun googleAiStudioUsesHeaderAuthAndFiltersGenerateContentModels() {
        withServer { exchange ->
            assertEquals("GET", exchange.requestMethod)
            assertEquals("gemini-key", exchange.requestHeaders.getFirst("x-goog-api-key"))
            assertFalse(exchange.requestURI.toString().contains("gemini-key"))
            exchange.replyJson(
                200,
                """
                {
                  "models": [
                    {"name": "models/embedding-001", "supportedGenerationMethods": ["embedContent"]},
                    {"name": "models/gemini-2.5-pro", "displayName": "Gemini 2.5 Pro", "supportedGenerationMethods": ["generateContent"]},
                    {"name": "models/$GEMINI_MODEL", "displayName": "Gemini Flash", "supportedGenerationMethods": ["generateContent"]}
                  ]
                }
                """.trimIndent(),
            )
        }.use { server ->
            val models = runBlocking {
                verifyProviderKeyAndFetchModels(ModelProvider.GOOGLE_AI_STUDIO, "gemini-key", server.factory)
            }
            assertEquals(listOf(GEMINI_MODEL, "gemini-2.5-pro"), models.map { it.id })
            assertTrue(models.all { it.supportsImages })
        }
    }

    @Test
    fun anthropicVerifiesWithVersionHeaderAndVisionCapabilities() {
        withServer { exchange ->
            assertEquals("GET", exchange.requestMethod)
            assertEquals("anth-key", exchange.requestHeaders.getFirst("x-api-key"))
            assertEquals(ANTHROPIC_API_VERSION, exchange.requestHeaders.getFirst("anthropic-version"))
            exchange.replyJson(
                200,
                """
                {
                  "data": [
                    {"id": "claude-sonnet-4-5", "display_name": "Claude Sonnet 4.5", "capabilities": {"vision": true}},
                    {"id": "claude-legacy-text", "display_name": "Legacy", "capabilities": {"vision": false}}
                  ]
                }
                """.trimIndent(),
            )
        }.use { server ->
            val models = runBlocking {
                verifyProviderKeyAndFetchModels(ModelProvider.ANTHROPIC, "anth-key", server.factory)
            }
            assertEquals(listOf("claude-sonnet-4-5", "claude-legacy-text"), models.map { it.id })
            assertTrue(models[0].supportsImages)
            assertFalse(models[1].supportsImages)
        }
    }

    @Test
    fun openRouterVerifiesAuthKeyBeforeFetchingModels() {
        var authCalls = 0
        var modelCalls = 0
        withServer { exchange ->
            when (exchange.requestURI.path) {
                "/api/v1/auth/key" -> {
                    authCalls++
                    val auth = exchange.requestHeaders.getFirst("Authorization")
                    if (auth == "Bearer bad-or-key") {
                        exchange.replyJson(401, """{"error":{"message":"User not found"}}""")
                    } else {
                        exchange.replyJson(200, """{"data":{"label":"ok"}}""")
                    }
                }
                "/api/v1/models" -> {
                    modelCalls++
                    exchange.replyJson(
                        200,
                        """
                        {
                          "data": [
                            {"id": "vendor-z/some-model", "architecture": {"input_modalities": ["text"]}},
                            {"id": "openai/gpt-4o-mini", "architecture": {"input_modalities": ["text", "image"]}}
                          ]
                        }
                        """.trimIndent(),
                    )
                }
                else -> exchange.sendResponseHeaders(404, -1)
            }
        }.use { server ->
            val failure = assertThrows(ChatFailure::class.java) {
                runBlocking {
                    verifyProviderKeyAndFetchModels(ModelProvider.OPENROUTER, "bad-or-key", server.factory)
                }
            }
            assertEquals(ChatIssue.AUTHENTICATION, failure.issue)
            assertEquals(1, authCalls)
            assertEquals(0, modelCalls)

            val models = runBlocking {
                verifyProviderKeyAndFetchModels(ModelProvider.OPENROUTER, "good-or-key", server.factory)
            }
            assertEquals(2, authCalls)
            assertEquals(1, modelCalls)
            assertEquals(listOf("openai/gpt-4o-mini", "vendor-z/some-model"), models.map { it.id })
            assertTrue(models[0].supportsImages)
            assertFalse(models[1].supportsImages)
        }
    }

    @Test
    fun rejectsEmptyInvalidOrUnauthorizedCatalogResponses() {
        withServer { it.replyJson(200, """{"data":[]}""") }.use { server ->
            val failure = assertThrows(ChatFailure::class.java) {
                runBlocking {
                    verifyProviderKeyAndFetchModels(ModelProvider.DEEPSEEK, "ds-key", server.factory)
                }
            }
            assertEquals(ChatIssue.INVALID_RESPONSE, failure.issue)
        }

        withServer { it.replyJson(401, """{}""") }.use { server ->
            val failure = assertThrows(ChatFailure::class.java) {
                runBlocking {
                    verifyProviderKeyAndFetchModels(ModelProvider.OPENAI, "bad-key", server.factory)
                }
            }
            assertEquals(ChatIssue.AUTHENTICATION, failure.issue)
        }
    }

    private fun HttpExchange.replyJson(status: Int, json: String) {
        val bytes = json.toByteArray()
        responseHeaders.set("Content-Type", "application/json")
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }

    private class LocalCatalogServer(
        private val server: HttpServer,
        private val pool: java.util.concurrent.ExecutorService,
        val factory: Call.Factory,
    ) : AutoCloseable {
        override fun close() {
            server.stop(0)
            pool.shutdownNow()
        }
    }

    private fun withServer(handler: (HttpExchange) -> Unit): LocalCatalogServer {
        val pool = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = pool
        server.createContext("/") { exchange -> handler(exchange) }
        server.start()
        val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
        val factory = Call.Factory { req ->
            val pathAndQuery = buildString {
                append(req.url.encodedPath)
                req.url.encodedQuery?.let { append('?').append(it) }
            }
            val redirected = req.newBuilder().url("http://127.0.0.1:${server.address.port}$pathAndQuery").build()
            client.newCall(redirected)
        }
        return LocalCatalogServer(server, pool, factory)
    }
}
