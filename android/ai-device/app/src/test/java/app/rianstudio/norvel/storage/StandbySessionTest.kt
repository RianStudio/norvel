package app.rianstudio.norvel.storage

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class StandbySessionTest {
    @Test
    fun copyReturnsIndependentArrayAndCloseZeroesKey() {
        val backing = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val session = StandbySession(backing, "key-id-1")

        assertTrue(session.isActive())
        val firstCopy = session.copyKey()
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8), firstCopy)
        assertNotSame(backing, firstCopy)
        firstCopy[0] = 99
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8), session.copyKey())

        session.close()
        assertFalse(session.isActive())
        assertArrayEquals(ByteArray(8), backing)

        try {
            session.copyKey()
            fail("Expected StoreFailure(LOCKED) after closing StandbySession")
        } catch (expected: StoreFailure) {
            assertTrue(expected.issue == StoreIssue.LOCKED)
        }
    }
}
