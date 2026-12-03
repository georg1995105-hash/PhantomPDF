package pro.veor.phantompdf

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class PdfToolsDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun pageToolsPreserveSourceAndCreateValidResults() {
        val tools = PdfTools(context)
        val input = File.createTempFile("page-test-", ".pdf", context.cacheDir)
        val outputFiles = mutableListOf<File>()
        try {
            PDDocument().use { pdf ->
                pdf.addPage(PDPage(PDRectangle.A4))
                pdf.addPage(PDPage(PDRectangle.LETTER))
                pdf.addPage(PDPage(PDRectangle.A5))
                pdf.save(input)
            }
            val original = input.readBytes()
            val source = Uri.fromFile(input)
            assertEquals(3, tools.pageCount(source))
            val reorganized = tools.rearrange(source, listOf(PdfTools.Page(3, 90), PdfTools.Page(1))).also { outputFiles += it }
            PDDocument.load(reorganized).use { pdf ->
                assertEquals(2, pdf.numberOfPages)
                assertEquals(90, pdf.getPage(0).rotation)
                assertEquals(PDRectangle.A5.width, pdf.getPage(0).mediaBox.width, .01f)
                assertEquals(PDRectangle.A4.width, pdf.getPage(1).mediaBox.width, .01f)
            }
            val merged = tools.merge(listOf(source, Uri.fromFile(reorganized))).also { outputFiles += it }
            assertEquals(5, tools.pageCount(Uri.fromFile(merged)))
            val split = tools.split(source).also { outputFiles += it }
            ZipFile(split).use { zip ->
                assertEquals(3, zip.size())
                zip.getInputStream(zip.getEntry("page-0002.pdf")).use { stream ->
                    PDDocument.load(stream).use { pdf ->
                        assertEquals(1, pdf.numberOfPages)
                        assertEquals(PDRectangle.LETTER.width, pdf.getPage(0).mediaBox.width, .01f)
                    }
                }
            }
            val protected = tools.protect(source, "", "test-password").also { outputFiles += it }
            assertEquals(3, tools.pageCount(Uri.fromFile(protected), "test-password"))
            assertThrows(com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException::class.java) {
                tools.pageCount(Uri.fromFile(protected), "wrong-password")
            }
            val unlocked = tools.unlockCopy(Uri.fromFile(protected), "test-password").also { outputFiles += it }
            PDDocument.load(unlocked).use { pdf ->
                assertEquals(3, pdf.numberOfPages)
                assertFalse(pdf.isEncrypted)
            }
            assertArrayEquals(original, input.readBytes())
        } finally {
            outputFiles.forEach(File::delete)
            input.delete()
        }
    }
    @Test
    fun fillTextFieldInkAndPrintSubset() {
        val tools = PdfTools(context)
        val input = File.createTempFile("form-test-", ".pdf", context.cacheDir)
        val outputs = mutableListOf<File>()
        try {
            PDDocument().use { doc ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                doc.addPage(PDPage(PDRectangle.A5))
                val form = PDAcroForm(doc)
                doc.documentCatalog.acroForm = form
                form.defaultResources = PDResources().apply { put(COSName.getPDFName("Helv"), PDType1Font.HELVETICA) }
                form.defaultAppearance = "/Helv 12 Tf 0 g"
                val field = PDTextField(form)
                field.partialName = "name"
                val widget = field.widgets[0]
                widget.rectangle = PDRectangle(60f, 60f, 200f, 32f)
                widget.page = page
                page.annotations.add(widget)
                form.fields.add(field)
                field.setValue("Original")
                doc.save(input)
            }
            val original = input.readBytes()
            val uri = Uri.fromFile(input)
            assertEquals("Original", tools.supportedFormFields(uri).single().value)
            val filled = tools.fillForm(uri, "", mapOf("name" to "Updated")).also { outputs += it }
            assertEquals("Updated", tools.supportedFormFields(Uri.fromFile(filled)).single().value)
            val ink = tools.signInk(Uri.fromFile(filled), "", 2, listOf(listOf(
                PdfTools.InkPoint(.1f, .1f), PdfTools.InkPoint(.9f, .9f)
            ))).also { outputs += it }
            PDDocument.load(ink).use { doc ->
                assertEquals(2, doc.numberOfPages)
                assertTrue(doc.getPage(1).hasContents())
                assertTrue(doc.signatureDictionaries.isEmpty())
            }
            assertEquals(2, tools.printPageCount(Uri.fromFile(ink), ""))
            val subset = tools.printCopy(Uri.fromFile(ink), "", listOf(1)).also { outputs += it }
            PDDocument.load(subset).use { doc ->
                assertEquals(1, doc.numberOfPages)
                assertEquals(PDRectangle.A5.width, doc.getPage(0).mediaBox.width, .01f)
            }
            assertArrayEquals(original, input.readBytes())
        } finally {
            outputs.forEach(File::delete)
            input.delete()
        }
    }
}
