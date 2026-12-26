package pro.veor.phantompdf

import android.net.Uri
import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import androidx.core.content.FileProvider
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
            store.setThemeMode("modern")
            store.updateTrimWhiteMargins(false)
        }
        val docs=mutableListOf<Document>()
        val noteIds=mutableListOf<String>()
        val fixtures = listOf(
            Triple("Проект — план работ.pdf","ПЛАН ПРОЕКТА",4),
            Triple("Отчёт за месяц.pdf","ЕЖЕМЕСЯЧНЫЙ ОТЧЁТ",3),
            Triple("Договор — образец.pdf","ДОГОВОР · ОБРАЗЕЦ",2)
        )
        val scanInput=File(File(context.cacheDir,"scanner").apply{mkdirs()},"store-sample.jpg")
        try {
            fixtures.forEach { (name, title, count) ->
                val temp=File(context.cacheDir,name)
                writeDemoPdf(temp,title,count)
                val doc=runBlocking { store.import(Uri.fromFile(temp)) }
                docs+=doc
                instrumentation.runOnMainSync { store.upsert(doc) }
                temp.delete()
            }
            instrumentation.runOnMainSync {
                store.toggleFavorite(docs[0].id)
                val samples=listOf(
                    "Идеи для проекта\nУточнить дизайн и подготовить презентацию.",
                    "Рабочая встреча\nСогласовать план работ и сроки.",
                    "План на неделю\nПроверить документы\nОтправить отчёт\nПодготовить материалы",
                    "Важные документы\nДоговор, отчёт и проект — всё под рукой."
                )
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
                assertTrue(device.wait(Until.hasObject(By.text(fixtures[0].first)),12000))
                assertEquals("Screenshot configuration", "ru",context.resources.configuration.locales[0].language)
                val month=java.text.SimpleDateFormat("MMM",java.util.Locale.forLanguageTag("ru-RU")).format(java.util.Date()).trimEnd('.').take(3)
                assertTrue("Russian date missing from document metadata",device.wait(Until.hasObject(By.textContains(month)),6000))
                capture("01-library")
                click("Избранное")
                assertTrue(device.wait(Until.hasObject(By.text(fixtures[0].first)),6000))
                assertTrue(device.wait(Until.gone(By.text(fixtures[1].first)),6000))
                click("Все")
                assertTrue(device.wait(Until.hasObject(By.text(fixtures[1].first)),6000))
                click(fixtures[0].first)
                Thread.sleep(1800)
                device.click(device.displayWidth/2,device.displayHeight/2)
                assertTrue("Reader toolbar not visible",device.wait(Until.hasObject(By.desc("Увеличить масштаб")),8000))
                capture("02-reader")
                device.pressBack()
                assertTrue("Return to library before opening tools",device.wait(Until.hasObject(By.text("Открыть PDF")),10000))
                click("Инструменты")
                assertTrue("Tools landing screen",device.wait(Until.hasObject(By.text("Управление PDF")),10000))
                fun tileBounds(text:String):android.graphics.Rect {
                    fun diagnostics():String {
                        val bytes=java.io.ByteArrayOutputStream()
                        device.dumpWindowHierarchy(bytes)
                        return bytes.toString("UTF-8").take(26000)
                    }
                    val node=device.wait(Until.findObject(By.text(text)),10000)
                        ?: error("Missing tool label '$text': "+diagnostics())
                    return (generateSequence(node){it.parent}.firstOrNull { it.isClickable }
                        ?: error("Missing clickable surface for '$text': "+diagnostics())).visibleBounds
                }
                val left=tileBounds("Организовать страницы");val right=tileBounds("Сохранить открытый PDF")
                assertEquals("Tools row: tops",left.top,right.top)
                assertEquals("Tools row: bottoms",left.bottom,right.bottom)
                capture("03-pdf-tools")
                for(label in listOf("Объединить PDF","Разделить PDF","Организовать страницы","Сохранить открытый PDF","Заполнить форму","Подписать от руки","Установить пароль","Печать PDF")) {
                    click(label)
                    assertTrue(device.wait(Until.hasObject(By.text(if(label=="Объединить PDF") "Выбрать PDF-файлы" else "Выбрать PDF")),6000))
                    device.pressBack()
                    assertTrue(device.wait(Until.hasObject(By.text("Управление PDF")),6000))
                }
                device.pressBack()
                click("Сканер")
                assertTrue(device.wait(Until.hasObject(By.text("Из галереи")),12000))
                assertTrue("Real CameraX capture was never ready", device.wait(Until.hasObject(By.desc("Снять").enabled(true)),20000))
                for(label in listOf("Документы","Инструменты","Заметки"))
                    assertTrue("Idle scanner lost its bottom tab: "+label,device.wait(Until.hasObject(By.text(label)),6000))
                capture("04a-scanner-live")
                click("Инструменты")
                assertTrue(device.wait(Until.hasObject(By.text("Управление PDF")),6000))
                click("Сканер")
                assertTrue(device.wait(Until.hasObject(By.desc("Снять").enabled(true)),20000))
                // Feed a fictional photographed document through the real gallery
                // import contract. No screenshots are fabricated or composited.
                writeDemoPhoto(scanInput)
                val uri=FileProvider.getUriForFile(context,context.packageName+".updates",scanInput)
                val result=Intent().setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val filter=IntentFilter(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    addDataType("image/*")
                }
                val monitor=instrumentation.addMonitor(filter,Instrumentation.ActivityResult(Activity.RESULT_OK,result),true)
                try {
                    click("Из галереи")
                    assertTrue("Imported scan editor not visible",device.wait(Until.hasObject(By.text("Границы")),15000))
                    assertTrue(device.wait(Until.hasObject(By.text("Сохранить PDF · 1 стр.")),10000))
                    capture("04-scanner")
                } finally { instrumentation.removeMonitor(monitor) }
                device.pressBack()
                click("Закрыть")
                click("Заметки")
                capture("05-notes")
                click("Идеи для проекта")
                assertTrue(device.wait(Until.hasObject(By.text("Заметка")),8000))
                device.pressBack()
                assertTrue(device.wait(Until.hasObject(By.text("Новая заметка")),8000))
                device.pressBack()
                click("Выбрать")
                click(fixtures[0].first)
                click(fixtures[1].first)
                assertTrue(device.wait(Until.hasObject(By.text("Выбрано: 2")),8000))
                capture("06-selection")
                device.pressBack()
                try {
                    device.setOrientationNatural()
                    device.executeShellCommand("wm size 1200x1920")
                    device.executeShellCommand("wm density 240")
                    assertTrue(device.wait(Until.hasObject(By.text(fixtures[0].first)),15000))
                    device.waitForIdle()
                    assertTrue("Portrait tablet expected",device.displayWidth < device.displayHeight)
                    capture("07-tablet-portrait")
                    device.setOrientationLeft()
                    device.waitForIdle()
                    assertTrue(device.wait(Until.hasObject(By.text(fixtures[0].first)),15000))
                    assertTrue("Landscape tablet expected",device.displayWidth > device.displayHeight)
                    capture("08-tablet-wide")
                } finally {
                    device.setOrientationNatural()
                    device.executeShellCommand("wm size 1080x1920")
                    device.executeShellCommand("wm density 420")
                    device.unfreezeRotation()
                }
            }
        } finally {
            scanInput.delete()
            instrumentation.runOnMainSync {
                val current=Store(context)
                docs.forEach { doc -> current.documents.firstOrNull{it.id==doc.id}?.let(current::remove) }
                val currentNotes=NotesStore(context)
                noteIds.forEach(currentNotes::delete)
            }
        }
    }
}

private fun drawDemoPage(canvas:Canvas,title:String,page:Int,total:Int) {
    val p=Paint(Paint.ANTI_ALIAS_FLAG)
    fun fill(color:Int,left:Float,top:Float,right:Float,bottom:Float){
        p.color=color;p.style=Paint.Style.FILL;canvas.drawRect(left,top,right,bottom,p)
    }
    fun text(value:String,x:Float,y:Float,size:Float,color:Int,bold:Boolean=false){
        p.color=color;p.textSize=size
        p.typeface=if(bold)Typeface.create("sans-serif",Typeface.BOLD) else Typeface.create("sans-serif",Typeface.NORMAL)
        canvas.drawText(value,x,y,p)
    }
    val navy=Color.rgb(24,42,65);val muted=Color.rgb(87,106,130);val blue=Color.rgb(49,94,155)
    canvas.drawColor(Color.WHITE)
    fill(navy,0f,0f,595f,146f)
    text("NORTH / STUDIO",40f,38f,13f,Color.rgb(168,197,235),true)
    text(title,40f,88f,25f,Color.WHITE,true)
    text("Декабрь 2026 • Рабочие материалы",40f,116f,12f,Color.rgb(199,213,231))
    text("01   ОБЗОР",40f,184f,15f,blue,true)
    text("Ключевые задачи и сроки проекта",40f,211f,17f,navy,true)
    val rows=listOf("Подготовка материалов" to "Готово","Анализ требований" to "Готово","Разработка решения" to "В работе","Согласование результата" to "12 дек.")
    fill(Color.rgb(238,242,249),40f,237f,555f,272f)
    text("ЭТАП",54f,260f,11f,muted,true);text("СТАТУС",411f,260f,11f,muted,true)
    rows.forEachIndexed { i,(name,status) ->
        val y=272f+i*46
        fill(if(i%2==0)Color.rgb(248,250,253) else Color.WHITE,40f,y,555f,y+46)
        text("0${i+1}",54f,y+28,12f,blue,true)
        text(name,85f,y+28,13f,navy)
        text(status,411f,y+28,12f,if(i<2)Color.rgb(34,121,94) else blue,true)
    }
    text("02   СЛЕДУЮЩИЕ ШАГИ",40f,504f,15f,blue,true)
    listOf("Утвердить итоговый вариант документа.","Подготовить материалы к рабочей встрече.","Согласовать сроки и распределение задач.").forEachIndexed{i,v->
        fill(blue,42f,531f+i*31,47f,536f+i*31);text(v,60f,540f+i*31,13f,navy)
    }
    fill(Color.rgb(235,241,249),40f,653f,555f,725f)
    text("Результат этапа",56f,679f,15f,navy,true)
    text("Систематизированные материалы и готовый план.",56f,704f,12f,muted)
    fill(Color.rgb(225,231,240),40f,773f,555f,774f)
    text("Образец документа • PDF Pro",40f,800f,11f,muted)
    text("$page / $total",510f,800f,11f,muted)
}
private fun writeDemoPdf(file:File,title:String,count:Int) {
    val pdf=PdfDocument()
    try {
        repeat(count) { index ->
            val page=pdf.startPage(PdfDocument.PageInfo.Builder(595,842,index+1).create())
            drawDemoPage(page.canvas,title,index+1,count)
            pdf.finishPage(page)
        }
        file.outputStream().use(pdf::writeTo)
    } finally { pdf.close() }
}
private fun writeDemoPhoto(file:File) {
    val paper=Bitmap.createBitmap(595,842,Bitmap.Config.ARGB_8888)
    Canvas(paper).apply {
        drawColor(Color.WHITE)
        translate(18f,18f)
        scale(559f/595f,806f/842f)
        drawDemoPage(this,"ПЛАН ПРОЕКТА",1,1)
    }
    val photo=Bitmap.createBitmap(1000,1300,Bitmap.Config.ARGB_8888)
    try {
        val canvas=Canvas(photo)
        canvas.drawColor(Color.rgb(57,65,76))
        val matrix=Matrix()
        check(matrix.setPolyToPoly(floatArrayOf(0f,0f,595f,0f,595f,842f,0f,842f),0,
            floatArrayOf(154f,132f,879f,196f,829f,1170f,98f,1107f),0,4))
        canvas.drawBitmap(paper,matrix,Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        file.outputStream().use { check(photo.compress(Bitmap.CompressFormat.JPEG,96,it)) }
    } finally { paper.recycle();photo.recycle() }
}
