package pro.veor.phantompdf

import android.content.Context
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.core.app.ActivityScenario
import kotlinx.coroutines.runBlocking
import com.infomaniak.lib.pdfview.PDFView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class NotesDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)

    @Test fun storageRoundTripAndMerge() {
        instrumentation.runOnMainSync {
            val store = NotesStore(context)
            val id = UUID.randomUUID().toString()
            val note = Note(id = id, text = "{\"nested\":[1,true,null]}", created = 1000, modified = 2000, pinned = true)
            store.save(note)
            try {
                val reopened = NotesStore(context)
                assertEquals(note, reopened.notes.first { it.id == id })
                val backup = NoteBackup.decode(reopened.export())
                assertTrue(backup.contains(note))
                assertEquals(0, reopened.import(listOf(note)).added)
                assertEquals(1, reopened.import(listOf(note.copy(text = "different"))).conflicts)
                assertEquals(note, reopened.notes.first { it.id == id })
                val before = reopened.notes.size
                reopened.save(Note(text = " "))
                assertEquals(before, reopened.notes.size)
                assertTrue(runCatching { NoteBackup.decode("{\"format\":\"phantom-notes\",\"version\":1,\"notes\":[{}]}") }.isFailure)
            } finally { NotesStore(context).delete(id) }
        }
    }

    @Test fun exportPdfProducesReadableMultiplePages() {
        val file = java.io.File.createTempFile("note-test-", ".pdf", context.cacheDir)
        try {
            writeNotePdf(file, (1..220).joinToString("\n") { "Строка $it — Phantom PDF" })
            val descriptor = android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
            android.graphics.pdf.PdfRenderer(descriptor).use { renderer ->
                assertTrue(renderer.pageCount > 1)
                renderer.openPage(0).use { page ->
                    val bitmap = android.graphics.Bitmap.createBitmap(page.width, page.height, android.graphics.Bitmap.Config.ARGB_8888)
                    try {
                        page.render(bitmap, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        assertTrue(bitmap.width > 0)
                    } finally { bitmap.recycle() }
                }
            }
        } finally { file.delete() }
    }

    @Test fun pdfInternalLinkNavigatesToDestination() {
        val temp = java.io.File(context.cacheDir, "internal-link.pdf")
        instrumentation.context.assets.open("internal-link.pdf").use { input -> temp.outputStream().use { input.copyTo(it) } }
        lateinit var store: Store
        instrumentation.runOnMainSync { store = Store(context) }
        val doc = runBlocking { store.import(android.net.Uri.fromFile(temp)) }.copy(name = "internal-link.pdf")
        instrumentation.runOnMainSync { store.upsert(doc) }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                val target = device.wait(Until.findObject(By.text("internal-link.pdf")), 12000)
                assertNotNull(target)
                target.click()
                fun findPdf(view: android.view.View): PDFView? {
                    if (view is PDFView) return view
                    if (view is android.view.ViewGroup) {
                        for (i in 0 until view.childCount) findPdf(view.getChildAt(i))?.let { return it }
                    }
                    return null
                }
                fun waitPdfPage(expected: Int): Boolean {
                    repeat(40) {
                        var found = false
                        activity.onActivity { a ->
                            val pdf = findPdf(a.window.decorView)
                            found = pdf != null && !pdf.isRecycled && pdf.pageCount == 2 && pdf.currentPage == expected
                        }
                        if (found) return true
                        Thread.sleep(250)
                    }
                    return false
                }
                assertTrue("PDF did not load", waitPdfPage(0))
                Thread.sleep(700)
                var x = 0; var y = 0
                activity.onActivity { a ->
                    val pdf = checkNotNull(findPdf(a.window.decorView))
                    val location = IntArray(2); pdf.getLocationOnScreen(location)
                    x = location[0] + pdf.width / 2
                    y = location[1] + pdf.height / 2
                }
                device.click(x, y)
                assertTrue("Internal PDF link did not navigate", waitPdfPage(1))
            }
        } finally {
            instrumentation.runOnMainSync { Store(context).documents.firstOrNull { it.id == doc.id }?.let { Store(context).remove(it) } }
            temp.delete()
        }
    }

    @Test fun createEditReopenAndDeleteThroughUi() {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        fun click(text: String) {
            val target = device.wait(Until.findObject(By.text(text)), 12000)
            assertNotNull("Missing UI: $text", target)
            target.click()
        }
        click("Заметки")
        click("Новая заметка")
        val editor = device.wait(Until.findObject(By.clazz("android.widget.EditText").focused(true)), 12000)
        assertNotNull(editor)
        val value = "{\"hello\":true,\"number\":123}"
        editor.text = value
        device.waitForIdle()
        assertTrue(device.wait(Until.hasObject(By.text("✓ Корректный JSON")), 10000))
        click("Форматировать")
        device.pressBack() // dismiss IME if open
        if (device.hasObject(By.textContains("Готово"))) device.findObject(By.textContains("Готово")).click()
        assertTrue(device.wait(Until.hasObject(By.text("Заметки")),10000))
        val saved = NotesStore(context).notes.first { it.text.contains("\"hello\"") }
        assertTrue(saved.text.contains("\n"))
        assertTrue(saved.text.contains("123"))
        instrumentation.runOnMainSync { NotesStore(context).delete(saved.id) }
    }
}
