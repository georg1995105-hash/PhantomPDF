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
import androidx.core.view.doOnLayout
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import java.util.concurrent.Executors

private data class Detection(val corners:List<Offset>,val contrast:Int)

private fun detectFrame(frame:ImageProxy):Detection? {
    val plane=frame.planes.firstOrNull()?:return null
    val buffer=plane.buffer.duplicate()
    val rect=frame.cropRect
    val w=128
    val h=128
    val values=IntArray(w*h)
    for(y in 0 until h) for(x in 0 until w) {
        val sx=rect.left+x*rect.width()/w
        val sy=rect.top+y*rect.height()/h
        val index=sy*plane.rowStride+sx*plane.pixelStride
        if(index>=buffer.limit())return null
        values[y*w+x]=buffer.get(index).toInt() and 255
    }
    val contour=detectDocument(values,w,h,true) ?: return null
    val corners=contour.corners.map{Offset(it.x,it.y)}
    val rotated=corners.map {p -> when(frame.imageInfo.rotationDegrees){90->Offset(1-p.y,p.x);180->Offset(1-p.x,1-p.y);270->Offset(p.y,1-p.x);else->p}}
    // Use a consistent order regardless of device orientation.
    val ordered=listOf(rotated.minByOrNull{it.x+it.y}?:return null,
        rotated.maxByOrNull{it.x-it.y}?:return null,
        rotated.maxByOrNull{it.x+it.y}?:return null,
        rotated.minByOrNull{it.x-it.y}?:return null)
    return Detection(ordered,contour.contrast)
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
    BackHandler { if(!capturing)onBack() }
    DisposableEffect(Unit){live=true;onDispose{live=false}}
    val view=preview
    DisposableEffect(granted,view,owner) {
        var active=true
        val worker=Executors.newSingleThreadExecutor()
        var provider:ProcessCameraProvider?=null
        if(granted&&view!=null) view.doOnLayout {
            if(!active)return@doOnLayout
            val future=ProcessCameraProvider.getInstance(context)
            future.addListener({
                if(active)try {
                    provider=future.get()
                    val imageCapture=ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build()
                    val imagePreview=Preview.Builder().build().also{it.setSurfaceProvider(view.surfaceProvider)}
                    val analyzer=ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                    var previous:Detection?=null
                    var stableSince=0L
                    var lastAnalysis=0L
                    analyzer.setAnalyzer(worker){ frame ->
                        try {
                            val now=android.os.SystemClock.elapsedRealtime()
                            if(now-lastAnalysis<120L)return@setAnalyzer
                            lastAnalysis=now
                            val result=detectFrame(frame)
                            val stable=result!=null&&previous!=null&&result.corners.indices.all{(result.corners[it]-previous!!.corners[it]).getDistance()<.025f}
                            if(!stable)stableSince=now
                            previous=result
                            val stableFor=now-stableSince
                            main.execute {
                                if(active){
                                    val shown=detection
                                    if(result==null || shown==null || result.corners.indices.any{(result.corners[it]-shown.corners[it]).getDistance()>.008f}) {
                                        if(shown!=null || result!=null)detection=result
                                    }
                                    if(aligned&&result!=null&&result.contrast>=65&&stable&&stableFor>1100&&currentAuto)take()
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
    val colors=MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {
        if(granted&&!failed) {
            AndroidView(
                factory={PreviewView(it).apply {
                    scaleType=PreviewView.ScaleType.FILL_CENTER
                    implementationMode=PreviewView.ImplementationMode.COMPATIBLE
                    preview=this
                }},
                modifier=Modifier.fillMaxSize()
            )
            if(aligned)detection?.let {d ->
                Canvas(Modifier.fillMaxSize()) {
                    val points=d.corners.map{Offset(it.x*size.width,it.y*size.height)}
                    points.indices.forEach{i->
                        drawLine(colors.primary,points[i],points[(i+1)%4],3.dp.toPx())
                        drawCircle(colors.primary,5.dp.toPx(),points[i])
                    }
                }
            }
        } else Column(Modifier.padding(24.dp),horizontalAlignment=Alignment.CenterHorizontally) {
            Text(if(!granted)"Камере нужен доступ" else "Не удалось запустить камеру")
            TextButton(onClick={if(!granted)permission.launch(Manifest.permission.CAMERA) else onFallback()}) {
                Text(if(!granted)"Разрешить" else "Открыть системную камеру")
            }
        }
        Surface(
            modifier=Modifier.align(Alignment.TopCenter).fillMaxWidth(),
            color=colors.surface.copy(alpha=.92f)
        ) {
            Row(Modifier.statusBarsPadding().displayCutoutPadding().padding(horizontal=8.dp),
                verticalAlignment=Alignment.CenterVertically) {
                TextButton(onClick=onBack,enabled=!capturing){Text("‹")}
                Text("Сканер документов",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
                IconButton(enabled=camera?.cameraInfo?.hasFlashUnit()==true&&!capturing,onClick={
                    flash=!flash;camera?.cameraControl?.enableTorch(flash)
                }) {Text(if(flash)"⚡" else "ϟ")}
            }
        }
        Surface(
            modifier=Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
            color=colors.surface.copy(alpha=.92f)
        ) {
            Column(Modifier.navigationBarsPadding().displayCutoutPadding().padding(horizontal=16.dp,vertical=10.dp),
                horizontalAlignment=Alignment.CenterHorizontally,
                verticalArrangement=Arrangement.spacedBy(4.dp)) {
                if(granted&&!failed) {
                    Text(if(capturing)"Сохраняем снимок…" else if(capture==null)"Запускаем камеру…" else if(detection!=null)"Документ обнаружен · держите ровно" else "Поместите документ целиком в кадр",
                        color=if(detection!=null)colors.primary else colors.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        Text("Автоматический захват",Modifier.weight(1f))
                        Switch(auto,{auto=it},enabled=!capturing)
                    }
                    Button(onClick=::take,shape=CircleShape,enabled=capture!=null&&!capturing,
                        modifier=Modifier.size(68.dp),contentPadding=PaddingValues(0.dp)) {
                        Text("●",style=MaterialTheme.typography.headlineMedium)
                    }
                }
            }
        }
    }
}
