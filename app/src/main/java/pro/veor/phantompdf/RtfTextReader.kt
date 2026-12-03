package pro.veor.phantompdf

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset

/**
 * Offline RTF text reader. Interprets group-scoped code pages, ANSI byte
 * escapes and signed UTF-16 code units. Does not promise original layout,
 * fonts, images or embedded object rendering.
 */
internal fun parseRtfText(bytes: ByteArray): String {
    require(bytes.size <= 8 * 1024 * 1024) { "Документ RTF слишком большой" }
    // One Latin-1 character per input byte, preserving original legacy bytes.
    val input = bytes.toString(Charsets.ISO_8859_1).removePrefix("\u00ef\u00bb\u00bf").trimStart()
    require(input.startsWith("{\\rtf") && input.getOrNull(5)?.isDigit() == true) { "Некорректный заголовок RTF" }
    data class State(
        var codePage: Int = 1252,
        var unicodeFallback: Int = 1,
        var font: Int = -1,
        var inFontTable: Boolean = false,
        var skip: Boolean = false,
        var hidden: Boolean = false,
        var starred: Boolean = false,
        var uprChildren: Int = -1,
        var allowUnicodeDestination: Boolean = false
    )
    val fonts = HashMap<Int, Int>()
    val charsets = HashMap<Int, Charset>()
    var defaultFont = -1
    val stack = ArrayDeque<State>()
    var state = State()
    var index = 0
    var fallback = 0
    val output = StringBuilder()
    val pending = ByteArrayOutputStream()
    val skipDestinations = setOf(
        "fonttbl", "colortbl", "stylesheet", "info", "pict", "object", "objdata", "objclass",
        "filetbl", "listtable", "listoverridetable", "rsidtbl", "revtbl", "xmlnstbl",
        "latentstyles", "themedata", "colorschememapping", "datastore", "docvar",
        "generator", "fldinst", "annotation", "atnauthor", "atnid", "private",
        "shp", "shppict", "nonshppict", "mmathPr"
    )
    fun charset(codePage: Int): Charset = charsets.getOrPut(codePage) {
        val names = when (codePage) {
            65001 -> listOf("UTF-8")
            10000 -> listOf("x-MacRoman", "MacRoman")
            932 -> listOf("windows-31j", "Shift_JIS")
            936 -> listOf("GBK", "GB2312")
            949 -> listOf("x-windows-949", "EUC-KR")
            950 -> listOf("Big5")
            else -> listOf("windows-$codePage", "CP$codePage", "IBM$codePage")
        }
        names.firstNotNullOfOrNull { name -> runCatching { Charset.forName(name) }.getOrNull() }
            ?: Charset.forName("windows-1252")
    }
    fun fontCodePage(charset: Int): Int? = when (charset) {
        77 -> 10000
        128 -> 932
        129 -> 949
        130 -> 1361
        134 -> 936
        136 -> 950
        161 -> 1253
        162 -> 1254
        163 -> 1258
        177 -> 1255
        178 -> 1256
        186 -> 1257
        204 -> 1251
        222 -> 874
        238 -> 1250
        254, 255 -> 437
        else -> null
    }
    fun flush() {
        if (pending.size() != 0) {
            val code = fonts[state.font.takeIf { it >= 0 } ?: defaultFont] ?: state.codePage
            output.append(pending.toByteArray().toString(charset(code)))
            pending.reset()
        }
    }
    fun allowed() = !state.skip && !state.hidden
    fun emitByte(value: Int) {
        if (fallback > 0) { fallback--; return }
        if (allowed()) pending.write(value and 0xff)
    }
    fun emitText(value: String) {
        if (fallback > 0) { fallback--; return }
        if (allowed()) { flush(); output.append(value) }
    }
    fun literal(value: Char) = emitByte(value.code)
    while (index < input.length) {
        val ch = input[index++]
        when (ch) {
            '{' -> {
                flush(); fallback = 0
                require(stack.size < 256) { "Слишком сложная структура RTF" }
                val previous = state
                val uprPart = previous.uprChildren.takeIf { it >= 0 }
                if (uprPart != null) previous.uprChildren++
                stack.addLast(previous)
                state = previous.copy(starred = false, uprChildren = -1,
                    skip = previous.skip || uprPart == 0, allowUnicodeDestination = uprPart == 1)
            }
            '}' -> {
                flush(); fallback = 0
                require(stack.isNotEmpty()) { "Несбалансированные группы RTF" }
                state = stack.removeLast()
                if (stack.isEmpty()) {
                    require(input.substring(index).isBlank()) { "Лишние данные после RTF" }
                    break
                }
            }
            '\r', '\n' -> Unit // Source formatting is not visible text.
            '\\' -> {
                require(index < input.length) { "Незавершённая команда RTF" }
                val symbol = input[index++]
                when {
                    symbol in 'a'..'z' || symbol in 'A'..'Z' -> {
                        val start = index - 1
                        while (index < input.length && (input[index] in 'a'..'z' || input[index] in 'A'..'Z')) index++
                        val word = input.substring(start, index).lowercase(java.util.Locale.ROOT)
                        val numberStart = index
                        if (input.getOrNull(index) == '-' && input.getOrNull(index + 1)?.isDigit() == true) index++
                        while (index < input.length && input[index] in '0'..'9') index++
                        val number = input.substring(numberStart, index).toIntOrNull()
                        if (input.getOrNull(index) == ' ') index++ // Delimiter, not text.
                        if (word == "bin") {
                            flush()
                            val length = number ?: error("Некорректный бинарный блок RTF")
                            require(length >= 0 && length <= input.length - index) { "Повреждён бинарный блок RTF" }
                            index += length
                            if (fallback > 0) fallback--
                            continue
                        }
                        // The ANSI fallback after Unicode is character-counted; a
                        // complete control symbol/word counts as one fallback token.
                        if (fallback > 0 && word != "u") { fallback--; continue }
                        flush()
                        if (state.starred) {
                            if (!(word == "ud" && state.allowUnicodeDestination)) state.skip = true
                            state.starred = false
                        }
                        if (word in skipDestinations || word == "mmathpr") state.skip = true
                        when (word) {
                            "fonttbl" -> state.inFontTable = true
                            "deff" -> if (number != null) defaultFont = number
                            "f" -> if (number != null) state.font = number
                            "fcharset" -> if (state.inFontTable && state.font >= 0 && number != null) {
                                fontCodePage(number)?.let { if (!fonts.containsKey(state.font)) fonts[state.font] = it }
                            }
                            "cpg" -> if (number != null && number in 1..65535) {
                                if (state.inFontTable && state.font >= 0) fonts[state.font] = number
                                else state.codePage = number
                            }
                            "ansi" -> state.codePage = 1252
                            "mac" -> state.codePage = 10000
                            "pc" -> state.codePage = 437
                            "pca" -> state.codePage = 850
                            "ansicpg" -> if (number != null && number in 1..65535) state.codePage = number
                            "uc" -> if (number != null) state.unicodeFallback = number.coerceIn(0, 64)
                            "u" -> if (number != null) {
                                require(number in -32768..65535) { "Некорректный символ RTF" }
                                fallback = 0
                                if (allowed()) output.append((number and 0xffff).toChar())
                                fallback = state.unicodeFallback
                            }
                            "upr" -> state.uprChildren = 0
                            "v" -> state.hidden = number != 0
                            "plain" -> { state.hidden = false; state.font = defaultFont }
                            "par", "line", "row", "nestrow", "page", "sect" -> emitText("\n")
                            "tab", "cell", "nestcell" -> emitText("\t")
                            "emdash" -> emitText("—")
                            "endash" -> emitText("–")
                            "emspace" -> emitText("\u2003")
                            "enspace" -> emitText("\u2002")
                            "qmspace" -> emitText("\u2005")
                            "bullet" -> emitText("•")
                            "lquote" -> emitText("‘")
                            "rquote" -> emitText("’")
                            "ldblquote" -> emitText("“")
                            "rdblquote" -> emitText("”")
                        }
                    }
                    symbol == '\'' -> {
                        require(index + 2 <= input.length) { "Повреждён символ RTF" }
                        val value = input.substring(index, index + 2).toIntOrNull(16)
                        require(value != null) { "Некорректный символ RTF" }
                        index += 2
                        emitByte(value)
                    }
                    symbol == '*' -> { flush(); state.starred = true }
                    symbol == '\\' || symbol == '{' || symbol == '}' -> literal(symbol)
                    symbol == '~' -> emitText("\u00a0")
                    symbol == '-' -> emitText("\u00ad")
                    symbol == '_' -> emitText("\u2011")
                    symbol == '\r' || symbol == '\n' -> {
                        if (symbol == '\r' && input.getOrNull(index) == '\n') index++
                        emitText("\n")
                    }
                    else -> if (fallback > 0) fallback--
                }
            }
            else -> literal(ch)
        }
    }
    flush()
    require(stack.isEmpty()) { "Незакрытая группа RTF" }
    return output.toString()
}
