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

/** Screenshots of real app UI and synthetic, clearly fictional documents only. */
@RunWith(AndroidJUnit4::class)
class StoreScreenshotDeviceTest {
    @Test fun captureActualStoreScreens() {
        if (InstrumentationRegistry.getArguments().getString("storeScreenshots") != "true") return
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val context=instrumentation.targetContext
        val device=UiDevice.getInstance(instrumentation)
        // Scanner now opens camera immediately; grant its runtime permission on the
        // test device so a system dialog cannot cover the actual screenshot.
        if(context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_ANY)){
            device.executeShellCommand("pm grant ${context.packageName} android.permission.CAMERA")
            assertEquals(android.content.pm.PackageManager.PERMISSION_GRANTED,
                context.checkSelfPermission(android.Manifest.permission.CAMERA))
        }
        val output=File(checkNotNull(context.getExternalFilesDir(null)),"store-screenshots").apply { mkdirs() }
        lateinit var store: Store
        lateinit var notes: NotesStore
        instrumentation.runOnMainSync {
            store=Store(context)
            notes=NotesStore(context)
            store.setThemeMode("light")
        }
        val docs=mutableListOf<Document>()
        val noteIds=mutableListOf<String>()
        val fixtures = listOf(
            "План проекта.pdf" to "ПЛАН ПРОЕКТА\n\n01. Подготовка материалов\n02. Анализ требований\n03. Разработка\n04. Проверка результата\n\nСроки и задачи\nУточнить документы и согласовать следующий этап.",
            "Отчёт за месяц.pdf" to "ОТЧЁТ ЗА МЕСЯЦ\n\nИтоги работы\nПодготовлены документы и обработаны материалы.\n\nСледующий этап\nСистематизация информации.",
            "Инструкция.pdf" to "ИНСТРУКЦИЯ\n\n1. Откройте документ.\n2. Ознакомьтесь с содержанием.\n3. Сохраните нужные страницы."
        )
        try {
            fixtures.forEach { (name, text) ->
                val temp=File(context.cacheDir,name)
                writeNotePdf(temp,text)
                val doc=runBlocking { store.import(Uri.fromFile(temp)) }
                docs+=doc
                instrumentation.runOnMainSync { store.upsert(doc) }
                temp.delete()
            }
            instrumentation.runOnMainSync {
                val samples=listOf("План на неделю\nПроверить документы и сохранить важные файлы.", "Список задач\nСобрать материалы. Подготовить отчёт.")
                samples.forEach { value -> val note=Note(text=value); notes.save(note); noteIds+=note.id }
            }
            fun click(text:String) {
                val deadline=android.os.SystemClock.elapsedRealtime()+15000
                while (android.os.SystemClock.elapsedRealtime()<deadline) {
                    device.waitForIdle()
                    try {
                        val node=device.findObject(By.text(text))
                        if (node!=null) {
                            val bounds=node.visibleBounds
                            if (!bounds.isEmpty && device.click(bounds.centerX(),bounds.centerY())) {
                                device.waitForIdle()
                                Thread.sleep(600)
                                return
                            }
                        }
                    } catch (_: androidx.test.uiautomator.StaleObjectException) {
                        // Compose may replace the accessibility node during navigation.
                    }
                    Thread.sleep(200)
                }
                fail("Missing or unstable screen element: $text")
            }
            fun capture(name:String) {
                device.waitForIdle()
                // ATD images can report successful capture of a completely black frame.
                // Reject blank or nearly uniform frames before they can reach the catalog.
                val file=File(output,name+".png")
                Thread.sleep(700)
                assertTrue("Screenshot failed: $name", device.takeScreenshot(file))
                val bitmap=checkNotNull(android.graphics.BitmapFactory.decodeFile(file.absolutePath))
                try {
                    val colors=mutableSetOf<Int>()
                    for(y in 0 until bitmap.height step 11)
                        for(x in 0 until bitmap.width step 11) colors+=bitmap.getPixel(x,y)
                    assertTrue("Blank or uniform screenshot: $name (${colors.size} sampled colors)",colors.size>=24)
                } finally { bitmap.recycle() }
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                assertTrue(device.wait(Until.hasObject(By.text("План проекта.pdf")),12000))
                capture("01-library")
                click("План проекта.pdf")
                Thread.sleep(1500)
                capture("02-reader")
                device.pressBack()
                click("PDF-инструменты")
                capture("03-pdf-tools")
                device.pressBack()
                click("Сканер")
                assertTrue("Gallery must be available without opening a second screen",
                    device.wait(Until.hasObject(By.text("Из галереи")),12000))
                if(context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_ANY)) {
                    assertTrue("Scanner must open directly in camera mode",
                        device.wait(Until.hasObject(By.text("Сканирование")),12000))
                    val galleryIntent=android.content.Intent(android.content.Intent.ACTION_GET_CONTENT).setType("image/*")
                        .addCategory(android.content.Intent.CATEGORY_OPENABLE)
                    if(galleryIntent.resolveActivity(context.packageManager)!=null){
                        click("Из галереи")
                        assertTrue("Gallery must open",device.wait(Until.gone(By.text("Сканирование")),12000))
                        device.pressBack()
                        assertTrue("Cancelling gallery must return to camera mode",
                            device.wait(Until.hasObject(By.text("Сканирование")),12000))
                        assertTrue(device.wait(Until.hasObject(By.text("Из галереи")),12000))
                    }
                }
                capture("04-scanner")
                device.pressBack()
                click("Заметки")
                capture("05-notes")
            }
        } finally {
            instrumentation.runOnMainSync {
                val current=Store(context)
                docs.forEach { doc -> current.documents.firstOrNull{it.id==doc.id}?.let(current::remove) }
                val currentNotes=NotesStore(context)
                noteIds.forEach(currentNotes::delete)
            }
        }
    }
}
