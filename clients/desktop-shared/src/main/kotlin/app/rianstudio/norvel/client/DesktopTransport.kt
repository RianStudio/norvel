package app.rianstudio.norvel.client

import java.io.ByteArrayOutputStream
import java.net.ProxySelector
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.Flow
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

internal class DesktopTransport(private val origin: URI, leaf: TrustedLeaf) : DeviceTransport {
    private val client = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .followRedirects(HttpClient.Redirect.NEVER)
        .proxy(ProxySelector.of(null))
        .sslContext(leaf.sslContext(origin))
        .connectTimeout(Duration.ofSeconds(4))
        .build()

    override suspend fun post(path: String, authorization: String, body: ByteArray, limit: Int): WireReply {
        val request = HttpRequest.newBuilder(origin.resolve(path))
            .header("Origin", origin.toASCIIString())
            .header("Authorization", authorization)
            .header("Accept", "application/json")
            .POST(HttpRequest.BodyPublishers.ofByteArray(body))
        if (body.isNotEmpty()) request.header("Content-Type", "application/json")
        return suspendCancellableCoroutine { continuation ->
            val pending = client.sendAsync(request.build()) { BoundedBody(limit) }
            continuation.invokeOnCancellation { pending.cancel(true) }
            pending.whenComplete { response, failure ->
                if (failure == null) continuation.resume(WireReply(response.statusCode(), response.body()))
                else continuation.resumeWithException((failure as? CompletionException)?.cause ?: failure)
            }
        }
    }
}

internal class BoundedBody(private val limit: Int) : HttpResponse.BodySubscriber<ByteArray> {
    private val result = CompletableFuture<ByteArray>()
    private val output = ByteArrayOutputStream()
    private lateinit var subscription: Flow.Subscription

    override fun getBody() = result

    override fun onSubscribe(subscription: Flow.Subscription) {
        this.subscription = subscription
        subscription.request(1)
    }

    override fun onNext(buffers: List<ByteBuffer>) {
        for (buffer in buffers) {
            if (buffer.remaining() > limit - output.size()) {
                subscription.cancel()
                result.completeExceptionally(ProtocolFailure("INVALID_RESPONSE"))
                return
            }
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            output.write(bytes)
        }
        subscription.request(1)
    }

    override fun onError(error: Throwable) { result.completeExceptionally(error) }
    override fun onComplete() { result.complete(output.toByteArray()) }
}
