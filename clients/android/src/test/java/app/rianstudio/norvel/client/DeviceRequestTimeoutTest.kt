package app.rianstudio.norvel.client

import java.net.SocketTimeoutException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DeviceRequestTimeoutTest {
    @Test(timeout = 20_000)
    fun missingReceiptTimesOutAndAnExplicitRetryUsesTheOriginalRequest() = runBlocking {
        val requestId = "10000000-0000-4000-8000-000000000001"
        val recordId = "10000000-0000-4000-8000-000000000002"
        val mutation = MemoryMutation.Delete(recordId)
        val grant = Grant("a".repeat(43), setOf("memory:delete"))
        val bodies = mutableListOf<String>()
        var cancelled = false
        val device = DeviceConnection(DeviceTransport { _, _, body, _ ->
            bodies.add(body.decodeToString())
            if (bodies.size == 1) {
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            }
            WireReply(200, """
                {"protocol_version":1,"ok":true,"request_id":"$requestId",
                 "result":{"memory_id":"$recordId","revision":2,"committed_at":1234,"state":"deleted"}}
            """.trimIndent().encodeToByteArray())
        })

        try {
            device.mutate(grant, requestId, mutation)
            fail("Expected the missing receipt to time out")
        } catch (_: SocketTimeoutException) {
            assertTrue(cancelled)
            assertEquals(1, bodies.size)
        }
        val receipt = device.mutate(grant, requestId, mutation)
        assertEquals(recordId, receipt.id)
        assertTrue(receipt.deleted)
        assertEquals(2, bodies.size)
        assertEquals(bodies.first(), bodies.last())
    }

    @Test(timeout = 3_000)
    fun closingTheSessionCancelsTheTransportWithoutWaitingForTheDeadline() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var released = false
        val device = DeviceConnection(DeviceTransport { _, _, _, _ ->
            started.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                released = true
            }
        })
        val request = launch { device.request("a".repeat(43)) }
        started.await()
        request.cancelAndJoin()
        assertTrue(request.isCancelled)
        assertTrue(released)
    }
}
