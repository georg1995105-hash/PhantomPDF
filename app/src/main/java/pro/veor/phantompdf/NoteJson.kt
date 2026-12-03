package pro.veor.phantompdf

/** Strict JSON grammar, with formatting that preserves every non-whitespace token verbatim. */
object NoteJson {
    fun looksLikeJson(text: String): Boolean {
        val start = text.trimStart()
        return start.startsWith("[") || start.startsWith("{")
    }

    fun format(text: String): String? = try {
        Parser(text).run()
    } catch (_: IllegalArgumentException) {
        null
    }

    private class Parser(private val source: String) {
        private var i = 0
        private val out = StringBuilder()
        private fun ws() { while (i < source.length && source[i] in " \t\r\n") i++ }
        private fun peek(): Char? { ws(); return source.getOrNull(i) }
        private fun take(c: Char) { require(peek() == c); i++; out.append(c) }
        private fun line(depth: Int) { out.append('\n'); repeat(depth * 2) { out.append(' ') } }
        fun run(): String {
            value(0)
            ws()
            require(i == source.length)
            return out.toString()
        }
        private fun value(depth: Int) {
            require(depth <= 128)
            when (peek()) {
                '{' -> group('{', '}', depth, true)
                '[' -> group('[', ']', depth, false)
                '"' -> string()
                't' -> literal("true")
                'f' -> literal("false")
                'n' -> literal("null")
                '-', in '0'..'9' -> number()
                else -> throw IllegalArgumentException("Invalid JSON")
            }
        }
        private fun group(open: Char, close: Char, depth: Int, obj: Boolean) {
            take(open)
            if (peek() == close) { take(close); return }
            while (true) {
                line(depth + 1)
                if (obj) { string(); take(':'); out.append(' ') }
                value(depth + 1)
                if (peek() != ',') break
                take(',')
            }
            line(depth)
            take(close)
        }
        private fun literal(text: String) {
            require(source.startsWith(text, i))
            out.append(text); i += text.length
        }
        private fun string() {
            require(peek() == '"')
            val start = i++
            while (i < source.length) {
                val c = source[i++]
                if (c == '"') { out.append(source, start, i); return }
                require(c >= ' ')
                if (c == '\\') {
                    require(i < source.length)
                    val esc = source[i++]
                    if (esc == 'u') {
                        repeat(4) { require(i < source.length && source[i++] in "0123456789abcdefABCDEF") }
                    } else require(esc in "\"\\/bfnrt")
                }
            }
            throw IllegalArgumentException("Unterminated string")
        }
        private fun number() {
            val start = i
            if (source.getOrNull(i) == '-') i++
            if (source.getOrNull(i) == '0') i++ else {
                require(source.getOrNull(i)?.let { it in '1'..'9' } == true)
                digits()
            }
            if (source.getOrNull(i) == '.') { i++; require(digits()) }
            if (source.getOrNull(i) == 'e' || source.getOrNull(i) == 'E') {
                i++
                if (source.getOrNull(i) == '+' || source.getOrNull(i) == '-') i++
                require(digits())
            }
            out.append(source, start, i)
        }
        private fun digits(): Boolean {
            val start = i
            while (source.getOrNull(i)?.let { it in '0'..'9' } == true) i++
            return i > start
        }
    }
}
