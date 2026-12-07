package app.rianstudio.norvel.client

import java.nio.ByteBuffer
import java.util.concurrent.ExecutionException
import java.util.concurrent.Flow
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopBodyTest {
    @Test
    fun acceptsAResponseAtTheLimitAcrossBuffers() {
        val subscription = RecordingSubscription()
        val body = BoundedBody(3)
        body.onSubscribe(subscription)
        body.onNext(listOf(ByteBuffer.wrap(byteArrayOf(1)), ByteBuffer.wrap(byteArrayOf(2, 3))))
        body.onComplete()

        assertArrayEquals(byteArrayOf(1, 2, 3), body.getBody().get(1, TimeUnit.SECONDS))
        assertFalse(subscription.cancelled)
    }

    @Test
    fun cancelsTheStreamWhenAChunkWouldExceedTheLimit() {
        val subscription = RecordingSubscription()
        val body = BoundedBody(3)
        body.onSubscribe(subscription)
        body.onNext(listOf(ByteBuffer.wrap(byteArrayOf(1, 2))))
        body.onNext(listOf(ByteBuffer.wrap(byteArrayOf(3, 4))))

        val failure = assertThrows(ExecutionException::class.java) { body.getBody().get(1, TimeUnit.SECONDS) }
        assertEquals("INVALID_RESPONSE", (failure.cause as ProtocolFailure).code)
        assertTrue(subscription.cancelled)
    }

    private class RecordingSubscription : Flow.Subscription {
        var cancelled = false
            private set

        override fun request(count: Long) = Unit
        override fun cancel() { cancelled = true }
    }
}
