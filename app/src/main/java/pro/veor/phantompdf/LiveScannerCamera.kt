package pro.veor.phantompdf

import android.annotation.SuppressLint
import android.os.SystemClock
import android.view.Surface
import android.view.MotionEvent
import androidx.activity.compose.BackHandler
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.*

private data class CameraQuality(val corners:List<BoundaryPoint>?,val message:String)

// Analysis deliberately operates on landscape sensor coordinates: only frame-to-frame
// motion stability is compared, so no dependency on display orientation or preview crop.
private fun inspectFrame(image:ImageProxy):CameraQuality{
    val plane=image.planes.firstOrNull()?:return CameraQuality(null,"Кадр недоступен")
    val rect=image.cropRect
    val factor=min(1f,160f/max(rect.width(),rect.height()))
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
    if(corners.any { it.x<.025f||it.x>.975f||it.y<.025f||it.y>.975f })
        return CameraQuality(null,"Оставьте немного места вокруг документа")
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
    if(count<40||luma.toDouble()/count<65)return CameraQuality(null,"Добавьте света")
    // Conservative blur check only when enough text/texture is present. A plain sheet
    // remains manually capturable, and the detector has already confirmed sharp edges.
    if(edgeCount>count/50&&sharpCount.toDouble()/edgeCount<.23)return CameraQuality(null,"Наведите резкость")
    return CameraQuality(corners,"Держите камеру неподвижно")
}

/** CameraX preview and optional automatic capture; no Google Play services required. */
@SuppressLint("MissingPermission")
@Composable
internal fun LiveScannerCamera(
    onBack:()->Unit,
    onSystemCamera:()->Unit,
    onCaptured:(File)->Unit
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
    var status by remember{mutableStateOf("Подключаем камеру…")}
    var failed by remember{mutableStateOf(false)}
    var auto by rememberSaveable{mutableStateOf(false)}
    val autoCurrent by rememberUpdatedState(auto)
    var torch by remember{mutableStateOf(false)}
    var camera by remember{mutableStateOf<Camera?>(null)}
    var capture by remember{mutableStateOf<ImageCapture?>(null)}
    var analyserReady by remember{mutableStateOf(false)}
    val active=remember{AtomicBoolean(true)}
    fun takePhoto(){
        val capturer=capture?:return
        if(!active.get()||!captured.compareAndSet(false,true))return
        busy=true;status="Сохраняем снимок…"
        val dir=File(context.cacheDir,"scanner").apply{mkdirs()}
        val file=File(dir,UUID.randomUUID().toString()+".jpg")
        try{
            capturer.targetRotation=previewView.display?.rotation?:Surface.ROTATION_0
            capturer.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(),main,object:ImageCapture.OnImageSavedCallback{
            override fun onImageSaved(outputFileResults:ImageCapture.OutputFileResults){
                if(active.get()&&file.length()>0)onCapturedCurrent(file)
                else {
                    file.delete();captured.set(false)
                    if(active.get()){auto=false;busy=false;status="Не удалось сохранить снимок"}
                }
            }
            override fun onError(exception:ImageCaptureException){
                file.delete();captured.set(false)
                if(active.get()){auto=false;busy=false;status="Не удалось сделать снимок. Попробуйте ещё раз."}
            }
        })
        }catch(_:Exception){
            file.delete();captured.set(false);auto=false;busy=false;status="Не удалось сделать снимок. Попробуйте ещё раз."
        }
    }
    val currentTakePhoto by rememberUpdatedState(::takePhoto)
    BackHandler { if(!busy)onBackCurrent() }
    DisposableEffect(lifecycle,previewView){
        active.set(true)
        val executor=Executors.newSingleThreadExecutor()
        val future=runCatching{ProcessCameraProvider.getInstance(context)}.getOrElse{
            failed=true;status="Не удалось открыть камеру";executor.shutdownNow();return@DisposableEffect onDispose{}
        }
        var provider:ProcessCameraProvider?=null
        var analysis:ImageAnalysis?=null
        var preview:Preview?=null
        var imageCapture:ImageCapture?=null
        future.addListener({
            if(active.get())try{
                val instance=future.get();provider=instance
                val rotation=previewView.display?.rotation?:Surface.ROTATION_0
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
                        if(!active.get()||captured.get()||time-lastCheck<280)return@setAnalyzer
                        lastCheck=time
                        val quality=inspectFrame(image)
                        val points=quality.corners
                        val old=baseline
                        if(points==null){baseline=null;stableSince=0;stableFrames=0}
                        else if(old==null||points.zip(old).any{(a,b)->hypot(a.x-b.x,a.y-b.y)>.023f}){
                            baseline=points;stableSince=time;stableFrames=1
                        }else stableFrames++
                        val ready=points!=null&&time-stableSince>=950&&stableFrames>=3
                        main.execute{
                            if(active.get()&&!captured.get()){
                                status=if(ready)"Документ готов к съёмке" else quality.message
                                if(ready&&autoCurrent)currentTakePhoto()
                            }
                        }
                    }catch(_:Exception){
                        baseline=null;stableSince=0;stableFrames=0
                        main.execute{if(active.get()&&!captured.get())status="Совместите документ с кадром или снимите вручную"}
                    }finally{image.close()}
                }
                val selector=if(instance.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA))CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
                camera=try{instance.bindToLifecycle(lifecycle,selector,viewUseCase,photo,analyzer).also{analyserReady=true}}
                catch(_:Exception){
                    // Some older cameras cannot support all three use cases simultaneously.
                    instance.unbind(viewUseCase,photo,analyzer)
                    analyzer.clearAnalyzer()
                    auto=false;analyserReady=false
                    instance.bindToLifecycle(lifecycle,selector,viewUseCase,photo)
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
            active.set(false)
            previewView.setOnTouchListener(null)
            analysis?.clearAnalyzer()
            val cases=listOfNotNull(preview,imageCapture,analysis)
            if(cases.isNotEmpty())runCatching{provider?.unbind(*cases.toTypedArray())}
            executor.shutdownNow()
        }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){
            TextButton(enabled=!busy,onClick=onBack){Text("‹ Назад")}
            Text("Сканирование",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f))
            if(camera?.cameraInfo?.hasFlashUnit()==true)
                TextButton(enabled=!busy,onClick={
                    val next=!torch
                    runCatching{camera?.cameraControl?.enableTorch(next)}
                    torch=next
                }){Text(if(torch)"Свет: вкл." else "Свет: выкл.")}
        }
        Box(Modifier.fillMaxWidth().weight(1f),contentAlignment=Alignment.Center){
            if(failed)Text(status)
            else AndroidView(factory={previewView},modifier=Modifier.fillMaxSize())
            if(busy)CircularProgressIndicator()
        }
        Text(status,style=MaterialTheme.typography.bodyMedium)
        if(!failed)Text("Коснитесь документа для фокусировки",style=MaterialTheme.typography.bodySmall)
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("Автоматическая съёмка",Modifier.weight(1f))
            Switch(checked=auto,onCheckedChange={auto=it},enabled=!busy&&analyserReady)
        }
        Button(enabled=!busy&&capture!=null,onClick={takePhoto()},modifier=Modifier.fillMaxWidth()){Text("Сделать снимок")}
        TextButton(enabled=!busy,onClick=onSystemCamera,modifier=Modifier.fillMaxWidth()){Text("Открыть системную камеру")}
    }
}
