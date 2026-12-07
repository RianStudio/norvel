package app.rianstudio.norvel.chat

import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.Proxy
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicInteger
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
import app.rianstudio.norvel.storage.DraftTask
import app.rianstudio.norvel.storage.SourceDetail
import app.rianstudio.norvel.storage.TaskDetail
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DeepSeekChatTest {
    @Test
    fun streamsTextOnlyAndRequiresTerminalMarker() = withServer({ exchange ->
        assertEquals("POST", exchange.requestMethod)
        assertEquals("Bearer fixture-key", exchange.requestHeaders.getFirst("Authorization"))
        assertEquals("text/event-stream", exchange.requestHeaders.getFirst("Accept"))
        val payload = JsonParser.parseString(exchange.requestBody.bufferedReader().use { it.readText() }).asJsonObject
        assertEquals("deepseek-flash", payload["model"].asString)
        assertEquals(1_024, payload["max_tokens"].asInt)
        assertEquals("disabled", payload.getAsJsonObject("thinking")["type"].asString)
        assertTrue(payload["stream"].asBoolean)
        assertFalse(payload.has("tools"))
        assertEquals(2, payload.getAsJsonArray("messages").size())
        exchange.sse(
            ": keep-alive\n\n" + event("""{"delta":{"role":"assistant","reasoning_content":"ignored"},"finish_reason":null}""") +
                event("""{"delta":{"content":"Hi"},"finish_reason":null}""") +
                event("""{"delta":{"content":"!"},"finish_reason":"stop"}""") +
                "data: [DONE]\n\n",
        )
    }) { model, _ ->
        val outputs = runBlocking { model.stream("fixture-key", messages).toList() }
        assertEquals(listOf("Hi", "!"), outputs.filterIsInstance<ModelEvent.Text>().map { it.value })
        assertFalse((outputs.last() as ModelEvent.Finish).limited)
    }

    @Test
    fun byteOrderMarkAndLineEndingsPreserveEveryTextFragment() {
        for (ending in listOf("\n", "\r\n", "\r")) {
            val stream = listOf(
                "\uFEFFdata: {\"choices\":[",
                "data: {\"delta\":{\"content\":\"A💡\"},\"finish_reason\":null}]}",
                "",
                ": heartbeat",
                "",
                "data: {\"choices\":[{\"delta\":{\"content\":\"B\uFEFFC\"},\"finish_reason\":\"stop\"}]}",
                "",
                "data: [DONE]",
                "",
                "",
            ).joinToString(ending)
            withServer({ exchange ->
                exchange.responseHeaders.set("Content-Type", "text/event-stream")
                exchange.sendResponseHeaders(200, 0)
                exchange.responseBody.use { out ->
                    for (byte in stream.toByteArray()) {
                        out.write(byte.toInt())
                        out.flush()
                    }
                }
            }) { model, calls ->
                val events = runBlocking { model.stream("fixture-key", messages).toList() }
                assertEquals(listOf("A💡", "B\uFEFFC"), events.filterIsInstance<ModelEvent.Text>().map { it.value })
                assertFalse((events.last() as ModelEvent.Finish).limited)
                assertEquals(1, calls.size)
            }
        }
    }

    @Test
    fun onlyASettledCompletionReportsValidatedProviderCounts() {
        val good = """{"prompt_tokens":16,"completion_tokens":2,"total_tokens":18}"""
        val zero = """{"prompt_tokens":0,"completion_tokens":0,"total_tokens":0}"""
        fun frame(usage: String, finish: String) =
            """data: {"choices":[{"delta":{},"finish_reason":"$finish"}],"usage":$usage}""" + "\n\n"
        fun run(tail: String, expected: ModelUsage?, status: TurnStatus) {
            val body = event("""{"delta":{"content":"fixture"},"finish_reason":null}""") + tail
            withServer({ it.sse(body) }) { model, _ ->
                runBlocking {
                    val session = Conversation(this, model)
                    session.enable("fixture-key")
                    session.send("fixture")
                    val turn = withTimeout(5_000) { session.view.first { !it.generating } }.turns.single()
                    assertEquals(status, turn.status)
                    assertEquals(expected, turn.usage)
                }
            }
        }
        val done = "data: [DONE]\n\n"
        run(frame(good, "stop") + done, ModelUsage(16, 2), TurnStatus.COMPLETED)
        run(frame(zero, "length") + done, ModelUsage(0, 0), TurnStatus.LIMITED)
        fun cached(hit: String, miss: String) = good.dropLast(1) + ""","prompt_cache_hit_tokens":$hit,"prompt_cache_miss_tokens":$miss}"""
        run(frame(cached("5", "11"), "stop") + done, ModelUsage(16, 2, 5), TurnStatus.COMPLETED)
        run(frame(cached("0", "16"), "length") + done, ModelUsage(16, 2, 0), TurnStatus.LIMITED)
        for (report in listOf(cached("5", "10"), cached("-1", "17"), cached("null", "16"),
            cached("2147483647", "17"), cached("5", "null"))) {
            run(frame(report, "stop") + done, ModelUsage(16, 2), TurnStatus.COMPLETED)
        }
        run(frame(cached("5", "11"), "stop"), null, TurnStatus.FAILED)
        run(frame(good, "stop"), null, TurnStatus.FAILED)
        run(frame(good, "content_filter") + done, null, TurnStatus.FAILED)
        run(event("""{"delta":{},"finish_reason":"stop"}""") + done, null, TurnStatus.COMPLETED)
        for (invalid in listOf("null", "[]", """{"prompt_tokens":16}""", good.replace("16", "-16"),
            good.replace("16", "\"16\""), good.replace("16", "16.5"), good.replace("16", "2147483648"),
            good.replace("18", "19"))) {
            run(frame(invalid, "stop") + done, null, TurnStatus.COMPLETED)
        }
    }

    @Test
    fun generatedTaskHttpBodyContainsOnlySelectedTextAndLocalOrdinals() {
        val detail = TaskDetail(DraftTask("private-task-id", "group rooms", 1),
            listOf(SourceDetail("private-note-id", 1, 1, "kitchen lamp")))
        withServer({ exchange ->
            val json = JsonParser.parseString(exchange.requestBody.bufferedReader().use { it.readText() }).asJsonObject
            val messages = json.getAsJsonArray("messages")
            assertEquals(2, messages.size())
            assertEquals(TASK_DRAFT_PROMPT, messages[0].asJsonObject["content"].asString)
            val user = JsonParser.parseString(messages[1].asJsonObject["content"].asString)
            assertEquals(JsonParser.parseString("""{"instruction":"group rooms","notes":[{"index":1,"content":"kitchen lamp"}]}"""), user)
            assertFalse(json.has("tools"))
            exchange.sse("""data: {"choices":[{"delta":{"content":"fixture [1]"},"finish_reason":"stop"}],"usage":{"prompt_tokens":15,"completion_tokens":3,"total_tokens":18,"prompt_cache_hit_tokens":10,"prompt_cache_miss_tokens":5}}""" + "\n\ndata: [DONE]\n\n")
        }) { model, calls ->
            val draft = runBlocking { generateTaskDraft(model, "fixture-key", draftPreview(detail)) {} }
            assertEquals("fixture [1]", draft.content)
            assertEquals(ModelUsage(15, 3, 10), draft.usage)
            assertEquals(1, calls.size)
        }
    }

    @Test
    fun malformedOrInterruptedStreamDoesNotFinishSuccessfully() {
        for (body in listOf(
            event("""{"delta":{"content":"partial"},"finish_reason":null}"""),
            event("""{"delta":{},"finish_reason":null}""") + "data: [DONE]\n\n",
            "data: {not-json}\n\n",
            ":" + "a".repeat(65_536) + "\r\r",
            event("""{"delta":{"content":"partial"},"finish_reason":"stop"}""") + "data: [DONE]\r",
            "data: " + " ".repeat(40_000) + "\rdata: " + " ".repeat(26_000) + "\r\r",
        )) {
            withServer({ it.sse(body) }) { model, _ ->
                val failure = assertThrows(ChatFailure::class.java) {
                    runBlocking { model.stream("fixture-key", messages).toList() }
                }
                assertEquals(ChatIssue.INVALID_RESPONSE, failure.issue)
            }
        }
    }

    @Test
    fun errorsAreMappedWithoutExposingTheProviderBody() {
        for ((status, issue) in listOf(
            401 to ChatIssue.AUTHENTICATION, 402 to ChatIssue.BALANCE,
            429 to ChatIssue.RATE_LIMIT, 503 to ChatIssue.PROVIDER,
        )) {
            withServer({ exchange ->
                val body = "fixture sensitive error".toByteArray()
                exchange.sendResponseHeaders(status, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }) { model, _ ->
                val failure = assertThrows(ChatFailure::class.java) {
                    runBlocking { model.stream("fixture-key", messages).toList() }
                }
                assertEquals(issue, failure.issue)
                assertEquals(issue.name, failure.message)
            }
        }
    }

    @Test
    fun providerDelayIsPresentedOnTheFailedTurnWithoutRepeatingThePost() {
        fun check(status: Int, headers: List<String>, expected: IntRange?) {
            val requests = AtomicInteger()
            withServer({ exchange ->
                requests.incrementAndGet()
                headers.forEach { exchange.responseHeaders.add("Retry-After", it) }
                exchange.sendResponseHeaders(status, -1)
            }) { model, calls ->
                runBlocking {
                    val session = Conversation(this, model)
                    assertTrue(session.enable("fixture-key"))
                    assertTrue(session.send("fixture prompt"))
                    val turn = withTimeout(5_000) { session.view.first { !it.generating } }.turns.single()
                    assertEquals(TurnStatus.FAILED, turn.status)
                    val issue = when (status) {
                        401 -> ChatIssue.AUTHENTICATION
                        503 -> ChatIssue.PROVIDER
                        else -> ChatIssue.RATE_LIMIT
                    }
                    assertEquals(issue, turn.issue)
                    if (expected == null) assertEquals(null, turn.retryAfterSeconds)
                    else assertTrue(checkNotNull(turn.retryAfterSeconds) in expected)
                    assertEquals("", turn.reply)
                    assertEquals(1, requests.get())
                    assertEquals(1, calls.size)
                }
            }
        }
        check(429, listOf("12"), 12..12)
        check(429, listOf("0.25"), 1..1)
        val date = ZonedDateTime.now(ZoneOffset.UTC).plusMinutes(5)
        check(503, listOf(DateTimeFormatter.RFC_1123_DATE_TIME.format(date)), 1..300)
        check(401, listOf("12"), null)
        for (invalid in listOf(emptyList(), listOf("0"), listOf("-4"), listOf("fixture raw message"),
            listOf("Sun, 06 Nov 1994 08:49:37 GMT"), listOf("3000000000"), listOf("1", "2"))) {
            check(429, invalid, null)
        }
    }

    @Test
    fun truncatedAndFilteredRepliesAreDistinguished() {
        withServer({ it.sse(event("""{"delta":{"content":"part"},"finish_reason":"length"}""") + "data: [DONE]\n\n") }) { model, _ ->
            val result = runBlocking { model.stream("fixture-key", messages).toList() }
            assertTrue((result.last() as ModelEvent.Finish).limited)
        }
        withServer({ it.sse(event("""{"delta":{},"finish_reason":"content_filter"}""") + "data: [DONE]\n\n") }) { model, _ ->
            val failure = assertThrows(ChatFailure::class.java) {
                runBlocking { model.stream("fixture-key", messages).toList() }
            }
            assertEquals(ChatIssue.FILTERED, failure.issue)
        }
    }

    @Test
    fun aFilterDecisionWithdrawsPartialTextWhileTheConnectionIsStillOpen() {
        verifyTerminalFailure("content_filter", ChatIssue.FILTERED, "")
    }

    @Test
    fun anInterruptedProviderReportsItsReasonBeforeDisconnecting() {
        verifyTerminalFailure("aborted", ChatIssue.PROVIDER_INTERRUPTED, "fixture [1]")
        verifyTerminalFailure("insufficient_system_resource", ChatIssue.INSUFFICIENT_RESOURCES, "fixture [1]")
    }

    private fun verifyTerminalFailure(reason: String, expected: ChatIssue, displayedReply: String) {
        val stream = event("""{"delta":{"content":"fixture [1]"},"finish_reason":null}""") +
            event("""{"delta":{"content":"withheld"},"finish_reason":"$reason"}""")
        val release = CountDownLatch(1)
        withServer({ exchange ->
            exchange.responseHeaders.set("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { out ->
                out.write(stream.toByteArray())
                out.flush()
                release.await(5, TimeUnit.SECONDS)
            }
        }) { model, calls ->
            try {
                runBlocking {
                    val session = Conversation(this, model)
                    assertTrue(session.enable("fixture-key"))
                    assertTrue(session.send("fixture"))
                    val turn = withTimeout(3_000) { session.view.first { !it.generating } }.turns.single()
                    assertEquals(TurnStatus.FAILED, turn.status)
                    assertEquals(expected, turn.issue)
                    assertEquals(displayedReply, turn.reply)
                    assertEquals(null, turn.usage)
                }
                assertEquals(1, calls.size)
            } finally {
                release.countDown()
            }
        }
        withServer({ it.sse(stream) }) { model, calls ->
            val detail = TaskDetail(DraftTask("task", "group", 1), listOf(SourceDetail("note", 1, 1, "lamp")))
            val failure = assertThrows(ChatFailure::class.java) {
                runBlocking { generateTaskDraft(model, "fixture-key", draftPreview(detail)) {} }
            }
            assertEquals(expected, failure.issue)
            assertEquals(1, calls.size)
        }
    }

    @Test
    fun cancellingCollectorCancelsTheHttpCallDuringAnOpenResponse() {
        val releaseServer = CountDownLatch(1)
        withServer({ exchange ->
            exchange.responseHeaders.set("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { stream ->
                stream.write(event("""{"delta":{"content":"first"},"finish_reason":null}""").toByteArray())
                stream.flush()
                releaseServer.await(5, TimeUnit.SECONDS)
            }
        }) { model, calls ->
            try {
                runBlocking {
                    val events = Channel<ModelEvent>()
                    val collecting = launch {
                        model.stream("fixture-key", messages).collect { events.send(it) }
                    }
                    assertEquals("first", (withTimeout(3_000) { events.receive() } as ModelEvent.Text).value)
                    withTimeout(2_000) { collecting.cancelAndJoin() }
                }
                assertTrue(calls.last().isCanceled())
            } finally {
                releaseServer.countDown()
            }
        }
    }

    private fun event(choice: String) = "data: {\"choices\":[$choice]}\n\n"

    private fun HttpExchange.sse(body: String) {
        responseHeaders.set("Content-Type", "text/event-stream; charset=utf-8")
        val bytes = body.toByteArray()
        sendResponseHeaders(200, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }

    private fun withServer(serve: (HttpExchange) -> Unit, check: (DeepSeekChat, List<Call>) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newCachedThreadPool()
        server.executor = executor
        server.createContext("/chat/completions") { exchange -> exchange.use(serve) }
        server.start()
        val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).callTimeout(5, TimeUnit.SECONDS).build()
        val calls = mutableListOf<Call>()
        val factory = Call.Factory { request: Request ->
            assertEquals("https://api.deepseek.com/chat/completions", request.url.toString())
            assertEquals(true, request.body?.isOneShot())
            http.newCall(request.newBuilder().url("http://127.0.0.1:${server.address.port}/chat/completions").build())
                .also(calls::add)
        }
        try {
            check(DeepSeekChat(factory), calls)
        } finally {
            server.stop(0)
            executor.shutdownNow()
            http.connectionPool.evictAll()
            http.dispatcher.executorService.shutdownNow()
        }
    }

    private val messages = listOf(ModelMessage("system", "Norvel fixture"), ModelMessage("user", "Hello"))
}
