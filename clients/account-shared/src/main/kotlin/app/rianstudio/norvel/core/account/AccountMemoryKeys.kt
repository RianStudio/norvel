package app.rianstudio.norvel.core.account

import java.io.IOException
import java.nio.ByteBuffer
import java.util.Base64
import java.util.UUID
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.bouncycastle.crypto.hpke.HPKE

/** One identity per foreground account login. Private key material stays in this instance. */
internal class AccountMemoryKeys {
    private val hpke = HPKE(HPKE.mode_auth, HPKE.kem_X25519_SHA256, HPKE.kdf_HKDF_SHA256, HPKE.aead_AES_GCM128)
    private val keys = hpke.generatePrivateKey()
    val publicKey: String = Base64.getUrlEncoder().withoutPadding().encodeToString(hpke.serializePublicKey(keys.public))

    fun seal(peer: String, context: ByteArray, plaintext: ByteArray): ByteArray {
        try {
            val sender = hpke.setupAuthS(hpke.deserializePublicKey(raw(peer)), context, keys)
            return sender.encapsulation + sender.seal(byteArrayOf(), plaintext)
        } catch (failure: Exception) {
            throw IOException("Cannot encrypt memory envelope", failure)
        }
    }

    fun open(peer: String, context: ByteArray, packet: ByteArray): ByteArray {
        if (packet.size <= 48) throw IOException("Invalid encrypted memory envelope")
        try {
            val receiver = hpke.setupAuthR(packet.copyOfRange(0, 32), keys, context, hpke.deserializePublicKey(raw(peer)))
            return receiver.open(byteArrayOf(), packet.copyOfRange(32, packet.size))
        } catch (failure: Exception) {
            throw IOException("Memory envelope authentication failed", failure)
        }
    }

    private fun raw(key: String): ByteArray = Base64.getUrlDecoder().decode(key).also { require(it.size == 32) }
}

internal fun memoryContext(device: UUID, access: UUID, exchange: UUID, response: Boolean): ByteArray {
    val direction = if (response) "response" else "request"
    return "norvel-account-memory-v1/$device/$access/$exchange/$direction".encodeToByteArray()
}

internal fun progressContext(device: UUID, delivery: MemoryDelivery, sequence: Int): ByteArray {
    require(sequence in 1..256)
    return "norvel-account-memory-v1/$device/${delivery.accessId}/${delivery.exchangeId}/progress/$sequence".encodeToByteArray()
}

/** Polls the selected device asynchronously so leaving the foreground cancels retrieval. */
internal suspend fun AccountApi.callDevice(
    access: MemoryAccess, keys: AccountMemoryKeys, request: ByteArray, waitForDevice: Boolean = false,
    onProgress: (suspend (String) -> Unit)? = null,
): Pair<Int, ByteArray> = withContext(Dispatchers.IO) {
    val delivery = MemoryDelivery(access.id, UUID.randomUUID())
    val requestInfo = memoryContext(access.deviceId, access.id, delivery.exchangeId, false)
    val packetToSend = keys.seal(access.deviceKey, requestInfo, request)
    val start = TimeSource.Monotonic.markNow()
    var realtime: Boolean
    try {
        while (true) {
            try {
                realtime = sendPacket(delivery, false, packetToSend, stream = onProgress != null)
                break
            } catch (busy: AccountDeviceBusy) {
                if (!waitForDevice || start.elapsedNow() >= 8.seconds) throw busy
                delay(900)
            }
        }
    } finally { packetToSend.fill(0) }
    val deadline = start + 60.seconds
    var sequence = 0
    var prefix = ""
    var terminal: ByteArray? = null
    val wakeups = if (realtime) ExchangeWakeups(this, "reply", 2_000L, 200L) { openReplySocket(delivery, it) } else null
    try {
        while (!deadline.hasPassedNow()) {
            val frame = receivePacket(delivery, false, if (onProgress != null) sequence else null)
            if (frame != null) {
                val next = frame.sequence
                if (next == null) {
                    terminal = frame.bytes
                    break
                }
                val bytes = keys.open(access.deviceKey, progressContext(access.deviceId, delivery, next), frame.bytes)
                val text = try { bytes.decodeToString(throwOnInvalidSequence = true) } finally { bytes.fill(0) }
                require(text.length > prefix.length && text.startsWith(prefix))
                checkNotNull(onProgress)(text)
                prefix = text
                sequence = next
            }
            if (wakeups != null) wakeups.awaitNext() else delay(if (onProgress == null) 900L else 200L)
        }
    } finally {
        wakeups?.close()
    }
    val replyInfo = memoryContext(access.deviceId, access.id, delivery.exchangeId, true)
    val plain = keys.open(access.deviceKey, replyInfo, terminal ?: throw IOException("Device response timed out"))
    try {
        require(plain.size > 2)
        ByteBuffer.wrap(plain).short.toInt() to plain.copyOfRange(2, plain.size)
    } finally {
        plain.fill(0)
    }
}
