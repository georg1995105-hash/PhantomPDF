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

internal object LocalOcr {
    fun recognize(context: Context, file: File, page: Int): String {
        PdfPreviewSession(file).use {renderer ->
            val bitmap=renderer.render(page,2000)
            try {return recognizeBitmap(context,bitmap)} finally {bitmap.recycle()}
        }
    }
    @Synchronized fun recognizeBitmap(context: Context, bitmap: android.graphics.Bitmap): String {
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
            tess.setImage(bitmap)
            return tess.getUTF8Text().orEmpty()
        } finally { tess.recycle() }
    }
}

@Composable
fun RecognizePage(store:Store,doc:Document,page:Int,dismiss:()->Unit) {
    val context=LocalContext.current
    var result by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var all by remember { mutableStateOf(false) }
    var started by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    var running by remember {mutableStateOf(false)}
    LaunchedEffect(doc.id,page,started) {
        if(!started)return@LaunchedEffect
        failed=false;running=true;progress=0
        try {
            val targets=if(all)(0 until doc.total).toList() else listOf(page)
            for(p in targets) {
                ensureActive()
                val recognized=withContext(Dispatchers.IO) {
                    store.ocrText(doc.id,p) ?: LocalOcr.recognize(context.applicationContext,store.file(doc.id),p).also{store.saveOcrText(doc.id,p,it)}
                }
                if(p==page)result=recognized
                progress++
            }
        } catch(e:CancellationException) { throw e }
        catch(e:Exception) { failed=true }
        catch(e:LinkageError) { failed=true }
        finally {running=false}
    }
    AlertDialog(onDismissRequest=dismiss,title={Text("Распознавание текста")},text={
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            if(!started) {
                Text("Русский и английский · без подключения к интернету")
                Row {FilterChip(!all,{all=false},{Text("Стр. ${page+1}")});Spacer(Modifier.width(8.dp));FilterChip(all,{all=true},{Text("Весь PDF")})}
            } else if(running) {
                LinearProgressIndicator(progress={progress.toFloat()/(if(all)doc.total else 1).coerceAtLeast(1)},modifier=Modifier.fillMaxWidth())
                Text("Распознавание на устройстве: $progress / ${if(all)doc.total else 1}")
            } else if(failed) Text("Не удалось распознать текст на этом устройстве.")
            else {
                if(all)Text("Обработано страниц: $progress. Ниже текст текущей страницы.",style=MaterialTheme.typography.bodySmall)
                if(result.isNullOrBlank())Text("На текущей странице текст не найден")
                else SelectionContainer { Text(result.orEmpty(),Modifier.heightIn(max=300.dp).verticalScroll(rememberScrollState())) }
            }
        }
    },confirmButton={
        if(!started)TextButton(onClick={started=true}){Text("Распознать")}
        else TextButton(enabled=!running&&!result.isNullOrBlank(),onClick={
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Текст документа",result.orEmpty()))
        }){Text("Копировать")}
    },dismissButton={TextButton(onClick=dismiss){Text(if(running)"Отменить" else "Закрыть")}})
}
