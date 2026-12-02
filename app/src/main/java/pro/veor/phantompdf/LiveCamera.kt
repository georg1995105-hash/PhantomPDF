package pro.veor.phantompdf

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs

private data class Detection(val corners:List<Offset>,val contrast:Int)

private fun detectFrame(frame:ImageProxy):Detection? {
    val plane=frame.planes.firstOrNull()?:return null
    val buffer=plane.buffer.duplicate()
    val rect=frame.cropRect
    val w=96
    val h=96
    val values=IntArray(w*h)
    for(y in 0 until h) for(x in 0 until w) {
        val sx=rect.left+x*rect.width()/w
        val sy=rect.top+y*rect.height()/h
        val index=sy*plane.rowStride+sx*plane.pixelStride
        if(index>=buffer.limit())return null
        values[y*w+x]=buffer.get(index).toInt() and 255
    }
    val sorted=values.sorted()
    val low=sorted[sorted.size/8];val high=sorted[sorted.size*7/8]
    if(high-low<55 || high<125)return null
    val threshold=(low+high)/2
    val points=ArrayList<Offset>()
    for(y in 2 until h-2)for(x in 2 until w-2){
        if(values[y*w+x]>=threshold&&values[y*w+x-1]>=threshold&&values[y*w+x+1]>=threshold&&values[(y-1)*w+x]>=threshold&&values[(y+1)*w+x]>=threshold)
            points.add(Offset(x.toFloat()/w,y.toFloat()/h))
    }
    if(points.size<values.size/5||points.size>values.size*.85)return null
    val corners=listOf(points.minByOrNull{it.x+it.y}?:return null,points.maxByOrNull{it.x-it.y}?:return null,points.maxByOrNull{it.x+it.y}?:return null,points.minByOrNull{it.x-it.y}?:return null)
    if(corners.any{it.x<.05f||it.x>.95f||it.y<.05f||it.y>.95f})return null
    if(corners.indices.any{(corners[it]-corners[(it+1)%4]).getDistance()<.35f})return null
    val rotated=corners.map {p -> when(frame.imageInfo.rotationDegrees){90->Offset(1-p.y,p.x);180->Offset(1-p.x,1-p.y);270->Offset(p.y,1-p.x);else->p}}
    return Detection(rotated,high-low)
}

@Composable
fun LiveDocumentCamera(directory:File,onBack:()->Unit,onFallback:()->Unit,onCaptured:(File)->Unit) {
    val context=LocalContext.current
    val owner=LocalLifecycleOwner.current
    val main=remember {ContextCompat.getMainExecutor(context)}
    var granted by remember {mutableStateOf(ContextCompat.checkSelfPermission(context,Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED)}
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){granted=it}
    LaunchedEffect(Unit){if(!granted)permission.launch(Manifest.permission.CAMERA)}
    var preview by remember {mutableStateOf<PreviewView?>(null)}
    var camera by remember {mutableStateOf<Camera?>(null)}
    var capture by remember {mutableStateOf<ImageCapture?>(null)}
    var detection by remember {mutableStateOf<Detection?>(null)}
    var aligned by remember {mutableStateOf(false)}
    var failed by remember {mutableStateOf(false)}
    var capturing by remember {mutableStateOf(false)}
    var auto by remember {mutableStateOf(true)}
    var flash by remember {mutableStateOf(false)}
    val currentAuto by rememberUpdatedState(auto)
    val currentCapture by rememberUpdatedState(capture)
    val currentOnCaptured by rememberUpdatedState(onCaptured)
    var live by remember {mutableStateOf(true)}
    fun take() {
        val imageCapture=currentCapture?:return
        if(capturing||!live)return
        capturing=true
        val file=try {File.createTempFile("capture-",".jpg",directory)} catch(e:Exception){capturing=false;failed=true;return}
        imageCapture.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(),main,object:ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output:ImageCapture.OutputFileResults) {
                if(live) currentOnCaptured(file) else file.delete()
            }
            override fun onError(exception:ImageCaptureException){file.delete();if(live){capturing=false;failed=true}}
        })
    }
    BackHandler(enabled=!capturing,onBack=onBack)
    DisposableEffect(Unit){live=true;onDispose{live=false}}
    val view=preview
    DisposableEffect(granted,view,owner) {
        var active=true
        val worker=Executors.newSingleThreadExecutor()
        var provider:ProcessCameraProvider?=null
        if(granted&&view!=null) {
            val future=ProcessCameraProvider.getInstance(context)
            future.addListener({
                if(active)try {
                    provider=future.get()
                    val imageCapture=ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build()
                    val imagePreview=Preview.Builder().build().also{it.setSurfaceProvider(view.surfaceProvider)}
                    val analyzer=ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                    var previous:Detection?=null
                    var stableSince=0L
                    analyzer.setAnalyzer(worker){ frame ->
                        try {
                            val result=detectFrame(frame)
                            val now=android.os.SystemClock.elapsedRealtime()
                            val stable=result!=null&&previous!=null&&result.corners.indices.all{(result.corners[it]-previous!!.corners[it]).getDistance()<.025f}
                            if(!stable)stableSince=now
                            previous=result
                            val stableFor=now-stableSince
                            main.execute {
                                if(active){
                                    detection=result
                                    if(result!=null&&stable&&stableFor>1000&&currentAuto)take()
                                }
                            }
                        } catch(_:Exception){} finally{frame.close()}
                    }
                    provider!!.unbindAll()
                    val viewport=view.viewPort
                    if(viewport!=null) {
                        val group=UseCaseGroup.Builder().setViewPort(viewport).addUseCase(imagePreview).addUseCase(imageCapture).addUseCase(analyzer).build()
                        camera=provider!!.bindToLifecycle(owner,CameraSelector.DEFAULT_BACK_CAMERA,group)
                        aligned=true
                    } else camera=provider!!.bindToLifecycle(owner,CameraSelector.DEFAULT_BACK_CAMERA,imagePreview,imageCapture,analyzer)
                    capture=imageCapture
                }catch(e:Exception){failed=true}
            },main)
        }
        onDispose{active=false;provider?.unbindAll();worker.shutdown();capture=null;camera=null}
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically){
            TextButton(onClick=onBack,enabled=!capturing){Text("‹")}
            Text("Сканер документов",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
            IconButton(enabled=camera?.cameraInfo?.hasFlashUnit()==true&&!capturing,onClick={flash=!flash;camera?.cameraControl?.enableTorch(flash)}){Text(if(flash)"⚡" else "ϟ")}
        }
        Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center) {
            if(granted&&!failed) {
                AndroidView(factory={PreviewView(it).apply{scaleType=PreviewView.ScaleType.FILL_CENTER;implementationMode=PreviewView.ImplementationMode.COMPATIBLE;preview=this}},modifier=Modifier.fillMaxSize())
                val outline=MaterialTheme.colorScheme.primary
                if(aligned) detection?.let {d ->
                    Canvas(Modifier.fillMaxSize()) {
                        val points=d.corners.map{Offset(it.x*size.width,it.y*size.height)}
                        points.indices.forEach{i->drawLine(outline,points[i],points[(i+1)%4],3.dp.toPx());drawCircle(outline,5.dp.toPx(),points[i])}
                    }
                }
            } else Column(horizontalAlignment=Alignment.CenterHorizontally) {
                Text(if(!granted)"Камере нужен доступ" else "Не удалось запустить камеру")
                TextButton(onClick={if(!granted)permission.launch(Manifest.permission.CAMERA) else onFallback()}){Text(if(!granted)"Разрешить" else "Открыть системную камеру")}
            }
        }
        Text(if(capturing)"Сохраняем снимок…" else if(detection!=null)"Документ обнаружен · держите ровно" else "Поместите документ целиком в кадр",color=if(detection!=null)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment=Alignment.CenterVertically){Text("Автоматический захват",Modifier.weight(1f));Switch(auto,{auto=it},enabled=!capturing)}
        Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center){
            Button(onClick=::take,shape=CircleShape,enabled=capture!=null&&!capturing,modifier=Modifier.size(72.dp),contentPadding=PaddingValues(0.dp)){Text("●",style=MaterialTheme.typography.headlineMedium)}
        }
    }
}
