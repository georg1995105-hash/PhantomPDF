package pro.veor.phantompdf

import org.junit.Assert.*
import org.junit.Test

class OtherDocumentTest {
    @Test fun detectsSupportedFormatsWithoutOfficeFalsePositives() {
        assertEquals(OtherDocumentKind.IMAGE, OtherDocumentKind.detect("PHOTO.HEIC"))
        assertEquals(OtherDocumentKind.CSV, OtherDocumentKind.detect("data.csv", "text/plain"))
        assertEquals(OtherDocumentKind.TXT, OtherDocumentKind.detect("file", "text/plain"))
        assertNull(OtherDocumentKind.detect("report.docx", "text/plain"))
        assertNull(OtherDocumentKind.detect("report.pdf", "text/plain"))
    }

    @Test fun csvSupportsQuotedDelimitersEscapesAndNewlines() {
        assertEquals(listOf(listOf("a", "b"), listOf("x;y", "two\nlines"), listOf("quotes", "hello \"world\"")),
            parseDocumentCsv("a;b\r\n\"x;y\";\"two\nlines\"\r\nquotes;\"hello \"\"world\"\"\""))
    }

    @Test fun csvRetainsEmptyCellsAndRows() {
        assertEquals(listOf(listOf("a", ""), listOf("", ""), listOf("last", "")), parseDocumentCsv("a,\n,\nlast,"))
    }

    @Test(expected = IllegalArgumentException::class) fun rejectsUnclosedCsvQuotes() {
        parseDocumentCsv("a,b\n\"unclosed,x")
    }

    @Test fun readsUtf8AndLegacyRussian() {
        val value = "Пример документа"
        assertEquals(value, decodeDocumentText(value.toByteArray(Charsets.UTF_8)))
        assertEquals(value, decodeDocumentText(value.toByteArray(java.nio.charset.Charset.forName("windows-1251"))))
        assertEquals(value, decodeDocumentText(byteArrayOf(0xff.toByte(), 0xfe.toByte()) + value.toByteArray(Charsets.UTF_16LE)))
    }
}
