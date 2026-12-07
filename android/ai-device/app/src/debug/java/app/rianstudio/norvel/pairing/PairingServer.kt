package app.rianstudio.norvel.pairing

import io.netty.bootstrap.ServerBootstrap
import io.netty.buffer.Unpooled
import io.netty.channel.Channel
import io.netty.channel.ChannelFutureListener
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.ChannelInitializer
import io.netty.channel.ChannelOption
import io.netty.channel.MultiThreadIoEventLoopGroup
import io.netty.channel.SimpleChannelInboundHandler
import io.netty.channel.group.DefaultChannelGroup
import io.netty.channel.nio.NioIoHandler
import io.netty.channel.socket.SocketChannel
import io.netty.channel.socket.nio.NioServerSocketChannel
import io.netty.handler.codec.http.DefaultFullHttpResponse
import io.netty.handler.codec.http.FullHttpRequest
import io.netty.handler.codec.http.HttpDecoderConfig
import io.netty.handler.codec.http.HttpHeaderNames
import io.netty.handler.codec.http.HttpHeaderValues
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpObjectAggregator
import io.netty.handler.codec.http.HttpRequest
import io.netty.handler.codec.http.HttpResponseStatus
import io.netty.handler.codec.http.HttpServerCodec
import io.netty.handler.codec.http.HttpVersion
import io.netty.handler.ssl.SslContext
import io.netty.handler.ssl.SslContextBuilder
import io.netty.handler.ssl.SslProvider
import io.netty.util.NetUtil
import io.netty.util.ReferenceCountUtil
import io.netty.util.concurrent.ImmediateEventExecutor
import java.io.File
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private const val LAN_PORT = 18443
private const val MAX_CONNECTIONS = 12
private const val MAX_API_REQUESTS = 60
private const val REQUEST_WINDOW_MS = 60_000L
private val secretFormat = Regex("[A-Za-z0-9_-]{43}")

internal fun pairingTlsProtocols(enabled: Array<String>): List<String> =
    listOf("TLSv1.3", "TLSv1.2").filter { it in enabled }.also {
        require(it.isNotEmpty()) { "Pairing requires TLS 1.2 or later" }
    }

internal class LanSettings(
    val bind: InetSocketAddress,
    val client: Inet4Address,
    val certificate: File,
    val key: File,
    val fingerprint: String,
) {
    companion object {
        fun load(directory: File): LanSettings {
            val addressFile = File(directory, "tls-lan.txt")
            require(addressFile.length() in 1L..34L)
            val lines = addressFile.bufferedReader().use { input ->
                List(2) {
                    requireNotNull(input.readLine()).also { require(it.length in 7..15) }
                }.also { require(input.readLine() == null) }
            }
            val (device, client) = lines.map {
                val address = NetUtil.createInetAddressFromIpAddressString(it)
                require(address is Inet4Address && address.isSiteLocalAddress && address.hostAddress == it)
                address
            }
            require(device != client)
            val certificate = File(directory, "tls-cert.pem")
            val key = File(directory, "tls-key.pem")
            require(certificate.length() in 1L..16_384L && key.length() in 1L..16_384L)
            val leaf = certificate.inputStream().use {
                CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
            }
            leaf.checkValidity()
            require(leaf.basicConstraints < 0)
            val san = leaf.subjectAlternativeNames.orEmpty()
            require(san.any { it == listOf(7, device.hostAddress) })
            val fingerprint = MessageDigest.getInstance("SHA-256").digest(leaf.encoded)
                .joinToString(":") { "%02X".format(it) }
            return LanSettings(InetSocketAddress(device, LAN_PORT), client, certificate, key, fingerprint)
        }
    }
}

internal class PairingServer(
    val access: PairingAccess,
    private val settings: LanSettings,
    private val assets: Map<String, PairingAsset>,
    private val clock: () -> Long,
    private val memory: MemoryEndpoint? = null,
) : AutoCloseable {
    private val workers = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val eventLoop = MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory())
    private val connections = DefaultChannelGroup(ImmediateEventExecutor.INSTANCE, true)
    private val rateLimit = RequestLimit(clock)
    private lateinit var tls: SslContext
    val relayState = kotlinx.coroutines.flow.MutableStateFlow(RelayState.Disabled)
    private var relay: OutboundRelay? = null
    private var listener: Channel? = null
    val fingerprint: String get() = settings.fingerprint

    val hasLanListener: Boolean get() = listener != null

    val origin: String
        get() {
            val address = listener?.localAddress() as? InetSocketAddress ?: settings.bind
            return "https://${address.address.hostAddress}:${address.port}"
        }

    // Start before exposing the owner controls. Stop and revoke are non-blocking from the UI.
    fun start(remoteOnly: RelaySettings? = null) {
        check(!::tls.isInitialized && !eventLoop.isShuttingDown)
        val serverEngine = SSLContext.getDefault().createSSLEngine().apply { useClientMode = false }
        tls = SslContextBuilder.forServer(settings.certificate, settings.key)
            .sslProvider(SslProvider.JDK)
            .protocols(pairingTlsProtocols(serverEngine.enabledProtocols))
            .build()
        if (remoteOnly != null) {
            startRelay(remoteOnly, settings.bind)
            return
        }
        listener = ServerBootstrap()
            .group(eventLoop)
            .channel(NioServerSocketChannel::class.java)
            .option(ChannelOption.SO_BACKLOG, MAX_CONNECTIONS)
            .childHandler(object : ChannelInitializer<SocketChannel>() {
                override fun initChannel(channel: SocketChannel) {
                    if (channel.remoteAddress().address == settings.client) acceptDeviceConnection(channel, channel.localAddress()) else channel.close()
                }
            })
            .bind(settings.bind).syncUninterruptibly().channel()
    }

    private fun acceptDeviceConnection(channel: SocketChannel, address: InetSocketAddress): Boolean {
        if (connections.size >= MAX_CONNECTIONS || !connections.add(channel)) {
            channel.close()
            return false
        }
        val decoder = HttpDecoderConfig()
            .setMaxInitialLineLength(1_024)
            .setMaxHeaderSize(4_096)
            .setChunkedSupported(false)
            .setAllowDuplicateContentLengths(false)
            .setStrictLineParsing(true)
        channel.eventLoop().schedule({ channel.close() }, 10, TimeUnit.SECONDS)
            .also { timeout -> channel.closeFuture().addListener { timeout.cancel(false) } }
        channel.pipeline().addLast(
            tls.newHandler(channel.alloc()).also { it.handshakeTimeoutMillis = 5_000 },
            HttpServerCodec(decoder, 1),
            RequestFraming(),
            HttpObjectAggregator(MAX_REQUEST_BYTES),
            PairingHandler(access, "${address.address.hostAddress}:${address.port}", assets, rateLimit, workers, memory),
        )
        return true
    }

    @Synchronized
    fun enableRelay(config: RelaySettings) {
        val local = checkNotNull(listener).also { check(it.isActive && relay == null) }.localAddress() as InetSocketAddress
        startRelay(config, local)
    }

    private fun startRelay(config: RelaySettings, local: InetSocketAddress) {
        relay = OutboundRelay(config, eventLoop, relayState) { channel -> acceptDeviceConnection(channel, local) }.also { it.start() }
    }

    fun revoke() = synchronized(access) {
        access.revoke()
        // A group with stayClosed=true is reserved for shutdown. Revocation keeps listening.
        connections.forEach { it.close() }
    }

    @Synchronized
    override fun close() {
        relay?.close()
        synchronized(access) {
            access.stop()
            listener?.close()
            connections.close()
        }
        workers.cancel()
        eventLoop.shutdownGracefully(0, 5, TimeUnit.SECONDS)
    }
}

internal class PairingAsset(val type: String, val bytes: ByteArray)

private class RequestLimit(private val clock: () -> Long) {
    private val requests = ArrayDeque<Long>()

    fun allow(): Boolean {
        val now = clock()
        while (requests.isNotEmpty() && now - requests.first() >= REQUEST_WINDOW_MS) {
            requests.removeFirst()
        }
        if (requests.size >= MAX_API_REQUESTS) return false
        requests.addLast(now)
        return true
    }
}

// Reject illegal framing before waiting for a body or emitting 100 Continue.
private class RequestFraming : ChannelInboundHandlerAdapter() {
    private var rejected = false

    override fun channelRead(channel: ChannelHandlerContext, message: Any) {
        if (rejected) {
            ReferenceCountUtil.release(message)
            return
        }
        val failure = (message as? HttpRequest)?.let(::validateFraming)
        if (failure == null) {
            channel.fireChannelRead(message)
            return
        }
        rejected = true
        ReferenceCountUtil.release(message)
        error(channel, failure.first, failure.second)
    }

    private fun validateFraming(request: HttpRequest): Pair<Int, String>? {
        val headers = request.headers()
        val lengths = headers.getAll(HttpHeaderNames.CONTENT_LENGTH)
        val invalid = 400 to "INVALID_REQUEST"
        if (!request.decoderResult().isSuccess || request.protocolVersion() != HttpVersion.HTTP_1_1 ||
            headers.contains(HttpHeaderNames.TRANSFER_ENCODING) || headers.contains(HttpHeaderNames.EXPECT)
        ) return invalid
        if (request.uri() != MEMORY_PATH || request.method() != HttpMethod.POST) {
            return if (lengths.isEmpty() || lengths == listOf("0")) null else invalid
        }
        val size = lengths.singleOrNull()?.toLongOrNull()?.takeIf { it > 0 } ?: return invalid
        if (size > MAX_REQUEST_BYTES) return 413 to "PAYLOAD_TOO_LARGE"
        val type = headers.getAll(HttpHeaderNames.CONTENT_TYPE).singleOrNull()
        if (headers.contains(HttpHeaderNames.CONTENT_ENCODING) ||
            (type?.equals("application/json", ignoreCase = true) != true &&
                type?.equals("application/json; charset=utf-8", ignoreCase = true) != true)
        ) return 415 to "UNSUPPORTED_MEDIA_TYPE"
        return null
    }
}

private class PairingHandler(
    private val access: PairingAccess,
    private val host: String,
    private val assets: Map<String, PairingAsset>,
    private val rateLimit: RequestLimit,
    private val workers: CoroutineScope,
    private val memory: MemoryEndpoint?,
) : SimpleChannelInboundHandler<FullHttpRequest>() {
    private var responded = false

    override fun channelRead0(channel: ChannelHandlerContext, request: FullHttpRequest) {
        if (responded) return
        responded = true
        val headers = request.headers()
        if (!request.decoderResult().isSuccess) {
            error(channel, 400, "INVALID_REQUEST")
            return
        }
        val origin = headers.getAll(HttpHeaderNames.ORIGIN)
        if (headers.getAll(HttpHeaderNames.HOST) != listOf(host) ||
            ((origin.isNotEmpty() || request.method() == HttpMethod.POST) && origin != listOf("https://$host"))
        ) {
            error(channel, 403, "FORBIDDEN")
            return
        }
        if (request.method() == HttpMethod.GET) {
            val asset = assets[request.uri()]
            if (asset == null) error(channel, 404, "NOT_FOUND")
            else respond(channel, 200, asset.type, asset.bytes)
            return
        }
        if (request.method() != HttpMethod.POST) {
            error(channel, 405, "METHOD_NOT_ALLOWED")
            return
        }
        if (!rateLimit.allow()) {
            error(channel, 429, "RATE_LIMITED")
            return
        }

        // Serialize scheduling the response with owner-side revoke and stop.
        synchronized(access) {
            try {
                when (request.uri()) {
                    "/api/v1/pairing/request" -> {
                        val result = access.request(credential(request, "Pairing"))
                        json(channel, 201, """{"device_id":"${access.deviceId}","client_id":"${result.clientId}","verification":"${result.verification}","claim":"${result.claim}"}""")
                    }
                    "/api/v1/pairing/claim" -> {
                        val grant = access.claim(credential(request, "Claim"))
                        if (grant == null) {
                            json(channel, 202, """{"state":"pending"}""")
                        } else {
                            val scopes = grant.scopes.joinToString(",") { "\"${it.wireName}\"" }
                            json(channel, 200, """{"token":"${grant.token}","scopes":[$scopes]}""")
                        }
                    }
                    "/api/v1/device/status" -> {
                        val client = access.authenticate(credential(request, "Bearer"), Scope.DEVICE_READ)
                        json(channel, 200, """{"device_id":"${access.deviceId}","client_id":"${client.clientId}","state":"ready"}""")
                    }
                    MEMORY_PATH -> {
                        if (memory == null) error(channel, 404, "NOT_FOUND")
                        else handleMemory(channel, request, memory)
                    }
                    else -> error(channel, 404, "NOT_FOUND")
                }
            } catch (failure: AccessFailure) {
                error(channel, failure.error.status, failure.error.name)
            }
        }
    }

    private fun handleMemory(channel: ChannelHandlerContext, request: FullHttpRequest, endpoint: MemoryEndpoint) {
        val token = credential(request, "Bearer")
        val session = access.memorySession(token)
        val bytes = ByteArray(request.content().readableBytes())
        request.content().readBytes(bytes)
        val job = workers.launch {
            try {
                val response = endpoint.handle(bytes, session)
                synchronized(access) {
                    if (channel.channel().isActive) {
                        session.requireScope(Scope.DEVICE_READ)
                        respond(channel, response.status, "application/json", response.body)
                    }
                }
            } catch (failure: AccessFailure) {
                if (channel.channel().isActive) error(channel, failure.error.status, failure.error.name)
            } finally {
                bytes.fill(0)
            }
        }
        channel.channel().closeFuture().addListener { job.cancel() }
    }

    private fun credential(request: HttpRequest, scheme: String): String {
        val field = request.headers().getAll(HttpHeaderNames.AUTHORIZATION).singleOrNull()
        if (field == null || !field.startsWith("$scheme ")) throw AccessFailure(AccessError.UNAUTHENTICATED)
        val value = field.substring(scheme.length + 1)
        if (!secretFormat.matches(value)) throw AccessFailure(AccessError.UNAUTHENTICATED)
        return value
    }

    // Payload fields come from server-generated UUIDs, Base64URL credentials and fixed enums.
    private fun json(channel: ChannelHandlerContext, status: Int, result: String) =
        respond(channel, status, "application/json", """{"protocol_version":1,"ok":true,"result":$result}""".toByteArray())

    override fun exceptionCaught(channel: ChannelHandlerContext, cause: Throwable) {
        channel.close()
    }
}

private fun error(channel: ChannelHandlerContext, status: Int, code: String) =
    respond(channel, status, "application/json", """{"protocol_version":1,"ok":false,"error":{"code":"$code"}}""".toByteArray())

private fun respond(channel: ChannelHandlerContext, status: Int, type: String, body: ByteArray) {
    val response = DefaultFullHttpResponse(
        HttpVersion.HTTP_1_1, HttpResponseStatus.valueOf(status), Unpooled.wrappedBuffer(body),
    )
    response.headers()
        .set(HttpHeaderNames.CONTENT_TYPE, "$type; charset=utf-8")
        .setInt(HttpHeaderNames.CONTENT_LENGTH, body.size)
        .set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE)
        .set(HttpHeaderNames.CACHE_CONTROL, "no-store")
        .set("X-Content-Type-Options", "nosniff")
        .set("Referrer-Policy", "no-referrer")
        .set("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; frame-ancestors 'none'; form-action 'none'; base-uri 'none'")
    channel.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE)
}
