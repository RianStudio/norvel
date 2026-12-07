package app.rianstudio.norvel.core.tasks

import org.junit.Assert.assertEquals
import org.junit.Test

class DraftCitationTest {
    @Test fun onlyValidLineEndCitationsSelectExistingNotes() {
        val draft = "🛒 ex [3] lamp [2,1,2]  \r\n\ncheck [3]\runknown [4]\n[1]\nmid [1] text\nurl https://example.invalid"
        val spans = draftCitations(draft, 3)
        assertEquals(listOf("[2,1,2]", "[3]"), spans.map { draft.substring(it.start, it.end) })
        assertEquals(listOf(listOf(2, 1), listOf(3)), spans.map { it.numbers })
        for (suffix in listOf("[0]", "[01]", "[1,4]", "[]", "[-1]", "[1, 2]", "[100]")) {
            assertEquals(emptyList<DraftCitation>(), draftCitations("text $suffix", 3))
        }
    }
}
