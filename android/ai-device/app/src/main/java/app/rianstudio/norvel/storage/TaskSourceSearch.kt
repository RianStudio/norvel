package app.rianstudio.norvel.storage

import android.icu.text.BreakIterator
import androidx.room.RoomRawQuery
import java.util.Locale

internal data class TaskSourceCandidate(val memoryId: String, val revision: Int, val excerpt: String, val related: Boolean)
internal data class TaskSourceHit(val memoryId: String, val revision: Int, val content: String, val literal: Boolean)

internal class TaskSourceSearch(private val query: String) {
    private val terms = buildList {
        fun collect(locale: Locale) {
            val words = BreakIterator.getWordInstance(locale)
            words.setText(query)
            var start = words.first()
            var end = words.next()
            while (end != BreakIterator.DONE) {
                val word = query.substring(start, end).lowercase(Locale.ROOT)
                if (word.codePointCount(0, word.length) >= 2 && word.any(Char::isLetterOrDigit) &&
                    !word.equals(query, ignoreCase = true) && word !in this) add(word)
                start = end
                end = words.next()
            }
        }
        collect(Locale.getDefault())
        if (query.any { ch ->
                val script = Character.UnicodeScript.of(ch.code)
                script == Character.UnicodeScript.HAN ||
                    script == Character.UnicodeScript.HIRAGANA ||
                    script == Character.UnicodeScript.KATAKANA ||
                    script == Character.UnicodeScript.HANGUL
            }
        ) {
            collect(Locale.CHINESE)
        }
    }

    fun page(offset: Int, limit: Int): RoomRawQuery {
        val literal = if (query.isEmpty()) "1" else "instr(lower(content), lower(?)) > 0"
        val score = terms.joinToString(" + ") { "(instr(lower(content), lower(?)) > 0)" }.ifEmpty { "0" }
        val rankOrder = if (terms.isEmpty()) "" else "literal DESC, term_matches DESC,"
        val sql = """WITH candidates AS (
            SELECT memory_id, revision, content, created_at, ($literal) AS literal, ($score) AS term_matches
            FROM memories
        ) SELECT memory_id AS memoryId, revision, content, literal FROM candidates
          WHERE literal OR term_matches > 0
          ORDER BY $rankOrder created_at DESC, memory_id DESC LIMIT ? OFFSET ?"""
        return RoomRawQuery(sql) { statement ->
            var index = 1
            if (query.isNotEmpty()) statement.bindText(index++, query)
            for (term in terms) statement.bindText(index++, term)
            statement.bindLong(index++, limit.toLong())
            statement.bindLong(index, offset.toLong())
        }
    }

    fun candidate(hit: TaskSourceHit): TaskSourceCandidate {
        val text = hit.content
        val match = if (hit.literal) text.indexOf(query, ignoreCase = true)
            else terms.firstNotNullOfOrNull { term -> text.indexOf(term, ignoreCase = true).takeIf { it >= 0 } } ?: 0
        val at = match.coerceAtLeast(0)
        val start = text.offsetByCodePoints(at, -minOf(18, text.codePointCount(0, at)))
        val length = text.codePointCount(start, text.length)
        val end = text.offsetByCodePoints(start, minOf(96, length))
        val excerpt = buildString {
            if (start > 0) append('…')
            append(text, start, end)
            if (end < text.length) append('…')
        }
        return TaskSourceCandidate(hit.memoryId, hit.revision, excerpt, !hit.literal)
    }
}
