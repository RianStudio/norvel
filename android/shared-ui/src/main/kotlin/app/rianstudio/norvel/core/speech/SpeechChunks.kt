package app.rianstudio.norvel.core.speech

private val cjkTerminals = setOf('。', '！', '？')
private val allTerminals = setOf('。', '！', '？', '!', '?', '.', '…')
private val closingDelimiters = setOf('”', '’', '」', '』', '》', '】', '）', ')', ']', '"', '\'')
private val abbreviations = setOf("mr", "mrs", "ms", "dr", "prof", "sr", "jr", "vs", "etc", "no", "fig", "st")

// Splits text at natural sentence boundaries while protecting code, math, URLs, decimals, and list markers.
// Falls back to UTF-16 surrogate-safe slicing only when a single sentence exceeds the TTS input limit.
internal fun speechChunks(content: String, limit: Int): List<String> {
    require(limit >= 2)
    if (content.isEmpty()) return emptyList()
    val chunks = mutableListOf<String>()
    var sentenceStart = 0
    var i = 0
    while (i < content.length) {
        val protectedEnd = protectedRegionEnd(content, i)
        if (protectedEnd > i) {
            i = protectedEnd
            continue
        }
        if (isSentenceTerminal(content, i)) {
            var end = i + 1
            while (end < content.length && content[end] in allTerminals) end++
            while (end < content.length && content[end] in closingDelimiters) end++
            while (end < content.length && content[end].isWhitespace() && end - sentenceStart < limit) end++
            emitBounded(content, sentenceStart, end, limit, chunks)
            sentenceStart = end
            i = end
            continue
        }
        i++
    }
    if (sentenceStart < content.length) {
        emitBounded(content, sentenceStart, content.length, limit, chunks)
    }
    return chunks
}

internal class SpeechQueueRunner(
    private val request: Long,
    private val currentGeneration: () -> Long,
    private val enqueue: (chunk: String, flush: Boolean, utteranceId: String) -> Boolean,
    private val onStatus: (reading: Boolean, finished: Boolean, failed: Boolean) -> Unit,
) {
    private var lastId: String? = null

    fun submit(content: String, limit: Int): List<String> {
        val chunks = speechChunks(content, limit)
        if (chunks.isEmpty()) return emptyList()
        lastId = "$request-${chunks.lastIndex}"
        for ((index, chunk) in chunks.withIndex()) {
            if (!enqueue(chunk, index == 0, "$request-$index")) {
                onStatus(false, true, true)
                return emptyList()
            }
        }
        return chunks
    }

    fun onStart() {
        if (request == currentGeneration()) onStatus(true, false, false)
    }

    fun onDone(utteranceId: String?) {
        if (request == currentGeneration() && utteranceId == lastId) onStatus(false, true, false)
    }

    fun onError() {
        if (request == currentGeneration()) onStatus(false, true, true)
    }
}

private fun emitBounded(content: String, from: Int, to: Int, limit: Int, out: MutableList<String>) {
    var start = from
    while (start < to) {
        var end = start + minOf(limit, to - start)
        if (end < to && content[end - 1].isHighSurrogate() && content[end].isLowSurrogate()) end--
        out += content.substring(start, end)
        start = end
    }
}

private fun protectedRegionEnd(text: String, index: Int): Int {
    val ch = text[index]
    // Fenced code blocks: ```...``` or ~~~...~~~ at start of line
    if ((ch == '`' || ch == '~') && atLineStart(text, index)) {
        var fenceLen = 0
        while (index + fenceLen < text.length && text[index + fenceLen] == ch) fenceLen++
        if (fenceLen >= 3) {
            val fence = ch.toString().repeat(fenceLen)
            val afterOpen = text.indexOf('\n', index + fenceLen)
            if (afterOpen < 0) return text.length
            var cursor = afterOpen + 1
            while (cursor < text.length) {
                val lineEnd = text.indexOf('\n', cursor).let { if (it < 0) text.length else it }
                val trimmed = text.substring(cursor, lineEnd).trimStart()
                if (trimmed.startsWith(fence) && trimmed.drop(fenceLen).all { it == ch || it.isWhitespace() }) {
                    return if (lineEnd < text.length) lineEnd + 1 else text.length
                }
                cursor = if (lineEnd < text.length) lineEnd + 1 else text.length
            }
            return text.length
        }
    }
    // Inline code spans: `...`
    if (ch == '`') {
        var ticks = 0
        while (index + ticks < text.length && text[index + ticks] == '`') ticks++
        val close = findExactTicks(text, index + ticks, ticks)
        if (close >= 0) return close + ticks
    }
    // Display math $$...$$ or inline math $...$ (excluding currency like $100 ... $20)
    if (ch == '$' && !isEscaped(text, index)) {
        if (index + 1 < text.length && text[index + 1] == '$') {
            val close = findUnescaped(text, "$$", index + 2)
            if (close >= 0) return close + 2
        } else if (index + 1 < text.length && !text[index + 1].isWhitespace()) {
            var pos = index + 1
            while (pos < text.length) {
                if (text[pos] == '\n' && pos + 1 < text.length && text[pos + 1] == '\n') break
                if (text[pos] == '$' && !isEscaped(text, pos) && !text[pos - 1].isWhitespace() &&
                    (pos + 1 >= text.length || !text[pos + 1].isDigit())
                ) {
                    return pos + 1
                }
                pos++
            }
        }
    }
    // LaTeX \(...\) and \[...\]
    if (ch == '\\' && !isEscaped(text, index) && index + 1 < text.length) {
        val next = text[index + 1]
        if (next == '(' || next == '[') {
            val closeToken = if (next == '(') "\\)" else "\\]"
            val close = findUnescaped(text, closeToken, index + 2)
            if (close >= 0) return close + 2
        }
    }
    // HTTP(S) URLs
    if (text.regionMatches(index, "https://", 0, 8, ignoreCase = true) ||
        text.regionMatches(index, "http://", 0, 7, ignoreCase = true)
    ) {
        var end = index + 7
        while (end < text.length && isUrlBodyChar(text[end])) end++
        while (end > index && text[end - 1] in setOf('.', ',', '!', '?', ';', ':', ')', ']')) end--
        return end
    }
    return index
}

private fun isSentenceTerminal(text: String, index: Int): Boolean {
    val ch = text[index]
    if (ch in cjkTerminals) return true
    if (ch == '!' || ch == '?') return true
    if (ch == '…') return true
    if (ch != '.') return false
    // Ellipsis "..."
    if ((index + 1 < text.length && text[index + 1] == '.') || (index > 0 && text[index - 1] == '.')) {
        var end = index + 1
        while (end < text.length && text[end] == '.') end++
        return end >= text.length || text[end].isWhitespace() || text[end] in closingDelimiters || text[end].code > 0x7F
    }
    // Decimal or version number: digit.digit
    if (index > 0 && text[index - 1].isDigit() && index + 1 < text.length && text[index + 1].isDigit()) return false
    // Numbered list marker at start of line: e.g. "1. " or "12."
    if (isListMarkerDot(text, index)) return false
    // Dotted abbreviation like e.g. or i.e. or Mr. / Dr.
    if (isAbbreviationDot(text, index)) return false
    // Require ASCII period to be followed by end, whitespace, closing quote/bracket, or non-ASCII (e.g. CJK)
    if (index + 1 >= text.length) return true
    val next = text[index + 1]
    return next.isWhitespace() || next in closingDelimiters || next.code > 0x7F
}

private fun isListMarkerDot(text: String, dot: Int): Boolean {
    var pos = dot - 1
    if (pos < 0 || !text[pos].isDigit()) return false
    while (pos >= 0 && text[pos].isDigit()) pos--
    while (pos >= 0 && (text[pos] == ' ' || text[pos] == '\t')) pos--
    return pos < 0 || text[pos] == '\n' || text[pos] == '\r'
}

private fun isAbbreviationDot(text: String, dot: Int): Boolean {
    if (dot >= 3 && text[dot - 2] == '.' && text[dot - 1].isLetter() && text[dot - 3].isLetter()) return true
    if (dot + 2 < text.length && text[dot + 1].isLetter() && text[dot + 2] == '.') return true
    var start = dot - 1
    while (start >= 0 && text[start].isLetter()) start--
    val word = text.substring(start + 1, dot).lowercase()
    return word in abbreviations
}

private fun atLineStart(text: String, index: Int): Boolean {
    var pos = index - 1
    while (pos >= 0 && (text[pos] == ' ' || text[pos] == '\t')) pos--
    return pos < 0 || text[pos] == '\n' || text[pos] == '\r'
}

private fun findExactTicks(text: String, from: Int, count: Int): Int {
    var pos = from
    while (pos < text.length) {
        if (text[pos] == '`') {
            var run = 0
            while (pos + run < text.length && text[pos + run] == '`') run++
            if (run == count) return pos
            pos += run
        } else pos++
    }
    return -1
}

private fun findUnescaped(text: String, needle: String, from: Int): Int {
    var pos = from
    while (pos <= text.length - needle.length) {
        if (text.regionMatches(pos, needle, 0, needle.length) && !isEscaped(text, pos)) return pos
        pos++
    }
    return -1
}

private fun isEscaped(text: String, index: Int): Boolean {
    var slashes = 0
    var pos = index - 1
    while (pos >= 0 && text[pos] == '\\') {
        slashes++
        pos--
    }
    return slashes % 2 == 1
}

private fun isUrlBodyChar(ch: Char): Boolean =
    !ch.isWhitespace() && ch.code in 0x21..0x7E && ch !in setOf('<', '>', '"', '\'')

private val mdFenceOpen = Regex("^\\s{0,3}(`{3,}|~{3,}).*$")
private val mdHr = Regex("^\\s*([-*_])(\\s*\\1){2,}\\s*$")
private val mdHeading = Regex("^\\s*#{1,6}\\s+(.+?)\\s*#*\\s*$")
private val mdQuote = Regex("^\\s*(?:>\\s*)+")
private val mdBullet = Regex("^\\s*[-*+]\\s+")
private val mdTaskBox = Regex("^\\s*\\[[ xX]]\\s+")
private val mdImage = Regex("!\\[([^\\]]*)]\\([^)\\r\\n]+\\)")
private val mdLink = Regex("\\[([^\\]]+)]\\([^)\\r\\n]+\\)")
private val mdInlineCode = Regex("(?<!\\\\)`+([^`]+)`+")
private val mdBoldStar = Regex("(?<!\\\\)\\*\\*(.+?)(?<!\\\\)\\*\\*")
private val mdBoldUnder = Regex("(?<!\\\\)__(.+?)(?<!\\\\)__")
private val mdStrike = Regex("~~(.+?)~~")
private val mdItalicStar = Regex("(?<![*\\\\])\\*(?!\\s)([^*]+?)(?<![\\s\\\\])\\*(?!\\*)")
private val mdItalicUnder = Regex("(?<![A-Za-z0-9_\\\\])_(?!\\s)([^_]+?)(?<![\\s\\\\])_(?![A-Za-z0-9_])")
private val mdEscape = Regex("\\\\([*#_`\\[\\]])")
private val mdHeadingPunctuation = setOf('。', '！', '？', '!', '?', '.', '…', '：', ':', '；', ';')

// Converts Markdown formatting into clean spoken prose while preserving numbers, math, and identifiers.
internal fun markdownToSpokenText(markdown: String): String {
    if (markdown.isBlank()) return ""
    val normalized = markdown.replace("\r\n", "\n").replace('\r', '\n')
    val lines = normalized.split('\n')
    val out = mutableListOf<String>()
    var i = 0
    while (i < lines.size) {
        val rawLine = lines[i]
        val fenceMatch = mdFenceOpen.matchEntire(rawLine)
        if (fenceMatch != null) {
            val fenceToken = fenceMatch.groupValues[1]
            val fenceChar = fenceToken[0]
            val minLen = fenceToken.length
            i++
            while (i < lines.size) {
                val close = lines[i].trimStart()
                if (close.length >= minLen && close.takeWhile { it == fenceChar }.length >= minLen &&
                    close.dropWhile { it == fenceChar }.isBlank()
                ) {
                    i++
                    break
                }
                i++
            }
            out += "Code snippet skipped."
            continue
        }
        i++
        if (mdHr.matches(rawLine)) continue
        var line = mdQuote.replaceFirst(rawLine, "")
        var isHeading = false
        val headingMatch = mdHeading.matchEntire(line)
        if (headingMatch != null) {
            line = headingMatch.groupValues[1]
            isHeading = true
        } else {
            line = mdBullet.replaceFirst(line, "")
            line = mdTaskBox.replaceFirst(line, "")
        }
        line = mdImage.replace(line) { it.groupValues[1].trim() }
        line = mdLink.replace(line) { it.groupValues[1] }
        line = mdInlineCode.replace(line) { it.groupValues[1] }
        line = mdBoldStar.replace(line) { it.groupValues[1] }
        line = mdBoldUnder.replace(line) { it.groupValues[1] }
        line = mdStrike.replace(line) { it.groupValues[1] }
        line = mdItalicStar.replace(line) { it.groupValues[1] }
        line = mdItalicUnder.replace(line) { it.groupValues[1] }
        line = mdEscape.replace(line) { it.groupValues[1] }.trim()
        if (line.isEmpty()) continue
        if (isHeading && line.last() !in mdHeadingPunctuation) line += "."
        out += line
    }
    return out.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()
}
