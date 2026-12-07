package app.rianstudio.norvel.core.account

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import kotlin.random.Random

/** A WebSocket hint only schedules a fresh authorized HTTPS read. */
internal class ExchangeWakeups(
    scope: CoroutineScope, private val signal: String,
    private val connectedWaitMs: Long, private val fallbackWaitMs: Long,
    open: (WebSocketListener) -> WebSocket,
) {
    private val changes = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var connected = false
    private val job = scope.launch {
        var retryMs = 1_000L
        while (true) {
            val ended = CompletableDeferred<Unit>()
            val listener = object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (text == signal) {
                        connected = true
                        changes.trySend(Unit)
                    } else webSocket.cancel()
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    ended.complete(Unit)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    ended.complete(Unit)
                }
            }
            val socket = open(listener)
            try {
                ended.await()
            } finally {
                if (connected) retryMs = 1_000L
                connected = false
                changes.trySend(Unit)
                socket.cancel()
            }
            delay(retryMs + Random.nextLong(retryMs / 2))
            retryMs = (retryMs * 2).coerceAtMost(60_000L)
        }
    }

    suspend fun awaitNext() {
        withTimeoutOrNull(if (connected) connectedWaitMs else fallbackWaitMs) { changes.receive() }
    }

    fun close() = job.cancel()
}
