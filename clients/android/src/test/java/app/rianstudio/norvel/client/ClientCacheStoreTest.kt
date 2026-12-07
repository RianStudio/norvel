package app.rianstudio.norvel.client

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import app.rianstudio.norvel.companion.Dialogue
import app.rianstudio.norvel.companion.DialogueUsage
import app.rianstudio.norvel.companion.Exchange

class ClientCacheStoreTest {
    @Test
    fun roundTripsSnapshotAndRejectsMismatchedScopeOrCorruptPayload() {
        val deviceId = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val otherDeviceId = UUID.fromString("22222222-2222-4222-8222-222222222222")
        val originWithSlash = "https://accounts.example.com/"
        val originNoSlash = "https://accounts.example.com"

        val snapshot = CachedHostSnapshot(
            dialogue = Dialogue(
                revision = 5L,
                recent = listOf(Exchange("t-1", "Which day to reply?", "Moved to Monday.", at = 1_764_000_000_000L)),
                enabled = true,
                summary = "## Current Commitments\nReply to email Monday morning.",
                providerLabel = "DeepSeek (deepseek-flash)",
                lastUsage = DialogueUsage(120, 45, cachedInputTokens = 80),
                supportsReferences = true,
                dueReviewCount = 1,
            ),
            tasks = listOf(CachedTaskItem("task-1", "Organize shopping list", "pending", 2, "ready", false)),
            reviews = listOf(CachedReviewItem("task-1", "Organize shopping list", 1_764_000_500_000L)),
            memories = listOf(CachedMemoryItem("mem-1", "Bring water bottle for evening walk", "client", "src-1", 100L, 200L, 1)),
            updatedAt = 1_764_000_123_000L,
        )

        val encoded = encodeClientCacheSnapshot(originWithSlash, "Rian", deviceId, snapshot)
        val decoded = decodeClientCacheSnapshot(encoded, originNoSlash, "Rian", deviceId)

        assertEquals(snapshot.dialogue, decoded?.dialogue)
        assertEquals(snapshot.tasks, decoded?.tasks)
        assertEquals(snapshot.reviews, decoded?.reviews)
        assertEquals(snapshot.memories, decoded?.memories)
        assertEquals(snapshot.updatedAt, decoded?.updatedAt)

        // Scope mismatches are rejected cleanly.
        assertNull(decodeClientCacheSnapshot(encoded, "https://other.local:18443", "Rian", deviceId))
        assertNull(decodeClientCacheSnapshot(encoded, originNoSlash, "OtherUser", deviceId))
        assertNull(decodeClientCacheSnapshot(encoded, originNoSlash, "Rian", otherDeviceId))

        // Corrupt JSON is rejected safely.
        assertNull(decodeClientCacheSnapshot("not-json".toByteArray(Charsets.UTF_8), originNoSlash, "Rian", deviceId))
    }
}
