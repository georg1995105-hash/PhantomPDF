package pro.veor.phantompdf

import org.junit.Test
import org.junit.Assert.*
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class OfficeArchiveBoundaryTest {
    private fun fixture(entries: Map<String,String>, action: (File)->Unit) {
        val f=File.createTempFile("office-test", ".docx")
        try {
            ZipOutputStream(f.outputStream()).use { out ->
                entries.forEach { (name,value) ->
                    out.putNextEntry(ZipEntry(name)); out.write(value.toByteArray()); out.closeEntry()
                }
            }
            action(f)
        } finally { f.delete() }
    }

    @Test fun acceptsARecognizedZipStructure() {
        fixture(mapOf("[Content_Types].xml" to "<Types/>","word/document.xml" to "<doc/>")) {
            validateOfficeArchive(it,"docx")
        }
        assertEquals("docx",officeExtensionForMime("application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
        assertNull(officeExtensionForMime("application/octet-stream"))
    }
    @Test fun rejectsUnsafeArchiveNameOrWrongFormat() {
        fixture(mapOf("[Content_Types].xml" to "<Types/>","word/document.xml" to "<doc/>","../escape" to "x")) {
            assertTrue(runCatching { validateOfficeArchive(it,"docx") }.isFailure)
        }
        fixture(mapOf("[Content_Types].xml" to "<Types/>","word/document.xml" to "<doc/>")) {
            assertTrue(runCatching { validateOfficeArchive(it,"xlsx") }.isFailure)
        }
    }
}
