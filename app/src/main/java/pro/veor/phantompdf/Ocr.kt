package pro.veor.phantompdf

import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.googlecode.tesseract.android.TessBaseAPI
import kotlinx.coroutines.*
import java.io.File

private object LocalOcr {
    @Synchronized fun recognize(context: Context, file: File, page: Int): String {
        val root=File(context.filesDir,"ocr-v1")
        val data=File(root,"tessdata").apply { mkdirs() }
        for(language in listOf("eng","rus")) {
            val model=File(data,"$language.traineddata")
            if(!model.isFile) {
                val tmp=File(data,"$language.tmp")
                try {
                    context.assets.open("tessdata/$language.traineddata").use { input -> tmp.outputStream().use { input.copyTo(it) } }
                    check(tmp.renameTo(model))
                } finally { tmp.delete() }
            }
        }
        val tess=TessBaseAPI()
        try {
            check(tess.init(root.absolutePath,"rus+eng")) { "OCR initialization failed" }
            PdfPreviewSession(file).use { renderer ->
                val bitmap=renderer.render(page,2000)
                try { tess.setImage(bitmap);return tess.getUTF8Text().orEmpty() }
                finally { bitmap.recycle() }
            }
        } finally { tess.recycle() }
    }
}

@Composable
fun RecognizePage(store:Store,doc:Document,page:Int,dismiss:()->Unit) {
    val context=LocalContext.current
    var result by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(doc.id,page) {
        try {
            result=withContext(Dispatchers.IO) { LocalOcr.recognize(context.applicationContext,store.file(doc.id),page) }
        } catch(e:CancellationException) { throw e }
        catch(e:Exception) { failed=true }
        catch(e:LinkageError) { failed=true }
    }
    AlertDialog(onDismissRequest=dismiss,title={Text("Распознанный текст · стр. ${page+1}")},text={
        when {
            failed -> Text("Не удалось распознать текст на этом устройстве.")
            result==null -> Column {LinearProgressIndicator(Modifier.fillMaxWidth());Text("Распознавание на устройстве…",Modifier.padding(top=12.dp))}
            result!!.isBlank() -> Text("Текст не найден")
            else -> SelectionContainer { Text(result.orEmpty(),Modifier.heightIn(max=380.dp).verticalScroll(rememberScrollState())) }
        }
    },confirmButton={TextButton(enabled=!result.isNullOrBlank(),onClick={
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Текст документа",result.orEmpty()))
    }){Text("Копировать")}},dismissButton={TextButton(onClick=dismiss){Text("Закрыть")}})
}
