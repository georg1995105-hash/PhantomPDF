package pro.veor.phantompdf

import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class LibrarySelectionDeviceTest {
    @Test fun selectMultipleUndoAndPersistConfirmedDeletion() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val context=instrumentation.targetContext
        val device=UiDevice.getInstance(instrumentation)
        lateinit var store:Store
        instrumentation.runOnMainSync { store=Store(context) }
        val originals=mutableListOf<File>()
        val docs=mutableListOf<Document>()
        fun click(label:String) {
            val deadline=android.os.SystemClock.elapsedRealtime()+12000
            while(android.os.SystemClock.elapsedRealtime()<deadline) {
                try {
                    val node=device.findObject(By.text(label))
                    if(node!=null) {
                        val bounds=node.visibleBounds
                        if(!bounds.isEmpty&&device.click(bounds.centerX(),bounds.centerY())) {
                            Thread.sleep(400)
                            return
                        }
                    }
                } catch(_:androidx.test.uiautomator.StaleObjectException) {}
                Thread.sleep(150)
            }
            fail("Missing: $label")
        }
        try {
            repeat(2) { index ->
                val name="Тест выбора ${index+1}.pdf"
                val file=File(context.cacheDir,name)
                originals+=file
                writeNotePdf(file,"Library selection fixture ${index+1}")
                val doc=runBlocking { store.import(Uri.fromFile(file)) }
                docs+=doc
                instrumentation.runOnMainSync { store.upsert(doc);store.toggleFavorite(doc.id) }
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                assertTrue(device.wait(Until.hasObject(By.text(docs[0].name)),12000))
                click("Выбрать")
                click(docs[0].name)
                click(docs[1].name)
                assertTrue(device.wait(Until.hasObject(By.text("Выбрано: 2")),5000))
                click("Удалить (2)")
                click("Отмена")
                assertTrue(device.wait(Until.hasObject(By.text("Выбрано: 2")),5000))
                click("Удалить (2)")
                click("Удалить")
                assertTrue(device.wait(Until.gone(By.text(docs[0].name)),5000))
                click("Отменить")
                assertTrue(device.wait(Until.hasObject(By.text(docs[0].name)),5000))
                click("Выбрать")
                click(docs[0].name)
                click(docs[1].name)
                click("Удалить (2)")
                click("Удалить")
                assertTrue(device.wait(Until.gone(By.text(docs[1].name)),5000))
                // Leaving the library while Undo is visible must not restore deleted documents.
                click("Заметки")
                device.pressBack()
                assertTrue(device.wait(Until.hasObject(By.text("Документы")),10000))
                assertTrue(device.wait(Until.gone(By.text(docs[0].name)),5000))
                assertTrue(device.wait(Until.gone(By.text(docs[1].name)),5000))
            }
            instrumentation.runOnMainSync {
                val reloaded=Store(context)
                docs.forEach {
                    assertTrue(reloaded.documents.none { d -> d.id==it.id })
                    assertFalse(it.id in reloaded.favorites)
                    assertFalse(reloaded.file(it).exists())
                }
            }
            assertTrue(originals.all(File::isFile))
        } finally {
            instrumentation.runOnMainSync {
                val reloaded=Store(context)
                docs.forEach(reloaded::remove)
            }
            originals.forEach { it.delete() }
        }
    }
}
