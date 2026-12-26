package pro.veor.phantompdf

import android.Manifest
import android.content.pm.PackageManager
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfDocument
import android.media.ExifInterface
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import kotlin.coroutines.coroutineContext
import java.util.UUID
import kotlin.math.*

internal enum class ScanFilter(val label: String) { ORIGINAL("Оригинал"), COLOR("Документ"), GRAY("Ч/Б") }
internal data class ScanPoint(val x: Float, val y: Float)
private val fullCorners = listOf(ScanPoint(0f,0f),ScanPoint(1f,0f),ScanPoint(1f,1f),ScanPoint(0f,1f))
internal data class ScanPage(val file: File, val points: List<ScanPoint>, val filter: ScanFilter = ScanFilter.COLOR, val rotation: Int = 0, val autoMissing: Boolean = false)

private fun scanCache(context: Context) = File(context.cacheDir,"scanner").apply { mkdirs() }
private fun Context.activity(): Activity? = when(this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
private fun pageSaver(context:Context) = listSaver<SnapshotStateList<ScanPage>,String>(
    save={list -> list.map{page ->
        (listOf(page.file.name,page.filter.name,page.rotation.toString()) +
            page.points.flatMap{listOf(it.x.toString(),it.y.toString())} + page.autoMissing.toString()).joinToString("|")
    }},
    restore={entries ->
        mutableStateListOf<ScanPage>().apply {
            // Resolve only safe basenames in the private scanner directory.
            entries.forEach { entry ->
                runCatching {
                    val fields=entry.split("|")
                    require(fields.size in 11..12 && UUID.fromString(fields[0].substringBeforeLast('.')).toString()==fields[0].substringBeforeLast('.'))
                    val corners=(0..3).map { ScanPoint(fields[3+it*2].toFloat(),fields[4+it*2].toFloat()) }
                    require(validCorners(corners))
                    val file=File(scanCache(context),fields[0]);if(file.isFile) add(ScanPage(file,corners,ScanFilter.valueOf(fields[1]),fields[2].toInt(),fields.getOrNull(11)?.toBoolean() == true))
                }
            }
        }
    }
)


private fun decodeScan(file: File, max: Int): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds=true }
    BitmapFactory.decodeFile(file.path,bounds)
    require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Неизвестный формат изображения" }
    var sample=1
    while(maxOf(bounds.outWidth,bounds.outHeight)/sample > max*2) sample*=2
    val bitmap=BitmapFactory.decodeFile(file.path,BitmapFactory.Options().apply { inSampleSize=sample;inPreferredConfig=Bitmap.Config.ARGB_8888 })
        ?: error("Не удалось открыть изображение")
    val orientation=runCatching { ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION,1) }.getOrDefault(1)
    val matrix=Matrix().apply {
        when(orientation) {
            2 -> setScale(-1f,1f)
            3 -> setRotate(180f)
            4 -> setScale(1f,-1f)
            5 -> { setRotate(90f);postScale(-1f,1f) }
            6 -> setRotate(90f)
            7 -> { setRotate(-90f);postScale(-1f,1f) }
            8 -> setRotate(-90f)
        }
    }
    val oriented=Bitmap.createBitmap(bitmap,0,0,bitmap.width,bitmap.height,matrix,true)
    if(oriented !== bitmap) bitmap.recycle()
    val ratio=min(1f,max.toFloat()/maxOf(oriented.width,oriented.height))
    if(ratio>=1f) return oriented
    val scaled=Bitmap.createScaledBitmap(oriented,max(1,(oriented.width*ratio).toInt()),max(1,(oriented.height*ratio).toInt()),true)
    if(scaled !== oriented) oriented.recycle()
    return scaled
}

// Use a local four-sided contour with independent edge support; leave uncertain crops untouched.
private fun estimateCorners(bitmap: Bitmap, detectionSize:Int=320): List<ScanPoint>? {
    val scale=min(1f,detectionSize.toFloat()/max(bitmap.width,bitmap.height))
    val width=(bitmap.width*scale).roundToInt().coerceAtLeast(1)
    val height=(bitmap.height*scale).roundToInt().coerceAtLeast(1)
    if(min(width,height)<24)return null
    val small=Bitmap.createScaledBitmap(bitmap,width,height,true)
    val pixels=IntArray(width*height);small.getPixels(pixels,0,width,0,0,width,height)
    if(small!==bitmap)small.recycle()
    for(i in pixels.indices){
        val color=pixels[i]
        pixels[i]=(AndroidColor.red(color)*30+AndroidColor.green(color)*59+AndroidColor.blue(color)*11)/100
    }
    val detected=DocumentBoundary.detect(pixels,width,height)?.map { ScanPoint(it.x,it.y) }
    return detected?.takeIf(::validCorners)
}
private fun validCorners(q:List<ScanPoint>):Boolean {
    if(q.size!=4) return false
    return (0..3).all { i ->
        val a=q[i];val b=q[(i+1)%4];val c=q[(i+2)%4]
        ((b.x-a.x)*(c.y-b.y)-(b.y-a.y)*(c.x-b.x)) > .006f
    }
}
internal fun correctedScan(page: ScanPage, max: Int): Bitmap {
    val source=decodeScan(page.file,max)
    try {
        val q=page.points.map { ScanPoint(it.x*source.width,it.y*source.height) }
        fun dist(a:ScanPoint,b:ScanPoint)=hypot((a.x-b.x).toDouble(),(a.y-b.y).toDouble()).toFloat()
        var w=max(dist(q[0],q[1]),dist(q[2],q[3])).coerceAtLeast(1f)
        var h=max(dist(q[0],q[3]),dist(q[1],q[2])).coerceAtLeast(1f)
        val scale=min(1f,max/maxOf(w,h));w*=scale;h*=scale
        val dst=Bitmap.createBitmap(w.roundToInt().coerceAtLeast(1),h.roundToInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888)
        val matrix=Matrix()
        check(matrix.setPolyToPoly(q.flatMap { listOf(it.x,it.y) }.toFloatArray(),0,floatArrayOf(0f,0f,w,0f,w,h,0f,h),0,4))
        AndroidCanvas(dst).apply { drawColor(AndroidColor.WHITE);drawBitmap(source,matrix,Paint(Paint.FILTER_BITMAP_FLAG)) }
        if(page.filter!=ScanFilter.ORIGINAL) {
            val width=dst.width;val height=dst.height
            val pixels=IntArray(width*height);dst.getPixels(pixels,0,width,0,0,width,height)
            // Estimate local illumination on a coarse grid to reduce shadows.
            val cols=32;val rows=32
            val background=FloatArray(cols*rows)
            for(gy in 0 until rows) for(gx in 0 until cols) {
                val sx=gx*width/cols;val sy=gy*height/rows
                val ex=((gx+1)*width/cols).coerceAtLeast(sx+1).coerceAtMost(width)
                val ey=((gy+1)*height/rows).coerceAtLeast(sy+1).coerceAtMost(height)
                var best=120
                for(y in sy until ey step max(1,(ey-sy)/8)) for(x in sx until ex step max(1,(ex-sx)/8)){
                    val c=pixels[y*width+x]
                    best=max(best,(AndroidColor.red(c)*30+AndroidColor.green(c)*59+AndroidColor.blue(c)*11)/100)
                }
                background[gy*cols+gx]=best.toFloat()
            }
            val smooth=FloatArray(cols*rows) { i ->
                val x=i%cols;val y=i/cols
                var sum=0f;var n=0
                for(j in max(0,y-1)..min(rows-1,y+1)) for(k in max(0,x-1)..min(cols-1,x+1)){sum+=background[j*cols+k];n++}
                sum/n
            }
            for(y in 0 until height) for(x in 0 until width){
                val i=y*width+x;val c=pixels[i]
                val gx=(x.toFloat()/width*cols-.5f).coerceIn(0f,(cols-1).toFloat())
                val gy=(y.toFloat()/height*rows-.5f).coerceIn(0f,(rows-1).toFloat())
                val x0=gx.toInt();val y0=gy.toInt();val x1=min(cols-1,x0+1);val y1=min(rows-1,y0+1)
                val a=gx-x0;val b=gy-y0
                val light=(smooth[y0*cols+x0]*(1-a)+smooth[y0*cols+x1]*a)*(1-b)+(smooth[y1*cols+x0]*(1-a)+smooth[y1*cols+x1]*a)*b
                val gain=(238f/light).coerceIn(.9f,1.8f)
                fun adj(v:Int)=(v*gain).roundToInt().coerceIn(0,255)
                val r=adj(AndroidColor.red(c));val g=adj(AndroidColor.green(c));val bl=adj(AndroidColor.blue(c))
                pixels[i]=if(page.filter==ScanFilter.GRAY) {
                    val v=(r*30+g*59+bl*11)/100
                    AndroidColor.rgb(v,v,v)
                } else AndroidColor.rgb(r,g,bl)
            }
            dst.setPixels(pixels,0,width,0,0,width,height)
        }
        if(page.rotation==0) return dst
        val rotated=Bitmap.createBitmap(dst,0,0,dst.width,dst.height,Matrix().apply { setRotate(page.rotation.toFloat()) },true)
        if(rotated!==dst) dst.recycle()
        return rotated
    } finally { source.recycle() }
}

/** Exports the same corrected pages shown in preview without modifying the original photo files. */
internal suspend fun writeScannedPdf(pages:List<ScanPage>,stream:OutputStream) {
    require(pages.isNotEmpty())
    val pdf=PdfDocument()
    try {
        pages.forEachIndexed { i,p ->
            coroutineContext.ensureActive()
            val bitmap=correctedScan(p,2200)
            try {
                val ratio=842f/max(bitmap.width,bitmap.height)
                val width=(bitmap.width*ratio).roundToInt().coerceAtLeast(1)
                val height=(bitmap.height*ratio).roundToInt().coerceAtLeast(1)
                val page=pdf.startPage(PdfDocument.PageInfo.Builder(width,height,i+1).create())
                try {
                    page.canvas.drawBitmap(bitmap,null,android.graphics.Rect(0,0,width,height),Paint(Paint.FILTER_BITMAP_FLAG))
                } finally {
                    pdf.finishPage(page)
                }
            } finally {bitmap.recycle()}
        }
        coroutineContext.ensureActive()
        pdf.writeTo(stream)
    } finally {pdf.close()}
}

internal fun writeScannedImage(page:ScanPage,mime:String,stream:OutputStream) {
    require(mime=="image/png" || mime=="image/jpeg")
    val bitmap=correctedScan(page,2200)
    try {
        check(bitmap.compress(if(mime=="image/png") Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG,95,stream))
    } finally {bitmap.recycle()}
}

@Composable
fun ScannerScreen(onBack: () -> Unit, onSaved: (Uri) -> Unit = {}, bottomNav: @Composable () -> Unit = {}) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val pages=rememberSaveable(saver=pageSaver(context)) { mutableStateListOf<ScanPage>() }
    var selected by rememberSaveable { mutableStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmExit by remember { mutableStateOf(false) }
    var crop by rememberSaveable { mutableStateOf(true) }
    var entryHandled by rememberSaveable { mutableStateOf(false) }
    val hasCamera=remember(context) { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    var liveCamera by rememberSaveable {
        mutableStateOf(hasCamera && ContextCompat.checkSelfPermission(context,Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED)
    }
    var autoCapture by rememberSaveable { mutableStateOf(true) }
    var galleryFromCamera by rememberSaveable { mutableStateOf(false) }
    var pendingName by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingFile= { pendingName?.let { File(scanCache(context),it) } }
    var image by remember { mutableStateOf<Bitmap?>(null) }
    var previewLoading by remember { mutableStateOf(false) }
    var output by rememberSaveable { mutableStateOf("application/pdf") }
    fun back(){ if(!busy){if(pages.isEmpty()) onBack() else confirmExit=true} }
    BackHandler(enabled=!liveCamera) { back() }
    DisposableEffect(Unit) { onDispose { if(context.activity()?.isChangingConfigurations!=true) { pages.forEach{it.file.delete()};pendingFile()?.delete() } } }
    LaunchedEffect(pages.size){ selected=selected.coerceIn(0,pages.lastIndex.coerceAtLeast(0)) }
    fun add(files:List<File>){
        busy=true
        scope.launch {
            try {
                val prepared=withContext(Dispatchers.IO){
                    files.mapNotNull { file ->
                        coroutineContext.ensureActive()
                        runCatching {
                            val bitmap=decodeScan(file,600)
                            try {
                                val corners=estimateCorners(bitmap)?:estimateCorners(bitmap,420)
                                ScanPage(file,corners?:fullCorners,autoMissing=corners==null)
                            }finally{bitmap.recycle()}
                        }.getOrElse { file.delete();null }
                    }
                }
                if(prepared.size!=files.size) error="Не удалось открыть часть изображений"
                if(prepared.isNotEmpty()){selected=pages.size;pages.addAll(prepared);crop=true}
            }catch(e:CancellationException){files.forEach{it.delete()};throw e}
            finally{busy=false}
        }
    }
    val camera=rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val file=pendingFile();pendingName=null
        if(file!=null){if(success && file.length()>0) add(listOf(file)) else file.delete()}
    }
    fun systemCamera(){
        val f=File(scanCache(context),UUID.randomUUID().toString()+".jpg")
        try{pendingName=f.name;camera.launch(FileProvider.getUriForFile(context,context.packageName+".updates",f))}
        catch(_:Exception){pendingName=null;f.delete();error="Камера недоступна. Выберите фото из галереи."}
    }
    val cameraPermission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){granted->
        if(granted)liveCamera=true else error="Доступ к камере не предоставлен. Разрешите его в настройках Android или выберите фотографии из галереи."
    }
    fun openCamera(){
        if(!hasCamera){error="Камера недоступна. Выберите фото из галереи.";return}
        if(ContextCompat.checkSelfPermission(context,Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED)liveCamera=true
        else cameraPermission.launch(Manifest.permission.CAMERA)
    }
    // Handle only the first entry, not returns from pickers, rotation or draft editing.
    LaunchedEffect(Unit){
        if(!entryHandled){
            entryHandled=true
            if(pages.isEmpty()&&hasCamera)openCamera()
        }
    }
    val gallery=rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        val returnToCamera=galleryFromCamera
        galleryFromCamera=false
        if(uris.isEmpty()){
            if(returnToCamera&&hasCamera&&ContextCompat.checkSelfPermission(context,Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED){
                liveCamera=true
            }
        }else{
            busy=true
            scope.launch {
                val created=mutableListOf<File>()
                val remaining=(50-pages.size).coerceAtLeast(0)
                try{
                    val result=withContext(Dispatchers.IO){
                        uris.take(remaining).mapNotNull { uri ->
                            coroutineContext.ensureActive()
                            val file=File(scanCache(context),UUID.randomUUID().toString()+".image")
                            created.add(file)
                            runCatching {
                                context.contentResolver.openInputStream(uri)?.use{input->file.outputStream().use{out->
                                    val buf=ByteArray(65536);var n:Long=0
                                    while(true){coroutineContext.ensureActive();val count=input.read(buf);if(count<0)break;n+=count;require(n<=100L*1024*1024);out.write(buf,0,count)}
                                }} ?: error("Файл недоступен")
                                file
                            }.getOrElse{file.delete();if(it is CancellationException) throw it;null}
                        }
                    }
                    if(result.size!=uris.size) error="Не удалось импортировать все изображения"
                    if(result.isNotEmpty()) add(result) else busy=false
                }catch(e:CancellationException){created.forEach{it.delete()};throw e}catch(_:Exception){created.forEach{it.delete()};busy=false;error="Не удалось импортировать изображения"}
            }
        }
    }
    fun openGallery(fromCamera:Boolean){
        galleryFromCamera=fromCamera
        if(fromCamera)liveCamera=false
        try{gallery.launch("image/*")}
        catch(_:Exception){
            galleryFromCamera=false
            // Keep the draft fallback visible if the picker cannot launch; the
            // prior camera session was already disarmed by its gallery button.
            error="Галерея недоступна."
        }
    }
    fun export(uri:Uri?,mime:String){
        if(uri==null)return
        val snapshot=pages.toList();val index=selected
        busy=true
        scope.launch {
            try{
                withContext(Dispatchers.IO){
                    context.contentResolver.openOutputStream(uri,"w")?.use{stream->
                        if(mime=="application/pdf") writeScannedPdf(snapshot,stream)
                        else writeScannedImage(snapshot[index],mime,stream)
                    } ?: error("Не удалось создать файл")
                }
                if(mime=="application/pdf") onSaved(uri) else error="Изображение сохранено"
            }catch(e:CancellationException){throw e}catch(e:Exception){error="Не удалось сохранить файл. Проверьте свободное место."}
            finally{busy=false}
        }
    }
    val savePdf=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { export(it,"application/pdf") }
    val saveJpeg=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { export(it,"image/jpeg") }
    val savePng=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { export(it,"image/png") }
    val page=pages.getOrNull(selected)
    fun retryDetection(page:ScanPage){
        busy=true
        scope.launch{
            try{
                val corners=withContext(Dispatchers.IO){
                    val bitmap=decodeScan(page.file,800)
                    try{estimateCorners(bitmap,420)}finally{bitmap.recycle()}
                }
                val index=pages.indexOfFirst{it.file==page.file}
                if(index>=0){
                    val current=pages[index]
                    pages[index]=if(corners==null)current.copy(autoMissing=true)
                        else current.copy(points=corners,autoMissing=false)
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){error="Не удалось определить границы. Поправьте их вручную."}
            finally{busy=false}
        }
    }
    DisposableEffect(image) { val old=image; onDispose { old?.recycle() } }
    LaunchedEffect(page?.file,crop,if(crop)null else page){
        image=null
        previewLoading=page!=null
        if(page!=null) {
            var loaded:Bitmap?=null
            try {
                withContext(Dispatchers.IO) {
                    loaded=runCatching {if(crop)decodeScan(page.file,1000) else correctedScan(page,1000)}.getOrNull()
                }
                image=loaded
                loaded=null
            } finally { loaded?.recycle() }
            previewLoading=false
        }
    }
    var captureBusy by remember(liveCamera){mutableStateOf(false)}
    // Read the state while composing. Reading it inside a SideEffect used to leave
    // the parent tab strip hidden after the first permission/initialization transition.
    val showTabs = !captureBusy && pages.isEmpty() && !busy && !confirmExit &&
        pendingName==null && !galleryFromCamera && error==null && (entryHandled || !hasCamera)
    Column(Modifier.fillMaxSize()) {
    Box(Modifier.weight(1f).fillMaxWidth()) {
    if(liveCamera){
        LiveScannerCamera(
            auto=autoCapture,
            onCaptureBusy={captureBusy=it},
            onAutoChange={autoCapture=it},
            pageCount=pages.size,
            onBack={liveCamera=false;if(pages.isEmpty())onBack()},
            onSystemCamera={liveCamera=false;systemCamera()},
            onGallery={openGallery(true)},
            onCaptured={file->
                liveCamera=false
                add(listOf(file))
            }
        )
    } else {
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding(),contentAlignment=Alignment.TopCenter){
    val shortEditor=page!=null&&maxHeight<540.dp
    val scroll=rememberScrollState()
    Column(Modifier.widthIn(max=760.dp).fillMaxSize().then(if(shortEditor)Modifier.verticalScroll(scroll) else Modifier).padding(horizontal=16.dp,vertical=6.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){
            TextButton(onClick=::back,enabled=!busy){Text("‹ Назад")}
            Text("Сканер",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f))
            Text("${pages.size}/50")
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Button(enabled=!busy&&pages.size<50&&hasCamera,onClick=::openCamera,modifier=Modifier.weight(1f)){
                Text(if(pages.isEmpty())"Камера" else "Добавить страницу")
            }
            FilledTonalButton(enabled=!busy&&pages.size<50,onClick={openGallery(false)},modifier=Modifier.weight(1f)){Text("Из галереи")}
        }
        if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if(page==null){
            Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
                Text(if(hasCamera) "Сфотографируйте документ или выберите изображения" else "Камера недоступна. Выберите изображения из галереи.")
            }
        }else{
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp),verticalAlignment=Alignment.CenterVertically){
                FilterChip(crop,{crop=true},{Text("Границы",maxLines=1)},enabled=!busy,modifier=Modifier.weight(1f))
                FilterChip(!crop,{crop=false},{Text("Результат",maxLines=1)},enabled=!busy,modifier=Modifier.weight(1f))
                if(crop){
                    TextButton(enabled=!busy,onClick={retryDetection(page)},contentPadding=PaddingValues(horizontal=4.dp)){Text("Авто")}
                    TextButton(enabled=!busy,onClick={pages[selected]=page.copy(points=fullCorners,autoMissing=false)},contentPadding=PaddingValues(horizontal=4.dp)){Text("Сброс")}
                }
            }
            val bitmap=image
            Box((if(shortEditor)Modifier.height(200.dp) else Modifier.weight(1f)).fillMaxWidth().clip(RoundedCornerShape(14.dp)).border(1.dp,MaterialTheme.colorScheme.outlineVariant,RoundedCornerShape(14.dp)),contentAlignment=Alignment.Center){
                if(bitmap!=null){
                    if(crop) CropPreview(bitmap,page.points,!busy){ q->pages[selected]=pages[selected].copy(points=q,autoMissing=false)}
                    else Image(bitmap.asImageBitmap(),"Результат",Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                }else if(previewLoading) CircularProgressIndicator() else Text("Предпросмотр недоступен")
            }
            if(crop) Text(
                if(page.autoMissing) "Границы не найдены. Нажмите «Авто» ещё раз или поправьте углы вручную."
                else "Поправьте углы, если нужно",
                style=MaterialTheme.typography.bodySmall,
                color=if(page.autoMissing)MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                ScanFilter.entries.forEach{f->FilterChip(page.filter==f,{pages[selected]=page.copy(filter=f);crop=false},{Text(f.label)},enabled=!busy)}
            }
            LazyRow(horizontalArrangement=Arrangement.spacedBy(4.dp)){itemsIndexed(pages){i,_->FilterChip(i==selected,{selected=i;crop=true},{Text("${i+1}")},enabled=!busy)}}
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                TextButton(enabled=!busy&&selected>0,onClick={val old=pages.removeAt(selected);selected--;pages.add(selected,old)}){Text("←")}
                TextButton(enabled=!busy&&selected<pages.lastIndex,onClick={val old=pages.removeAt(selected);selected++;pages.add(selected,old)}){Text("→")}
                TextButton(enabled=!busy,onClick={pages[selected]=page.copy(rotation=(page.rotation+90)%360);crop=false}){Text("Повернуть")}
                TextButton(enabled=!busy,onClick={pages.removeAt(selected).file.delete();selected=selected.coerceAtMost((pages.size-1).coerceAtLeast(0))}){Text("Удалить")}
            }
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                listOf("application/pdf" to "PDF","image/jpeg" to "JPEG","image/png" to "PNG").forEach{(mime,label)->FilterChip(output==mime,{output=mime},{Text(label)},enabled=!busy)}
            }
            Button(enabled=!busy,onClick={
                val name="Скан_"+System.currentTimeMillis()
                when(output){"image/jpeg"->saveJpeg.launch("$name.jpg");"image/png"->savePng.launch("$name.png");else->savePdf.launch("$name.pdf")}
            },modifier=Modifier.fillMaxWidth()){Text(if(output=="application/pdf")"Сохранить PDF · ${pages.size} стр." else "Сохранить выбранную страницу")}
        }
    }
    }
    } // non-live editor
    } // bounded content; reserve exactly the measured tab strip for idle capture
    if(showTabs) bottomNav()
    }
    error?.let{message->AlertDialog(onDismissRequest={error=null},text={Text(message)},confirmButton={TextButton(onClick={error=null}){Text("ОК")}})}
    if(confirmExit)AlertDialog(onDismissRequest={confirmExit=false},title={Text("Закрыть сканер?")},text={Text("Несохранённые страницы будут удалены.")},confirmButton={TextButton(onClick={confirmExit=false;onBack()}){Text("Закрыть")}},dismissButton={TextButton(onClick={confirmExit=false}){Text("Отмена")}})
}

@Composable
private fun CropPreview(bitmap:Bitmap,points:List<ScanPoint>,enabled:Boolean,onChange:(List<ScanPoint>)->Unit){
    val edgeColor=MaterialTheme.colorScheme.primary
    val current by rememberUpdatedState(points)
    val update by rememberUpdatedState(onChange)
    BoxWithConstraints(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
        val ratio=bitmap.width.toFloat()/bitmap.height
        val w=min(maxWidth.value,maxHeight.value*ratio).dp
        val h=w/ratio
        Box(Modifier.size(w,h)){
            Image(bitmap.asImageBitmap(),"Документ",Modifier.fillMaxSize(),contentScale=ContentScale.FillBounds)
            Canvas(Modifier.fillMaxSize().pointerInput(enabled,bitmap){
                if(enabled){
                    var dragging=-1
                    detectDragGestures(onDragStart={pos->
                        dragging=current.indices.minByOrNull{ i-> val p=current[i];(Offset(p.x*size.width,p.y*size.height)-pos).getDistance()}?:-1
                    },onDragEnd={dragging=-1},onDragCancel={dragging=-1}){change,delta->
                        if(dragging>=0){
                            change.consume()
                            val p=current[dragging]
                            val width = size.width.coerceAtLeast(1)
                            val height = size.height.coerceAtLeast(1)
                            val next=current.toMutableList().apply{set(dragging,ScanPoint((p.x+delta.x/width).coerceIn(0f,1f),(p.y+delta.y/height).coerceIn(0f,1f)))}
                            if(validCorners(next))update(next)
                        }
                    }
                }
            }){
                val corners=points.map{Offset(it.x*size.width,it.y*size.height)}
                for(i in 0..3)drawLine(edgeColor,corners[i],corners[(i+1)%4],strokeWidth=3.dp.toPx())
                corners.forEach{drawCircle(Color.Black,10.dp.toPx(),it);drawCircle(Color.White,7.dp.toPx(),it)}
            }
        }
    }
}
