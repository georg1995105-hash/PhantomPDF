package pro.veor.phantompdf

import org.junit.Assert.*
import org.junit.Test

class RtfTextReaderTest {
    private fun parse(value: String) = parseRtfText(value.toByteArray(Charsets.ISO_8859_1))

    @Test fun nestedGroupsAndIgnoredDestinations() {
        val document = """{\rtf1\ansi{\fonttbl{\f0 Arial;}}{\info{\title Private metadata}}
            First {\b bold {\i nested} remains} end.\par
            {\v Hidden text}Visible{\*\unknown Secret}{\field{\*\fldinst HYPERLINK hidden}{\fldrslt link}}
        }""".trimIndent().replace("\n", "").replace("            ", "").replace("        }", "}")
        assertEquals("First bold nested remains end.\nVisiblelink", parse(document))
    }

    @Test fun cyrillicLegacyBytesAndFontCodepage() {
        val legacy = """{\rtf1\ansi\ansicpg1251 \'cf\'f0\'e8\'e2\'e5\'f2}"""
        assertEquals("Привет", parse(legacy))
        val font = """{\rtf1\ansi\ansicpg1252\deff0{\fonttbl{\f0\fcharset204 Arial;}}\f0 \'cf\'f0\'e8\'e2\'e5\'f2}"""
        assertEquals("Привет", parse(font))
    }

    @Test fun literalCyrillicBytesAndScopedCodePage() {
        val raw = "{\\rtf1\\ansi\\ansicpg1251 ".toByteArray(Charsets.US_ASCII) +
            "Русский".toByteArray(java.nio.charset.Charset.forName("windows-1251")) + "}".toByteArray(Charsets.US_ASCII)
        assertEquals("Русский", parseRtfText(raw))
        assertEquals("éЯé", parse("""{\rtf1\ansi\ansicpg1252 \'e9{\ansicpg1251 \'df}\'e9}"""))
    }

    @Test fun unicodeFallbackScopesAndSurrogatePair() {
        val document = """{\rtf1\ansi\uc1\u1055?\u1088?{\uc2\u1080??}\u1074?\u1077?\u1090? \u-10179?\u-8704?}"""
        assertEquals("Привет 😀", parse(document))
    }

    @Test fun hexadecimalUnicodeFallbackAndUnicodeAlternative() {
        assertEquals("Я", parse("""{\rtf1\ansi\uc1\u1071\'3f}"""))
        assertEquals("Я", parse("""{\rtf1\ansi{\upr{?}{\*\ud\u1071?}}}"""))
    }

    @Test fun specialSymbolsAndBinaryBlock() {
        assertEquals("A{B} \\ –—\tZ", parse("""{\rtf1 A\{B\} \\\~\endash\emdash\tab Z{\pict\bin4 {}\x}}"""))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsTruncatedGroups() {
        parse("""{\rtf1 Hello {\b world}""")
    }
}
