package pro.veor.phantompdf

import org.junit.Assert.*
import org.junit.Test

class NoteJsonTest {
    @Test fun formatKeepsExactNumericAndStringTokens() {
        val source = """{"n":123456789012345678901234567890,"decimal":-0.0001e+50,"a":["a b",true,null,{"escaped":"a\n\u0041"}]}"""
        val pretty = NoteJson.format(source)!!
        assertTrue(pretty.contains("123456789012345678901234567890"))
        assertTrue(pretty.contains("-0.0001e+50"))
        assertTrue(pretty.contains(""" "a b" """.trim()))
        assertTrue(pretty.contains("""a\n\u0041"""))
        assertEquals(pretty, NoteJson.format(pretty))
    }
    @Test fun rejectsMalformedAndTrailingContent() {
        listOf("{a:1}", """{"a":01}""", """{"a":1,}""", "[1,]", "[1e]", "[1.]",
            """{"a":"\q"}""", """{"a":true}x""", """{"a":}""", "{", "[NaN]").forEach {
            assertNull(it, NoteJson.format(it))
        }
    }
    @Test fun onlyStructuredNotesAutoDetect() {
        assertTrue(NoteJson.looksLikeJson("  {"))
        assertTrue(NoteJson.looksLikeJson("[1]"))
        assertFalse(NoteJson.looksLikeJson("https://example.com"))
        assertFalse(NoteJson.looksLikeJson("Обычная заметка"))
        assertFalse(NoteJson.looksLikeJson("true"))
    }
}
