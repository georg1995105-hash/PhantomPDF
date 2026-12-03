package pro.veor.phantompdf

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ScannerDeviceTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun correctPerspectiveFilterRotateAndExport() = runBlocking {
        val source=File.createTempFile("scanner-photo-",".png",context.cacheDir)
        val output=File.createTempFile("scanner-document-",".pdf",context.cacheDir)
        val image=File.createTempFile("scanner-image-",".png",context.cacheDir)
        val corners=listOf(ScanPoint(.14f,.12f),ScanPoint(.86f,.20f),ScanPoint(.91f,.84f),ScanPoint(.09f,.91f))
        try {
            val bitmap=Bitmap.createBitmap(200,240,Bitmap.Config.ARGB_8888)
            try {
                val canvas=Canvas(bitmap)
                canvas.drawColor(Color.rgb(20,20,20))
                val polygon=Path().apply {
                    moveTo(corners[0].x*200,corners[0].y*240)
                    corners.drop(1).forEach{lineTo(it.x*200,it.y*240)}
                    close()
                }
                val paint=Paint().apply{color=Color.rgb(150,200,230)}
                canvas.drawPath(polygon,paint)
                paint.color=Color.BLACK
                canvas.drawRect(80f,110f,120f,130f,paint)
                source.outputStream().use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}
            }finally{bitmap.recycle()}
            val original=source.readBytes()
            val page=ScanPage(source,corners,ScanFilter.ORIGINAL)
            val crop=correctedScan(page,500)
            val w=crop.width;val h=crop.height
            try {
                assertTrue(w in 145..180)
                assertTrue(h in 180..200)
                assertEquals(Color.BLACK,crop.getPixel(w/2,h/2))
                assertTrue(Color.blue(crop.getPixel(w/4,h/4))>180)
            }finally{crop.recycle()}
            val gray=page.copy(filter=ScanFilter.GRAY,rotation=90)
            val rotated=correctedScan(gray,500)
            try {
                assertEquals(h,rotated.width)
                assertEquals(w,rotated.height)
                val pixel=rotated.getPixel(rotated.width/4,rotated.height/4)
                assertEquals(Color.red(pixel),Color.green(pixel))
                assertEquals(Color.green(pixel),Color.blue(pixel))
                assertTrue(Color.red(pixel)>100)
            }finally{rotated.recycle()}
            image.outputStream().use{writeScannedImage(gray,"image/png",it)}
            val saved=BitmapFactory.decodeFile(image.path)
            assertNotNull(saved)
            saved!!.let{try{assertEquals(h,it.width);assertEquals(w,it.height)}finally{it.recycle()}}
            output.outputStream().use{writeScannedPdf(listOf(page,gray),it)}
            val renderer=PdfRenderer(ParcelFileDescriptor.open(output,ParcelFileDescriptor.MODE_READ_ONLY))
            try {
                assertEquals(2,renderer.pageCount)
                renderer.openPage(0).use{first ->
                    assertTrue(first.height>first.width)
                    val rendered=Bitmap.createBitmap(180,220,Bitmap.Config.ARGB_8888)
                    try{
                        first.render(rendered,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        assertTrue("Central ink should remain dark",Color.red(rendered.getPixel(90,110))<35)
                    }finally{rendered.recycle()}
                }
                renderer.openPage(1).use{second ->assertTrue(second.width>second.height)}
            } finally {renderer.close()}
            assertArrayEquals(original,source.readBytes())
        }finally {
            source.delete();output.delete();image.delete()
        }
    }
}
