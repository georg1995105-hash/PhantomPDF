package pro.veor.phantompdf

import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.infomaniak.lib.pdfview.PDFView
import com.infomaniak.lib.pdfview.util.FitPolicy
import com.shockwave.pdfium.PdfiumCore
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import kotlin.math.roundToInt

data class PdfHighlight(val page:Int,val color:Int,val left:Float,val top:Float,val right:Float,val bottom:Float)

data class Document(val id: String, val name: String, val page: Int = 0, val total: Int = 0,
                    val marks: Set<Int> = emptySet(), val opened: Long = System.currentTimeMillis())

class Store(private val context: Context) {
    private val prefs = context.getSharedPreferences("pdf", Context.MODE_PRIVATE)
    private val dir = File(context.filesDir, "documents").apply { mkdirs() }
    var documents by mutableStateOf(load()); private set
    var favorites by mutableStateOf(prefs.getStringSet("favorites", emptySet()).orEmpty().toSet()); private set
    fun toggleFavorite(id: String) {
        favorites = if (id in favorites) favorites - id else favorites + id
        prefs.edit().putStringSet("favorites", favorites).apply()
    }
    var theme by mutableStateOf((prefs.getString("theme","system") ?: "system").let { if(it == "dark") "navy" else it }); private set
    fun setThemeMode(value: String) { theme = value; prefs.edit().putString("theme",value).apply() }
    fun file(id: String) = File(dir, "$id.pdf")
    private val thumbnails=object:android.util.LruCache<String,Bitmap>(4*1024*1024) {
        override fun sizeOf(key:String,value:Bitmap):Int=value.allocationByteCount
    }
    suspend fun preview(id:String):Bitmap?=withContext(Dispatchers.IO) {
        thumbnails.get(id) ?: runCatching { PdfPreviewSession(file(id)).use { it.render(0,120) } }.getOrNull()?.also { thumbnails.put(id,it) }
    }

    fun highlights(id:String):List<PdfHighlight> = runCatching {
        val a=JSONArray(prefs.getString("highlights:$id","[]"))
        List(a.length()) { i -> val o=a.getJSONObject(i); PdfHighlight(o.getInt("page"),o.getInt("color"),o.getDouble("l").toFloat(),o.getDouble("t").toFloat(),o.getDouble("r").toFloat(),o.getDouble("b").toFloat()) }
    }.getOrDefault(emptyList())
    fun saveHighlights(id:String,items:List<PdfHighlight>) {
        val a=JSONArray()
        items.forEach { a.put(JSONObject().put("page",it.page).put("color",it.color).put("l",it.left.toDouble()).put("t",it.top.toDouble()).put("r",it.right.toDouble()).put("b",it.bottom.toDouble())) }
        prefs.edit().putString("highlights:$id",a.toString()).apply()
    }
    private fun ocrDir(id:String)=File(context.filesDir,"ocr-text/$id")
    fun ocrText(id:String,page:Int):String? = runCatching {File(ocrDir(id),"$page.txt").takeIf {it.isFile}?.readText()}.getOrNull()
    fun saveOcrText(id:String,page:Int,text:String) {
        val target=File(ocrDir(id).apply{mkdirs()},"$page.txt")
        val tmp=File.createTempFile("ocr-",".tmp",target.parentFile)
        try {tmp.writeText(text);check(tmp.renameTo(target))}finally{tmp.delete()}
    }
    fun readerZoom(id: String) = prefs.getFloat("zoom:$id",1f)
    fun readerOffset(id: String) = prefs.getFloat("offset:$id",-1f)
    fun readerRotation(id:String)=prefs.getInt("rotation:$id",0)
    fun saveRotation(id:String,rotation:Int){prefs.edit().putInt("rotation:$id",rotation).apply()}
    fun readerNight(id: String) = prefs.getBoolean("night:$id",false)
    fun saveReader(id: String, zoom: Float, offset: Float) { prefs.edit().putFloat("zoom:$id",zoom).putFloat("offset:$id",offset).apply() }
    fun saveNight(id: String, night: Boolean) { prefs.edit().putBoolean("night:$id",night).apply() }
    private fun load(): List<Document> = runCatching {
        val array = JSONArray(prefs.getString("docs", "[]"))
        (0 until array.length()).mapNotNull { i -> runCatching {
            val o = array.getJSONObject(i); val m = o.optJSONArray("marks") ?: JSONArray()
            val id=o.getString("id")
            require(id.matches(Regex("[a-f0-9]{64}")))
            Document(id,o.getString("name"),o.optInt("page").coerceAtLeast(0),o.optInt("total").coerceAtLeast(0),
                (0 until m.length()).mapNotNull { j -> m.optInt(j,-1).takeIf {it>=0} }.toSet(),o.optLong("opened"))
        }.getOrNull() }.filter { file(it.id).isFile }
    }.getOrDefault(emptyList())
    private fun save() {
        val a = JSONArray()
        documents.forEach { d -> a.put(JSONObject().put("id",d.id).put("name",d.name).put("page",d.page)
            .put("total",d.total).put("marks",JSONArray(d.marks.sorted())).put("opened",d.opened)) }
        prefs.edit().putString("docs",a.toString()).apply()
    }
    fun upsert(d: Document) { documents = (documents.filterNot { it.id == d.id } + d).sortedByDescending { it.opened }; save() }
    fun remove(d: Document) { thumbnails.remove(d.id); ocrDir(d.id).deleteRecursively(); prefs.edit().remove("highlights:${d.id}").remove("zoom:${d.id}").remove("offset:${d.id}").remove("night:${d.id}").remove("rotation:${d.id}").apply(); if(d.id in favorites) toggleFavorite(d.id); documents = documents.filterNot { it.id == d.id }; save(); file(d.id).delete() }
    suspend fun import(uri: Uri): Document = withContext(Dispatchers.IO) {
        val name = runCatching { context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use { if(it.moveToFirst()) it.getString(0) else null } }.getOrNull() ?: "Документ.pdf"
        val tmp = File.createTempFile("import-", ".tmp", dir)
        try {
            val hash = MessageDigest.getInstance("SHA-256")
            context.contentResolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { output ->
                    val buf = ByteArray(65536)
                    while (true) { ensureActive(); val n = input.read(buf); if(n < 0) break; output.write(buf,0,n); hash.update(buf,0,n) }
                }
            } ?: error("Не удалось открыть файл")
            val id = hash.digest().joinToString("") { "%02x".format(it) }
            val count = openRenderer(tmp).use { it.pageCount }
            require(count > 0) { "В документе нет страниц" }
            if (!file(id).exists()) check(tmp.renameTo(file(id))) { "Не удалось сохранить файл" }
            val previous = withContext(Dispatchers.Main) { documents.firstOrNull { it.id == id } }
            (previous ?: Document(id,name,total=count)).copy(opened=System.currentTimeMillis())
        } finally { tmp.delete() }
    }
}

/** Lightweight renderer used only for the library preview thumbnails. */
private fun openRenderer(file:File):PdfRenderer {
    val descriptor=ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY)
    return try {PdfRenderer(descriptor)} catch(e:Exception){descriptor.close();throw e}
}

class PdfPreviewSession(file: File) : AutoCloseable {
    private val renderer = openRenderer(file)
    private var closed = false
    val count = renderer.pageCount
    @Synchronized fun render(index: Int, requestedWidth: Int): Bitmap {
        check(!closed)
        return renderer.openPage(index).use { p ->
            val ratio = p.height.toFloat() / p.width.coerceAtLeast(1)
            val w = requestedWidth.coerceIn(128,2000).coerceAtMost((3000 / ratio).toInt().coerceAtLeast(1))
            val h = (w * ratio).roundToInt().coerceIn(1,3000)
            Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888).apply {
                eraseColor(android.graphics.Color.WHITE)
                p.render(this,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
        }
    }
    @Synchronized override fun close() { if(!closed) { closed = true; renderer.close() } }
}

/**
 * Pdfium text access works on Android 6+ and keeps document-wide search independent
 * from the visual PDF component. Selection itself is performed directly by PDFView.
 */
class PdfTextIndex(context: Context, file: File) : AutoCloseable {
    private val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val core = PdfiumCore(context.applicationContext)
    private val document = try {core.newDocument(descriptor)} catch(e:Exception){descriptor.close();throw e}
    private var closed = false
    val count = core.getPageCount(document)

    @Synchronized fun highlight(page:Int, selected:String, color:Int):List<PdfHighlight> {
        check(!closed)
        core.openPage(document,page)
        core.openTextPage(document,page)
        try {
            val text=core.getPageText(document,page)
            val start=text.indexOf(selected)
            require(start>=0 && text.indexOf(selected,start+1)<0) { "Выделите уникальный фрагмент текста" }
            val dim=10000
            return (start until minOf(start+selected.length,core.getPageTextCount(document,page))).mapNotNull { index ->
                val box=core.getCharBox(document,page,index) ?: return@mapNotNull null
                val rect=core.mapRectToDevice(document,page,0,0,dim,dim,0,box) ?: return@mapNotNull null
                rect.sort()
                if(rect.width()<=0 || rect.height()<=0) null else PdfHighlight(page,color,rect.left/dim,rect.top/dim,rect.right/dim,rect.bottom/dim)
            }
        } finally {core.closeTextPage(document,page)}
    }
    @Synchronized fun findPages(query: String): List<Int> {
        check(!closed)
        val needle = query.trim()
        if (needle.isEmpty()) return emptyList()
        return buildList {
            repeat(count) { page ->
                core.openPage(document, page)
                core.openTextPage(document, page)
                try {
                    if (core.getPageText(document, page).contains(needle, ignoreCase = true)) add(page)
                } finally {
                    core.closeTextPage(document, page)
                }
            }
        }
    }

    @Synchronized override fun close() {
        if (!closed) {
            closed = true
            core.closeDocument(document)
            descriptor.close()
        }
    }
}

class MainActivity : ComponentActivity() {
    private var incoming by mutableStateOf<List<Uri>>(emptyList())
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        incoming = pdfUris(intent)
        enableEdgeToEdge()
        val store = Store(this)
        setContent {
            val dark = when(store.theme) { "dark", "navy", "forest", "graphite", "amoled" -> true; "light", "sepia" -> false; else -> isSystemInDarkTheme() }
            SideEffect {
                if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
                WindowCompat.getInsetsController(window,window.decorView).apply {
                    isAppearanceLightStatusBars=!dark
                    isAppearanceLightNavigationBars=!dark
                }
            }
            val base = when (store.theme) {
                "amoled" -> darkColorScheme(primary=Color(0xFFDADADA), onPrimary=Color.Black, primaryContainer=Color(0xFF282828), onPrimaryContainer=Color.White, background=Color.Black, surface=Color(0xFF121212))
                "forest" -> darkColorScheme(primary=Color(0xFFB2DFBF), onPrimary=Color(0xFF123824), primaryContainer=Color(0xFF203C2D), onPrimaryContainer=Color(0xFFE0F4E4), background=Color(0xFF101D17), surface=Color(0xFF1A2B21))
                "graphite" -> darkColorScheme(primary=Color(0xFFB7C9E4), onPrimary=Color(0xFF26374D), primaryContainer=Color(0xFF343E49), onPrimaryContainer=Color(0xFFE1EAF5), background=Color(0xFF191B1E), surface=Color(0xFF282C31))
                "sepia" -> lightColorScheme(primary=Color(0xFF77543A), onPrimary=Color.White, primaryContainer=Color(0xFFEDDDCB), onPrimaryContainer=Color(0xFF2D1A0F), background=Color(0xFFF9F1E8), surface=Color(0xFFFFF8F1))
                else -> if(dark) darkColorScheme(primary=Color(0xFFAFC8FF), onPrimary=Color(0xFF102E55), primaryContainer=Color(0xFF263950), onPrimaryContainer=Color(0xFFDCE9FF), background=Color(0xFF111722), surface=Color(0xFF192232)) else lightColorScheme(primary=Color(0xFF365F9D), onPrimary=Color.White, primaryContainer=Color(0xFFDAE4F6), onPrimaryContainer=Color(0xFF142E4E), background=Color(0xFFF2F5FA), surface=Color.White)
            }
            val ink = if(dark) Color(0xFFF5F5F5) else Color(0xFF131313)
            val text = lerp(ink, base.primary, .12f)
            val muted = lerp(text, base.background, .25f)
            val scheme = base.copy(
                onBackground=text, onSurface=text, onSurfaceVariant=muted,
                secondary=base.primary, onSecondary=base.onPrimary,
                secondaryContainer=base.primaryContainer, onSecondaryContainer=base.onPrimaryContainer,
                tertiary=base.primary, onTertiary=base.onPrimary,
                tertiaryContainer=base.primaryContainer, onTertiaryContainer=base.onPrimaryContainer,
                surfaceVariant=lerp(base.surface,base.primary,.12f),
                surfaceTint=base.primary, outline=lerp(muted,base.background,.30f),
                outlineVariant=lerp(muted,base.background,.65f),
                surfaceDim=lerp(base.background,base.surface,.25f), surfaceBright=lerp(base.surface,base.primary,.08f),
                surfaceContainerLowest=base.background, surfaceContainerLow=lerp(base.background,base.surface,.65f),
                surfaceContainer=base.surface, surfaceContainerHigh=lerp(base.surface,base.primary,.07f),
                surfaceContainerHighest=lerp(base.surface,base.primary,.13f),
                inverseSurface=text, inverseOnSurface=base.background, inversePrimary=base.onPrimary,
                error=if(dark) Color(0xFFFFB4AB) else Color(0xFFBA1A1A),
                onError=if(dark) Color(0xFF690005) else Color.White,
                errorContainer=if(dark) Color(0xFF482524) else Color(0xFFFFDAD6),
                onErrorContainer=if(dark) Color(0xFFFFDAD6) else Color(0xFF410002)
            )
            MaterialTheme(colorScheme = scheme) {
                Surface(Modifier.fillMaxSize(), color=MaterialTheme.colorScheme.background) {
                    PhantomApp(store,incoming,{ incoming=emptyList() },::setReaderFullscreen)
                }
            }
        }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); incoming=pdfUris(intent) }
    private fun setReaderFullscreen(fullscreen: Boolean) {
        WindowCompat.getInsetsController(window,window.decorView).apply {
            systemBarsBehavior=WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if(fullscreen) hide(WindowInsetsCompat.Type.systemBars())
            else show(WindowInsetsCompat.Type.systemBars())
        }
    }
    private fun pdfUris(i: Intent): List<Uri> {
        val primary = when(i.action) {
            Intent.ACTION_VIEW -> listOfNotNull(i.data)
            Intent.ACTION_SEND -> listOfNotNull(i.streamUri())
            Intent.ACTION_SEND_MULTIPLE -> i.streamUris()
            else -> emptyList()
        }
        val clips=i.clipData?.let { clip -> (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } }.orEmpty()
        return (primary+clips).distinct().filter { it.scheme in setOf("content","file") }
    }
    @Suppress("DEPRECATION")
    private fun Intent.streamUri(): Uri? = if (Build.VERSION.SDK_INT >= 33) {
        getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
    } else getParcelableExtra(Intent.EXTRA_STREAM)
    @Suppress("DEPRECATION")
    private fun Intent.streamUris(): List<Uri> = if (Build.VERSION.SDK_INT >= 33) {
        getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
    } else getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
}

@Composable
fun PhantomApp(store: Store, incoming: List<Uri>, consumed: () -> Unit, onFullscreen: (Boolean)->Unit) {
    var current by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var scanning by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun open(uris: List<Uri>) {
        if(busy || uris.isEmpty()) return
        busy = true
        scope.launch {
            var first: Document?=null
            var failed=0
            try {
                for(uri in uris) {
                    try {
                        val doc=store.import(uri)
                        store.upsert(doc)
                        if(first==null) first=doc
                    } catch(e: CancellationException) { throw e }
                    catch(e: Exception) { failed++ }
                }
                first?.let { current=it.id }
                if(failed>0) error=if(first==null) "Не удалось открыть PDF. Возможно, файл повреждён или защищён паролем."
                    else "Не удалось открыть файлов: $failed. Остальные сохранены в библиотеке."
            } finally { busy=false }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let { uri -> open(listOf(uri)) } }
    LaunchedEffect(incoming,busy) { if(incoming.isNotEmpty() && !busy) { open(incoming); consumed() } }
    val doc = store.documents.firstOrNull { it.id == current }
    var expanded by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(current) { expanded=false }
    BackHandler(doc != null && !scanning) { if(expanded) expanded=false else current=null }
    if(scanning) { ScanScreen(store,onClose={scanning=false},onSaved={d -> store.upsert(d);current=d.id;scanning=false}); return }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 840.dp
        val launchPicker = { picker.launch(arrayOf("application/pdf")); Unit }
        val select: (Document)->Unit = { d -> store.upsert(d.copy(opened=System.currentTimeMillis())); current=d.id }
        val split = wide && !expanded
        Row(Modifier.fillMaxSize().then(if(split || doc == null) Modifier.safeDrawingPadding() else Modifier)) {
            if(split || doc == null) Box(if(split) Modifier.width(340.dp).fillMaxHeight() else Modifier.weight(1f), contentAlignment=Alignment.TopCenter) {
                LibraryScreen(store,launchPicker,select,current,onCamera={scanning=true})
            }
            if(split) VerticalDivider()
            if(doc != null) Box(Modifier.weight(1f).fillMaxHeight()) {
                key(doc.id,split) { Reader(store,doc,onBack={if(expanded) expanded=false else current=null},onError={error=it; current=null},onFullscreen={onFullscreen(it && !split)},embedded=split,onExpand={expanded=!expanded}) }
            } else if(split) Box(Modifier.weight(1f).fillMaxHeight(),contentAlignment=Alignment.Center) {
                Text("Выберите документ",color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if(busy) Surface(Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.background.copy(alpha=.85f)) {
            Box(contentAlignment=Alignment.Center) { Column(horizontalAlignment=Alignment.CenterHorizontally) { CircularProgressIndicator(); Text("Открываем документ…",Modifier.padding(16.dp)) } }
        }
    }
    error?.let { AlertDialog(onDismissRequest={error=null},title={Text("Документ недоступен")},text={Text(it)},confirmButton={TextButton(onClick={error=null}){Text("Понятно")}}) }
}

@Composable
fun LibraryScreen(store: Store, onOpen: () -> Unit, onDocument: (Document) -> Unit, selected: String? = null, onCamera: () -> Unit = {}) {
    var settings by rememberSaveable { mutableStateOf(false) }
    var delete by remember { mutableStateOf<Document?>(null) }
    var filter by rememberSaveable { mutableStateOf("") }
    var onlyFavorites by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf<String?>(null) }
    var sort by rememberSaveable { mutableStateOf("Дата") }
    var sortMenu by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf<Document?>(null) }
    val context = LocalContext.current
    if(settings) { SettingsScreen(store,{settings=false}); return }
    Column(Modifier.widthIn(max=720.dp).fillMaxWidth().fillMaxHeight().padding(horizontal=16.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
            Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_pdf_outline),null,Modifier.size(30.dp),tint=MaterialTheme.colorScheme.primary)
            Text("Phantom PDF",Modifier.weight(1f).padding(start=10.dp),style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
            IconButton(onClick={settings=true}) { Icon(Icons.Default.Settings,"Настройки") }
        }
        Text("Документы",Modifier.padding(top=12.dp,bottom=12.dp),style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.SemiBold)
        OutlinedTextField(filter,{filter=it},Modifier.fillMaxWidth(),placeholder={Text("Поиск документов")},leadingIcon={Icon(Icons.Default.Search,null)},singleLine=true,shape=RoundedCornerShape(12.dp))
        Row(Modifier.fillMaxWidth().padding(top=12.dp),verticalAlignment=Alignment.CenterVertically) {
            Text(if(onlyFavorites) "Избранное" else "Недавние (${store.documents.size})",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
            Box { TextButton(onClick={sortMenu=true}) { Text(sort) }; DropdownMenu(sortMenu,{sortMenu=false}) { listOf("Дата","Имя","Размер").forEach { option -> DropdownMenuItem(text={Text(option)},onClick={sort=option;sortMenu=false}) } } }
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) { FilterChip(!onlyFavorites,{onlyFavorites=false},{Text("Все документы")}); FilterChip(onlyFavorites,{onlyFavorites=true},{Text("Избранное")}) }
        val filtered = store.documents.filter { it.name.contains(filter,true) && (!onlyFavorites || it.id in store.favorites) }
        val items = when(sort) { "Имя" -> filtered.sortedBy { it.name.lowercase(java.util.Locale.ROOT) }; "Размер" -> filtered.sortedByDescending { store.file(it.id).length() }; else -> filtered.sortedByDescending { it.opened } }
        if(items.isEmpty()) Box(Modifier.fillMaxWidth().weight(1f),contentAlignment=Alignment.Center) {
            Text(if(store.documents.isEmpty()) "Откройте первый PDF-файл" else "Ничего не найдено",color=MaterialTheme.colorScheme.onSurfaceVariant)
        } else LazyVerticalGrid(columns=GridCells.Adaptive(minSize=280.dp),modifier=Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp),horizontalArrangement=Arrangement.spacedBy(12.dp),contentPadding=PaddingValues(vertical=10.dp)) {
            items(items,key={it.id}) { d ->
                Card(onClick={onDocument(d)},modifier=Modifier.fillMaxWidth(),colors=CardDefaults.cardColors(containerColor=if(d.id==selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface),shape=RoundedCornerShape(12.dp)) {
                    Row(Modifier.padding(8.dp),verticalAlignment=Alignment.CenterVertically) {
                        DocumentPreview(store, d)
                        Column(Modifier.weight(1f).padding(horizontal=12.dp)) {
                            Text(d.name,maxLines=2,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.Medium)
                            Text("${d.total} стр. · ${android.text.format.Formatter.formatFileSize(context,store.file(d.id).length())}",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                            LinearProgressIndicator(progress={(d.page+1).toFloat()/d.total.coerceAtLeast(1)},modifier=Modifier.fillMaxWidth().padding(top=8.dp).height(3.dp))
                        }
                        IconButton(onClick={store.toggleFavorite(d.id)},modifier=Modifier.size(40.dp)) { Text(if(d.id in store.favorites) "★" else "☆",color=MaterialTheme.colorScheme.primary,style=MaterialTheme.typography.titleLarge) }
                        Box {
                            IconButton(onClick={menu=d.id},modifier=Modifier.size(40.dp)) { Icon(Icons.Default.MoreVert,"Действия") }
                            DropdownMenu(expanded=menu==d.id,onDismissRequest={menu=null}) {
                                DropdownMenuItem(text={Text("Переименовать")},onClick={menu=null;rename=d})
                                DropdownMenuItem(text={Text("Поделиться PDF")},onClick={menu=null;sharePdf(context,store,d)})
                                DropdownMenuItem(text={Text("Удалить из библиотеки")},onClick={menu=null;delete=d})
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Button(onClick=onOpen,modifier=Modifier.weight(1f).height(54.dp),shape=RoundedCornerShape(14.dp)) { Icon(Icons.Default.Add,null); Spacer(Modifier.width(8.dp)); Text("Открыть PDF") }
            FilledTonalButton(onClick=onCamera,modifier=Modifier.width(64.dp).height(54.dp),shape=RoundedCornerShape(14.dp),contentPadding=PaddingValues(0.dp)) { Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_camera),"Сканер документов",Modifier.size(24.dp)) }
        }
        Spacer(Modifier.height(12.dp))
    }
    rename?.let { d -> RenameDocument(d,{rename=null},{name -> store.upsert(d.copy(name=name));rename=null}) }
    delete?.let { d -> AlertDialog(onDismissRequest={delete=null},title={Text("Удалить из приложения?")},text={Text("Будут удалены локальная копия и закладки. Исходный файл останется.")},confirmButton={TextButton(onClick={store.remove(d);delete=null}){Text("Удалить")}},dismissButton={TextButton(onClick={delete=null}){Text("Отмена")}}) }
}

@Composable
fun DocumentPreview(store: Store, doc: Document) {
    val preview by produceState<Bitmap?>(initialValue=null, doc.id) {
        value = store.preview(doc.id)
    }
    Surface(color=MaterialTheme.colorScheme.primaryContainer, shape=RoundedCornerShape(8.dp), modifier=Modifier.size(width=48.dp,height=62.dp)) {
        Box(contentAlignment=Alignment.Center) {
            preview?.let { Image(it.asImageBitmap(), contentDescription="Первая страница", modifier=Modifier.fillMaxSize()) }
                ?: Text("PDF",fontWeight=FontWeight.Bold,style=MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
fun Reader(store: Store, doc: Document, onBack: () -> Unit, onError: (String) -> Unit, onFullscreen: (Boolean)->Unit, embedded: Boolean = false, onExpand: () -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    var selectionMode by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(embedded) { onFullscreen(!embedded) }
    DisposableEffect(Unit) { onDispose { onFullscreen(false) } }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<Int>>(emptyList()) }
    var searchReady by remember { mutableStateOf(false) }
    var page by rememberSaveable { mutableIntStateOf(doc.page.coerceIn(0, doc.total.coerceAtLeast(1) - 1)) }
    var viewer by remember { mutableStateOf<PDFView?>(null) }
    var rotation by rememberSaveable { mutableIntStateOf(store.readerRotation(doc.id)) }
    var night by rememberSaveable { mutableStateOf(store.readerNight(doc.id)) }
    var zoom by remember { mutableFloatStateOf(store.readerZoom(doc.id)) }
    DisposableEffect(doc.id) { onDispose { viewer?.let { store.saveReader(doc.id,it.zoom,it.positionOffset) } } }
    LaunchedEffect(viewer) {
        while(true) {
            delay(800)
            viewer?.let { pdf ->
                if(pdf.pageCount > 0) {
                    zoom=pdf.zoom
                    if(store.readerZoom(doc.id)!=pdf.zoom || store.readerOffset(doc.id)!=pdf.positionOffset)
                        store.saveReader(doc.id,pdf.zoom,pdf.positionOffset)
                }
            }
        }
    }
    var textIndex by remember { mutableStateOf<PdfTextIndex?>(null) }
    var marks by remember { mutableStateOf(false) }
    var actions by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var recognizing by remember { mutableStateOf(false) }
    var markerDialog by remember { mutableStateOf(false) }
    var markerColor by remember { mutableStateOf<Int?>(null) }
    var highlights by remember { mutableStateOf(store.highlights(doc.id)) }
    val latestHighlights by rememberUpdatedState(highlights)
    val latestMarker by rememberUpdatedState(markerColor)
    val latestPage by rememberUpdatedState(page)
    val latestIndex by rememberUpdatedState(textIndex)
    val markerScope=rememberCoroutineScope()
    val activityContext = LocalContext.current
    var jump by remember { mutableStateOf(false) }
    var pageInput by remember { mutableStateOf("") }
    val latestDoc by rememberUpdatedState(doc)
    val latestStore by rememberUpdatedState(store)
    val latestMenu by rememberUpdatedState { actions=true }
    BackHandler(enabled=selectionMode) {
        viewer?.clearTextSelection(); selectionMode=false; markerColor=null
    }
    val context = LocalContext.current.applicationContext
    LaunchedEffect(doc.id) {
        try {
            textIndex = withContext(Dispatchers.IO) { PdfTextIndex(context, store.file(doc.id)) }
            searchReady = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            searchReady = false
        }
    }
    val activeIndex = textIndex
    DisposableEffect(activeIndex) { onDispose { if(activeIndex!=null) CoroutineScope(Dispatchers.IO).launch {runCatching {activeIndex.close()}} } }
    LaunchedEffect(query, searching, textIndex) {
        searchResults = emptyList()
        val index = textIndex ?: return@LaunchedEffect
        val needle = query.trim()
        if (searching && needle.isNotEmpty()) {
            delay(300)
            searchResults = withContext(Dispatchers.IO) {
                val native=runCatching { index.findPages(needle) }.getOrDefault(emptyList())
                val recognized=(0 until doc.total).filter { p -> ensureActive();store.ocrText(doc.id,p)?.contains(needle,true)==true }
                (native+recognized).distinct().sorted()
            }
        }
    }
    fun go(target: Int) { viewer?.jumpTo(target.coerceIn(0, doc.total.coerceAtLeast(1) - 1), true) }
    fun previousSearch() { if (searchResults.isNotEmpty()) go(searchResults.lastOrNull { it < page } ?: searchResults.last()) }
    fun nextSearch() { if (searchResults.isNotEmpty()) go(searchResults.firstOrNull { it > page } ?: searchResults.first()) }
    val paperColor=if(night) Color.Black else Color.White
    Box(Modifier.fillMaxSize().background(paperColor)) {
            key(colors.primary, colors.surface, colors.background) { AndroidView(
                modifier=Modifier.fillMaxSize().layout { measurable,constraints ->
                    val w=constraints.maxWidth;val h=constraints.maxHeight
                    val quarter=rotation%180!=0
                    val result=measurable.measure(Constraints.fixed(if(quarter)h else w,if(quarter)w else h))
                    layout(w,h){result.place((w-result.width)/2,(h-result.height)/2)}
                }.graphicsLayer{rotationZ=rotation.toFloat()},
                factory={ context ->
                    ReaderGestureHost(context).also { host ->
                        val pdf=host.pdf
                        host.onMenu={latestMenu()}
                        pdf.setBackgroundColor(paperColor.toArgb())
                        viewer = pdf
                        pdf.fromFile(store.file(doc.id))
                            .defaultPage(doc.page.coerceIn(0, doc.total.coerceAtLeast(1) - 1))
                            .nightMode(night)
                            .onLoad { _ -> val saved=store.readerOffset(doc.id); pdf.zoomTo(store.readerZoom(doc.id).coerceIn(pdf.minZoom,pdf.maxZoom)); if(saved in 0f..1f) pdf.setPositionOffset(saved,false) }
                            .enableSwipe(true)
                            .swipeHorizontal(false)
                            .enableDoubletap(true)
                            .pageFitPolicy(FitPolicy.BOTH)
                            .fitEachPage(true)
                            .pageSeparatorSpacing(0)
                            .enableTextSelection(true)
                            .selectionPopupEnabled(true)
                            .selectionPopupText(if(markerColor==null) "Копировать" else "Выделить")
                            .onDrawAll { canvas,w,h,p ->
                                latestHighlights.filter { it.page==p }.forEach { a -> canvas.drawRect(a.left*w,a.top*h,a.right*w,a.bottom*h,android.graphics.Paint().apply {color=a.color; alpha=90}) }
                            }
                            .selectionHandleColor(lerp(colors.primary, colors.onPrimary, .25f).toArgb())
                            .selectionHighlightColor(colors.primary.copy(alpha=.40f).toArgb())
                            .selectionPopupBackgroundColor(colors.surfaceContainerHigh.toArgb())
                            .selectionPopupTextColor(colors.onSurface.toArgb())
                            .onPageChange { nextPage, _ ->
                                page = nextPage
                                if (latestDoc.page != nextPage) latestStore.upsert(latestDoc.copy(page=nextPage))
                            }
                            .onSelectionAction { selected ->
                                val color=latestMarker
                                if(color==null) {
                                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                                    clipboard.setPrimaryClip(ClipData.newPlainText("Текст из PDF", selected))
                                } else {
                                    val p=latestPage
                                    val index=latestIndex
                                    markerScope.launch {
                                        try {
                                            val boxes=withContext(Dispatchers.IO){requireNotNull(index).highlight(p,selected,color)}
                                            check(boxes.isNotEmpty())
                                            highlights=highlights+boxes;store.saveHighlights(doc.id,highlights);pdf.invalidate()
                                        } catch(e:CancellationException){throw e}
                                        catch(e:Exception){android.widget.Toast.makeText(context,"Не удалось выделить. Выберите уникальный фрагмент текста.",android.widget.Toast.LENGTH_LONG).show()}
                                    }
                                }
                            }
                            .onTap { false }
                            .onError { onError("Не удалось открыть PDF. Возможно, файл повреждён или защищён паролем.") }
                            .load()
                    }
                },update={host ->
                    host.selectionMode=selectionMode
                    host.onMenu={latestMenu()}
                    host.updateSelectionLabel(if(markerColor==null) "Копировать" else "Выделить")
                }
            ) }
        if(selectionMode) {
            Surface(
                modifier=Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(8.dp),
                color=colors.surfaceContainerHigh,
                shape=RoundedCornerShape(24.dp)
            ) {
                TextButton(onClick={viewer?.clearTextSelection();selectionMode=false;markerColor=null}) {
                    Text("Готово")
                }
            }
        }
    }
    if(actions) AlertDialog(
        onDismissRequest={actions=false},
        title={Column {
            Text("Действия с PDF")
            Text(doc.name,style=MaterialTheme.typography.bodySmall,maxLines=2,overflow=TextOverflow.Ellipsis)
        }},
        text={Column(Modifier.heightIn(max=480.dp).verticalScroll(rememberScrollState())) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
                TextButton(onClick={viewer?.let{it.zoomTo((it.zoom-.25f).coerceAtLeast(it.minZoom));zoom=it.zoom}}){Text("−")}
                Text("${(zoom*100).roundToInt()}%")
                TextButton(onClick={viewer?.let{it.zoomTo((it.zoom+.25f).coerceAtMost(it.maxZoom));zoom=it.zoom}}){Text("+")}
            }
            Row(Modifier.fillMaxWidth()) {
                TextButton(onClick={actions=false;viewer?.let{it.zoomTo(it.minZoom);it.jumpTo(page,false);zoom=it.zoom}},modifier=Modifier.weight(1f)){Text("Целиком")}
                TextButton(onClick={actions=false;viewer?.let{it.fitToWidth(page);zoom=it.zoom}},modifier=Modifier.weight(1f)){Text("По ширине")}
            }
            HorizontalDivider()
            TextButton(onClick={actions=false;pageInput=(page+1).toString();jump=true}) {Text("Страница ${page+1} из ${doc.total}")}
            TextButton(onClick={actions=false;searching=true}) {Text("Поиск по документу")}
            TextButton(onClick={actions=false;markerColor=null;selectionMode=true;android.widget.Toast.makeText(activityContext,"Удерживайте текст для выделения",android.widget.Toast.LENGTH_SHORT).show()}) {Text("Выделить и копировать текст")}
            TextButton(onClick={actions=false;markerDialog=true}) {Text("Выделить маркером")}
            TextButton(onClick={store.upsert(doc.copy(marks=if(page in doc.marks)doc.marks-page else doc.marks+page));actions=false}) {Text(if(page in doc.marks) "Удалить закладку" else "Добавить закладку")}
            TextButton(onClick={actions=false;marks=true}) {Text("Закладки")}
            TextButton(onClick={actions=false;recognizing=true}) {Text("Распознать текст")}
            TextButton(onClick={actions=false;exporting=true}) {Text("Сохранить как изображение")}
            TextButton(onClick={actions=false;rotation=(rotation+90)%360;store.saveRotation(doc.id,rotation)}) {Text("Повернуть страницу")}
            TextButton(onClick={actions=false;night=!night;store.saveNight(doc.id,night);viewer?.apply{setNightMode(night);setBackgroundColor(if(night) android.graphics.Color.BLACK else android.graphics.Color.WHITE)}}) {Text(if(night) "Дневной режим" else "Ночной режим")}
            TextButton(onClick={actions=false;rename=true}) {Text("Переименовать")}
            TextButton(onClick={actions=false;sharePdf(activityContext,store,doc)}) {Text("Поделиться PDF")}
            if(embedded) TextButton(onClick={actions=false;onExpand()}) {Text("Полноэкранный режим")}
            TextButton(onClick={actions=false;onBack()}) {Text("Назад к документам")}
        }},
        confirmButton={TextButton(onClick={actions=false}){Text("Закрыть")}}
    )
    if(searching) AlertDialog(
        onDismissRequest={searching=false},
        title={Text("Поиск по документу")},
        text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(query,{query=it},Modifier.fillMaxWidth(),placeholder={Text("Введите текст")},singleLine=true)
            Text(when {
                query.isBlank()->"Введите текст"
                !searchReady->"Подготовка поиска…"
                searchResults.isEmpty()->"Совпадений пока нет"
                else->"Страниц с совпадениями: ${searchResults.size}"
            },style=MaterialTheme.typography.bodySmall)
            LazyColumn(Modifier.heightIn(max=260.dp)) {
                items(searchResults){p -> TextButton(onClick={go(p);searching=false}){Text("Страница ${p+1}")}}
            }
        }},
        confirmButton={TextButton(onClick={searching=false}){Text("Закрыть")}}
    )
    if(markerDialog) AlertDialog(onDismissRequest={markerDialog=false},title={Text("Цвет маркера")},text={Column {
        listOf("Жёлтый" to 0xFFFFFF00.toInt(),"Зелёный" to 0xFF50D890.toInt(),"Розовый" to 0xFFF080B0.toInt(),"Голубой" to 0xFF66C8FF.toInt()).forEach { (label,color) -> TextButton(onClick={markerColor=color;selectionMode=true;markerDialog=false;android.widget.Toast.makeText(activityContext,"Удерживайте текст и нажмите «Выделить»",android.widget.Toast.LENGTH_LONG).show()}){Text(label,color=Color(color))} }
        TextButton(onClick={markerColor=null;selectionMode=true;markerDialog=false}){Text("Режим копирования")}
        TextButton(onClick={highlights=highlights.filterNot { it.page==page };store.saveHighlights(doc.id,highlights);viewer?.invalidate();markerDialog=false}){Text("Очистить выделения страницы")}
    }},confirmButton={TextButton(onClick={markerDialog=false}){Text("Закрыть")}})
    if(rename) RenameDocument(doc,{rename=false},{name -> store.upsert(doc.copy(name=name));rename=false})
    if(exporting) ExportImages(store,doc,page,{exporting=false})
    if(recognizing) RecognizePage(store,doc,page,{recognizing=false})
    if(marks) AlertDialog(onDismissRequest={marks=false},title={Text("Закладки")},text={
        if(doc.marks.isEmpty()) Text("Удерживайте страницу и выберите «Добавить закладку».")
        else LazyColumn(Modifier.heightIn(max=360.dp)) {items(doc.marks.sorted()){p->TextButton(onClick={go(p);marks=false}){Text("Страница ${p+1}")}}}
    },confirmButton={TextButton(onClick={marks=false}){Text("Закрыть")}})
    if(jump) AlertDialog(onDismissRequest={jump=false},title={Text("Перейти на страницу")},text={OutlinedTextField(pageInput,{pageInput=it.filter(Char::isDigit)},singleLine=true,label={Text("1–${doc.total}")})},confirmButton={TextButton(enabled=(pageInput.toIntOrNull() ?: 0) in 1..doc.total,onClick={go(pageInput.toInt()-1);jump=false}){Text("Перейти")}},dismissButton={TextButton(onClick={jump=false}){Text("Отмена")}})
}
