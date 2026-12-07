package app.rianstudio.norvel.client

import io.netty.bootstrap.Bootstrap
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelFutureListener
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInitializer
import io.netty.channel.ChannelOption
import io.netty.channel.EventLoopGroup
import io.netty.channel.SimpleChannelInboundHandler
import io.netty.channel.socket.SocketChannel
import io.netty.channel.socket.nio.NioSocketChannel
import io.netty.handler.codec.TooLongFrameException
import io.netty.handler.codec.http.DefaultFullHttpRequest
import io.netty.handler.codec.http.FullHttpRequest
import io.netty.handler.codec.http.FullHttpResponse
import io.netty.handler.codec.http.HttpClientCodec
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpObjectAggregator
import io.netty.handler.codec.http.HttpVersion
import io.netty.handler.ssl.SslHandler
import io.netty.handler.ssl.SslHandshakeTimeoutException
import io.netty.util.NetUtil
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine

private const val RELAY_PROTOCOL = "norvel-relay-v1"

internal class RelayTransport(private val profile: RelayProfile, private val loop: EventLoopGroup) : DeviceTransport {
    private val outer = profile.relayLeaf?.pinnedContext() ?: SSLContext.getDefault()
    private val inner = profile.deviceLeaf.sslContext(profile.origin)

    override suspend fun post(path: String, authorization: String, body: ByteArray, limit: Int): WireReply =
        suspendCancellableCoroutine { pending ->
            val exchange = Exchange(pending, path, authorization, body, limit)
            val open = Bootstrap().group(loop).channel(NioSocketChannel::class.java)
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 4000)
                .handler(exchange).connect(profile.relay.peerHost, httpsPort(profile.relay))
            open.addListener(ChannelFutureListener { result -> if (!result.isSuccess) exchange.fail(result.cause()) })
            open.channel().closeFuture().addListener { exchange.fail(null) }
            pending.invokeOnCancellation { open.channel().close() }
        }

    private inner class Exchange(
        private val pending: CancellableContinuation<WireReply>,
        private val path: String,
        private val authorization: String,
        private val body: ByteArray,
        private val limit: Int,
    ) : ChannelInitializer<SocketChannel>() {
        override fun initChannel(ch: SocketChannel) {
            install(ch, profile.relay, outer, 1024, ::connectRequest) { ctx, reply ->
                when (reply.status().code()) {
                    403 -> throw ProtocolFailure("RELAY_DENIED")
                    503 -> throw IOException("Device unavailable")
                    101 -> if (!reply.headers().containsValue("Connection", "upgrade", true) ||
                        !RELAY_PROTOCOL.equals(reply.headers().get("Upgrade"), true)) throw ProtocolFailure("INVALID_RESPONSE")
                    else -> throw ProtocolFailure("INVALID_RESPONSE")
                }
                ch.pipeline().remove(ctx.name())
                ch.pipeline().remove(HttpObjectAggregator::class.java)
                ch.pipeline().remove(HttpClientCodec::class.java)
                // Keep the outer TLS handler and begin a fresh TLS session addressed to the device.
                install(ch, profile.origin, inner, limit, ::deviceRequest) { _, message ->
                    val bytes = ByteArray(message.content().readableBytes())
                    message.content().readBytes(bytes)
                    if (pending.isActive) pending.resume(WireReply(message.status().code(), bytes))
                    ch.close()
                }
            }
        }

        private fun install(
            ch: SocketChannel, origin: URI, trust: SSLContext, maxBytes: Int,
            request: () -> FullHttpRequest, receive: (ChannelHandlerContext, FullHttpResponse) -> Unit,
        ) {
            val peerHost = origin.peerHost
            val engine = trust.createSSLEngine(peerHost, httpsPort(origin)).apply {
                useClientMode = true
                sslParameters = sslParameters.also { it.endpointIdentificationAlgorithm = "HTTPS" }
            }
            val tls = SslHandler(engine).apply { handshakeTimeoutMillis = 4000 }
            ch.pipeline().addLast(tls, HttpClientCodec(), HttpObjectAggregator(maxBytes),
                object : SimpleChannelInboundHandler<FullHttpResponse>() {
                    override fun channelRead0(ctx: ChannelHandlerContext, reply: FullHttpResponse) {
                        if (!reply.decoderResult().isSuccess) throw ProtocolFailure("INVALID_RESPONSE")
                        receive(ctx, reply)
                    }
                    override fun exceptionCaught(ctx: ChannelHandlerContext, cause: Throwable) {
                        fail(cause)
                        ctx.close()
                    }
                })
            tls.handshakeFuture().addListener { result ->
                when {
                    !result.isSuccess || !pending.isActive -> {
                        fail(result.cause())
                        ch.close()
                    }
                    !HttpsURLConnection.getDefaultHostnameVerifier().verify(peerHost, engine.session) -> {
                        fail(SSLPeerUnverifiedException("TLS peer name mismatch"))
                        ch.close()
                    }
                    else -> ch.writeAndFlush(request()).addListener(ChannelFutureListener.CLOSE_ON_FAILURE)
                }
            }
        }

        private fun connectRequest() = DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/v1/connect").apply {
            headers().set("Host", profile.relay.rawAuthority).set("Connection", "Upgrade")
                .set("Upgrade", RELAY_PROTOCOL).set("Authorization", "Bearer ${profile.token}")
        }

        private fun deviceRequest() = DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, path,
            Unpooled.wrappedBuffer(body)).apply {
            headers().set("Host", profile.origin.rawAuthority).set("Origin", profile.origin.toASCIIString())
                .set("Authorization", authorization).set("Content-Length", body.size)
                .set("Accept", "application/json").set("Connection", "close")
            if (body.isNotEmpty()) headers().set("Content-Type", "application/json")
        }

        fun fail(cause: Throwable?) {
            if (!pending.isActive) return
            val tls = generateSequence(cause) { it.cause }.filterIsInstance<SSLException>().firstOrNull()
            val error = when {
                tls is SslHandshakeTimeoutException -> SocketTimeoutException("TLS handshake timed out").apply { initCause(tls) }
                tls != null -> tls
                cause is ProtocolFailure -> cause
                cause is TooLongFrameException -> ProtocolFailure("INVALID_RESPONSE")
                else -> IOException("Device connection unavailable", cause)
            }
            pending.resumeWithException(error)
        }
    }

    private val URI.peerHost: String get() = if (host.startsWith("[") && '%' !in host) {
        NetUtil.bytesToIpAddress(requireNotNull(NetUtil.createByteArrayFromIpAddressString(host)))
    } else host.removeSurrounding("[", "]")

    private fun httpsPort(origin: URI) = origin.port.takeIf { it > 0 } ?: 443
}
