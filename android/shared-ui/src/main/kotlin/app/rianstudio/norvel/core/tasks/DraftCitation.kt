package app.rianstudio.norvel.core.tasks

internal data class DraftCitation(val start: Int, val end: Int, val numbers: List<Int>)

private val citedLine = Regex("""^(.+?)\s*(\[([1-9][0-9]?(?:,[1-9][0-9]?)*)])$""")
private val lines = Regex("""[^\r\n]+""")

internal fun citationAtLineEnd(line: String, sourceCount: Int): DraftCitation? {
    val match = citedLine.matchEntire(line.trimEnd()) ?: return null
    if (match.groupValues[1].isBlank()) return null
    val numbers = match.groupValues[3].split(',').map(String::toInt)
    if (numbers.any { it !in 1..sourceCount }) return null
    val range = checkNotNull(match.groups[2]).range
    return DraftCitation(range.first, range.last + 1, numbers.distinct())
}

internal fun draftCitations(text: String, sourceCount: Int): List<DraftCitation> =
    lines.findAll(text).mapNotNull { line ->
        citationAtLineEnd(line.value, sourceCount)?.let { span ->
            span.copy(start = line.range.first + span.start, end = line.range.first + span.end)
        }
    }.toList()
