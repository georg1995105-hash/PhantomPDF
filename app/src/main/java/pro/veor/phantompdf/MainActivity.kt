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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.ui.res.painterResource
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Share
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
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
import com.infomaniak.lib.pdfview.link.DefaultLinkHandler
import com.infomaniak.lib.pdfview.util.FitPolicy
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import kotlin.math.roundToInt

data class PdfHighlight(val page:Int,val color:Int,val left:Float,val top:Float,val right:Float,val bottom:Float)

data class Document(val id: String, val name: String, val page: Int = 0, val total: Int = 0,
                    val marks: Set<Int> = emptySet(), val opened: Long = System.currentTimeMillis(),
                    val format: String = "pdf", val encrypted: Boolean = false, val folder: String = "")

class Store(private val context: Context) {
    private val prefs = context.getSharedPreferences("pdf", Context.MODE_PRIVATE)
    private val dir = File(context.filesDir, "documents").apply { mkdirs() }
    var documents by mutableStateOf(load()); private set
    var favorites by mutableStateOf(prefs.getStringSet("favorites", emptySet()).orEmpty().toSet()); private set
    fun toggleFavorite(id: String) {
        favorites = if (id in favorites) favorites - id else favorites + id
        prefs.edit().putStringSet("favorites", favorites).apply()
    }
    var theme by mutableStateOf((prefs.getString("theme","modern") ?: "modern").let { if(it == "dark") "navy" else it }); private set
    fun setThemeMode(value: String) { theme = value; prefs.edit().putString("theme",value).apply() }
    fun file(id: String) = File(dir, "$id.pdf")
    fun file(doc: Document) = if(doc.format == "pdf") file(doc.id) else File(dir, "${doc.id}.document")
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
    var trimWhiteMargins by mutableStateOf(prefs.getBoolean("trimWhiteMargins",true)); private set
    fun updateTrimWhiteMargins(value:Boolean) {
        trimWhiteMargins=value
        prefs.edit().putBoolean("trimWhiteMargins",value).apply()
    }
    fun readerZoom(id: String) = prefs.getFloat("zoom:$id",1f)
    fun savePage(id:String,page:Int) {
        val current=documents.firstOrNull{it.id==id}?:return
        if(current.page!=page)upsert(current.copy(page=page))
    }
    fun readerOffset(id: String) = prefs.getFloat("offset:$id",-1f)
    fun readerHorizontalOffset(id: String) = prefs.getFloat("horizontal:$id",Float.NaN)
    fun readerRotation(id:String)=prefs.getInt("rotation:$id",0)
    fun saveRotation(id:String,rotation:Int){prefs.edit().putInt("rotation:$id",rotation).apply()}
    fun readerNight(id: String) = prefs.getBoolean("night:$id",false)
    fun saveReader(id: String, zoom: Float, offset: Float, horizontal: Float = Float.NaN) {
        if(!zoom.isFinite())return
        prefs.edit().putFloat("zoom:$id",zoom.coerceIn(1f,5f))
            .putFloat("offset:$id",if(offset.isFinite()&&offset>=0f)offset.coerceIn(0f,1f) else -1f)
            .putFloat("horizontal:$id",horizontal).apply()
    }
    fun saveNight(id: String, night: Boolean) { prefs.edit().putBoolean("night:$id",night).apply() }
    private fun load(): List<Document> = runCatching {
        val array = JSONArray(prefs.getString("docs", "[]"))
        (0 until array.length()).mapNotNull { i -> runCatching {
            val o = array.getJSONObject(i); val m = o.optJSONArray("marks") ?: JSONArray()
            val id=o.getString("id")
            require(id.matches(Regex("[a-f0-9]{64}")))
            Document(id,o.getString("name"),o.optInt("page").coerceAtLeast(0),o.optInt("total").coerceAtLeast(0),
                (0 until m.length()).mapNotNull { j -> m.optInt(j,-1).takeIf {it>=0} }.toSet(),o.optLong("opened"),o.optString("format","pdf"),o.optBoolean("encrypted",false),o.optString("folder",""))
        }.getOrNull() }.filter { file(it).isFile }
    }.getOrDefault(emptyList())
    private fun save() {
        val a = JSONArray()
        documents.forEach { d -> a.put(JSONObject().put("id",d.id).put("name",d.name).put("page",d.page)
            .put("folder",d.folder).put("encrypted",d.encrypted).put("format",d.format).put("total",d.total).put("marks",JSONArray(d.marks.sorted())).put("opened",d.opened)) }
        prefs.edit().putString("docs",a.toString()).apply()
    }
    fun upsert(d: Document) { documents = (documents.filterNot { it.id == d.id } + d).sortedByDescending { it.opened }; save() }
    private val pendingRemovalKey="pendingLibraryRemoval"
    init {
        // Recover confirmed removals if Android killed the process during Undo.
        val pending=prefs.getStringSet(pendingRemovalKey,emptySet()).orEmpty().toSet()
        if(pending.isNotEmpty())finishRemoval(pending,undo=false)
    }
    fun stageRemoval(ids:Collection<String>):Boolean {
        val pending=prefs.getStringSet(pendingRemovalKey,emptySet()).orEmpty().toSet()
        return prefs.edit().putStringSet(pendingRemovalKey,pending+ids).commit()
    }
    fun finishRemoval(ids:Collection<String>,undo:Boolean) {
        if(!undo)removeAll(ids)
        val pending=prefs.getStringSet(pendingRemovalKey,emptySet()).orEmpty().toSet()
        prefs.edit().putStringSet(pendingRemovalKey,pending-ids.toSet()).commit()
    }
    fun remove(d: Document) { removeAll(listOf(d.id)) }
    fun removeAll(ids:Collection<String>) {
        val targets=documents.filter { it.id in ids }
        if(targets.isEmpty())return
        val removed=targets.map{it.id}.toSet()
        val editor=prefs.edit()
        targets.forEach { d ->
            thumbnails.remove(d.id)
            listOf("highlights","zoom","offset","horizontal","night","rotation").forEach { editor.remove("$it:${d.id}") }
            file(d).delete()
        }
        favorites=favorites-removed
        editor.putStringSet("favorites",favorites).apply()
        documents=documents.filterNot { it.id in removed }
        save()
    }
    suspend fun import(uri: Uri, password: String? = null): Document = withContext(Dispatchers.IO) {
        val rawName = runCatching { context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use { if(it.moveToFirst()) it.getString(0) else null } }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Документ.pdf"
        val mime=context.contentResolver.getType(uri)
        val officeExt=officeExtension(rawName) ?: officeExtensionForMime(mime)
        val name=if(officeExt!=null&&officeExtension(rawName)==null) "$rawName.$officeExt" else rawName
        val tmp = File.createTempFile("import-", ".tmp", dir)
        try {
            val hash = MessageDigest.getInstance("SHA-256")
            context.contentResolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { output ->
                    val buf = ByteArray(65536)
                    var bytes=0L
                    while (true) { ensureActive(); val n = input.read(buf); if(n < 0) break; bytes+=n
                        if(officeExt!=null) require(bytes<=OFFICE_FILE_LIMIT) { "Офисный документ слишком большой" }
                        output.write(buf,0,n); hash.update(buf,0,n)
                    }
                }
            } ?: error("Не удалось открыть файл")
            val id = hash.digest().joinToString("") { "%02x".format(it) }
            val previous = withContext(Dispatchers.Main) { documents.firstOrNull { it.id == id } }
            if(officeExt!=null) validateOfficeArchive(tmp,officeExt)
            val kind=OtherDocumentKind.detect(name,mime)
            val format=previous?.format ?: (if(officeExt!=null) "OFFICE" else kind?.name ?: "pdf")
            val target=if(format=="pdf") file(id) else File(dir,"$id.document")
            var encrypted = previous?.encrypted ?: false
            val count=if(format!="pdf") 1
                else {
                    val info=readPdfAccess(context,tmp,password.orEmpty())
                    encrypted=info.encrypted
                    info.pages
                }
            require(count > 0) { "В документе нет страниц" }
            if (!target.exists()) check(tmp.renameTo(target)) { "Не удалось сохранить файл" }
            (previous ?: Document(id,name,total=count,format=format,encrypted=encrypted)).copy(total=count,encrypted=encrypted,opened=System.currentTimeMillis())
        } finally { tmp.delete() }
    }
}

internal data class PdfAccess(val pages:Int,val encrypted:Boolean,val copyAllowed:Boolean)
internal fun readPdfAccess(context:Context,file:File,password:String):PdfAccess {
    com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(context.applicationContext)
    val memory=com.tom_roush.pdfbox.io.MemoryUsageSetting.setupTempFileOnly().setTempDir(context.cacheDir)
    return com.tom_roush.pdfbox.pdmodel.PDDocument.load(file,password,memory).use {
        PdfAccess(it.numberOfPages,it.isEncrypted,it.currentAccessPermission.canExtractContent())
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

class MainActivity : ComponentActivity() {
    private var incoming by mutableStateOf<List<Uri>>(emptyList())
    private var incomingNotes by mutableStateOf<List<IncomingNote>>(emptyList())
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if(savedInstanceState == null) receive(intent)
        enableEdgeToEdge()
        val store = Store(this)
        setContent {
            val dark = when(store.theme) { "modern","dark", "navy", "forest", "graphite", "amoled" -> true; "light", "sepia" -> false; else -> isSystemInDarkTheme() }
            SideEffect {
                if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
                WindowCompat.getInsetsController(window,window.decorView).apply {
                    isAppearanceLightStatusBars=!dark
                    isAppearanceLightNavigationBars=!dark
                }
            }
            val base = when (store.theme) {
                "modern" -> darkColorScheme(primary=Color(0xFFA9C5FA),onPrimary=Color(0xFF142A48),primaryContainer=Color(0xFF253750),onPrimaryContainer=Color(0xFFDAE7FF),background=Color(0xFF111722),surface=Color(0xFF19202C))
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
                outlineVariant=if(store.theme=="modern")Color(0xFF344052) else lerp(muted,base.background,.65f),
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
                    val updates=remember { UpdateRequests() }
                    CompositionLocalProvider(LocalUpdateRequests provides updates) {
                        PhantomApp(store,incoming,{ incoming=emptyList() },::setReaderFullscreen, incomingNotes.firstOrNull(), { item -> incomingNotes=incomingNotes.dropWhile { it === item } })
                    }
                }
            }
        }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); receive(intent) }
    private fun receive(intent: Intent) {
        val share = intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE
        if (share && intent.component?.className == "$packageName.ShareToNotes") {
            incomingNotes = incomingNotes + IncomingNote(intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty(),
                pdfUris(intent).filter { it.scheme == "content" }, intent.type)
        } else incoming = pdfUris(intent)
    }
    private fun setReaderFullscreen(fullscreen: Boolean) {
        WindowCompat.getInsetsController(window,window.decorView).apply {
            systemBarsBehavior=WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            show(WindowInsetsCompat.Type.systemBars())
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
        return (primary+clips).distinct().filter { uri ->
            uri.scheme=="content" || (uri.scheme=="file" && runCatching {
                val root=android.os.Environment.getExternalStorageDirectory().canonicalFile
                val file=File(uri.path ?: error("Missing path")).canonicalFile
                val prefix=root.path+File.separator
                file.path.startsWith(prefix) &&
                    !file.path.startsWith(prefix+"Android"+File.separator+"data"+File.separator) &&
                    !file.path.startsWith(prefix+"Android"+File.separator+"obb"+File.separator)
            }.getOrDefault(false))
        }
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
fun PhantomApp(store: Store, incoming: List<Uri>, consumed: () -> Unit, onFullscreen: (Boolean)->Unit, incomingNote: IncomingNote? = null, noteConsumed: (IncomingNote) -> Unit = {}) {
    var current by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var notesOpen by rememberSaveable { mutableStateOf(false) }
    var scannerOpen by rememberSaveable { mutableStateOf(false) }
    var toolsOpen by rememberSaveable { mutableStateOf(false) }
    var lockedUris by rememberSaveable { mutableStateOf(arrayListOf<Uri>()) }
    val lockedUri=lockedUris.firstOrNull()
    var unlockedId by remember { mutableStateOf<String?>(null) }
    var sessionPassword by remember { mutableStateOf("") }
    var copyAllowed by remember { mutableStateOf(true) }
    var passwordText by remember { mutableStateOf("") }
    var passwordError by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val notes = remember { NotesStore(context.applicationContext) }
    if(!BuildConfig.RUSTORE_BUILD) UpdateControls(
        showTrigger = false,
        automaticPromptAllowed = current == null && !scannerOpen && !toolsOpen && !notesOpen && !busy && lockedUri == null
    )
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var sharedNoteId by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(incomingNote) {
        val item = incomingNote ?: return@LaunchedEffect
        if(item.uris.isNotEmpty()) android.widget.Toast.makeText(context, "Сохраняем вложения…", android.widget.Toast.LENGTH_SHORT).show()
        val copied = mutableListOf<NoteAttachment>()
        var saved = false
        var failures = 0
        try {
            for (uri in item.uris) {
                try { copied += notes.attachments.copy(uri, item.mime) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { failures++ }
            }
            if (item.text.isNotBlank() || copied.isNotEmpty()) {
                val note = Note(text = item.text, attachments = copied.toList())
                notes.save(note)
                saved = true
                sharedNoteId = note.id
                notesOpen = true
            }
            if (failures > 0 || !saved) android.widget.Toast.makeText(context, "Не удалось импортировать файлов: $failures", android.widget.Toast.LENGTH_LONG).show()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { android.widget.Toast.makeText(context, "Не удалось сохранить заметку", android.widget.Toast.LENGTH_LONG).show() }
        finally { if (!saved) copied.forEach(notes.attachments::remove); noteConsumed(item) }
    }
    fun open(uris: List<Uri>, password: String? = null) {
        if(busy || uris.isEmpty()) return
        busy = true
        scope.launch {
            var first: Document?=null
            var failed=0
            try {
                for(uri in uris) {
                    try {
                        val doc=store.import(uri,password)
                        if(doc.encrypted) {
                            val access=withContext(Dispatchers.IO){readPdfAccess(context,store.file(doc),password.orEmpty())}
                            unlockedId=doc.id; sessionPassword=password.orEmpty(); copyAllowed=access.copyAllowed
                        }
                        store.upsert(doc)
                        if(uri in lockedUris) { lockedUris=ArrayList(lockedUris.filterNot { it==uri }); passwordText="";passwordError=null }
                        if(first==null) first=doc
                    } catch(e: CancellationException) { throw e }
                    catch(e: com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException) {
                        if(uri !in lockedUris) lockedUris=ArrayList(lockedUris+uri); passwordError=if(password!=null) "Неверный пароль" else null
                    }
                    catch(e: Exception) { failed++ }
                }
                first?.let { notesOpen=false; scannerOpen=false; toolsOpen=false; current=it.id; if(lockedUris.isEmpty()){passwordText="";passwordError=null} }
                if(failed>0) error=if(first==null) "Не удалось открыть документ. Возможно, формат не поддерживается, файл повреждён или защищён паролем."
                    else "Не удалось открыть файлов: $failed. Остальные сохранены в библиотеке."
            } finally { busy=false }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let { uri -> open(listOf(uri)) } }
    LaunchedEffect(incoming,busy,scannerOpen,toolsOpen) { if(incoming.isNotEmpty() && !busy && !scannerOpen && !toolsOpen) { open(incoming); consumed() } }
    val doc = store.documents.firstOrNull { it.id == current }
    LaunchedEffect(current) {
        if(unlockedId!=current){unlockedId=null;sessionPassword="";copyAllowed=true}
        passwordText="";passwordError=null
    }
    var expanded by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(current) { expanded=false }
    BackHandler(doc != null && !notesOpen && !scannerOpen && !toolsOpen) { if(expanded) expanded=false else current=null }
    val section=when { scannerOpen->1; toolsOpen->2; notesOpen->3; else->0 }
    var detail by remember(section) { mutableStateOf(false) }
    val tabState=androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    fun go(index:Int){ if(section==1 && index!=1)tabState.removeState(1); scannerOpen=index==1; toolsOpen=index==2; notesOpen=index==3 }
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val wide = maxWidth >= 840.dp
        val launchPicker = { picker.launch(arrayOf("application/pdf")+OtherDocumentKind.mimeTypes+officeMimeTypes); Unit }
        val select: (Document)->Unit = { d -> store.upsert(d.copy(opened=System.currentTimeMillis())); current=d.id }
        val split = wide && !expanded && doc!=null
        Column(Modifier.fillMaxSize(),horizontalAlignment=Alignment.CenterHorizontally){
        Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.TopCenter) {
        tabState.SaveableStateProvider(section) {
        when(section){
          1 -> ScannerScreen(onBack={go(0)},onSaved={uri -> go(0); open(listOf(uri))},bottomNav={GraphiteTabs(1,::go)})
          2 -> PdfToolsScreen(onBack={go(0)},onDetail={detail=it})
          3 -> NotesScreen(notes,onBack={go(0)},openId=sharedNoteId,onOpened={sharedNoteId=null},onDetail={detail=it})
          else -> Row(Modifier.fillMaxSize(),horizontalArrangement=Arrangement.Center) {
            if(split || doc == null) Box(if(split) Modifier.width(324.dp).fillMaxHeight() else Modifier.weight(1f),contentAlignment=Alignment.TopCenter) {
                LibraryScreen(store,launchPicker,select,current,onDetail={detail=it})
            }
            if(split) VerticalDivider()
            if(doc != null) Box(Modifier.weight(1f).fillMaxHeight()) {
                key(doc.id,split) { if(doc.format=="OFFICE") {
                    OfficeDocumentScreen(store.file(doc),doc.name,onBack={current=null})
                } else if(doc.format!="pdf") {
                    val kind=OtherDocumentKind.values().firstOrNull { it.name==doc.format }
                    if(kind!=null) OtherDocumentScreen(store.file(doc),doc.name,kind,onBack={current=null})
                    else Text("Формат не поддерживается")
                } else if(doc.encrypted && unlockedId!=doc.id) {
                    Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){Text("Документ защищён паролем")}
                } else Reader(store,doc,password=if(doc.encrypted)sessionPassword else null,allowCopy=if(doc.encrypted)copyAllowed else true,onBack={if(expanded) expanded=false else current=null},onError={error=it; current=null},onFullscreen={onFullscreen(false)},embedded=split,onExpand={expanded=!expanded}) }
            }
        }
        } // when(section)
        } // per-tab state
        } // content
        if(section!=1 && !detail && !busy && (section!=0 || doc==null)) GraphiteTabs(section,::go)
        } // column
        if(busy) Surface(Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.background.copy(alpha=.85f)) {
            Box(contentAlignment=Alignment.Center) { Column(horizontalAlignment=Alignment.CenterHorizontally) { CircularProgressIndicator(); Text("Открываем документ…",Modifier.padding(16.dp)) } }
        }
    }
    if(lockedUri!=null || (doc?.encrypted==true && unlockedId!=doc.id)) {
        fun dismissPassword(){if(lockedUris.isNotEmpty()) lockedUris=ArrayList(lockedUris.drop(1));passwordText="";passwordError=null;if(doc?.encrypted==true&&unlockedId!=doc.id)current=null}
        AlertDialog(onDismissRequest={if(!busy)dismissPassword()},title={Text("Пароль PDF")},text={
            Column {
                OutlinedTextField(passwordText,{passwordText=it},singleLine=true,label={Text("Пароль документа")},visualTransformation=androidx.compose.ui.text.input.PasswordVisualTransformation())
                passwordError?.let { Text(it,color=MaterialTheme.colorScheme.error) }
            }
        },confirmButton={TextButton(enabled=!busy,onClick={
            val uri=lockedUri
            val pass=passwordText
            if(uri!=null) { open(listOf(uri),pass) }
            else if(doc!=null){busy=true; scope.launch {
                try {
                    val info=withContext(Dispatchers.IO){readPdfAccess(context,store.file(doc),pass)}
                    unlockedId=doc.id;sessionPassword=pass;copyAllowed=info.copyAllowed;passwordText="";passwordError=null
                } catch(e:CancellationException){throw e}
                catch(e:Exception){passwordError="Не удалось открыть документ. Проверьте пароль."}
                finally{busy=false}
            }}
        }){Text("Открыть")}},dismissButton={TextButton(enabled=!busy,onClick={dismissPassword()}){Text("Отмена")}})
    }
    error?.let { AlertDialog(onDismissRequest={error=null},title={Text("Документ недоступен")},text={Text(it)},confirmButton={TextButton(onClick={error=null}){Text("Понятно")}}) }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
fun LibraryScreen(store: Store, onOpen: () -> Unit, onDocument: (Document) -> Unit, selected: String? = null, onDetail: (Boolean) -> Unit = {}) {
    var settings by rememberSaveable { mutableStateOf(false) }
    var delete by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var marked by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var selecting by rememberSaveable { mutableStateOf(false) }
    val deleteScope=rememberCoroutineScope()
    val snackbar=remember { SnackbarHostState() }
    val hidden=remember { mutableStateListOf<String>() }
    fun exitSelection() { selecting=false;marked=arrayListOf() }
    fun toggleMark(id:String) {
        marked=ArrayList(if(id in marked) marked.filterNot{it==id} else marked+id)
    }
    fun confirmDelete(ids:List<String>) {
        val targets=store.documents.filter { it.id in ids && it.id !in hidden }.map { it.id }
        if(targets.isEmpty())return
        if(!store.stageRemoval(targets)) {
            deleteScope.launch { snackbar.showSnackbar("Не удалось удалить документы. Повторите попытку.") }
            return
        }
        hidden.addAll(targets)
        exitSelection()
        deleteScope.launch {
            var undo=false
            try {
                undo=snackbar.showSnackbar(
                    if(targets.size==1) "Документ удалён из списка" else "Удалено документов: ${targets.size}",
                    "Отменить",duration=SnackbarDuration.Long
                )==SnackbarResult.ActionPerformed
            } finally {
                // A confirmed deletion must survive leaving the library or recreation.
                store.finishRemoval(targets,undo)
                hidden.removeAll(targets.toSet())
            }
        }
    }
    var filter by rememberSaveable { mutableStateOf("") }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    val searchFocus=remember { FocusRequester() }
    val keyboard=LocalSoftwareKeyboardController.current
    fun closeSearch() {
        keyboard?.hide()
        filter=""
        searchOpen=false
    }
    BackHandler(enabled=(searchOpen||selecting)&&!settings) { if(selecting)exitSelection() else closeSearch() }
    var onlyFavorites by rememberSaveable { mutableStateOf(false) }
    var formatFilter by rememberSaveable { mutableStateOf("all") }
    var folderFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var folderMenu by remember { mutableStateOf(false) }
    var moveToFolder by remember { mutableStateOf<Document?>(null) }
    var menu by remember { mutableStateOf<String?>(null) }
    var sort by rememberSaveable { mutableStateOf("Дата") }
    var sortMenu by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf<Document?>(null) }
    val context = LocalContext.current
    SideEffect { onDetail(settings || selecting) }
    if(settings) { SettingsScreen(store,{settings=false}); return }
    val folders=store.documents.map { it.folder }.filter { it.isNotBlank() }.distinct().sorted()
    val formats=store.documents.map { it.format }.distinct().sorted()
    val filtered = store.documents.filter { it.id !in hidden && it.name.contains(filter,true) && (!onlyFavorites || it.id in store.favorites) && (formatFilter=="all" || formatFilter !in formats || it.format==formatFilter) && (folderFilter==null || (folderFilter!="" && folderFilter !in folders) || it.folder==folderFilter) }
    val items = when(sort) { "Имя" -> filtered.sortedBy { it.name.lowercase(java.util.Locale.ROOT) }; "Размер" -> filtered.sortedByDescending { store.file(it).length() }; else -> filtered.sortedByDescending { it.opened } }
    LaunchedEffect(items.map{it.id}) {
        val visibleIds=items.map{it.id}.toSet()
        if(marked.any{it !in visibleIds})marked=ArrayList(marked.filter{it in visibleIds})
    }
    Column(Modifier.widthIn(max=1080.dp).fillMaxWidth().fillMaxHeight().padding(horizontal=16.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
            if(selecting) {
                IconButton(onClick=::exitSelection) { Icon(Icons.Default.Close,"Отменить выбор") }
                Text("Выбрано: ${marked.size}",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge,maxLines=1)
                TextButton(onClick={
                    marked=if(items.isNotEmpty()&&items.all{it.id in marked}) arrayListOf() else ArrayList(items.map{it.id})
                },enabled=items.isNotEmpty()) { Text(if(items.isNotEmpty()&&items.all{it.id in marked}) "Снять все" else "Выбрать все") }
            } else if(searchOpen) {
                Icon(Icons.Default.Search,null,tint=MaterialTheme.colorScheme.primary)
                TextField(
                    value=filter,onValueChange={filter=it},
                    modifier=Modifier.weight(1f).focusRequester(searchFocus),
                    placeholder={Text("Поиск документов")},
                    singleLine=true,
                    colors=TextFieldDefaults.colors(
                        focusedContainerColor=MaterialTheme.colorScheme.background,
                        unfocusedContainerColor=MaterialTheme.colorScheme.background,
                        focusedIndicatorColor=androidx.compose.ui.graphics.Color.Transparent,
                        unfocusedIndicatorColor=androidx.compose.ui.graphics.Color.Transparent
                    )
                )
                IconButton(onClick=::closeSearch) { Icon(Icons.Default.Close,"Закрыть поиск") }
                LaunchedEffect(Unit) { searchFocus.requestFocus();keyboard?.show() }
            } else {
                Surface(color=MaterialTheme.colorScheme.primaryContainer,shape=RoundedCornerShape(11.dp)) {
                    Box(Modifier.size(37.dp),contentAlignment=Alignment.Center){ Icon(painterResource(R.drawable.ic_pdf_outline),null,Modifier.size(22.dp),tint=MaterialTheme.colorScheme.primary) }
                }
                Text("PDF Pro",Modifier.weight(1f).padding(start=10.dp),style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
                IconButton(onClick={searchOpen=true}) { Icon(Icons.Default.Search,"Поиск документов") }
                IconButton(onClick={settings=true}) { Icon(Icons.Default.Settings,"Настройки") }
            }
        }
        if(!selecting) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text("Документы",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
            TextButton(onClick={keyboard?.hide();selecting=true},enabled=items.isNotEmpty()) { Text("Выбрать") }
            Box { TextButton(onClick={sortMenu=true}) { Text(sort) }; DropdownMenu(sortMenu,{sortMenu=false}) { listOf("Дата","Имя","Размер").forEach { option -> DropdownMenuItem(text={Text(option)},onClick={sort=option;sortMenu=false}) } } }
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) { FilterChip(!onlyFavorites,{onlyFavorites=false},{Text("Все")}); FilterChip(onlyFavorites,{onlyFavorites=true},{Text("Избранное")}) }
        if(folders.isNotEmpty()) Box {
            TextButton(onClick={folderMenu=true}) { Text(folderFilter?.ifBlank{"Без папки"}?:"Все папки") }
            DropdownMenu(expanded=folderMenu,onDismissRequest={folderMenu=false}) {
                DropdownMenuItem(text={Text("Все папки")},onClick={folderFilter=null;folderMenu=false})
                DropdownMenuItem(text={Text("Без папки")},onClick={folderFilter="";folderMenu=false})
                folders.forEach { folder -> DropdownMenuItem(text={Text(folder)},onClick={folderFilter=folder;folderMenu=false}) }
            }
        }
        if(formats.size>1) Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            FilterChip(formatFilter=="all",{formatFilter="all"},{Text("Все форматы")})
            formats.forEach { format -> FilterChip(formatFilter==format,{formatFilter=format},{Text(when(format){"IMAGE"->"Фото";"OFFICE"->"Office";else->format.uppercase()})}) }
        }
        }
        if(items.isEmpty()) Box(Modifier.fillMaxWidth().weight(1f),contentAlignment=Alignment.Center) {
            Text(if(store.documents.none{it.id !in hidden}) "Откройте первый документ" else "Ничего не найдено",color=MaterialTheme.colorScheme.onSurfaceVariant)
        } else LazyVerticalGrid(columns=GridCells.Adaptive(minSize=340.dp),modifier=Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(0.dp),horizontalArrangement=Arrangement.spacedBy(18.dp),contentPadding=PaddingValues(vertical=4.dp)) {
            items(items,key={it.id}) { d ->
                Column(modifier=Modifier.fillMaxWidth().background(if(d.id in marked || d.id==selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent).combinedClickable(
                    onClick={keyboard?.hide();if(selecting)toggleMark(d.id) else onDocument(d)},
                    onLongClick={keyboard?.hide();selecting=true;if(d.id !in marked)toggleMark(d.id)}
                )) {
                    Row(Modifier.fillMaxWidth().padding(start=2.dp,end=0.dp,top=10.dp,bottom=10.dp),verticalAlignment=Alignment.CenterVertically) {
                        if(selecting) Checkbox(checked=d.id in marked,onCheckedChange=null,modifier=Modifier.padding(end=8.dp))
                        DocumentPreview(store, d)
                        Column(Modifier.weight(1f).padding(horizontal=12.dp)) {
                            Text(d.name,maxLines=2,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.Medium)
                            val dateFormat=remember(context.resources.configuration){android.text.format.DateFormat.getMediumDateFormat(context)}
                            Text(listOfNotNull(if(d.format=="pdf" && d.total>0) "${d.total} стр." else d.name.substringAfterLast('.', "").uppercase().takeIf{it.isNotBlank()}, if(d.opened>0)dateFormat.format(java.util.Date(d.opened)) else null).joinToString(" · "),maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if(!selecting) {
                        IconButton(onClick={store.toggleFavorite(d.id)}) {
                            Icon(painterResource(if(d.id in store.favorites) R.drawable.ic_star_on else R.drawable.ic_star_off),if(d.id in store.favorites) "Убрать из избранного" else "В избранное",Modifier.size(20.dp),tint=if(d.id in store.favorites)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Box {
                            IconButton(onClick={menu=d.id}) { Icon(Icons.Default.MoreVert,"Действия") }
                            DropdownMenu(expanded=menu==d.id,onDismissRequest={menu=null}) {
                                DropdownMenuItem(text={Text("Поделиться")},onClick={menu=null;shareDocument(context,store,d)})
                                DropdownMenuItem(text={Text("Переименовать")},onClick={menu=null;rename=d})
                                DropdownMenuItem(text={Text("Переместить в папку")},onClick={menu=null;moveToFolder=d})
                                DropdownMenuItem(text={Text("Удалить из библиотеки")},onClick={menu=null;delete=arrayListOf(d.id)})
                            }
                        }
                        }
                    }
                    HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
        SnackbarHost(snackbar)
        if(selecting) {
            Button(onClick={delete=ArrayList(marked)},enabled=marked.isNotEmpty(),modifier=Modifier.fillMaxWidth().padding(vertical=8.dp).heightIn(min=50.dp),
                colors=ButtonDefaults.buttonColors(containerColor=MaterialTheme.colorScheme.error,contentColor=MaterialTheme.colorScheme.onError)) { Text("Удалить (${marked.size})") }
        } else Box(Modifier.fillMaxWidth().padding(vertical=8.dp),contentAlignment=Alignment.CenterEnd) {
            Button(onClick=onOpen,modifier=Modifier.heightIn(min=50.dp),shape=RoundedCornerShape(14.dp)) { Icon(Icons.Default.Add,null,Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text("Открыть PDF") }
        }
    }
    moveToFolder?.let { d ->
        var folder by remember(d.id) { mutableStateOf(d.folder) }
        val existing=store.documents.map{it.folder}.filter{it.isNotBlank()}.distinct().sorted()
        AlertDialog(onDismissRequest={moveToFolder=null},title={Text("Папка документа")},text={
            Column(Modifier.heightIn(max=280.dp).verticalScroll(rememberScrollState())) {
                OutlinedTextField(folder,{folder=it.take(80)},singleLine=true,label={Text("Название папки")},supportingText={Text("Оставьте пустым, чтобы убрать из папки")})
                existing.forEach { item -> TextButton(onClick={folder=item}){Text(item)} }
            }
        },confirmButton={TextButton(onClick={store.documents.firstOrNull{it.id==d.id}?.let{store.upsert(it.copy(folder=folder.trim()))};moveToFolder=null}){Text("Сохранить")}},
          dismissButton={TextButton(onClick={moveToFolder=null}){Text("Отмена")}})
    }
    rename?.let { d -> RenameDocument(d,{rename=null},{name -> store.documents.firstOrNull{it.id==d.id}?.let{store.upsert(it.copy(name=name))};rename=null}) }
    if(delete.isNotEmpty()) AlertDialog(
        onDismissRequest={delete=arrayListOf()},
        title={Text(if(delete.size==1) "Удалить документ?" else "Удалить документы (${delete.size})?")},
        text={Text("Копии в PDF Pro будут удалены. Исходные файлы вне приложения останутся на устройстве.")},
        confirmButton={TextButton(onClick={val ids=delete.toList();delete=arrayListOf();confirmDelete(ids)}){Text("Удалить")}},
        dismissButton={TextButton(onClick={delete=arrayListOf()}){Text("Отмена")}}
    )
}

@Composable
fun DocumentPreview(store: Store, doc: Document) {
    val preview by produceState<Bitmap?>(initialValue=null, doc.id) {
        value = if(doc.format=="pdf") store.preview(doc.id) else null
    }
    Surface(color=MaterialTheme.colorScheme.primaryContainer, shape=RoundedCornerShape(8.dp), modifier=Modifier.size(width=44.dp,height=57.dp)) {
        Box(contentAlignment=Alignment.Center) {
            preview?.let { Image(it.asImageBitmap(), contentDescription="Первая страница", modifier=Modifier.fillMaxSize()) }
                ?: Text(if(doc.format=="pdf") "PDF" else doc.name.substringAfterLast('.').uppercase().take(6),fontWeight=FontWeight.Bold,style=MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
fun Reader(store: Store, doc: Document, onBack: () -> Unit, onError: (String) -> Unit, onFullscreen: (Boolean)->Unit, embedded: Boolean = false, onExpand: () -> Unit = {}, password: String? = null, allowCopy: Boolean = true) {
    val colors=MaterialTheme.colorScheme
    var toolbar by rememberSaveable { mutableStateOf(false) }
    val initialPage = remember(doc.id) { doc.page.coerceIn(0,doc.total.coerceAtLeast(1)-1) }
    var page by rememberSaveable { mutableIntStateOf(initialPage) }
    var viewer by remember { mutableStateOf<PDFView?>(null) }
    var ready by remember { mutableStateOf(false) }
    var zoom by remember { mutableFloatStateOf(store.readerZoom(doc.id).coerceIn(1f,5f)) }
    var interacted by remember { mutableStateOf(false) }
    var hostView by remember { mutableStateOf<ReaderGestureHost?>(null) }
    var exporting by remember { mutableStateOf(false) }
    val latestBack by rememberUpdatedState(onBack)
    val latestError by rememberUpdatedState(onError)
    val latestTap by rememberUpdatedState { interacted=true;toolbar=!toolbar }
    val latestInteraction by rememberUpdatedState { interacted=true }
    val latestScroll by rememberUpdatedState { show: Boolean -> toolbar=show }
    LaunchedEffect(Unit) { onFullscreen(false) }
    DisposableEffect(Unit) {
        onDispose {
            viewer?.let { pdf ->
                if(pdf.pageCount>0&&!pdf.isRecycled) {
                    store.savePage(doc.id,pdf.currentPage)
                    store.saveReader(doc.id,pdf.zoom,pdf.positionOffset,pdf.currentXOffset / pdf.width.coerceAtLeast(1))
                }
            }
        }
    }
    // A native tile refresh after a completed zoom prevents stale low-resolution tiles.
    // Page persistence is debounced so a fast fling does not rewrite the library repeatedly.
    LaunchedEffect(page,ready) {
        if(ready) {delay(450);store.savePage(doc.id,page)}
    }
    LaunchedEffect(viewer,ready,store.trimWhiteMargins) {
        val pdf=viewer?:return@LaunchedEffect
        if(!ready||!store.trimWhiteMargins||interacted||store.readerZoom(doc.id)>1.01f)return@LaunchedEffect
        val initialPage=page
        val bounds=withContext(Dispatchers.IO) {
            try { PdfPreviewSession(store.file(doc.id)).use { renderer ->
                val bitmap=renderer.render(initialPage,512)
                try {
                    val pixels=IntArray(bitmap.width*bitmap.height)
                    bitmap.getPixels(pixels,0,bitmap.width,0,0,bitmap.width,bitmap.height)
                    whiteMarginBounds(pixels,bitmap.width,bitmap.height)
                } finally {bitmap.recycle()}
            } } catch(e:CancellationException){throw e}
            catch(_:Exception){null}
        }
        // Never reposition the document after the user starts reading or changes pages.
        if(bounds!=null&&!interacted&&page==initialPage&&!pdf.isRecycled) {
            fitVisibleContent(pdf,initialPage,bounds)
            zoom=pdf.zoom
            hostView?.refreshZoomWhenIdle()
        }
    }
    LaunchedEffect(viewer,ready) {
        val pdf=viewer?:return@LaunchedEffect
        if(!ready)return@LaunchedEffect
        var lastZoom=Float.NaN
        var lastOffset=Float.NaN
        var lastX=Float.NaN
        while(true) {
            delay(350)
            if(pdf.isRecycled||pdf.pageCount==0)break
            val z=pdf.zoom
            val raw=pdf.positionOffset
            val pos=if(raw.isFinite())raw.coerceIn(0f,1f) else -1f
            val x=pdf.currentXOffset / pdf.width.coerceAtLeast(1)
            val savedX=store.readerHorizontalOffset(doc.id)
            if(kotlin.math.abs(z-lastZoom)<.001f&&kotlin.math.abs(pos-lastOffset)<.0001f&&kotlin.math.abs(x-lastX)<.0001f &&
                (kotlin.math.abs(store.readerZoom(doc.id)-z)>.001f ||
                kotlin.math.abs(store.readerOffset(doc.id)-pos)>.0001f || !savedX.isFinite() || kotlin.math.abs(savedX-x)>.0001f))store.saveReader(doc.id,z,pos,x)
            lastZoom=z;lastOffset=pos;lastX=x
        }
    }
    LaunchedEffect(viewer,toolbar,ready) {
        val pdf=viewer?:return@LaunchedEffect
        if(toolbar&&ready) while(true) {
            zoom=pdf.zoom
            delay(100)
        }
    }
    fun changeZoom(factor:Float) {
        val pdf=viewer?:return
        if(!ready)return
        interacted=true
        val target=(pdf.zoom*factor).coerceIn(1f,5f)
        if(kotlin.math.abs(target-pdf.zoom)>.001f) {
            pdf.zoomWithAnimation(target)
            hostView?.refreshZoomWhenIdle()
        }
    }
    fun resetZoom() {
        val pdf=viewer?:return
        if(!ready)return
        interacted=true
        pdf.zoomWithAnimation(1f)
        hostView?.refreshZoomWhenIdle()
    }

    Box(Modifier.fillMaxSize().background(Color.White)) {
        AndroidView(
            modifier=Modifier.fillMaxSize(),
            factory={context ->
                ReaderGestureHost(context).also {host ->
                    val pdf=host.pdf
                    viewer=pdf
                    hostView=host
                    host.onScrollDirection={latestScroll(it)}
                    host.onInteraction={latestInteraction()}
                    pdf.setBackgroundColor(android.graphics.Color.WHITE)
                    pdf.fromFile(store.file(doc.id))
                        .apply { if(password!=null) this.password(password) }
                        .defaultPage(initialPage)
                        .enableSwipe(true)
                        .swipeHorizontal(false)
                        .enableDoubletap(true)
                        .enableAntialiasing(true)
                        .useBestQuality(context.getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice!=true)
                        .enableAnnotationRendering(true)
                        .pageFitPolicy(FitPolicy.BOTH)
                        .fitEachPage(true)
                        .pageSeparatorSpacing(0)
                        .zoom(1f,2f,5f)
                        .enableTextSelection(allowCopy)
                        .selectionPopupEnabled(true)
                        .selectionPopupText("Копировать")
                        .selectionHandleColor(lerp(colors.primary, colors.onPrimary, .25f).toArgb())
                        .selectionHighlightColor(colors.primary.copy(alpha=.40f).toArgb())
                        .selectionPopupBackgroundColor(colors.surfaceContainerHigh.toArgb())
                        .selectionPopupTextColor(colors.onSurface.toArgb())
                        .onSelectionChange { active -> if(active) toolbar=false }
                        .onSelectionAction { selected ->
                            if(selected.isNotBlank()) {
                                context.getSystemService(ClipboardManager::class.java)
                                    .setPrimaryClip(ClipData.newPlainText("Текст из PDF", selected))
                            }
                        }
                        .onRender { _ ->
                            // onLoad runs before PDFView jumps to its default page.
                            // Restore only after the first native tile has been rendered.
                            pdf.post {
                                if(!pdf.isRecycled&&pdf.pageCount>0) {
                                    val saved=store.readerZoom(doc.id).coerceIn(1f,5f)
                                    val offset=store.readerOffset(doc.id)
                                    if(saved>1.01f) {
                                        pdf.zoomCenteredTo(saved,android.graphics.PointF(pdf.width/2f,pdf.height/2f))
                                        pdf.jumpTo(initialPage,false)
                                    }
                                    if(offset.isFinite()&&offset in 0f..1f)pdf.setPositionOffset(offset,false)
                                    val x=store.readerHorizontalOffset(doc.id)
                                    if(x.isFinite()&&saved>1.01f)pdf.moveTo(x*pdf.width,pdf.currentYOffset)
                                    pdf.loadPages()
                                    zoom=pdf.zoom
                                    ready=true
                                }
                            }
                        }
                        .onPageChange { next, _ -> page=next }
                        .linkHandler(DefaultLinkHandler(pdf))
                        .onTap { latestTap(); false }
                        .onError { latestError("Не удалось открыть PDF. Возможно, файл повреждён или защищён паролем.") }
                        .load()
                }
            },
            onRelease={host ->
                val pdf=host.pdf
                if(!pdf.isRecycled&&pdf.pageCount>0) {
                    store.savePage(doc.id,pdf.currentPage)
                    store.saveReader(doc.id,pdf.zoom,pdf.positionOffset,pdf.currentXOffset / pdf.width.coerceAtLeast(1))
                }
                pdf.recycle()
            },
            update={host -> host.onScrollDirection={latestScroll(it)};host.onInteraction={latestInteraction()}}
        )

        AnimatedVisibility(
            visible=toolbar,
            modifier=Modifier.align(Alignment.TopCenter).fillMaxWidth(),
            enter=slideInVertically { -it }+fadeIn(),
            exit=slideOutVertically { -it }+fadeOut()
        ) {
            Surface(color=colors.surface,shadowElevation=2.dp) {
                Row(Modifier.fillMaxWidth().height(48.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    IconButton(onClick={latestBack()}) {
                        Icon(Icons.Default.ArrowBack,"Назад",Modifier.size(20.dp))
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick={changeZoom(1f/1.25f)},enabled=ready) {
                        Icon(painterResource(R.drawable.ic_reader_minus),"Уменьшить масштаб",Modifier.size(20.dp))
                    }
                    TextButton(onClick=::resetZoom,enabled=ready,
                        modifier=Modifier.widthIn(min=48.dp,max=58.dp),contentPadding=PaddingValues(0.dp)) {
                        Text("${(zoom*100).roundToInt()}%",style=MaterialTheme.typography.labelMedium)
                    }
                    IconButton(onClick={changeZoom(1.25f)},enabled=ready) {
                        Icon(Icons.Default.Add,"Увеличить масштаб",Modifier.size(20.dp))
                    }
                    IconButton(onClick={exporting=true},enabled=ready && !doc.encrypted) {
                        Icon(painterResource(R.drawable.ic_reader_image),"Сохранить как изображение",Modifier.size(20.dp))
                    }
                    if(embedded) IconButton(onClick=onExpand) {
                        Icon(painterResource(R.drawable.ic_reader_expand),"Раскрыть документ",Modifier.size(20.dp))
                    }
                }
            }
        }
    }
    if(exporting) ExportImages(store,doc,page,{exporting=false})
}

private fun fitVisibleContent(pdf:PDFView,page:Int,bounds:ContentBounds) {
    val size=pdf.getPageSize(page)
    if(size.width<=0f||size.height<=0f||pdf.width<=0||pdf.height<=0)return
    val scale=contentFitZoom(pdf.width.toFloat(),pdf.height.toFloat(),size.width,size.height,bounds)
    if(scale<=1.04f)return
    val maxWidth=(0 until pdf.pageCount).maxOfOrNull{pdf.getPageSize(it).width}?:size.width
    pdf.zoomTo(scale)
    pdf.jumpTo(page,false)
    val x=pdf.width/2f-((maxWidth-size.width)/2f+size.width*bounds.centerX)*scale
    val y=pdf.currentYOffset+(pdf.height-size.height*bounds.height*scale)/2f-size.height*bounds.top*scale
    pdf.moveTo(x,y)
    pdf.loadPages()
}
