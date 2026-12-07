package app.rianstudio.norvel.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import app.rianstudio.norvel.companion.appendCompanionTranscript
import app.rianstudio.norvel.core.speech.SpeechQueueRunner
import app.rianstudio.norvel.core.speech.markdownToSpokenText
import app.rianstudio.norvel.core.speech.speechChunks

class SpeechChunksTest {
    private fun assertValidChunks(content: String, limit: Int, expected: List<String>? = null): List<String> {
        val chunks = speechChunks(content, limit)
        if (content.isEmpty()) {
            assertTrue(chunks.isEmpty())
            return chunks
        }
        assertTrue(chunks.isNotEmpty())
        for (chunk in chunks) {
            assertTrue("chunk must be non-empty", chunk.isNotEmpty())
            assertTrue("chunk exceeded limit $limit: ${chunk.length}", chunk.length <= limit)
            assertFalse("unpaired trailing high surrogate", chunk.last().isHighSurrogate())
            assertFalse("unpaired leading low surrogate", chunk.first().isLowSurrogate())
        }
        assertEquals(content, chunks.joinToString(""))
        if (expected != null) assertEquals(expected, chunks)
        return chunks
    }

    @Test fun splitsDecimalPriceSentenceAtNaturalBoundaryWithSmallLimit() {
        assertValidChunks(
            "\u4ef7\u683c12.50\u5143\u3002\u8fd8\u6709\u706f\u6ce1\uff01",
            limit = 9,
            expected = listOf("\u4ef7\u683c12.50\u5143\u3002", "\u8fd8\u6709\u706f\u6ce1\uff01"),
        )
        assertValidChunks(
            "Price is $12.50. Need a lamp!",
            limit = 20,
            expected = listOf("Price is $12.50. ", "Need a lamp!"),
        )
    }

    @Test fun handlesChineseAndEnglishTerminalsAndClosingQuotes() {
        val c1 = "\u4ed6\u8bf4\uff1a\u201c\u597d\u3002\u201d"
        val c2 = "\u4e0b\u4e00\u53e5\uff1f"
        val c3 = "\u771f\u7684\u5417\uff1f\uff01"
        assertValidChunks(
            "$c1$c2$c3",
            limit = 20,
            expected = listOf(c1, c2, c3),
        )
        assertValidChunks(
            "Hello Dr. Wang. Visit https://example.com/a.b?x=1! Done.",
            limit = 64,
            expected = listOf("Hello Dr. Wang. ", "Visit https://example.com/a.b?x=1! ", "Done."),
        )
    }

    @Test fun protectsNumberedListsCodeAndMathPeriods() {
        assertValidChunks(
            "1. Price is $12.50.\n2. Need a lamp!",
            limit = 24,
            expected = listOf("1. Price is $12.50.\n", "2. Need a lamp!"),
        )
        assertValidChunks(
            "Run `foo.bar()` now. Next line.",
            limit = 32,
            expected = listOf("Run `foo.bar()` now. ", "Next line."),
        )
        assertValidChunks(
            "```kotlin\nval a = b.c()\n```\nKeep going. End.",
            limit = 42,
            expected = listOf("```kotlin\nval a = b.c()\n```\nKeep going. ", "End."),
        )
        assertValidChunks(
            "Formula \$a.b = 1.5\$ holds. Second sentence.",
            limit = 32,
            expected = listOf("Formula \$a.b = 1.5\$ holds. ", "Second sentence."),
        )
        assertValidChunks(
            "Proof \$\$x.y = 2.5\$\$ done! Continue.",
            limit = 32,
            expected = listOf("Proof \$\$x.y = 2.5\$\$ done! ", "Continue."),
        )
        assertValidChunks(
            "Budget \$100, shipping \$20. Settle tomorrow.",
            limit = 32,
            expected = listOf("Budget \$100, shipping \$20. ", "Settle tomorrow."),
        )
    }

    @Test fun longReplyKeepsEmojiAcrossEngineLimitAndHandlesEmptyInput() {
        assertValidChunks("", limit = 9, expected = emptyList())
        assertValidChunks("A🌱B.", limit = 2, expected = listOf("A", "🌱", "B."))
        assertValidChunks("ab🌱cd", limit = 3, expected = listOf("ab", "🌱c", "d"))
        val unpunctuated = "unpunctuatedlongword".repeat(12)
        val sliced = assertValidChunks(unpunctuated, limit = 15)
        assertTrue(sliced.size > 1)
        val reply = "test🌱".repeat(1300)
        assertValidChunks(reply, limit = 4000)
    }

    @Test fun queueRunnerPreservesOrderFinishesOnlyOnLastChunkAndIgnoresStaleGeneration() {
        var generation = 7L
        val queued = mutableListOf<Triple<String, Boolean, String>>()
        val events = mutableListOf<String>()
        val runner = SpeechQueueRunner(
            request = 7L,
            currentGeneration = { generation },
            enqueue = { chunk, flush, id ->
                queued += Triple(chunk, flush, id)
                true
            },
            onStatus = { reading, finished, failed ->
                events += when {
                    failed -> "failed"
                    finished -> "finished"
                    reading -> "reading"
                    else -> "other"
                }
            },
        )
        assertTrue(runner.submit("", 20).isEmpty())
        assertTrue(queued.isEmpty())

        val submitted = runner.submit("Price is $12.50. Need a lamp! Third.", 20)
        assertEquals(listOf("Price is $12.50. ", "Need a lamp! ", "Third."), submitted)
        assertEquals(
            listOf(
                Triple("Price is $12.50. ", true, "7-0"),
                Triple("Need a lamp! ", false, "7-1"),
                Triple("Third.", false, "7-2"),
            ),
            queued,
        )
        runner.onStart()
        runner.onDone("7-0")
        runner.onDone("7-1")
        assertEquals(listOf("reading"), events)
        runner.onDone("7-2")
        assertEquals(listOf("reading", "finished"), events)

        // Late callback after generation incremented must not mutate the new session state.
        generation = 8L
        runner.onDone("7-2")
        runner.onError()
        assertEquals(listOf("reading", "finished"), events)
    }

    @Test fun markdownToSpokenTextStripsMarkupWhilePreservingProseNumbersAndIdentifiers() {
        val raw = """
            ## Checklist
            > Check **Door 7** and *living room* `amber-7` value.
            - [x] Verified price $12.50, computed 2 * 3 = 6 and 2 * 3 * 4.
            - Docs: [View guide](https://untrusted.example/path) and !["Diagram"](https://img.example/a.png)
            - Identifier foo_bar_baz stays intact, while _italic_ loses underscores and ~~strikethrough~~ loses tildes.
            ```kotlin
            val ignored = 42
            ```
            ---
            Finally verify \*important\* flag.
        """.trimIndent()
        val spoken = markdownToSpokenText(raw)
        assertFalse(spoken.contains("##"))
        assertFalse(spoken.contains("**"))
        assertFalse(spoken.contains("~~"))
        assertFalse(spoken.contains("`"))
        assertFalse(spoken.contains("untrusted.example"))
        assertFalse(spoken.contains("val ignored = 42"))
        assertTrue(spoken.contains("Checklist."))
        assertTrue(spoken.contains("Door 7"))
        assertTrue(spoken.contains("living room"))
        assertTrue(spoken.contains("amber-7"))
        assertTrue(spoken.contains("$12.50"))
        assertTrue(spoken.contains("2 * 3 = 6"))
        assertTrue(spoken.contains("2 * 3 * 4"))
        assertTrue(spoken.contains("View guide"))
        assertTrue(spoken.contains("foo_bar_baz"))
        assertTrue(spoken.contains("italic"))
        assertTrue(spoken.contains("strikethrough"))
        assertTrue(spoken.contains("Code snippet skipped."))
        assertTrue(spoken.contains("*important*"))
        assertTrue(speechChunks(spoken, 48).isNotEmpty())
    }

    @Test fun appendCompanionTranscriptAppendsAndEnforcesUtf8Cap() {
        assertEquals("" to false, appendCompanionTranscript("", "   "))
        assertEquals("Buy bulbs tomorrow" to false, appendCompanionTranscript("", " Buy bulbs tomorrow "))
        assertEquals("First line\nSecond line" to false, appendCompanionTranscript("First line", "Second line"))
        val nearLimit = "a".repeat(2_045)
        val (kept, exceeded) = appendCompanionTranscript(nearLimit, "\u4e2d\u6587\u5b57")
        assertTrue(exceeded)
        assertEquals(nearLimit, kept)
    }
}
