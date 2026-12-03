package pro.veor.phantompdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class LibraryMigrationDeviceTest {
    @Test fun legacyPdfAndReaderStateRemainReadable() = runBlocking {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val context=instrumentation.targetContext
        val sample=instrumentation.context.assets.open("text-selection.pdf").use { it.readBytes() }
        val id=MessageDigest.getInstance("SHA-256").digest(sample).joinToString("") { "%02x".format(it) }
        val file=File(File(context.filesDir,"documents").apply { mkdirs() },"$id.pdf")
        val prefs=context.getSharedPreferences("pdf",android.content.Context.MODE_PRIVATE)
        val oldDocs=prefs.getString("docs",null)
        val oldFavorites=prefs.getStringSet("favorites",null)?.toSet()
        val oldZoom=prefs.getFloat("zoom:$id",1f)
        val original=file.takeIf(File::isFile)?.readBytes()
        try {
            file.writeBytes(sample)
            val legacy=JSONObject().put("id",id).put("name","Old PDF.pdf").put("page",0)
                .put("total",1).put("marks",JSONArray().put(0)).put("opened",1000)
            assertTrue(prefs.edit().putString("docs",JSONArray().put(legacy).toString())
                .putStringSet("favorites",setOf(id)).putFloat("zoom:$id",2f).commit())
            val store=Store(context)
            val document=store.documents.single()
            assertEquals("pdf",document.format)
            assertFalse(document.encrypted)
            assertEquals("Old PDF.pdf",document.name)
            assertEquals(setOf(0),document.marks)
            assertTrue(id in store.favorites)
            assertEquals(2f,store.readerZoom(id),.001f)
            assertArrayEquals(sample,store.file(document).readBytes())
            assertNotNull(store.preview(id))
        } finally {
            if(original!=null) file.writeBytes(original) else file.delete()
            prefs.edit().putString("docs",oldDocs).putStringSet("favorites",oldFavorites)
                .putFloat("zoom:$id",oldZoom).commit()
        }
    }
}
