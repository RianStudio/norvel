package app.rianstudio.norvel.chat

import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AnthropicChatTest {
    private val sampleMessages = listOf(
        ModelMessage("system", "Persona"),
        ModelMessage("user", "Ref 1"),
        ModelMessage("user", "Look at image", listOf(ModelImage("image/jpeg", Base64.getEncoder().encodeToString(byteArrayOf(4, 5, 6))))),
        ModelMessage("assistant", "Got it"),
        ModelMessage("user", "Continue"),
    )

    @Test
    fun streamsTextWithSystemMergedTurnsImageBlockThinkingSkipAndUsage() = withServer({ exchange ->
        assertEquals("POST", exchange.requestMethod)
        assertEquals("fixture-key", exchange.requestHeaders.getFirst("x-api-key"))
        assertEquals(ANTHROPIC_API_VERSION, exchange.requestHeaders.getFirst("anthropic-version"))
        assertEquals("text/event-stream", exchange.requestHeaders.getFirst("Accept"))

        val payload = JsonParser.parseString(exchange.requestBody.bufferedReader().use { it.readText() }).asJsonObject
        assertEquals("claude-sonnet-4-5", payload["model"].asString)
        assertEquals("Persona", payload["system"].asString)
        assertEquals(4_096, payload["max_tokens"].asInt)
        assertTrue(payload["stream"].asBoolean)
        assertFalse(payload.has("tools"))

        val msgs = payload.getAsJsonArray("messages")
        assertEquals(3, msgs.size())
        assertEquals("user", msgs[0].asJsonObject["role"].asString)
        val firstUserBlocks = msgs[0].asJsonObject.getAsJsonArray("content")
        assertEquals(3, firstUserBlocks.size())
        assertEquals("image", firstUserBlocks[2].asJsonObject["type"].asString)
        assertEquals("base64", firstUserBlocks[2].asJsonObject.getAsJsonObject("source")["type"].asString)

        val stream = event("""{"type":"message_start","message":{"usage":{"input_tokens":10,"cache_read_input_tokens":4,"cache_creation_input_tokens":1}}}""") +
            event("""{"type":"ping"}""") +
            event("""{"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":"hidden"}}""") +
            event("""{"type":"content_block_delta","delta":{"type":"text_delta","text":"Hi"}}""") +
            event("""{"type":"content_block_delta","delta":{"type":"text_delta","text":"!"}}""") +
            event("""{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":6}}""") +
            event("""{"type":"message_stop"}""")
        exchange.sse(stream)
    }) { model, _ ->
        val events = runBlocking { model.stream("fixture-key", sampleMessages).toList() }
        assertEquals(listOf("Hi", "!"), events.filterIsInstance<ModelEvent.Text>().map { it.value })
        val finish = events.last() as ModelEvent.Finish
        assertFalse(finish.limited)
        assertEquals(ModelUsage(15, 6, 4), finish.usage)
    }

    @Test
    fun refusalWithdrawsPartialTextAndHttpStatusMapsAccurately() {
        val release = CountDownLatch(1)
        val stream = event("""{"type":"content_block_delta","delta":{"type":"text_delta","text":"partial"}}""") +
            event("""{"type":"message_delta","delta":{"stop_reason":"refusal"}}""") +
            event("""{"type":"message_stop"}""")
        withServer({ exchange ->
            exchange.responseHeaders.set("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { out ->
                out.write(stream.toByteArray())
                out.flush()
                release.await(5, TimeUnit.SECONDS)
            }
        }) { model, _ ->
            try {
                runBlocking {
                    val session = Conversation(this, model)
                    assertTrue(session.enable("fixture-key", ModelProvider.ANTHROPIC, "claude-sonnet-4-5"))
                    assertTrue(session.send("fixture"))
                    val turn = withTimeout(3_000) { session.view.first { !it.generating } }.turns.single()
                    assertEquals(TurnStatus.FAILED, turn.status)
                    assertEquals(ChatIssue.FILTERED, turn.issue)
                    assertEquals("", turn.reply)
                }
            } finally {
                release.countDown()
            }
        }

        val cases = listOf(
            401 to ChatIssue.AUTHENTICATION,
            400 to ChatIssue.BALANCE,
            529 to ChatIssue.INSUFFICIENT_RESOURCES,
        )
        for ((code, expected) in cases) {
            withServer({ exchange ->
                val body = if (code == 400) """{"error":{"message":"Your credit balance is too low"}}""" else "{}"
                val bytes = body.toByteArray()
                exchange.sendResponseHeaders(code, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }) { model, _ ->
                val failure = assertThrows(ChatFailure::class.java) {
                    runBlocking { model.stream("fixture-key", listOf(ModelMessage("user", "hi"))).toList() }
                }
                assertEquals(expected, failure.issue)
            }
        }

        withServer({ exchange ->
            exchange.responseHeaders.set("Retry-After", "9")
            exchange.sendResponseHeaders(429, -1)
        }) { model, _ ->
            val failure = assertThrows(ChatFailure::class.java) {
                runBlocking { model.stream("fixture-key", listOf(ModelMessage("user", "hi"))).toList() }
            }
            assertEquals(ChatIssue.RATE_LIMIT, failure.issue)
            assertEquals(9, failure.retryAfterSeconds)
        }
    }

    @Test
    fun cancellingCollectorCancelsOpenHttpCall() {
        val release = CountDownLatch(1)
        withServer({ exchange ->
            exchange.responseHeaders.set("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { out ->
                out.write(event("""{"type":"content_block_delta","delta":{"type":"text_delta","text":"first"}}""").toByteArray())
                out.flush()
                release.await(5, TimeUnit.SECONDS)
            }
        }) { model, calls ->
            try {
                runBlocking {
                    val events = Channel<ModelEvent>()
                    val job = launch { model.stream("fixture-key", listOf(ModelMessage("user", "hi"))).collect { events.send(it) } }
                    assertEquals("first", (withTimeout(3_000) { events.receive() } as ModelEvent.Text).value)
                    withTimeout(2_000) { job.cancelAndJoin() }
                }
                assertTrue(calls.last().isCanceled())
            } finally {
                release.countDown()
            }
        }
    }

    private fun event(json: String) = "data: $json\n\n"

    private fun HttpExchange.sse(body: String) {
        val bytes = body.toByteArray()
        responseHeaders.set("Content-Type", "text/event-stream; charset=utf-8")
        sendResponseHeaders(200, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }

    private fun withServer(serve: (HttpExchange) -> Unit, test: (AnthropicChat, List<Call>) -> Unit) {
        val pool = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = pool
        server.createContext("/v1/messages") { serve(it) }
        server.start()
        val calls = mutableListOf<Call>()
        val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
        val factory = Call.Factory { req ->
            val redirected = req.newBuilder().url("http://127.0.0.1:${server.address.port}/v1/messages").build()
            client.newCall(redirected).also { calls += it }
        }
        try {
            test(AnthropicChat(factory, "claude-sonnet-4-5"), calls)
        } finally {
            server.stop(0)
            pool.shutdownNow()
        }
    }
}
