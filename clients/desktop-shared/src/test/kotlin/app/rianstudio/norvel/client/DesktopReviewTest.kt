package app.rianstudio.norvel.client

import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopReviewTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun recordsOnlyAFlagAndRetainsItUntilExplicitlyCleared() {
        val file = folder.root.toPath().resolve("state").resolve("review")
        val review = DesktopReview(file)
        assertFalse(review.isRequired())

        review.open().use { handle ->
            assertFalse(handle.isRequired())
            handle.record()
            assertTrue(review.isRequired())
            assertEquals(1L, Files.size(file))
            assertThrows(IOException::class.java) { DesktopReview(file).open() }
        }

        assertArrayEquals(byteArrayOf(1), Files.readAllBytes(file))
        DesktopReview(file).open().use { handle ->
            assertTrue(handle.isRequired())
            handle.clear()
        }
        assertFalse(DesktopReview(file).isRequired())
    }

    @Test
    fun anUnusableStoreCannotBeAcquired() {
        val parent = folder.newFile("not-a-directory").toPath()
        assertThrows(IOException::class.java) { DesktopReview(parent.resolve("review")).open() }
        assertTrue(Files.isRegularFile(parent))
    }
}
