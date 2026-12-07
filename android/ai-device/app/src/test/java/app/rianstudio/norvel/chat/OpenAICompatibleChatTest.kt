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
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAICompatibleChatTest {
    private val sampleMessages = listOf(
        ModelMessage("system", "Persona"),
        ModelMessage("user", "Inspect this image", listOf(ModelImage("image/png", Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3))))),
    )

    @Test
    fun openaiOptionsTrailingUsageChunkAndMultimodalContentAreHandled() = withServer({ exchange ->
        assertEquals("Bearer fixture-key", exchange.requestHeaders.getFirst("Authorization"))
        val payload = JsonParser.parseString(exchange.requestBody.bufferedReader().use { it.readText() }).asJsonObject
        assertEquals("gpt-4o", payload["model"].asString)
        assertEquals(4_096, payload["max_completion_tokens"].asInt)
        assertFalse(payload.has("max_tokens"))
        assertFalse(payload.has("thinking"))
        assertTrue(payload.getAsJsonObject("stream_options")["include_usage"].asBoolean)

        val msgs = payload.getAsJsonArray("messages")
        val contentArr = msgs[1].asJsonObject.getAsJsonArray("content")
        assertEquals("text", contentArr[0].asJsonObject["type"].asString)
        assertEquals("Inspect this image", contentArr[0].asJsonObject["text"].asString)
        assertEquals("image_url", contentArr[1].asJsonObject["type"].asString)
        assertTrue(
            contentArr[1].asJsonObject.getAsJsonObject("image_url")["url"].asString.startsWith("data:image/png;base64,"),
        )

        val sse = "data: {\"choices\":[{\"delta\":{\"content\":\"Image reply.\"},\"finish_reason\":null}]}\n\n" +
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n" +
            "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":20,\"completion_tokens\":5,\"total_tokens\":25,\"prompt_tokens_details\":{\"cached_tokens\":8}}}\n\n" +
            "data: [DONE]\n\n"
        exchange.responseHeaders.set("Content-Type", "text/event-stream; charset=utf-8")
        val bytes = sse.toByteArray()
        exchange.sendResponseHeaders(200, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }) { url ->
        val model = OpenAICompatibleChat(
            endpoint = url,
            modelId = "gpt-4o",
            maxTokens = 4_096,
            useMaxCompletionTokens = true,
            disableThinking = false,
            includeStreamUsage = true,
            calls = localClient(),
        )
        val events = runBlocking { model.stream("fixture-key", sampleMessages).toList() }
        assertEquals(listOf("Image reply."), events.filterIsInstance<ModelEvent.Text>().map { it.value })
        val finish = events.last() as ModelEvent.Finish
        assertFalse(finish.limited)
        assertEquals(ModelUsage(20, 5, 8), finish.usage)
    }

    @Test
    fun rejectsInvalidModelIdsAndMapsBad400KeyToAuthentication() {
        assertThrows(IllegalArgumentException::class.java) {
            OpenAICompatibleChat("https://api.openai.com/v1/chat/completions", "../bad")
        }
        withServer({ exchange ->
            val body = """{"error":{"code":"invalid_api_key","type":"invalid_request_error"}}""".toByteArray()
            exchange.sendResponseHeaders(400, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }) { url ->
            val model = OpenAICompatibleChat(url, "qwen-plus", calls = localClient())
            val failure = assertThrows(ChatFailure::class.java) {
                runBlocking { model.stream("fixture-key", listOf(ModelMessage("user", "hi"))).toList() }
            }
            assertEquals(ChatIssue.AUTHENTICATION, failure.issue)
        }
    }

    private fun localClient(): OkHttpClient = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()

    private fun withServer(serve: (HttpExchange) -> Unit, block: (String) -> Unit) {
        val pool = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = pool
        server.createContext("/v1/chat/completions") { exchange -> serve(exchange) }
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}/v1/chat/completions")
        } finally {
            server.stop(0)
            pool.shutdownNow()
        }
    }
}
