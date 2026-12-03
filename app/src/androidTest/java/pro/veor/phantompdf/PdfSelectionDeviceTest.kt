package pro.veor.phantompdf

import android.content.ClipboardManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.infomaniak.lib.pdfview.PDFView
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PdfSelectionDeviceTest {
    @Test fun longPressDragAcrossLinesAndCopy() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val file = File(context.cacheDir, "text-selection.pdf")
        instrumentation.context.assets.open("text-selection.pdf").use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        lateinit var store: Store
        var trim = true
        instrumentation.runOnMainSync {
            store = Store(context)
            trim = store.trimWhiteMargins
            store.updateTrimWhiteMargins(false)
        }
        val doc = runBlocking { store.import(android.net.Uri.fromFile(file)) }.copy(name = "text-selection.pdf")
        instrumentation.runOnMainSync { store.upsert(doc) }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val item = device.wait(Until.findObject(By.text("text-selection.pdf")), 12000)
                assertNotNull(item)
                item.click()
                fun findPdf(view: View): PDFView? {
                    if (view is PDFView) return view
                    if (view is ViewGroup) for (i in 0 until view.childCount) {
                        findPdf(view.getChildAt(i))?.let { return it }
                    }
                    return null
                }
                var loaded = false
                for (attempt in 0 until 40) {
                    scenario.onActivity { a ->
                        val pdf = findPdf(a.window.decorView)
                        loaded = pdf != null && !pdf.isRecycled && pdf.pageCount == 1
                    }
                    if (loaded) break
                    Thread.sleep(250)
                }
                assertTrue("PDF did not load", loaded)
                Thread.sleep(800)
                var startX = 0f; var startY = 0f; var endX = 0f; var endY = 0f
                scenario.onActivity { a ->
                    val pdf = checkNotNull(findPdf(a.window.decorView))
                    assertTrue("Text selection disabled", pdf.isTextSelectionEnabled)
                    val pos = IntArray(2); pdf.getLocationOnScreen(pos)
                    val page = pdf.getPageSize(0)
                    val scale = page.width / 400f * pdf.zoom
                    val left = pos[0] + pdf.currentXOffset
                    val top = pos[1] + pdf.currentYOffset
                    startX = left + 69f * scale
                    startY = top + 162f * scale
                    endX = left + 144f * scale
                    endY = top + 202f * scale
                }
                val down = SystemClock.uptimeMillis()
                fun pointer(action: Int, x: Float, y: Float) {
                    MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0).apply {
                        source = InputDevice.SOURCE_TOUCHSCREEN
                    }.also { event -> try { instrumentation.sendPointerSync(event) } finally { event.recycle() } }
                }
                pointer(MotionEvent.ACTION_DOWN, startX, startY)
                SystemClock.sleep(700)
                for (i in 1..12) {
                    pointer(MotionEvent.ACTION_MOVE, startX+(endX-startX)*i/12f, startY+(endY-startY)*i/12f)
                    SystemClock.sleep(20)
                }
                pointer(MotionEvent.ACTION_UP, endX, endY)
                var selected = ""
                scenario.onActivity { a ->
                    selected = checkNotNull(findPdf(a.window.decorView)).selectedText
                }
                assertTrue("Expected both lines to be highlighted, got: $selected", selected.contains("lpha") && selected.contains("Beta"))
                val copy = device.wait(Until.findObject(By.text("Копировать")), 8000)
                assertNotNull("Copy action is missing", copy)
                copy.click()
                scenario.onActivity { a ->
                    val clipboard = a.getSystemService(ClipboardManager::class.java)
                    assertEquals(selected, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
                }
            }
        } finally {
            instrumentation.runOnMainSync {
                val current = Store(context)
                current.documents.firstOrNull { it.id == doc.id }?.let(current::remove)
                current.updateTrimWhiteMargins(trim)
            }
            file.delete()
        }
    }
}
