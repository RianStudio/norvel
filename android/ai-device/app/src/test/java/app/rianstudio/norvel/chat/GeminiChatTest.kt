package app.rianstudio.norvel.chat

import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.Proxy
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import app.rianstudio.norvel.storage.DraftTask
import app.rianstudio.norvel.storage.SourceDetail
import app.rianstudio.norvel.storage.TaskDetail

class GeminiChatTest {
    @Test
    fun streamsTextWithSystemInstructionMergedUsersThoughtFilteringAndUsage() = withServer({ exchange ->
        assertEquals("POST", exchange.requestMethod)
        assertEquals("fixture-key", exchange.requestHeaders.getFirst("x-goog-api-key"))
        assertEquals("text/event-stream", exchange.requestHeaders.getFirst("Accept"))
        val payload = JsonParser.parseString(exchange.requestBody.bufferedReader().use { it.readText() }).asJsonObject
        assertFalse(payload.has("tools"))
        assertEquals(
            "Persona",
            payload.getAsJsonObject("systemInstruction").getAsJsonArray("parts")[0].asJsonObject["text"].asString,
        )
        val contents = payload.getAsJsonArray("contents")
        assertEquals(3, contents.size())
        assertEquals("user", contents[0].asJsonObject["role"].asString)
        assertEquals(listOf("Ref 1", "Hello"), contents[0].asJsonObject.getAsJsonArray("parts").map { it.asJsonObject["text"].asString })
        assertEquals("model", contents[1].asJsonObject["role"].asString)
        assertEquals("user", contents[2].asJsonObject["role"].asString)
        val gen = payload.getAsJsonObject("generationConfig")
        assertEquals(4_096, gen["maxOutputTokens"].asInt)
        assertEquals("low", gen.getAsJsonObject("thinkingConfig")["thinkingLevel"].asString)
        exchange.sse(
            ": keep-alive\n\n" +
                event("""{"candidates":[{"content":{"parts":[{"thought":true,"text":"internal"},{"text":"Hi"}]}}]}""") +
                event("""{"candidates":[{"content":{"parts":[{"text":"!"}]},"finishReason":"STOP"}]}""") +
                event("""{"usageMetadata":{"promptTokenCount":12,"candidatesTokenCount":4,"thoughtsTokenCount":3,"cachedContentTokenCount":5,"totalTokenCount":19}}"""),
        )
    }) { model, _ ->
        val multiMessages = listOf(
            ModelMessage("system", "Persona"),
            ModelMessage("user", "Ref 1"),
            ModelMessage("user", "Hello"),
            ModelMessage("assistant", "Previous reply"),
            ModelMessage("user", "Continue"),
        )
        val outputs = runBlocking { model.stream("fixture-key", multiMessages).toList() }
        assertEquals(listOf("Hi", "!"), outputs.filterIsInstance<ModelEvent.Text>().map { it.value })
        val finish = outputs.last() as ModelEvent.Finish
        assertFalse(finish.limited)
        assertEquals(ModelUsage(12, 4, 5), finish.usage)
    }

    @Test
    fun byteOrderMarkAndLineEndingsPreserveEveryTextFragment() {
        for (ending in listOf("\n", "\r\n", "\r")) {
            val stream = listOf(
                "\uFEFFdata: {\"candidates\":[",
                "data: {\"content\":{\"parts\":[{\"text\":\"A💡\"}]}}]}",
                "",
                ": heartbeat",
                "",
                "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"B\uFEFFC\"}]},\"finishReason\":\"STOP\"}]}",
                "",
                "",
            ).joinToString(ending)
            withServer({ it.sse(stream) }) { model, _ ->
                val outputs = runBlocking { model.stream("fixture-key", messages).toList() }
                assertEquals(listOf("A💡", "B\uFEFFC"), outputs.filterIsInstance<ModelEvent.Text>().map { it.value })
            }
        }
    }

    @Test
    fun errorResponsesMapAuthBalanceRateLimitAndRetryAfter() {
        val cases = listOf(
            Triple(400, """{"error":{"code":400,"status":"INVALID_ARGUMENT","details":[{"reason":"API_KEY_INVALID"}]}}""", ChatIssue.AUTHENTICATION),
            Triple(400, """{"error":{"code":400,"status":"UNAUTHENTICATED"}}""", ChatIssue.AUTHENTICATION),
            Triple(400, """{"error":{"code":400,"status":"INVALID_ARGUMENT","message":"bad model"}}""", ChatIssue.PROVIDER),
            Triple(401, """{"error":{"code":401}}""", ChatIssue.AUTHENTICATION),
            Triple(403, """{"error":{"code":403}}""", ChatIssue.AUTHENTICATION),
            Triple(402, """{"error":{"code":402,"status":"RESOURCE_EXHAUSTED"}}""", ChatIssue.BALANCE),
            Triple(408, "", ChatIssue.TIMEOUT),
            Triple(504, "", ChatIssue.TIMEOUT),
        )
        for ((code, body, expected) in cases) {
            withServer({ it.reply(code, "application/json", body) }) { model, _ ->
                val failure = assertThrows(ChatFailure::class.java) {
                    runBlocking { model.stream("fixture-key", messages).toList() }
                }
                assertEquals("HTTP $code -> $expected", expected, failure.issue)
            }
        }
        withServer({
            it.responseHeaders.set("Retry-After", "7")
            it.reply(429, "application/json", "{}")
        }) { model, _ ->
            val failure = assertThrows(ChatFailure::class.java) {
                runBlocking { model.stream("fixture-key", messages).toList() }
            }
            assertEquals(ChatIssue.RATE_LIMIT, failure.issue)
            assertEquals(7, failure.retryAfterSeconds)
        }
        withServer({
            val futureDate = DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(ZoneOffset.UTC).plusSeconds(12))
            it.responseHeaders.set("Retry-After", futureDate)
            it.reply(503, "application/json", "{}")
        }) { model, _ ->
            val failure = assertThrows(ChatFailure::class.java) {
                runBlocking { model.stream("fixture-key", messages).toList() }
            }
            assertEquals(ChatIssue.PROVIDER, failure.issue)
            assertTrue((failure.retryAfterSeconds ?: 0) >= 1)
        }
    }

    @Test
    fun promptBlockAndFilterFinishReasonsWithdrawPartialText() {
        withServer({
            it.sse(event("""{"promptFeedback":{"blockReason":"SAFETY"}}"""))
        }) { model, _ ->
            val failure = assertThrows(ChatFailure::class.java) {
                runBlocking { model.stream("fixture-key", messages).toList() }
            }
            assertEquals(ChatIssue.FILTERED, failure.issue)
        }
        for (reason in listOf("SAFETY", "RECITATION", "PROHIBITED_CONTENT")) {
            val release = CountDownLatch(1)
            val stream = event("""{"candidates":[{"content":{"parts":[{"text":"partial"}]}}]}""") +
                event("""{"candidates":[{"finishReason":"$reason"}]}""")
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
                        assertTrue(session.enable("fixture-key", ModelProvider.GOOGLE_AI_STUDIO))
                        assertTrue(session.send("fixture"))
                        val turn = withTimeout(3_000) { session.view.first { !it.generating } }.turns.single()
                        assertEquals(TurnStatus.FAILED, turn.status)
                        assertEquals(ChatIssue.FILTERED, turn.issue)
                        assertEquals("", turn.reply)
                        assertNull(turn.usage)
                    }
                } finally {
                    release.countDown()
                }
            }
        }
    }

    @Test
    fun maxTokensAndReplyCapSetLimitedAndRejectInconsistentMetadata() {
        withServer({
            it.sse(
                event("""{"candidates":[{"content":{"parts":[{"text":"part"}]},"finishReason":"MAX_TOKENS"}],"usageMetadata":{"promptTokenCount":10,"candidatesTokenCount":4,"thoughtsTokenCount":99,"totalTokenCount":14}}"""),
            )
        }) { model, _ ->
            val result = runBlocking { model.stream("fixture-key", messages).toList() }
            val finish = result.last() as ModelEvent.Finish
            assertTrue(finish.limited)
            assertNull(finish.usage)
        }
        withServer({
            val big = "a".repeat(MAX_REPLY_BYTES + 10)
            it.sse(event("""{"candidates":[{"content":{"parts":[{"text":"$big"}]},"finishReason":"STOP"}]}"""))
        }) { model, _ ->
            val result = runBlocking { model.stream("fixture-key", messages).toList() }
            val finish = result.single() as ModelEvent.Finish
            assertTrue(finish.limited)
        }
    }

    @Test
    fun rejectsMalformedNonSseTruncatedOrPostFinishChunks() {
        withServer({ it.reply(200, "application/json", """{"ok":true}""") }) { model, _ ->
            assertEquals(
                ChatIssue.INVALID_RESPONSE,
                assertThrows(ChatFailure::class.java) { runBlocking { model.stream("fixture-key", messages).toList() } }.issue,
            )
        }
        val badStreams = listOf(
            "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"x\"}]}}}",
            "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"x\"}]},\"finishReason\":\"STOP\"}]}\n",
            event("""{"candidates":[{"finishReason":"STOP"}]}"""),
            event("""{"candidates":[{"content":{"parts":[{"text":"x"}]},"finishReason":"STOP"}]}""") +
                event("""{"candidates":[{"content":{"parts":[{"text":"extra"}]}}]}"""),
            "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"${"a".repeat(MAX_EVENT_BYTES)}\"}]}}]}\n\n",
        )
        for (bad in badStreams) {
            withServer({ it.sse(bad) }) { model, _ ->
                val failure = assertThrows(ChatFailure::class.java) {
                    runBlocking { model.stream("fixture-key", messages).toList() }
                }
                assertEquals(ChatIssue.INVALID_RESPONSE, failure.issue)
            }
        }
        withServer({ _ -> }) { model, calls ->
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { model.stream("fixture-key", listOf(ModelMessage("tool", "bad"))).toList() }
            }
            assertEquals(0, calls.size)
        }
    }

    @Test
    fun cancellingCollectorCancelsOpenHttpCall() {
        val releaseServer = CountDownLatch(1)
        withServer({ exchange ->
            exchange.responseHeaders.set("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { stream ->
                stream.write(event("""{"candidates":[{"content":{"parts":[{"text":"first"}]}}]}""").toByteArray())
                stream.flush()
                releaseServer.await(5, TimeUnit.SECONDS)
            }
        }) { model, calls ->
            try {
                runBlocking {
                    val events = Channel<ModelEvent>()
                    val collecting = launch { model.stream("fixture-key", messages).collect { events.send(it) } }
                    assertEquals("first", (withTimeout(3_000) { events.receive() } as ModelEvent.Text).value)
                    withTimeout(2_000) { collecting.cancelAndJoin() }
                }
                assertTrue(calls.last().isCanceled())
            } finally {
                releaseServer.countDown()
            }
        }
    }

    @Test
    fun integratesWithConversationCompanionModelAndGenerateTaskDraft() = withServer({ exchange ->
        val bodyText = exchange.requestBody.bufferedReader().use { it.readText() }
        val reply = if (bodyText.contains("instruction")) "Lamp list [1]" else "Sure, let's take a walk tonight."
        exchange.sse(
            event("""{"candidates":[{"content":{"parts":[{"text":"$reply"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":8,"candidatesTokenCount":3,"totalTokenCount":11}}"""),
        )
    }) { model, _ ->
        runBlocking {
            val session = Conversation(this) { provider ->
                assertEquals(ModelProvider.GOOGLE_AI_STUDIO, provider)
                model
            }
            assertTrue(session.enable("fixture-key", ModelProvider.GOOGLE_AI_STUDIO))
            assertEquals(ModelProvider.GOOGLE_AI_STUDIO, session.view.value.provider)
            assertTrue(session.send("Take a walk?"))
            val state = withTimeout(3_000) { session.view.first { !it.generating } }
            assertEquals("Sure, let's take a walk tonight.", state.turns.single().reply)

            val companion = CompanionModel(
                "fixture-key",
                model,
                { 0 },
                providerLabel = ModelProvider.GOOGLE_AI_STUDIO.displayName,
            ) {}
            assertEquals("Google AI Studio ($GEMINI_MODEL)", companion.providerLabel)
            val companionReply = companion.generate(listOf(ModelMessage("user", "Take a walk?")), null) {}
            assertEquals("Sure, let's take a walk tonight.", companionReply.text)
            assertEquals(ModelUsage(8, 3, null), companionReply.usage)

            val detail = TaskDetail(DraftTask("task", "Organize", 1), listOf(SourceDetail("note", 1, 1, "Lamps")))
            val draft = generateTaskDraft(model, "fixture-key", draftPreview(detail)) {}
            assertEquals("Lamp list [1]", draft.content)
            assertEquals(ModelUsage(8, 3, null), draft.usage)
        }
    }

    @Test
    fun customNonGemini3ModelRoutesUrlAndOmitsThinkingConfig() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newCachedThreadPool()
        server.executor = executor
        server.createContext("/v1beta/models/gemini-2.5-pro:streamGenerateContent") { exchange ->
            exchange.use {
                val payload = JsonParser.parseString(it.requestBody.bufferedReader().use { r -> r.readText() }).asJsonObject
                val gen = payload.getAsJsonObject("generationConfig")
                assertFalse(gen.has("thinkingConfig"))
                it.sse(event("""{"candidates":[{"content":{"parts":[{"text":"Received"}]},"finishReason":"STOP"}]}"""))
            }
        }
        server.start()
        val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).callTimeout(5, TimeUnit.SECONDS).build()
        val factory = Call.Factory { request ->
            assertEquals(
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-pro:streamGenerateContent?alt=sse",
                request.url.toString(),
            )
            http.newCall(
                request.newBuilder()
                    .url("http://127.0.0.1:${server.address.port}/v1beta/models/gemini-2.5-pro:streamGenerateContent?alt=sse")
                    .build(),
            )
        }
        try {
            val outputs = runBlocking { GeminiChat(factory, "gemini-2.5-pro").stream("fixture-key", messages).toList() }
            assertEquals(listOf("Received"), outputs.filterIsInstance<ModelEvent.Text>().map { it.value })
        } finally {
            server.stop(0)
            executor.shutdownNow()
            http.connectionPool.evictAll()
            http.dispatcher.executorService.shutdownNow()
        }
    }

    private fun event(json: String) = "data: $json\n\n"

    private fun HttpExchange.sse(body: String) = reply(200, "text/event-stream; charset=utf-8", body)

    private fun HttpExchange.reply(code: Int, contentType: String, body: String) {
        responseHeaders.set("Content-Type", contentType)
        val bytes = body.toByteArray()
        sendResponseHeaders(code, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }

    private fun withServer(serve: (HttpExchange) -> Unit, check: (GeminiChat, List<Call>) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newCachedThreadPool()
        server.executor = executor
        server.createContext("/v1beta/models/$GEMINI_MODEL:streamGenerateContent") { exchange -> exchange.use(serve) }
        server.start()
        val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).callTimeout(5, TimeUnit.SECONDS).build()
        val calls = mutableListOf<Call>()
        val factory = Call.Factory { request: Request ->
            assertEquals(
                "https://generativelanguage.googleapis.com/v1beta/models/$GEMINI_MODEL:streamGenerateContent?alt=sse",
                request.url.toString(),
            )
            assertEquals(true, request.body?.isOneShot())
            http.newCall(
                request.newBuilder()
                    .url("http://127.0.0.1:${server.address.port}/v1beta/models/$GEMINI_MODEL:streamGenerateContent?alt=sse")
                    .build(),
            ).also(calls::add)
        }
        try {
            check(GeminiChat(factory), calls)
        } finally {
            server.stop(0)
            executor.shutdownNow()
            http.connectionPool.evictAll()
            http.dispatcher.executorService.shutdownNow()
        }
    }

    private val messages = listOf(ModelMessage("system", "Norvel fixture"), ModelMessage("user", "Hello"))
}
