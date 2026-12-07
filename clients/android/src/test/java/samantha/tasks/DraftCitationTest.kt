package app.rianstudio.norvel.core.tasks

import org.junit.Assert.assertEquals
import org.junit.Test

class DraftCitationTest {
    @Test fun onlyValidLineEndCitationsSelectExistingNotes() {
        val draft = "🛒 例 [3] 灯 [2,1,2]  \r\n\n核对 [3]\r未知 [4]\n[1]\n中间 [1] 文字\n网址 https://example.invalid"
        val spans = draftCitations(draft, 3)
        assertEquals(listOf("[2,1,2]", "[3]"), spans.map { draft.substring(it.start, it.end) })
        assertEquals(listOf(listOf(2, 1), listOf(3)), spans.map { it.numbers })
        for (suffix in listOf("[0]", "[01]", "[1,4]", "[]", "[-1]", "[1, 2]", "[100]")) {
            assertEquals(emptyList<DraftCitation>(), draftCitations("文字 $suffix", 3))
        }
    }
}
