package pro.veor.phantompdf

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import java.io.File
import kotlin.math.*

private fun decodeScan(file: File): Bitmap {
    val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
    BitmapFactory.decodeFile(file.path,bounds)
    var sample=1
    while(max(bounds.outWidth,bounds.outHeight)/sample > 2400) sample*=2
    return requireNotNull(BitmapFactory.decodeFile(file.path,BitmapFactory.Options().apply { inSampleSize=sample }))
}

private fun correctScan(source: Bitmap, corners: List<Offset>, mode: String, rotation: Int): Bitmap {
    val points=corners.map { Offset(it.x*source.width,it.y*source.height) }
    val w=max((points[1]-points[0]).getDistance(),(points[2]-points[3]).getDistance()).roundToInt().coerceIn(1,2400)
    val h=max((points[3]-points[0]).getDistance(),(points[2]-points[1]).getDistance()).roundToInt().coerceIn(1,2400)
    val src=points.flatMap { listOf(it.x,it.y) }.toFloatArray()
    val dst=floatArrayOf(0f,0f,w.toFloat(),0f,w.toFloat(),h.toFloat(),0f,h.toFloat())
    val transform=Matrix()
    require(transform.setPolyToPoly(src,0,dst,0,4))
    val result=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
    AndroidCanvas(result).apply { drawColor(android.graphics.Color.WHITE);drawBitmap(source,transform,Paint(Paint.FILTER_BITMAP_FLAG)) }
    if(mode!="Оригинал") {
        val row=IntArray(w)
        for(y in 0 until h) {
            result.getPixels(row,0,w,0,y,w,1)
            for(x in row.indices) {
                val c=row[x]
                val r=(c shr 16) and 255; val g=(c shr 8) and 255; val b=c and 255
                val gray=(r*30+g*59+b*11)/100
                fun enhance(v:Int)=((v-128)*1.18f+145).roundToInt().coerceIn(0,255)
                row[x]=when(mode) {
                    "Ч/Б" -> if(gray>155) android.graphics.Color.WHITE else android.graphics.Color.BLACK
                    "Авто" -> android.graphics.Color.rgb(enhance(gray),enhance(gray),enhance(gray))
                    else -> android.graphics.Color.rgb(enhance(r),enhance(g),enhance(b))
                }
            }
            result.setPixels(row,0,w,0,y,w,1)
        }
    }
    if(rotation==0)return result
    return Bitmap.createBitmap(result,0,0,w,h,Matrix().apply {postRotate(rotation.toFloat())},true).also {if(it!==result)result.recycle()}
}

@Composable
fun ScanScreen(store: Store,onClose:()->Unit,onSaved:(Document)->Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val directory=remember { File(context.cacheDir,"scanner").apply {mkdirs()} }
    val pages=remember { mutableStateListOf<File>() }
    var pendingPath by rememberSaveable { mutableStateOf<String?>(null) }
    var source by remember { mutableStateOf<Bitmap?>(null) }
    var corners by remember { mutableStateOf(listOf(Offset(.03f,.03f),Offset(.97f,.03f),Offset(.97f,.97f),Offset(.03f,.97f))) }
    var selected by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf("Авто") }
    var rotation by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("Скан документа") }
    val camera=rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val file=pendingPath?.let(::File)
        pendingPath=null
        if(ok && file!=null) {
            busy=true
            scope.launch {
                try { source=withContext(Dispatchers.IO){decodeScan(file)};corners=listOf(Offset(.03f,.03f),Offset(.97f,.03f),Offset(.97f,.97f),Offset(.03f,.97f));rotation=0 }
                catch(e:Exception){error="Не удалось прочитать снимок"}
                finally {file.delete();busy=false}
            }
        } else file?.delete()
    }
    fun capture() {
        try {
            val file=File.createTempFile("capture-",".jpg",directory)
            pendingPath=file.path
            camera.launch(FileProvider.getUriForFile(context,context.packageName+".updates",file))
        } catch(e:Exception){error="Камера недоступна";pendingPath?.let{File(it).delete()};pendingPath=null}
    }
    fun close() { if(!busy){pages.forEach{it.delete()};source?.recycle();onClose()} }
    BackHandler { close() }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) { TextButton(onClick=::close,enabled=!busy){Text("‹")};Text(if(source!=null)"Обработка скана" else "Сканер документов",style=MaterialTheme.typography.titleLarge) }
        val image=source
        if(image!=null) {
            val primary=MaterialTheme.colorScheme.primary
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center) {
                val ratio=image.width.toFloat()/image.height
                val width=minOf(maxWidth,maxHeight*ratio)
                val height=width/ratio
                Box(Modifier.size(width,height)) {
                    Image(image.asImageBitmap(),"Снимок документа",Modifier.fillMaxSize(),contentScale=ContentScale.FillBounds)
                    val latestCorners by rememberUpdatedState(corners)
                    Canvas(Modifier.fillMaxSize().pointerInput(image) {
                        var corner=0
                        detectDragGestures(onDragStart={p -> corner=latestCorners.indices.minByOrNull { i -> (p-Offset(latestCorners[i].x*size.width,latestCorners[i].y*size.height)).getDistance() } ?: 0}) { change,delta ->
                            change.consume()
                            val old=latestCorners[corner]
                            corners=latestCorners.toMutableList().apply {set(corner,Offset((old.x+delta.x/size.width).coerceIn(0f,1f),(old.y+delta.y/size.height).coerceIn(0f,1f)))}
                        }
                    }) {
                        val pts=corners.map {Offset(it.x*size.width,it.y*size.height)}
                        pts.indices.forEach { i -> drawLine(primary,pts[i],pts[(i+1)%4],3.dp.toPx());drawCircle(primary,7.dp.toPx(),pts[i]) }
                    }
                }
            }
            Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) { listOf("Авто","Цветной","Ч/Б","Оригинал").forEach { m -> FilterChip(mode==m,{mode=m},{Text(m)},modifier=Modifier.weight(1f)) } }
            TextButton(onClick={rotation=(rotation+90)%360}){Text("Поворот: ${rotation}°")}
            Button(enabled=!busy,onClick={
                busy=true
                scope.launch {
                    try {
                        val file=withContext(Dispatchers.IO) {
                            val corrected=correctScan(image,corners,mode,rotation)
                            try { File.createTempFile("page-",".jpg",directory).also { f -> f.outputStream().use {check(corrected.compress(Bitmap.CompressFormat.JPEG,95,it))} } }
                            finally {corrected.recycle()}
                        }
                        pages.add(file);selected=pages.lastIndex;source=null;image.recycle()
                    } catch(e:Exception){error="Не удалось обработать страницу"}
                    finally {busy=false}
                }
            },modifier=Modifier.fillMaxWidth()){Text("Принять страницу")}
        } else {
            Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center) {
                if(pages.isEmpty()) Text("Снимите документ",color=MaterialTheme.colorScheme.onSurfaceVariant)
                else {
                    val preview by produceState<Bitmap?>(null,pages.getOrNull(selected)) {value=withContext(Dispatchers.IO){pages.getOrNull(selected)?.let {runCatching {decodeScan(it)}.getOrNull()}}}
                    preview?.let{Image(it.asImageBitmap(),"Страница ${selected+1}",Modifier.fillMaxSize(),contentScale=ContentScale.Fit)}
                }
            }
            LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {itemsIndexed(pages){i,_ -> FilterChip(i==selected,{selected=i},{Text("${i+1}")})}}
            if(pages.isNotEmpty()) Row {
                TextButton(enabled=selected>0,onClick={val f=pages.removeAt(selected);pages.add(selected-1,f);selected--}){Text("←")}
                TextButton(enabled=selected<pages.lastIndex,onClick={val f=pages.removeAt(selected);pages.add(selected+1,f);selected++}){Text("→")}
                TextButton(onClick={pages.removeAt(selected).delete();selected=selected.coerceAtMost(pages.lastIndex).coerceAtLeast(0)}){Text("Удалить")}
            }
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick=::capture,enabled=!busy,modifier=Modifier.weight(1f)){Text("+ Страница")}
                Button(onClick={saving=true},enabled=pages.isNotEmpty()&&!busy,modifier=Modifier.weight(1f)){Text("Сохранить")}
            }
        }
        if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
    }
    if(saving) AlertDialog(onDismissRequest={if(!busy)saving=false},title={Text("Сохранение")},text={OutlinedTextField(name,{name=it},label={Text("Имя документа")},singleLine=true)},confirmButton={TextButton(enabled=!busy&&name.isNotBlank(),onClick={
        saving=false;busy=true
        scope.launch {
            var pdfFile:File?=null
            try {
                pdfFile=withContext(Dispatchers.IO) {
                    val f=File.createTempFile("scan-",".pdf",directory)
                    PdfDocument().use { pdf ->
                        pages.forEachIndexed {i,file ->
                            val bitmap=decodeScan(file)
                            try {
                                val page=pdf.startPage(PdfDocument.PageInfo.Builder(bitmap.width,bitmap.height,i+1).create())
                                page.canvas.drawBitmap(bitmap,0f,0f,null);pdf.finishPage(page)
                            } finally {bitmap.recycle()}
                        }
                        f.outputStream().use{pdf.writeTo(it)}
                    }
                    f
                }
                val doc=store.import(FileProvider.getUriForFile(context,context.packageName+".updates",pdfFile)).copy(name=name.trim().removeSuffix(".pdf")+".pdf")
                pages.forEach{it.delete()};onSaved(doc)
            } catch(e:Exception){error="Не удалось сохранить PDF"}
            finally {pdfFile?.delete();busy=false}
        }
    }){Text("Сохранить PDF")}},dismissButton={TextButton(onClick={saving=false}){Text("Отмена")}})
}
