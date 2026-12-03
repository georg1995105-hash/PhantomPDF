package pro.veor.phantompdf

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import java.io.File

fun shareDocument(context: Context, store: Store, doc: Document) {
    try {
    val uri = FileProvider.getUriForFile(context, context.packageName + ".updates", store.file(doc),doc.name.replace('/','_').replace('\\','_'))
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = if(doc.format=="pdf") "application/pdf" else android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(doc.name.substringAfterLast('.').lowercase()) ?: "application/octet-stream"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Поделиться документом"))
    } catch(e:Exception){Toast.makeText(context,"Не удалось отправить документ",Toast.LENGTH_SHORT).show()}
}

fun sharePdf(context: Context, store: Store, doc: Document) = shareDocument(context,store,doc)

@Composable
fun RenameDocument(doc: Document, dismiss: () -> Unit, save: (String) -> Unit) {
    val suffix=doc.name.substringAfterLast('.',"").let { if(it.isBlank()) "" else ".$it" }
    var name by remember { mutableStateOf(doc.name.removeSuffix(suffix)) }
    AlertDialog(onDismissRequest=dismiss,title={Text("Переименовать")},text={
        OutlinedTextField(name,{name=it},singleLine=true,label={Text("Имя документа")})
    }, confirmButton={TextButton(enabled=name.isNotBlank() && name.length <= 180,onClick={save(name.trim().removeSuffix(suffix)+suffix)}){Text("Сохранить")}},
        dismissButton={TextButton(onClick=dismiss){Text("Отмена")}})
}

@Composable
fun ExportImages(store: Store, doc: Document, page: Int, dismiss: () -> Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var png by remember { mutableStateOf(true) }
    var high by remember { mutableStateOf(true) }
    var all by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(if(all) "application/zip" else if(png) "image/png" else "image/jpeg")) { uri ->
        if(uri!=null) {
            busy=true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        PdfPreviewSession(store.file(doc.id)).use { renderer ->
                            fun writePage(index:Int,out:java.io.OutputStream) {
                                val bitmap=renderer.render(index,if(high) 2000 else 1200)
                                try { check(bitmap.compress(if(png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG,if(high) 95 else 80,out)) }
                                finally { bitmap.recycle() }
                            }
                            context.contentResolver.openOutputStream(uri,"w")?.use { out ->
                                if(all) java.util.zip.ZipOutputStream(out).use { zip ->
                                    repeat(renderer.count) { index ->
                                        coroutineContext.ensureActive()
                                        zip.putNextEntry(java.util.zip.ZipEntry("page-%04d.%s".format(index+1,if(png)"png" else "jpg")))
                                        writePage(index,zip);zip.closeEntry()
                                    }
                                } else writePage(page,out)
                            } ?: error("Не удалось открыть файл")
                        }
                    }
                    Toast.makeText(context,"Изображение сохранено",Toast.LENGTH_SHORT).show()
                    dismiss()
                } catch(e: CancellationException) { throw e }
                catch(e: Exception) { error="Не удалось сохранить изображение" }
                finally { busy=false }
            }
        }
    }
    AlertDialog(onDismissRequest={if(!busy)dismiss()},title={Text("Сохранить как изображение")},text={
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Row { FilterChip(!all,{all=false},{Text("Стр. ${page+1}")}); Spacer(Modifier.width(8.dp)); FilterChip(all,{all=true},{Text("Все страницы")}) }
            if(all) Text("Все изображения в одном ZIP-архиве",style=MaterialTheme.typography.bodySmall)
            Row { FilterChip(png,{png=true},{Text("PNG")}); Spacer(Modifier.width(8.dp)); FilterChip(!png,{png=false},{Text("JPEG")}) }
            Row { FilterChip(!high,{high=false},{Text("Стандартное")}); Spacer(Modifier.width(8.dp)); FilterChip(high,{high=true},{Text("Высокое")}) }
            if(busy) LinearProgressIndicator()
            error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
        }
    },confirmButton={TextButton(enabled=!busy,onClick={picker.launch(doc.name.substringBeforeLast(".") + if(all) "-pages.zip" else "-${page+1}." + if(png) "png" else "jpg")}){Text("Сохранить")}},
    dismissButton={TextButton(enabled=!busy,onClick=dismiss){Text("Отмена")}})
}
