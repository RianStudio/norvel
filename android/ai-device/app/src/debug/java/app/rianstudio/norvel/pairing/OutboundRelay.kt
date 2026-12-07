package app.rianstudio.norvel.pairing

import io.netty.bootstrap.Bootstrap
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelFutureListener
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInitializer
import io.netty.channel.ChannelOption
import io.netty.channel.EventLoopGroup
import io.netty.channel.SimpleChannelInboundHandler
import io.netty.channel.group.DefaultChannelGroup
import io.netty.channel.socket.SocketChannel
import io.netty.channel.socket.nio.NioSocketChannel
import io.netty.handler.codec.http.DefaultFullHttpRequest
import io.netty.handler.codec.http.FullHttpResponse
import io.netty.handler.codec.http.HttpClientCodec
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpObjectAggregator
import io.netty.handler.codec.http.HttpVersion
import io.netty.handler.ssl.SslContext
import io.netty.handler.ssl.SslContextBuilder
import io.netty.handler.ssl.SslProvider
import io.netty.util.NetUtil
import io.netty.util.concurrent.ImmediateEventExecutor
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.net.URI
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.util.Properties
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLPeerUnverifiedException

private const val PROTOCOL = "norvel-relay-v1"

internal class RelaySettings(val host: String, val port: Int, val token: String, val trust: SslContext) {
    val peerHost = if (host.startsWith("[") && '%' !in host) {
        NetUtil.bytesToIpAddress(requireNotNull(NetUtil.createByteArrayFromIpAddressString(host)))
    } else host.removeSurrounding("[", "]")

    companion object {
        fun load(directory: File): RelaySettings {
            val file = File(directory, "relay.properties")
            require(file.length() in 1..4096)
            val props = Properties().also { file.inputStream().use(it::load) }
            val uri = URI(props.getProperty("origin"))
            require(uri.scheme == "https" && uri.host != null && uri.rawUserInfo == null &&
                uri.rawPath in listOf("", "/") && uri.rawQuery == null && uri.rawFragment == null)
            val port = if (uri.port == -1) 443 else uri.port
            require(port in 1..65535)
            val token = props.getProperty("token")
            require(token != null && Regex("[A-Za-z0-9_-]{43}").matches(token))
            val trust = SslContextBuilder.forClient().sslProvider(SslProvider.JDK)
            val ca = File(directory, "relay-ca.pem")
            if (ca.exists()) {
                require(ca.length() in 1..16_384)
                trust.trustManager(ca)
            }
            return RelaySettings(uri.host, port, token, trust.build())
        }
    }
}

internal enum class RelayState { Disabled, Connecting, Waiting, Reconnecting, Denied, CertificateError }

internal class OutboundRelay(
    private val config: RelaySettings,
    private val group: EventLoopGroup,
    private val state: MutableStateFlow<RelayState>,
    private val attach: (SocketChannel) -> Boolean,
) : AutoCloseable {
    private val sockets = DefaultChannelGroup(ImmediateEventExecutor.INSTANCE, true)
    @Volatile private var stopped = false

    private fun retryEnabled() = !stopped && !group.isShuttingDown && state.value != RelayState.Denied && state.value != RelayState.CertificateError

    fun start() {
        state.value = RelayState.Connecting
        offer()
    }

    private fun offer() {
        if (!retryEnabled()) return
        val connection = Bootstrap().group(group).channel(NioSocketChannel::class.java)
            .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 4000)
            .handler(object : ChannelInitializer<SocketChannel>() {
                override fun initChannel(ch: SocketChannel) {
                    val outer = config.trust.newHandler(ch.alloc(), config.peerHost, config.port)
                    outer.engine().apply {
                        sslParameters = sslParameters.also { it.endpointIdentificationAlgorithm = "HTTPS" }
                    }
                    outer.handshakeTimeoutMillis = 5000
                    ch.pipeline().addLast(outer, HttpClientCodec(), HttpObjectAggregator(1024), WaitForClient(ch))
                    outer.handshakeFuture().addListener { result ->
                        if (!result.isSuccess || stopped) {
                            if (!stopped && isCertificateFailure(result.cause())) {
                                state.value = RelayState.CertificateError
                            }
                            ch.close()
                        } else if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(config.peerHost, outer.engine().session)) {
                            state.value = RelayState.CertificateError
                            ch.close()
                        } else {
                            state.value = RelayState.Waiting
                            val request = DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/v1/device")
                            request.headers().set("Host", URI("https", null, config.host, config.port, null, null, null).rawAuthority)
                                .set("Authorization", "Bearer ${config.token}")
                                .set("Connection", "Upgrade").set("Upgrade", PROTOCOL)
                            ch.writeAndFlush(request).addListener(ChannelFutureListener.CLOSE_ON_FAILURE)
                        }
                    }
                }
            }).connect(config.peerHost, config.port)
        val channel = connection.channel()
        sockets.add(channel)
        // Failed connects can close before channelActive. Install the retry on the channel itself.
        val lease = channel.eventLoop().schedule({ channel.close() }, 42, TimeUnit.SECONDS)
        channel.closeFuture().addListener {
            lease.cancel(false)
            if (retryEnabled() && channel.attr(MATCHED).get() != true) {
                state.value = RelayState.Reconnecting
                group.schedule(::offer, 2, TimeUnit.SECONDS)
            }
        }
    }

    private inner class WaitForClient(private val ch: SocketChannel) : SimpleChannelInboundHandler<FullHttpResponse>() {
        override fun channelRead0(ctx: ChannelHandlerContext, response: FullHttpResponse) {
            if (!stopped && response.status().code() == 204 && response.decoderResult().isSuccess) {
                ch.attr(MATCHED).set(true)
                ch.close()
                offer()
                return
            }
            if (response.status().code() == 403) state.value = RelayState.Denied
            if (stopped || response.status().code() != 101 || !response.decoderResult().isSuccess ||
                !response.headers().containsValue("Connection", "upgrade", true) ||
                !PROTOCOL.equals(response.headers().get("Upgrade"), ignoreCase = true)) {
                ch.close()
                return
            }
            ch.pipeline().remove(HttpClientCodec::class.java)
            ch.pipeline().remove(HttpObjectAggregator::class.java)
            if (!attach(ch)) return
            // Write the readiness byte through the outer TLS handler, before the inner TLS pipeline.
            ctx.writeAndFlush(Unpooled.wrappedBuffer(byteArrayOf(1))).addListener(ChannelFutureListener.CLOSE_ON_FAILURE)
            ch.pipeline().remove(this)
            ch.attr(MATCHED).set(true)
            offer()
        }

        override fun exceptionCaught(ctx: ChannelHandlerContext, cause: Throwable) { ctx.close() }
    }

    override fun close() {
        stopped = true
        sockets.close()
    }

    private companion object {
        fun isCertificateFailure(cause: Throwable?): Boolean = generateSequence(cause) { it.cause }.any {
            it is CertificateException || it is CertPathValidatorException || it is SSLPeerUnverifiedException
        }

        val MATCHED = io.netty.util.AttributeKey.valueOf<Boolean>("norvel.relay.matched")
    }
}
