package pro.veor.phantompdf

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfficeBoundaryDeviceTest {
    @Test fun allowsOnlyOfficeAssetsAndOnePrivateDocument() {
        val root = "https://pdf-pro-office.invalid/office/"
        assertEquals("office/index.html", officeAssetPath(Uri.parse(root + "index.html?format=docx")))
        assertEquals("office/vendor/docx.mjs", officeAssetPath(Uri.parse(root + "vendor/docx.mjs")))
        assertEquals("office/vendor/assets/worker.js", officeAssetPath(Uri.parse(root + "vendor/assets/worker.js")))
        assertEquals("office/document.bin", officeAssetPath(Uri.parse(root + "document.bin")))
        for (url in listOf(
            "http://pdf-pro-office.invalid/office/document.bin",
            "https://example.org/office/document.bin",
            "https://pdf-pro-office.invalid:443/office/document.bin",
            "https://user@pdf-pro-office.invalid/office/document.bin",
            "https://pdf-pro-office.invalid/office/vendor/../document.bin",
            "https://pdf-pro-office.invalid/office/vendor/%2e%2e/document.bin",
            "https://pdf-pro-office.invalid/office/vendor/other/extra/secret",
            "https://pdf-pro-office.invalid/office/../private.json",
            "file:///office/document.bin",
            "content://pdf-pro-office.invalid/office/document.bin"
        )) {
            assertNull(url, officeAssetPath(Uri.parse(url)))
        }
    }

    @Test fun acceptsOnlySupportedOfficeFormats() {
        assertEquals("docx", officeExtension("example.DOCX"))
        assertEquals("xlsx", officeExtension("sheet.xlsx"))
        assertEquals("pptx", officeExtension("slides.pptx"))
        assertEquals("doc", officeExtension("old.doc"))
        assertEquals("xls", officeExtension("old.xls"))
        assertEquals("ppt", officeExtension("old.ppt"))
        assertEquals("odt", officeExtension("document.odt"))
        assertEquals("ods", officeExtension("sheet.ods"))
        assertEquals("odp", officeExtension("slides.odp"))
        assertNull(officeExtension("report.pdf"))
    }
}
