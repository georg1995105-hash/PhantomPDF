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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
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

private fun decodeScan(file: File, maxDimension:Int=2400): Bitmap {
    val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
    BitmapFactory.decodeFile(file.path,bounds)
    var sample=1
    while(max(bounds.outWidth,bounds.outHeight)/sample > maxDimension) sample*=2
    val bitmap=requireNotNull(BitmapFactory.decodeFile(file.path,BitmapFactory.Options().apply { inSampleSize=sample }))
    val orientation=runCatching {android.media.ExifInterface(file.path).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION,1)}.getOrDefault(1)
    val transform=Matrix()
    when(orientation) {
        2 -> transform.setScale(-1f,1f)
        3 -> transform.setRotate(180f)
        4 -> transform.setScale(1f,-1f)
        5 -> {transform.setRotate(90f);transform.postScale(-1f,1f)}
        6 -> transform.setRotate(90f)
        7 -> {transform.setRotate(270f);transform.postScale(-1f,1f)}
        8 -> transform.setRotate(270f)
    }
    return if(transform.isIdentity) bitmap else Bitmap.createBitmap(bitmap,0,0,bitmap.width,bitmap.height,transform,true).also {if(it!==bitmap)bitmap.recycle()}
}

private fun suggestCorners(source:Bitmap):List<Offset> {
    val fallback=listOf(Offset(0f,0f),Offset(1f,0f),Offset(1f,1f),Offset(0f,1f))
    val width=192
    val height=(width.toFloat()*source.height/source.width).roundToInt().coerceIn(32,320)
    val image=Bitmap.createScaledBitmap(source,width,height,true)
    try {
        val gray=IntArray(width*height)
        image.getPixels(gray,0,width,0,0,width,height)
        for(i in gray.indices){val c=gray[i];gray[i]=(((c shr 16) and 255)*30+((c shr 8) and 255)*59+(c and 255)*11)/100}
        return detectDocument(gray,width,height,false)?.corners?.map{Offset(it.x,it.y)} ?: fallback
    } finally {if(image!==source)image.recycle()}
}

private fun correctScan(source: Bitmap, corners: List<Offset>, mode: String, rotation: Int): Bitmap {
    val points=corners.map { Offset(it.x*source.width,it.y*source.height) }
    val cross=points.indices.map {i -> val a=points[(i+1)%4]-points[i];val b=points[(i+2)%4]-points[(i+1)%4];a.x*b.y-a.y*b.x}
    require(cross.all{it>0}||cross.all{it<0}){"Некорректные углы"}
    val w=max((points[1]-points[0]).getDistance(),(points[2]-points[3]).getDistance()).roundToInt().coerceIn(12,2400)
    val h=max((points[3]-points[0]).getDistance(),(points[2]-points[1]).getDistance()).roundToInt().coerceIn(12,2400)
    val src=points.flatMap { listOf(it.x,it.y) }.toFloatArray()
    val dst=floatArrayOf(0f,0f,w.toFloat(),0f,w.toFloat(),h.toFloat(),0f,h.toFloat())
    val transform=Matrix()
    require(transform.setPolyToPoly(src,0,dst,0,4))
    val result=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
    AndroidCanvas(result).apply { drawColor(android.graphics.Color.WHITE);drawBitmap(source,transform,Paint(Paint.FILTER_BITMAP_FLAG)) }
    if(mode!="Оригинал") {
        // Estimate the background from bright samples in small tiles; normalize
        // uneven illumination without blurring character edges.
        val tiles=12
        val background=FloatArray(tiles*tiles)
        fun gray(c:Int)=(((c shr 16) and 255)*30+((c shr 8) and 255)*59+(c and 255)*11)/100
        for(ty in 0 until tiles)for(tx in 0 until tiles) {
            val samples=ArrayList<Int>()
            val x0=tx*w/tiles;val x1=((tx+1)*w/tiles).coerceAtLeast(x0+1).coerceAtMost(w)
            val y0=ty*h/tiles;val y1=((ty+1)*h/tiles).coerceAtLeast(y0+1).coerceAtMost(h)
            for(y in y0 until y1 step max(1,(y1-y0)/12))for(x in x0 until x1 step max(1,(x1-x0)/12))samples.add(gray(result.getPixel(x,y)))
            samples.sort()
            background[ty*tiles+tx]=(samples.getOrNull(samples.size*4/5)?:255).coerceIn(75,255).toFloat()
        }
        fun illumination(x:Int,y:Int):Float {
            val gx=(x.toFloat()/w*tiles-.5f).coerceIn(0f,(tiles-1).toFloat())
            val gy=(y.toFloat()/h*tiles-.5f).coerceIn(0f,(tiles-1).toFloat())
            val x0=gx.toInt();val y0=gy.toInt();val x1=(x0+1).coerceAtMost(tiles-1);val y1=(y0+1).coerceAtMost(tiles-1)
            val a=gx-x0;val b=gy-y0
            return (background[y0*tiles+x0]*(1-a)+background[y0*tiles+x1]*a)*(1-b)+(background[y1*tiles+x0]*(1-a)+background[y1*tiles+x1]*a)*b
        }
        val row=IntArray(w)
        for(y in 0 until h) {
            result.getPixels(row,0,w,0,y,w,1)
            for(x in row.indices) {
                val c=row[x]
                val r=(c shr 16) and 255; val g=(c shr 8) and 255; val b=c and 255
                val gray=(r*30+g*59+b*11)/100
                val light=illumination(x,y)
                fun enhance(v:Int)=((v*245f/light-128)*1.12f+128).roundToInt().coerceIn(0,255)
                row[x]=when(mode) {
                    "Ч/Б" -> if(enhance(gray)>165) android.graphics.Color.WHITE else android.graphics.Color.BLACK
                    "Авто" -> if(maxOf(r,g,b)-minOf(r,g,b)>22)
                        android.graphics.Color.rgb(enhance(r),enhance(g),enhance(b))
                    else android.graphics.Color.rgb(enhance(gray),enhance(gray),enhance(gray))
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
    val haptic=LocalHapticFeedback.current
    val directory=remember { File(context.cacheDir,"scanner").apply {mkdirs()} }
    var pagePaths by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val pages=remember { mutableStateListOf<File>().apply {addAll(pagePaths.map(::File).filter {it.isFile})} }
    fun persistPages(){pagePaths=ArrayList(pages.map {it.path})}
    var liveCamera by rememberSaveable { mutableStateOf(pages.isEmpty()) }
    var pendingPath by rememberSaveable { mutableStateOf<String?>(null) }
    var source by remember { mutableStateOf<Bitmap?>(null) }
    var corners by remember { mutableStateOf(listOf(Offset(.03f,.03f),Offset(.97f,.03f),Offset(.97f,.97f),Offset(.03f,.97f))) }
    var selected by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(pages.size){selected=selected.coerceIn(0,pages.lastIndex.coerceAtLeast(0))}
    var mode by remember { mutableStateOf("Авто") }
    var rotation by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scanDate=remember { java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm-ss",java.util.Locale.ROOT).format(java.util.Date()) }
    var name by remember { mutableStateOf("Скан $scanDate") }
    var nameEdited by remember { mutableStateOf(false) }
    var discardDialog by remember { mutableStateOf(false) }
    var deletePage by remember { mutableStateOf<File?>(null) }
    val firstPage=pages.firstOrNull()
    LaunchedEffect(firstPage) {
        if(firstPage==null||nameEdited)return@LaunchedEffect
        val title=withContext(Dispatchers.IO) {
            try {
                val bitmap=decodeScan(firstPage,1600)
                try { scanDocumentType(LocalOcr.recognizeBitmap(context.applicationContext,bitmap)) }
                finally {bitmap.recycle()}
            } catch(e:CancellationException){throw e}
            catch(_:Exception){null}
            catch(_:LinkageError){null}
        }
        if(!nameEdited&&pages.firstOrNull()==firstPage)name="${title?:"Скан"} $scanDate"
    }
    var format by remember { mutableStateOf("PDF") }
    var highQuality by remember { mutableStateOf(true) }
    val imageDestination=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(if(pages.size>1)"application/zip" else if(format=="PNG")"image/png" else "image/jpeg")) { uri ->
        if(uri!=null) {
            busy=true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val png=format=="PNG"
                        fun write(file:File,out:java.io.OutputStream) {
                            val bitmap=decodeScan(file)
                            try {check(bitmap.compress(if(png)Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG,if(highQuality)95 else 80,out))}
                            finally {bitmap.recycle()}
                        }
                        context.contentResolver.openOutputStream(uri,"w")?.use { out ->
                            if(pages.size==1)write(pages.first(),out)
                            else java.util.zip.ZipOutputStream(out).use { zip ->
                                pages.forEachIndexed {i,file -> ensureActive();zip.putNextEntry(java.util.zip.ZipEntry("page-%04d.%s".format(i+1,if(png)"png" else "jpg")));write(file,zip);zip.closeEntry()}
                            }
                        } ?: error("Не удалось открыть файл")
                    }
                    android.widget.Toast.makeText(context,"Изображения сохранены",android.widget.Toast.LENGTH_SHORT).show()
                } catch(e:CancellationException){throw e}
                catch(e:Exception){error="Не удалось сохранить изображения"}
                finally {busy=false}
            }
        }
    }
    val camera=rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val file=pendingPath?.let(::File)
        pendingPath=null
        if(ok && file!=null) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            busy=true
            scope.launch {
                try { val decoded=withContext(Dispatchers.IO){decodeScan(file)};corners=withContext(Dispatchers.IO){suggestCorners(decoded)};source=decoded;rotation=0 }
                catch(e:Exception){error="Не удалось прочитать снимок"}
                finally {file.delete();busy=false}
            }
        } else file?.delete()
    }
    fun externalCapture() {
        try {
            val file=File.createTempFile("capture-",".jpg",directory)
            pendingPath=file.path
            camera.launch(FileProvider.getUriForFile(context,context.packageName+".updates",file))
        } catch(e:Exception){error="Камера недоступна";pendingPath?.let{File(it).delete()};pendingPath=null}
    }
    fun capture() {liveCamera=true}
    if(liveCamera) {
        LiveDocumentCamera(directory,onBack={if(pages.isEmpty())onClose() else liveCamera=false},onFallback={liveCamera=false;if(androidx.core.content.ContextCompat.checkSelfPermission(context,android.Manifest.permission.CAMERA)==android.content.pm.PackageManager.PERMISSION_GRANTED)externalCapture() else error="Разрешите доступ к камере"},onCaptured={file ->
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            liveCamera=false;busy=true
            scope.launch {
                try {
                    val decoded=withContext(Dispatchers.IO){decodeScan(file)}
                    corners=withContext(Dispatchers.IO){suggestCorners(decoded)};source=decoded;rotation=0
                } catch(e:CancellationException){throw e}
                catch(e:Exception){error="Не удалось прочитать снимок"}
                finally {file.delete();busy=false}
            }
        })
        return
    }
    fun discard() { pages.forEach{it.delete()};source=null;onClose() }
    fun close() { if(!busy){if(pages.isNotEmpty()||source!=null)discardDialog=true else discard()} }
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
                            val inputSize=size
                            corners=latestCorners.toMutableList().apply {set(corner,Offset((old.x+delta.x/inputSize.width).coerceIn(0f,1f),(old.y+delta.y/inputSize.height).coerceIn(0f,1f)))}
                        }
                    }) {
                        val pts=corners.map {Offset(it.x*size.width,it.y*size.height)}
                        pts.indices.forEach { i -> drawLine(primary,pts[i],pts[(i+1)%4],3.dp.toPx());drawCircle(primary,7.dp.toPx(),pts[i]) }
                    }
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) { listOf("Авто","Цветной","Ч/Б","Оригинал").forEach { m -> FilterChip(mode==m,{mode=m},{Text(m,maxLines=1)}) } }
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
                        pages.add(file);persistPages();selected=pages.lastIndex;source=null
                    } catch(e:Exception){error="Не удалось обработать страницу"}
                    finally {busy=false}
                }
            },modifier=Modifier.fillMaxWidth()){Text("Принять страницу")}
        } else {
            Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center) {
                if(pages.isEmpty()) Text("Снимите документ",color=MaterialTheme.colorScheme.onSurfaceVariant)
                else {
                    val preview by produceState<Bitmap?>(null,pages.getOrNull(selected)) {value=withContext(Dispatchers.IO){pages.getOrNull(selected)?.let {runCatching {decodeScan(it,1200)}.getOrNull()}}}
                    preview?.let{Image(it.asImageBitmap(),"Страница ${selected+1}",Modifier.fillMaxSize(),contentScale=ContentScale.Fit)}
                }
            }
            LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {itemsIndexed(pages){i,_ -> FilterChip(i==selected,{selected=i},{Text("${i+1}")})}}
            if(pages.isNotEmpty()) Row {
                TextButton(enabled=selected>0,onClick={val f=pages.removeAt(selected);pages.add(selected-1,f);persistPages();selected--}){Text("←")}
                TextButton(enabled=selected<pages.lastIndex,onClick={val f=pages.removeAt(selected);pages.add(selected+1,f);persistPages();selected++}){Text("→")}
                TextButton(onClick={deletePage=pages.getOrNull(selected)}){Text("Удалить")}
            }
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick=::capture,enabled=!busy,modifier=Modifier.weight(1f)){Text("+ Страница")}
                Button(onClick={saving=true},enabled=pages.isNotEmpty()&&!busy,modifier=Modifier.weight(1f)){Text("Сохранить")}
            }
        }
        if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
    }
    if(discardDialog) AlertDialog(onDismissRequest={discardDialog=false},
        title={Text("Закрыть сканер?")},text={Text("Несохранённые страницы будут удалены.")},
        confirmButton={TextButton(onClick={discardDialog=false;discard()}){Text("Закрыть")}},
        dismissButton={TextButton(onClick={discardDialog=false}){Text("Отмена")}})
    deletePage?.let{file ->
        AlertDialog(onDismissRequest={deletePage=null},title={Text("Удалить страницу?")},
            confirmButton={TextButton(onClick={
                if(pages.remove(file)){file.delete();persistPages();selected=selected.coerceAtMost(pages.lastIndex).coerceAtLeast(0)}
                deletePage=null
            }){Text("Удалить")}},
            dismissButton={TextButton(onClick={deletePage=null}){Text("Отмена")}})
    }
    if(saving) AlertDialog(onDismissRequest={if(!busy)saving=false},title={Text("Сохранение")},text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(name,{name=it;nameEdited=true},label={Text("Имя документа")},singleLine=true)
        Text("Формат файла")
        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {listOf("PDF","JPEG","PNG").forEach {f -> FilterChip(format==f,{format=f},{Text(f)})}}
        Text("Качество")
        Row {FilterChip(!highQuality,{highQuality=false},{Text("Стандартное")});Spacer(Modifier.width(8.dp));FilterChip(highQuality,{highQuality=true},{Text("Высокое")})}
        if(format!="PDF"&&pages.size>1)Text("Все страницы будут сохранены в ZIP-архиве",style=MaterialTheme.typography.bodySmall)
    }},confirmButton={TextButton(enabled=!busy&&name.isNotBlank(),onClick={
        saving=false
        if(format!="PDF") {
            imageDestination.launch(name.trim()+if(pages.size>1)".zip" else if(format=="PNG")".png" else ".jpg")
            return@TextButton
        }
        busy=true
        scope.launch {
            var pdfFile:File?=null
            try {
                pdfFile=withContext(Dispatchers.IO) {
                    val f=File.createTempFile("scan-",".pdf",directory)
                    val pdf=PdfDocument()
                    try {
                        pages.forEachIndexed {i,file ->
                            val decoded=decodeScan(file)
                            val bitmap=if(!highQuality&&max(decoded.width,decoded.height)>1400) {
                                val factor=1400f/max(decoded.width,decoded.height)
                                Bitmap.createScaledBitmap(decoded,(decoded.width*factor).roundToInt().coerceAtLeast(1),(decoded.height*factor).roundToInt().coerceAtLeast(1),true).also{if(it!==decoded)decoded.recycle()}
                            } else decoded
                            try {
                                val page=pdf.startPage(PdfDocument.PageInfo.Builder(bitmap.width,bitmap.height,i+1).create())
                                page.canvas.drawBitmap(bitmap,0f,0f,null);pdf.finishPage(page)
                            } finally {bitmap.recycle()}
                        }
                        f.outputStream().use{pdf.writeTo(it)}
                    } catch(e:Exception){f.delete();throw e}
                    finally {pdf.close()}
                    f
                }
                val doc=store.import(FileProvider.getUriForFile(context,context.packageName+".updates",requireNotNull(pdfFile))).copy(name=name.trim().removeSuffix(".pdf")+".pdf")
                pages.forEach{it.delete()};onSaved(doc)
            } catch(e:Exception){error="Не удалось сохранить PDF"}
            finally {pdfFile?.delete();busy=false}
        }
    }){Text("Сохранить документ")}},dismissButton={TextButton(onClick={saving=false}){Text("Отмена")}})
}
