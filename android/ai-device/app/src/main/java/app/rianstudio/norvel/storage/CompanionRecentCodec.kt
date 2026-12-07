package app.rianstudio.norvel.storage

internal data class CompanionTurn(
    val id: String,
    val question: String,
    val answer: String,
    val at: Long? = null,
)

internal data class CompanionBackup(
    val revision: Long,
    val summary: String,
    val turns: List<CompanionTurn>,
)

internal fun encodeCompanionTurns(turns: List<CompanionTurn>): String {
    if (turns.isEmpty()) return "[]"
    return buildString {
        append('[')
        turns.forEachIndexed { index, turn ->
            if (index > 0) append(',')
            append("{\"id\":")
            appendJsonString(turn.id)
            append(",\"question\":")
            appendJsonString(turn.question)
            append(",\"answer\":")
            appendJsonString(turn.answer)
            if (turn.at != null) {
                require(turn.at >= 0L) { "Negative timestamp: ${turn.at}" }
                append(",\"at\":")
                append(turn.at)
            }
            append('}')
        }
        append(']')
    }
}

internal fun parseCompanionTurns(json: String): List<CompanionTurn> =
    CompanionTurnsParser(json).parseArray()

private fun StringBuilder.appendJsonString(value: String) {
    require(Charsets.UTF_8.newEncoder().canEncode(value)) { "Invalid UTF-16 text" }
    append('"')
    for (ch in value) {
        when (ch) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\b' -> append("\\b")
            '\u000C' -> append("\\f")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (ch.code < 0x20) {
                append("\\u00")
                val code = ch.code
                append("0123456789abcdef"[code ushr 4])
                append("0123456789abcdef"[code and 0x0F])
            } else {
                append(ch)
            }
        }
    }
    append('"')
}

private class CompanionTurnsParser(private val input: String) {
    private var pos = 0

    fun parseArray(): List<CompanionTurn> {
        skipWhitespace()
        expect('[')
        skipWhitespace()
        if (peek() == ']') {
            pos++
            skipWhitespace()
            require(pos == input.length) { "Trailing characters after JSON array" }
            return emptyList()
        }
        val turns = mutableListOf<CompanionTurn>()
        while (true) {
            skipWhitespace()
            turns += parseObject()
            skipWhitespace()
            when (peek()) {
                ',' -> {
                    pos++
                }
                ']' -> {
                    pos++
                    skipWhitespace()
                    require(pos == input.length) { "Trailing characters after JSON array" }
                    return turns
                }
                else -> fail("Expected ',' or ']'")
            }
        }
    }

    private fun parseObject(): CompanionTurn {
        expect('{')
        skipWhitespace()
        require(peek() != '}') { "Empty turn object" }
        var id: String? = null
        var question: String? = null
        var answer: String? = null
        var at: Long? = null
        while (true) {
            skipWhitespace()
            val key = parseString()
            skipWhitespace()
            expect(':')
            skipWhitespace()
            when (key) {
                "id" -> {
                    require(id == null) { "Duplicate key: id" }
                    id = parseString()
                }
                "question" -> {
                    require(question == null) { "Duplicate key: question" }
                    question = parseString()
                }
                "answer" -> {
                    require(answer == null) { "Duplicate key: answer" }
                    answer = parseString()
                }
                "at" -> {
                    require(at == null) { "Duplicate key: at" }
                    at = parseNonNegativeLong()
                }
                else -> fail("Unexpected key: $key")
            }
            skipWhitespace()
            when (peek()) {
                ',' -> pos++
                '}' -> {
                    pos++
                    return CompanionTurn(
                        id ?: fail("Missing key: id"),
                        question ?: fail("Missing key: question"),
                        answer ?: fail("Missing key: answer"),
                        at,
                    )
                }
                else -> fail("Expected ',' or '}'")
            }
        }
    }

    private fun parseNonNegativeLong(): Long {
        val first = peek() ?: fail("Unexpected end in number")
        if (first !in '0'..'9') fail("Expected non-negative integer")
        if (first == '0') {
            pos++
            val next = peek()
            if (next != null && (next in '0'..'9' || next == '.' || next == 'e' || next == 'E')) {
                fail("Invalid integer format")
            }
            return 0L
        }
        var value = 0L
        while (pos < input.length) {
            val ch = input[pos]
            if (ch !in '0'..'9') break
            val digit = ch - '0'
            if (value > (Long.MAX_VALUE - digit) / 10L) fail("Integer overflow")
            value = value * 10L + digit
            pos++
        }
        val after = peek()
        if (after != null && (after == '.' || after == 'e' || after == 'E')) {
            fail("Non-integer timestamp")
        }
        return value
    }

    private fun parseString(): String {
        expect('"')
        val out = StringBuilder()
        while (pos < input.length) {
            val ch = input[pos++]
            when (ch) {
                '"' -> {
                    val result = out.toString()
                    require(Charsets.UTF_8.newEncoder().canEncode(result)) { "Invalid UTF-16 sequence" }
                    return result
                }
                '\\' -> {
                    if (pos >= input.length) fail("Unterminated escape")
                    when (val esc = input[pos++]) {
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        '/' -> out.append('/')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> out.append(parseUnicodeEscape())
                        else -> fail("Invalid escape: \\$esc")
                    }
                }
                else -> {
                    if (ch.code < 0x20) fail("Unescaped control character")
                    out.append(ch)
                }
            }
        }
        fail("Unterminated JSON string")
    }

    private fun parseUnicodeEscape(): Char {
        if (pos + 4 > input.length) fail("Incomplete unicode escape")
        var value = 0
        repeat(4) {
            val hex = input[pos++]
            val digit = when (hex) {
                in '0'..'9' -> hex - '0'
                in 'a'..'f' -> hex - 'a' + 10
                in 'A'..'F' -> hex - 'A' + 10
                else -> fail("Invalid hex digit in unicode escape")
            }
            value = (value shl 4) or digit
        }
        return value.toChar()
    }

    private fun skipWhitespace() {
        while (pos < input.length) {
            when (input[pos]) {
                ' ', '\t', '\n', '\r' -> pos++
                else -> return
            }
        }
    }

    private fun expect(expected: Char) {
        if (pos >= input.length || input[pos] != expected) {
            fail("Expected '$expected'")
        }
        pos++
    }

    private fun peek(): Char? = if (pos < input.length) input[pos] else null

    private fun fail(message: String): Nothing {
        throw IllegalArgumentException("$message at index $pos")
    }
}
