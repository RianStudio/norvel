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
            "价格12.50元。还有灯泡！",
            limit = 9,
            expected = listOf("价格12.50元。", "还有灯泡！"),
        )
    }

    @Test fun handlesChineseAndEnglishTerminalsAndClosingQuotes() {
        assertValidChunks(
            "他说：“好。”下一句？真的吗？！",
            limit = 20,
            expected = listOf("他说：“好。”", "下一句？", "真的吗？！"),
        )
        assertValidChunks(
            "Hello Dr. Wang. Visit https://example.com/a.b?x=1! Done.",
            limit = 64,
            expected = listOf("Hello Dr. Wang. ", "Visit https://example.com/a.b?x=1! ", "Done."),
        )
    }

    @Test fun protectsNumberedListsCodeAndMathPeriods() {
        assertValidChunks(
            "1. 价格12.50元。\n2. 还有灯泡！",
            limit = 24,
            expected = listOf("1. 价格12.50元。\n", "2. 还有灯泡！"),
        )
        assertValidChunks(
            "运行 `foo.bar()` 完成。下一句。",
            limit = 32,
            expected = listOf("运行 `foo.bar()` 完成。", "下一句。"),
        )
        assertValidChunks(
            "```kotlin\nval a = b.c()\n```\n继续说明。结束。",
            limit = 40,
            expected = listOf("```kotlin\nval a = b.c()\n```\n继续说明。", "结束。"),
        )
        assertValidChunks(
            "公式 \$a。b = 1.5\$ 成立。第二句。",
            limit = 32,
            expected = listOf("公式 \$a。b = 1.5\$ 成立。", "第二句。"),
        )
        assertValidChunks(
            "推导 \$\$x。y = 2.5\$\$ 完成！继续。",
            limit = 32,
            expected = listOf("推导 \$\$x。y = 2.5\$\$ 完成！", "继续。"),
        )
        assertValidChunks(
            "预算\$100，运费\$20。明天结算。",
            limit = 32,
            expected = listOf("预算\$100，运费\$20。", "明天结算。"),
        )
    }

    @Test fun longReplyKeepsEmojiAcrossEngineLimitAndHandlesEmptyInput() {
        assertValidChunks("", limit = 9, expected = emptyList())
        assertValidChunks("答🌱复。", limit = 2, expected = listOf("答", "🌱", "复。"))
        assertValidChunks("一二🌱三四", limit = 3, expected = listOf("一二", "🌱三", "四"))
        val unpunctuated = "没有标点的超长单句".repeat(12)
        val sliced = assertValidChunks(unpunctuated, limit = 15)
        assertTrue(sliced.size > 1)
        val reply = "测试🌱".repeat(1300)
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

        val submitted = runner.submit("价格12.50元。还有灯泡！第三句。", 20)
        assertEquals(listOf("价格12.50元。", "还有灯泡！", "第三句。"), submitted)
        assertEquals(
            listOf(
                Triple("价格12.50元。", true, "7-0"),
                Triple("还有灯泡！", false, "7-1"),
                Triple("第三句。", false, "7-2"),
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
            ## 核对清单
            > 请检查 **门号7号** 与 *客厅* 的 `amber-7` 参数。
            - [x] 已核对价格12.50元，计算 2 * 3 = 6 与 2 * 3 * 4。
            - 说明文档：[点击查看](https://untrusted.example/path) 与 !["示意图"](https://img.example/a.png)
            - 标识符 foo_bar_baz 保持原样，但 _斜体词_ 去掉下划线，~~作废项~~ 去掉删除线。
            ```kotlin
            val ignored = 42
            ```
            ---
            最后核对 \*重要\* 标记。
        """.trimIndent()
        val spoken = markdownToSpokenText(raw)
        assertFalse(spoken.contains("##"))
        assertFalse(spoken.contains("**"))
        assertFalse(spoken.contains("~~"))
        assertFalse(spoken.contains("`"))
        assertFalse(spoken.contains("untrusted.example"))
        assertFalse(spoken.contains("val ignored = 42"))
        assertTrue(spoken.contains("核对清单。"))
        assertTrue(spoken.contains("门号7号"))
        assertTrue(spoken.contains("客厅"))
        assertTrue(spoken.contains("amber-7"))
        assertTrue(spoken.contains("12.50元"))
        assertTrue(spoken.contains("2 * 3 = 6"))
        assertTrue(spoken.contains("2 * 3 * 4"))
        assertTrue(spoken.contains("点击查看"))
        assertTrue(spoken.contains("foo_bar_baz"))
        assertTrue(spoken.contains("斜体词"))
        assertTrue(spoken.contains("作废项"))
        assertTrue(spoken.contains("代码片段已略过。"))
        assertTrue(spoken.contains("*重要*"))
        assertTrue(speechChunks(spoken, 48).isNotEmpty())
    }

    @Test fun appendCompanionTranscriptAppendsAndEnforcesUtf8Cap() {
        assertEquals("" to false, appendCompanionTranscript("", "   "))
        assertEquals("明天买灯泡" to false, appendCompanionTranscript("", " 明天买灯泡 "))
        assertEquals("第一句\n第二句" to false, appendCompanionTranscript("第一句", "第二句"))
        val nearLimit = "a".repeat(2_045)
        val (kept, exceeded) = appendCompanionTranscript(nearLimit, "中文字")
        assertTrue(exceeded)
        assertEquals(nearLimit, kept)
    }
}
