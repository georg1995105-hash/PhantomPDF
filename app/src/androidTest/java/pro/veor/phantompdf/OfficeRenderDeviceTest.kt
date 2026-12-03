package pro.veor.phantompdf

import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class OfficeRenderDeviceTest {
    @Test fun opensAndPaintsRealOfficeDocumentWithNetworkBlocked() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val context=instrumentation.targetContext
        val fixture=File(context.cacheDir,"office-smoke.docx")
        instrumentation.context.assets.open("office-smoke.docx").use { input ->
            fixture.outputStream().use { input.copyTo(it) }
        }
        lateinit var store: Store
        instrumentation.runOnMainSync { store=Store(context) }
        val doc=runBlocking { store.import(Uri.fromFile(fixture)) }
        assertEquals("OFFICE",doc.format)
        instrumentation.runOnMainSync { store.upsert(doc) }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val device=UiDevice.getInstance(instrumentation)
                val item=device.wait(Until.findObject(By.text("office-smoke.docx")),12000)
                assertNotNull("Office file missing in library",item)
                item.click()
                fun find(view: View): WebView? {
                    if(view is WebView) return view
                    if(view is ViewGroup) for(i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
                    return null
                }
                var passed=false
                var last="no web view"
                val probe="""
                    (function() {
                        var controls=document.getElementById('controls');
                        var status=document.getElementById('status');
                        if(!controls||controls.hidden) return status ? status.textContent : 'loading';
                        var all=document.querySelectorAll('canvas');
                        for(var j=0;j<all.length;j++){
                            var c=all[j];
                            if(c.width<8||c.height<8) continue;
                            var data=c.getContext('2d').getImageData(0,0,c.width,c.height).data;
                            var dark=0;
                            for(var i=0;i<data.length;i+=4){
                                if(data[i+3]&&data[i]<190&&data[i+1]<190&&data[i+2]<190&&++dark>20) return 'rendered';
                            }
                        }
                        return 'blank';
                    })()
                """.trimIndent()
                for(attempt in 0 until 60) {
                    val latch=CountDownLatch(1)
                    scenario.onActivity { activity ->
                        val web=find(activity.window.decorView)
                        if(web==null) latch.countDown()
                        else {
                            assertTrue("WebView network not blocked",web.settings.blockNetworkLoads)
                            assertFalse(web.settings.allowFileAccess)
                            assertFalse(web.settings.allowContentAccess)
                            web.evaluateJavascript(probe) { result -> last=result; latch.countDown() }
                        }
                    }
                    latch.await(1,TimeUnit.SECONDS)
                    if(last=="\"rendered\""){passed=true; break}
                    Thread.sleep(500)
                }
                assertTrue("Office document failed to paint: $last",passed)
            }
        } finally {
            instrumentation.runOnMainSync { Store(context).documents.firstOrNull { it.id==doc.id }?.let { Store(context).remove(it) } }
            fixture.delete()
        }
    }
}
