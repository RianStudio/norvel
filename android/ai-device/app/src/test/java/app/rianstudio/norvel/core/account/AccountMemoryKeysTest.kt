package app.rianstudio.norvel.core.account

import java.io.IOException
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AccountMemoryKeysTest {
    @Test
    fun onlyTheTwoBoundEndpointsCanExchangeAuthenticatedMemory() {
        val device = AccountMemoryKeys()
        val client = AccountMemoryKeys()
        val stranger = AccountMemoryKeys()
        val deviceId = UUID.randomUUID()
        val grant = UUID.randomUUID()
        val exchange = UUID.randomUUID()
        val context = memoryContext(deviceId, grant, exchange, false)
        val content = "synthetic memory operation".encodeToByteArray()
        val packet = client.seal(device.publicKey, context, content)
        assertArrayEquals(content, device.open(client.publicKey, context, packet))
        assertThrows(IOException::class.java) { stranger.open(client.publicKey, context, packet) }
        assertThrows(IOException::class.java) { device.open(stranger.publicKey, context, packet) }
        for (wrong in listOf(memoryContext(deviceId, UUID.randomUUID(), exchange, false),
            memoryContext(deviceId, grant, UUID.randomUUID(), false), memoryContext(deviceId, grant, exchange, true))) {
            assertThrows(IOException::class.java) { device.open(client.publicKey, wrong, packet) }
        }
        val delivery = MemoryDelivery(grant, exchange)
        val progress = progressContext(deviceId, delivery, 1)
        val frame = device.seal(client.publicKey, progress, content)
        assertArrayEquals(content, client.open(device.publicKey, progress, frame))
        for (wrong in listOf(progressContext(deviceId, delivery, 2),
            progressContext(deviceId, delivery.copy(exchangeId = UUID.randomUUID()), 1),
            memoryContext(deviceId, grant, exchange, true))) {
            assertThrows(IOException::class.java) { client.open(device.publicKey, wrong, frame) }
        }
        packet[packet.lastIndex] = (packet.last().toInt() xor 1).toByte()
        assertThrows(IOException::class.java) { device.open(client.publicKey, context, packet) }
    }
}
