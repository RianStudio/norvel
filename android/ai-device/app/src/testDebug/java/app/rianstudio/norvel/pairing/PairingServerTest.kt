package app.rianstudio.norvel.pairing

import java.io.File
import java.io.IOException
import io.netty.handler.ssl.SslContextBuilder
import java.net.BindException
import java.net.ServerSocket
import java.net.SocketException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.KeyStore
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PairingServerTest {
    @get:Rule
    val files = TemporaryFolder()

    private var now = 0L
    private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)) as Inet4Address
    private val access = PairingAccess(UUID.randomUUID(), { now })
    private lateinit var settings: LanSettings
    private lateinit var trusted: SSLContext

    @Before
    fun createCertificate() {
        val keytool = File(System.getProperty("java.home"), "bin/keytool").absolutePath
        val storeFile = File(files.root, "test.p12")
        val password = "test-only".toCharArray()
        val process = ProcessBuilder(
            keytool, "-genkeypair", "-noprompt", "-storetype", "PKCS12", "-keystore", storeFile.path,
            "-storepass", String(password), "-alias", "norvel", "-keyalg", "RSA", "-keysize", "2048",
            "-dname", "CN=Norvel Test", "-ext", "SAN=ip:127.0.0.1,ip:192.168.10.7", "-validity", "1",
        ).redirectErrorStream(true).start()
        assertTrue(process.waitFor(30, TimeUnit.SECONDS))
        assertEquals(process.inputStream.bufferedReader().readText(), 0, process.exitValue())

        val store = KeyStore.getInstance("PKCS12").apply { storeFile.inputStream().use { load(it, password) } }
        val leaf = store.getCertificate("norvel")
        val trustStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry("norvel", leaf)
        }
        val trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(trustStore) }.trustManagers
        trusted = SSLContext.getInstance("TLS").apply { init(null, trustManagers, null) }
        settings = LanSettings(
            InetSocketAddress(loopback, 0), loopback,
            pem("CERTIFICATE", leaf.encoded, File(files.root, "cert.pem")),
            pem("PRIVATE KEY", store.getKey("norvel", password).encoded, File(files.root, "key.pem")),
            "fixture-fingerprint",
        )
    }

    @Test
    fun pairingUsesOnlyModernTlsVersionsEnabledByThePlatform() {
        assertEquals(listOf("TLSv1.2"), pairingTlsProtocols(arrayOf("TLSv1", "TLSv1.1", "TLSv1.2")))
        assertEquals(listOf("TLSv1.3", "TLSv1.2"), pairingTlsProtocols(arrayOf("TLSv1.2", "TLSv1.3")))
        assertThrows(IllegalArgumentException::class.java) {
            pairingTlsProtocols(arrayOf("SSLv3", "TLSv1", "TLSv1.1"))
        }
    }

    @Test
    fun negotiatesTls12AndTls13WithThePinnedTestCertificate() = service { server ->
        for (version in listOf("TLSv1.2", "TLSv1.3")) {
            socket(server).use { peer ->
                peer.enabledProtocols = arrayOf(version)
                peer.startHandshake()
                assertEquals(version, peer.session.protocol)
            }
        }
    }

    @Test
    fun servesPageAndPairsOverVerifiedTls() = service { server ->
        val page = request(server, "GET", "/")
        assertEquals(200, page.status)
        assertTrue(page.headers.contains("cache-control: no-store", ignoreCase = true))
        assertTrue(page.headers.contains("frame-ancestors 'none'"))
        assertThrows(SSLHandshakeException::class.java) {
            socket(server, SSLContext.getDefault()).use { it.startHandshake() }
        }
        assertThrows(SSLHandshakeException::class.java) {
            socket(server, tlsName = "localhost").use { it.startHandshake() }
        }
        assertEquals(401, request(server, "POST", STATUS).status)
        access.open()
        val code = (access.ownerState.value as OwnerState.Open).code
        val pair = request(server, "POST", PAIR, "Pairing $code")
        assertEquals(201, pair.status)
        val claim = pair.field("claim")
        val client = UUID.fromString(pair.field("client_id"))
        assertEquals(access.deviceId.toString(), pair.field("device_id"))
        assertEquals(202, request(server, "POST", CLAIM, "Claim $claim").status)
        access.approve(client)
        val approved = request(server, "POST", CLAIM, "Claim $claim")
        assertEquals(200, approved.status)
        assertTrue(approved.body.contains("device:read"))
        val token = approved.field("token")
        assertEquals(410, request(server, "POST", CLAIM, "Claim $claim").status)
        assertEquals(404, request(server, "POST", "/api/v1/memory/write", "Bearer $token").status)
        val status = request(server, "POST", STATUS, "Bearer $token")
        assertEquals(200, status.status)
        assertEquals(client.toString(), status.field("client_id"))

        socket(server).use { open ->
            open.startHandshake()
            server.revoke()
            assertEquals(-1, open.inputStream.read())
        }
        val revoked = request(server, "POST", STATUS, "Bearer $token")
        assertEquals(403, revoked.status)
        assertEquals("REVOKED", revoked.field("code"))
    }

    @Test
    fun rejectsOriginHostBodyAndRateOverflow() = service { server ->
        assertEquals(403, request(server, "POST", STATUS, origin = null).status)
        assertEquals(403, request(server, "POST", STATUS, origin = "https://other.invalid").status)
        assertEquals(403, request(server, "POST", STATUS, host = "other.invalid").status)
        assertEquals(403, request(server, "POST", STATUS, extra = "Host: duplicate.invalid\r\n").status)
        assertEquals(400, request(server, "POST", STATUS, extra = "Content-Length: 1\r\n").status)
        assertEquals(400, request(server, "POST", STATUS, extra = "Transfer-Encoding: chunked\r\n").status)
        assertEquals(404, request(server, "GET", STATUS).status)
        assertEquals(405, request(server, "OPTIONS", STATUS).status)
        repeat(60) { assertEquals(401, request(server, "POST", STATUS).status) }
        assertEquals(429, request(server, "POST", STATUS).status)
        now += 60_000L
        assertEquals(401, request(server, "POST", STATUS).status)
    }

    @Test
    fun remoteOnlyPairingStartsWhileItsLogicalListenPortIsAlreadyOccupied() {
        ServerSocket(0, 1, loopback).use { occupied ->
            val address = InetSocketAddress(loopback, occupied.localPort)
            val logical = LanSettings(address, settings.client, settings.certificate, settings.key, settings.fingerprint)
            PairingServer(access, logical, emptyMap(), { now }).use { direct ->
                assertThrows(BindException::class.java) { direct.start() }
            }
            val trust = SslContextBuilder.forClient().build()
            val relay = RelaySettings("127.0.0.1", occupied.localPort, "A".repeat(43), trust)
            PairingServer(PairingAccess(UUID.randomUUID(), { now }), logical, emptyMap(), { now }).use { remote ->
                remote.start(remoteOnly = relay)
                assertFalse(remote.hasLanListener)
                assertEquals("https://127.0.0.1:${occupied.localPort}", remote.origin)
                assertEquals(logical.fingerprint, remote.fingerprint)
            }
        }
    }

    @Test
    fun restrictedListenerRejectsOtherClientAddress() {
        val other = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 2)) as Inet4Address
        val restricted = LanSettings(settings.bind, other, settings.certificate, settings.key, settings.fingerprint)
        PairingServer(access, restricted, emptyMap(), { now }).use {
            it.start()
            socket(it).use { peer ->
                // The listener closes the accepted TCP connection before negotiating TLS.
                val failure = assertThrows(IOException::class.java) { peer.startHandshake() }
                assertTrue(failure.toString(), failure is SSLHandshakeException || failure.javaClass == SocketException::class.java)
            }
        }
    }

    @Test
    fun lanConfigurationRequiresPrivateAddressesAndMatchingLeaf() {
        val addresses = File(files.root, "tls-lan.txt")
        settings.certificate.copyTo(File(files.root, "tls-cert.pem"))
        settings.key.copyTo(File(files.root, "tls-key.pem"))
        addresses.writeText("192.168.10.7\n192.168.10.8\n")
        val config = LanSettings.load(files.root)
        assertEquals("192.168.10.7", config.bind.address.hostAddress)
        assertEquals("192.168.10.8", config.client.hostAddress)

        addresses.writeText("192.168.10.8\n192.168.10.7\n")
        assertThrows(IllegalArgumentException::class.java) { LanSettings.load(files.root) }
        addresses.writeText("192.168.10.7\n127.0.0.1\n")
        assertThrows(IllegalArgumentException::class.java) { LanSettings.load(files.root) }
    }

    @Test
    fun memoryFramingAndRevocationCancelInFlightWork() {
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val endpoint = MemoryEndpoint { body, session ->
            session.requireScope(Scope.MEMORY_WRITE)
            assertEquals("{}", body.decodeToString())
            try {
                started.countDown()
                awaitCancellation()
            } finally {
                cancelled.countDown()
            }
        }
        service(endpoint) { server ->
            access.open()
            val pair = access.request((access.ownerState.value as OwnerState.Open).code)
            access.approve(pair.clientId, allowMemory = true)
            val token = checkNotNull(access.claim(pair.claim)).token
            val oversize = request(server, "POST", MEMORY_PATH, "Bearer $token", extra =
                "Content-Type: application/json\r\nContent-Length: ${MAX_REQUEST_BYTES + 1}\r\n")
            assertEquals(413, oversize.status)
            assertEquals("PAYLOAD_TOO_LARGE", oversize.field("code"))
            assertEquals(415, request(server, "POST", MEMORY_PATH, "Bearer $token", extra =
                "Content-Type: text/plain\r\nContent-Length: 2\r\n").status)
            socket(server).use { connection ->
                val host = server.origin.removePrefix("https://")
                val request = "POST $MEMORY_PATH HTTP/1.1\r\nHost: $host\r\nOrigin: ${server.origin}\r\n" +
                    "Authorization: Bearer $token\r\nContent-Type: application/json\r\nContent-Length: 2\r\n\r\n{}"
                connection.outputStream.write(request.toByteArray())
                assertTrue(started.await(5, TimeUnit.SECONDS))
                server.revoke()
                assertEquals(-1, connection.inputStream.read())
                assertTrue(cancelled.await(5, TimeUnit.SECONDS))
            }
        }
    }

    private fun service(endpoint: MemoryEndpoint? = null, action: (PairingServer) -> Unit) {
        val assets = mapOf("/" to PairingAsset("text/html", "Pairing".toByteArray()))
        PairingServer(access, settings, assets, { now }, endpoint).use {
            it.start()
            action(it)
        }
    }

    private fun socket(server: PairingServer, context: SSLContext = trusted, tlsName: String? = null): SSLSocket {
        val port = server.origin.substringAfterLast(':').toInt()
        return (context.socketFactory.createSocket(tlsName ?: loopback.hostAddress, port) as SSLSocket).apply {
            soTimeout = 5_000
            sslParameters = sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
        }
    }

    private fun request(
        server: PairingServer,
        method: String,
        path: String,
        authorization: String? = null,
        origin: String? = if (method == "POST") server.origin else null,
        host: String = server.origin.removePrefix("https://"),
        extra: String = "",
    ): Response = socket(server).use { connection ->
        val request = buildString {
            append("$method $path HTTP/1.1\r\nHost: $host\r\n")
            if (origin != null) append("Origin: $origin\r\n")
            if (authorization != null) append("Authorization: $authorization\r\n")
            append(extra)
            append("\r\n")
        }
        connection.outputStream.write(request.toByteArray(Charsets.US_ASCII))
        val response = connection.inputStream.readBytes().toString(Charsets.UTF_8)
        val (headers, body) = response.split("\r\n\r\n", limit = 2)
        Response(headers.lineSequence().first().split(' ')[1].toInt(), headers, body)
    }

    private class Response(val status: Int, val headers: String, val body: String) {
        fun field(name: String): String {
            val match = Regex("\"$name\":\"([^\"]+)\"").find(body)
            assertNotNull("Missing field $name", match)
            return checkNotNull(match).groupValues[1]
        }
    }

    private fun pem(type: String, bytes: ByteArray, file: File): File = file.apply {
        val payload = Base64.getMimeEncoder(64, byteArrayOf(10)).encodeToString(bytes)
        writeText("-----BEGIN $type-----\n$payload\n-----END $type-----\n")
    }

    private companion object {
        const val PAIR = "/api/v1/pairing/request"
        const val CLAIM = "/api/v1/pairing/claim"
        const val STATUS = "/api/v1/device/status"
    }
}
