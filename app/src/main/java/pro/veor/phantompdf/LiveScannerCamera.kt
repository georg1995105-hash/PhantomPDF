package pro.veor.phantompdf

import android.annotation.SuppressLint
import android.os.SystemClock
import android.view.Surface
import android.view.MotionEvent
import android.util.Rational
import androidx.activity.compose.BackHandler
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.camera.view.TransformExperimental
import androidx.camera.view.transform.CoordinateTransform
import androidx.camera.view.transform.ImageProxyTransformFactory
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.*

private data class CameraQuality(val corners:List<BoundaryPoint>?,val message:String,val eligible:Boolean=corners!=null)

// Analysis deliberately operates on landscape sensor coordinates: only frame-to-frame
// motion stability is compared, so no dependency on display orientation or preview crop.
private fun inspectFrame(image:ImageProxy):CameraQuality{
    val plane=image.planes.firstOrNull()?:return CameraQuality(null,"Кадр недоступен")
    val rect=image.cropRect
    val factor=min(1f,220f/max(rect.width(),rect.height()))
    val width=(rect.width()*factor).roundToInt()
    val height=(rect.height()*factor).roundToInt()
    if(min(width,height)<24)return CameraQuality(null,"Кадр недоступен")
    val gray=IntArray(width*height)
    val buffer=plane.buffer
    val base=buffer.position()
    for(y in 0 until height){
        val sy=rect.top+((y+.5f)*rect.height()/height).toInt().coerceAtMost(rect.height()-1)
        for(x in 0 until width){
            val sx=rect.left+((x+.5f)*rect.width()/width).toInt().coerceAtMost(rect.width()-1)
            val pos=base+sy*plane.rowStride+sx*plane.pixelStride
            if(pos !in base until buffer.limit())return CameraQuality(null,"Кадр недоступен")
            gray[y*width+x]=buffer.get(pos).toInt() and 0xff
        }
    }
    val corners=DocumentBoundary.detect(gray,width,height)?:return CameraQuality(null,"Поместите документ целиком в кадр")
    // Do not auto-trigger if detected corners are clipped at the preview boundary.
    if(corners.any { it.x<.008f||it.x>.992f||it.y<.008f||it.y>.992f })
        return CameraQuality(corners,"Оставьте немного места вокруг документа",false)
    val minX=(corners.minOf{it.x}*width).toInt()
    val maxX=(corners.maxOf{it.x}*width).toInt()
    val minY=(corners.minOf{it.y}*height).toInt()
    val maxY=(corners.maxOf{it.y}*height).toInt()
    var luma=0L;var count=0;var edgeCount=0;var sharpCount=0
    for(y in max(1,minY+2)..min(height-2,maxY-2)){
        for(x in max(1,minX+2)..min(width-2,maxX-2)){
            // Exclude the background beyond a perspective-distorted polygon.
            if(!corners.indices.all{ i ->
                val a=corners[i];val b=corners[(i+1)%4]
                (b.x-a.x)*(y.toFloat()/height-a.y)-(b.y-a.y)*(x.toFloat()/width-a.x)>=0f
            })continue
            val p=y*width+x;val v=gray[p]
            luma+=v;count++
            val gradient=abs(gray[p-1]-gray[p+1])+abs(gray[p-width]-gray[p+width])
            if(gradient>=26){
                edgeCount++
                val laplacian=abs(gray[p-1]+gray[p+1]+gray[p-width]+gray[p+width]-4*v)
                if(laplacian>=18)sharpCount++
            }
        }
    }
    if(count<40||luma.toDouble()/count<50)return CameraQuality(corners,"Добавьте света",false)
    // Conservative blur check only when enough text/texture is present. A plain sheet
    // remains manually capturable, and the detector has already confirmed sharp edges.
    if(edgeCount>count/50&&sharpCount.toDouble()/edgeCount<.23)return CameraQuality(corners,"Наведите резкость",false)
    return CameraQuality(corners,"Держите камеру неподвижно")
}

/** CameraX preview and optional automatic capture; no Google Play services required. */
@SuppressLint("MissingPermission")
@androidx.annotation.OptIn(TransformExperimental::class)
@Composable
internal fun LiveScannerCamera(
    auto:Boolean,
    onAutoChange:(Boolean)->Unit,
    pageCount:Int,
    onBack:()->Unit,
    onSystemCamera:()->Unit,
    onGallery:()->Unit,
    onCaptured:(File)->Unit,
    onCaptureBusy:(Boolean)->Unit = {}
){
    val context=LocalContext.current
    val lifecycle=LocalLifecycleOwner.current
    val main=remember(context){ContextCompat.getMainExecutor(context)}
    val previewView=remember(context){
        PreviewView(context).apply {
            implementationMode=PreviewView.ImplementationMode.COMPATIBLE
            scaleType=PreviewView.ScaleType.FIT_CENTER
        }
    }
    val onCapturedCurrent by rememberUpdatedState(onCaptured)
    val onBackCurrent by rememberUpdatedState(onBack)
    val captured=remember{AtomicBoolean(false)}
    var busy by remember{mutableStateOf(false)}
    SideEffect { onCaptureBusy(busy) }
    var status by remember{mutableStateOf("Подключаем камеру…")}
    var failed by remember{mutableStateOf(false)}
    val autoCurrent by rememberUpdatedState(auto)
    val onAutoChangeCurrent by rememberUpdatedState(onAutoChange)
    var previewSize by remember { mutableStateOf(IntSize.Zero) }
    var outline by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var outlineReady by remember { mutableStateOf(false) }
    var torch by remember{mutableStateOf(false)}
    var camera by remember{mutableStateOf<Camera?>(null)}
    var capture by remember{mutableStateOf<ImageCapture?>(null)}
    var analyserReady by remember{mutableStateOf(false)}
    val active=remember{AtomicBoolean(false)}
    val activeSession=remember { AtomicReference<Any?>(null) }
    fun takePhoto(){
        val capturer=capture?:return
        val token=activeSession.get()?:return
        if(!active.get()||!captured.compareAndSet(false,true))return
        fun currentSession()=active.get()&&activeSession.get()===token
        busy=true;status="Сохраняем снимок…"
        val dir=File(context.cacheDir,"scanner").apply{mkdirs()}
        val file=File(dir,UUID.randomUUID().toString()+".jpg")
        try{
            capturer.targetRotation=previewView.display?.rotation?:Surface.ROTATION_0
            capturer.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(),main,object:ImageCapture.OnImageSavedCallback{
            override fun onImageSaved(outputFileResults:ImageCapture.OutputFileResults){
                if(!currentSession()){file.delete();return}
                if(file.length()>0)onCapturedCurrent(file)
                else {
                    file.delete();captured.set(false)
                    onAutoChangeCurrent(false);busy=false;status="Не удалось сохранить снимок"
                }
            }
            override fun onError(exception:ImageCaptureException){
                file.delete()
                if(currentSession()){captured.set(false);onAutoChangeCurrent(false);busy=false;status="Не удалось сделать снимок. Попробуйте ещё раз."}
            }
        })
        }catch(_:Exception){
            file.delete()
            if(currentSession()){captured.set(false);onAutoChangeCurrent(false);busy=false;status="Не удалось сделать снимок. Попробуйте ещё раз."}
        }
    }
    val currentTakePhoto by rememberUpdatedState(::takePhoto)
    BackHandler { if(!busy){active.set(false);onBackCurrent()} }
    DisposableEffect(lifecycle,previewView,previewSize){
        if(previewSize.width<=0 || previewSize.height<=0)return@DisposableEffect onDispose{}
        val token=Any()
        activeSession.set(token)
        active.set(true)
        captured.set(false)
        busy=false
        failed=false
        torch=false
        val sessionAlive=AtomicBoolean(true)
        outline=emptyList()
        outlineReady=false
        capture=null
        camera=null
        analyserReady=false
        status="Подключаем камеру…"
        val executor=Executors.newSingleThreadExecutor()
        val future=runCatching{ProcessCameraProvider.getInstance(context)}.getOrElse{
            sessionAlive.set(false)
            if(activeSession.compareAndSet(token,null))active.set(false)
            failed=true;status="Не удалось открыть камеру";executor.shutdownNow();return@DisposableEffect onDispose{}
        }
        var provider:ProcessCameraProvider?=null
        var analysis:ImageAnalysis?=null
        var preview:Preview?=null
        var imageCapture:ImageCapture?=null
        future.addListener({
            if(sessionAlive.get()&&active.get()&&activeSession.get()===token)try{
                val instance=future.get();provider=instance
                val rotation=previewView.display?.rotation?:Surface.ROTATION_0
                // The shared FOV makes analysis and PreviewView coordinates correspond.
                val viewPort=ViewPort.Builder(Rational(previewSize.width,previewSize.height),rotation)
                    .setScaleType(ViewPort.FIT).build()
                val transformFactory=ImageProxyTransformFactory().apply {
                    setUsingCropRect(true)
                    setUsingRotationDegrees(false)
                }
                val viewUseCase=Preview.Builder().setTargetRotation(rotation).build()
                preview=viewUseCase
                viewUseCase.setSurfaceProvider(previewView.surfaceProvider)
                val photo=ImageCapture.Builder().setTargetRotation(rotation)
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build()
                imageCapture=photo
                val analyzer=ImageAnalysis.Builder().setTargetRotation(rotation)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                analysis=analyzer
                var lastCheck=0L;var stableSince=0L;var baseline:List<BoundaryPoint>?=null;var stableFrames=0
                analyzer.setAnalyzer(executor){image->
                    try{
                        val time=SystemClock.elapsedRealtime()
                        if(!sessionAlive.get()||!active.get()||activeSession.get()!==token||captured.get()||time-lastCheck<220)return@setAnalyzer
                        lastCheck=time
                        val quality=inspectFrame(image)
                        val points=quality.corners?.takeIf { quality.eligible }
                        val old=baseline
                        if(points==null){baseline=null;stableSince=0;stableFrames=0}
                        else if(old==null||points.zip(old).any{(a,b)->hypot(a.x-b.x,a.y-b.y)>.023f}){
                            baseline=points;stableSince=time;stableFrames=1
                        }else stableFrames++
                        val ready=points!=null&&time-stableSince>=700&&stableFrames>=3
                        // Extract transforms while the ImageProxy is still open. Only use
                        // the mapped outline when PreviewView has a valid output transform.
                        val imageTransform=quality.corners?.let { runCatching{transformFactory.getOutputTransform(image)}.getOrNull() }
                        val framePoints=quality.corners?.flatMap{
                            listOf(it.x*(image.cropRect.width()-1),it.y*(image.cropRect.height()-1))
                        }?.toFloatArray()
                        main.execute{
                            if(sessionAlive.get()&&active.get()&&activeSession.get()===token&&!captured.get()){
                                val target=runCatching{previewView.outputTransform}.getOrNull()
                                val mapped=if(imageTransform!=null&&framePoints!=null&&target!=null)
                                    runCatching {
                                        CoordinateTransform(imageTransform,target).mapPoints(framePoints)
                                        framePoints.toList().chunked(2).map { Offset(it[0],it[1]) }
                                            .takeIf { q ->
                                                q.size==4 && q.all{it.x.isFinite()&&it.y.isFinite()&&
                                                    it.x in 0f..previewView.width.toFloat()&&it.y in 0f..previewView.height.toFloat()} &&
                                                    abs(q.indices.sumOf { i ->
                                                        val a=q[i];val b=q[(i+1)%4]
                                                        (a.x*b.y-a.y*b.x).toDouble()
                                                    })/2 > previewView.width.toDouble()*previewView.height*.01
                                            }
                                    }.getOrNull() else null
                                outline=mapped.orEmpty()
                                outlineReady=ready&&mapped!=null
                                status=when{
                                    ready&&mapped!=null -> "Документ готов к съёмке"
                                    ready -> "Границы найдены. Сделайте снимок вручную."
                                    else -> quality.message
                                }
                                if(ready&&mapped!=null&&autoCurrent)currentTakePhoto()
                            }
                        }
                    }catch(_:Exception){
                        baseline=null;stableSince=0;stableFrames=0
                        main.execute{if(sessionAlive.get()&&active.get()&&activeSession.get()===token&&!captured.get()){
                            outline=emptyList();outlineReady=false
                            status="Совместите документ с кадром или снимите вручную"
                        }}
                    }finally{image.close()}
                }
                val selector=if(instance.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA))CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
                camera=try{
                    val group=UseCaseGroup.Builder().setViewPort(viewPort).addUseCase(viewUseCase)
                        .addUseCase(photo).addUseCase(analyzer).build()
                    instance.bindToLifecycle(lifecycle,selector,group).also{analyserReady=true}
                }
                catch(_:Exception){
                    // Some older cameras cannot support all three use cases simultaneously.
                    instance.unbind(viewUseCase,photo,analyzer)
                    analyzer.clearAnalyzer()
                    analyserReady=false
                    val group=UseCaseGroup.Builder().setViewPort(viewPort).addUseCase(viewUseCase)
                        .addUseCase(photo).build()
                    instance.bindToLifecycle(lifecycle,selector,group)
                }
                capture=photo
                previewView.setOnTouchListener { view,event ->
                    if(event.action==MotionEvent.ACTION_UP){
                        view.performClick()
                        if(!busy)runCatching{
                            val point=previewView.meteringPointFactory.createPoint(event.x,event.y)
                            camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(point).build())
                        }
                    }
                    true
                }
                status=if(analyserReady)"Поместите документ целиком в кадр" else "Автосъёмка недоступна. Сделайте снимок вручную."
            }catch(_:Exception){failed=true;status="Не удалось открыть камеру"}
        },main)
        onDispose{
            sessionAlive.set(false)
            if(activeSession.compareAndSet(token,null))active.set(false)
            previewView.setOnTouchListener(null)
            analysis?.clearAnalyzer()
            val cases=listOfNotNull(preview,imageCapture,analysis)
            if(cases.isNotEmpty())runCatching{provider?.unbind(*cases.toTypedArray())}
            executor.shutdownNow()
        }
    }
    val colors=MaterialTheme.colorScheme
    val frameColor=colors.primary
    DisposableEffect(camera,lifecycle){
        val state=camera?.cameraInfo?.torchState
        val observer=androidx.lifecycle.Observer<Int>{torch=it==androidx.camera.core.TorchState.ON}
        state?.observe(lifecycle,observer);onDispose{state?.removeObserver(observer)}
    }
    val finder:@Composable (Modifier)->Unit={ place ->
        Box(place.clip(RoundedCornerShape(16.dp)).background(Color.Black),contentAlignment=Alignment.Center){
            if(failed)Text(status,color=Color.White) else {
                AndroidView(factory={previewView},modifier=Modifier.fillMaxSize().onSizeChanged{previewSize=it})
                if(outline.size==4)Canvas(Modifier.fillMaxSize()){
                    val path=Path().apply{
                        moveTo(outline[0].x,outline[0].y)
                        outline.drop(1).forEach{lineTo(it.x,it.y)}
                        close()
                    }
                    val accent=frameColor.copy(alpha=if(outlineReady)1f else .76f)
                    drawPath(path,accent.copy(alpha=.13f))
                    drawPath(path,accent,style=Stroke(width=2.5.dp.toPx()))
                    outline.forEach{drawCircle(accent,radius=4.dp.toPx(),center=it)}
                }
                if(capture!=null&&outline.size!=4)Box(Modifier.fillMaxWidth(.78f).fillMaxHeight(.76f).border(1.dp,frameColor.copy(alpha=.65f),RoundedCornerShape(12.dp)))
            }
            if(busy)CircularProgressIndicator()
        }
    }
    val deck:@Composable ()->Unit={
        Column(Modifier.fillMaxWidth(),horizontalAlignment=Alignment.CenterHorizontally){
            if(!failed){
                Box(Modifier.fillMaxWidth().height(46.dp),contentAlignment=Alignment.Center){Text(status,style=MaterialTheme.typography.bodyMedium,color=colors.onSurfaceVariant,maxLines=2,overflow=TextOverflow.Ellipsis)}
                Row(Modifier.fillMaxWidth().heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){Text("Автосъёмка",Modifier.weight(1f));Switch(checked=auto&&analyserReady,onCheckedChange=onAutoChange,enabled=!busy&&analyserReady)}
            }else TextButton(enabled=!busy,onClick={active.set(false);onSystemCamera()}){Text("Системная камера")}
            Row(Modifier.fillMaxWidth().padding(vertical=4.dp),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                FilledTonalButton(enabled=!busy,onClick={active.set(false);onGallery()},shape=RoundedCornerShape(12.dp),contentPadding=PaddingValues(horizontal=10.dp)){Text("Из галереи")}
                val ink=if(!busy&&capture!=null)frameColor else colors.outline
                IconButton(enabled=!busy&&capture!=null,onClick={takePhoto()},modifier=Modifier.size(62.dp).border(2.dp,ink,CircleShape).semantics{contentDescription="Снять"}){Box(Modifier.size(48.dp).background(ink,CircleShape))}
                FilledTonalButton(enabled=!busy&&pageCount>0,onClick={active.set(false);onBack()},shape=RoundedCornerShape(12.dp),contentPadding=PaddingValues(horizontal=10.dp)){Text("Готово")}
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding(),contentAlignment=Alignment.TopCenter){
        val side=maxWidth>=580.dp&&maxWidth>maxHeight
        Column(Modifier.widthIn(max=1060.dp).fillMaxSize().padding(horizontal=16.dp,vertical=4.dp)){
            Row(Modifier.fillMaxWidth().height(52.dp),verticalAlignment=Alignment.CenterVertically){
                IconButton(enabled=!busy,onClick={active.set(false);onBack()}){Icon(Icons.Default.ArrowBack,"Назад")}
                Text("Сканер",Modifier.weight(1f),style=MaterialTheme.typography.headlineSmall)
                if(pageCount>0)Text("$pageCount/50",style=MaterialTheme.typography.labelMedium)
                if(camera?.cameraInfo?.hasFlashUnit()==true){
                    val label=if(torch)"Выключить подсветку" else "Включить подсветку"
                    IconToggleButton(checked=torch,enabled=!busy,onCheckedChange={next->runCatching{camera?.cameraControl?.enableTorch(next)};Unit},modifier=Modifier.semantics{contentDescription=label}){
                        val ink=if(torch)frameColor else colors.onSurfaceVariant
                        Canvas(Modifier.size(22.dp)){val w=size.width;val h=size.height;val bolt=Path().apply{moveTo(.60f*w,.04f*h);lineTo(.20f*w,.55f*h);lineTo(.46f*w,.55f*h);lineTo(.40f*w,.95f*h);lineTo(.82f*w,.43f*h);lineTo(.56f*w,.43f*h);close()};drawPath(bolt,ink,style=Stroke(1.7.dp.toPx()))}
                    }
                }
            }
            if(side)Row(Modifier.fillMaxWidth().weight(1f),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)){finder(Modifier.weight(1f).fillMaxHeight());Box(Modifier.width(268.dp)){deck()}}else{finder(Modifier.fillMaxWidth().weight(1f));deck()}
        }
    }
}
