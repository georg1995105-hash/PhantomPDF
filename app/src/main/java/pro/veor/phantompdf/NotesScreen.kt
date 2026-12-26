package pro.veor.phantompdf

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.doOnAttach
import kotlinx.coroutines.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun dateLabel(time: Long) = SimpleDateFormat("d MMMM · HH:mm", Locale("ru")).format(Date(time))
private fun Context.noteToast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotesScreen(store: NotesStore, onBack: () -> Unit, openId: String? = null, onOpened: () -> Unit = {}, onDetail: (Boolean) -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var draftCreated by rememberSaveable { mutableLongStateOf(0L) }
    LaunchedEffect(openId) { if(openId != null) { selected = openId; onOpened() } }
    var search by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    SideEffect { onDetail(selected != null || busy) }
    val snackbar = remember { SnackbarHostState() }
    fun show(message: String) { scope.launch { snackbar.showSnackbar(message) } }
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    val (imported, created) = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.buffered()?.use { input ->
                            input.mark(4)
                            val zip = input.read() == 0x50 && input.read() == 0x4b
                            input.reset()
                            if(zip) store.attachments.readArchive(input)
                            else NoteBackup.decode(readNoteMetadata(input)).also { notes ->
                                require(notes.none { it.attachments.isNotEmpty() })
                            } to emptyList<NoteAttachment>()
                        } ?: error("Файл недоступен")
                    }
                    val result = try { store.import(imported) }
                    finally {
                        val used = store.notes.flatMap { it.attachments }.map { it.id }.toSet()
                        created.filterNot { it.id in used }.forEach(store.attachments::remove)
                    }
                    show("Добавлено: ${result.added}. Уже есть: ${result.existing}." +
                        if (result.conflicts > 0) " Конфликтов ID: ${result.conflicts}; исходные заметки не заменены." else "")
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { show("Некорректный файл резервной копии. Заметки не изменены.") }
                finally { busy = false }
            }
        }
    }
    fun exportTo(uri: Uri?, archive: Boolean) {
        if(uri == null) return
        busy = true
        scope.launch {
            try {
                val snapshot = store.notes.toList()
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                        if(archive) store.attachments.writeArchive(snapshot, out)
                        else {
                            require(snapshot.none { it.attachments.isNotEmpty() })
                            out.write(NoteBackup.encode(snapshot).toByteArray(Charsets.UTF_8))
                        }
                    } ?: error("Файл недоступен")
                }
                show("Заметки экспортированы")
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { show("Не удалось экспортировать заметки") }
            finally { busy = false }
        }
    }
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { exportTo(it, false) }
    val archivePicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { exportTo(it, true) }
    BackHandler { if (selected != null) selected = null else if (search) { search = false; query = "" } else onBack() }
    selected?.let { id ->
        val note = store.notes.firstOrNull { it.id == id } ?: Note(id = id, created = draftCreated, modified = draftCreated)
        key(id) { NoteEditor(store, note, onBack = { selected = null }) }
        return
    }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().height(64.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (search) { search = false; query = ""; keyboard?.hide() } else onBack() }) { Icon(Icons.Default.ArrowBack, "Назад") }
            if (search) {
                TextField(query, { query = it }, Modifier.weight(1f).focusRequester(focus),
                    placeholder = { Text("Поиск заметок") }, singleLine = true,
                    colors = TextFieldDefaults.colors(focusedContainerColor = colors.background, unfocusedContainerColor = colors.background))
                IconButton(onClick = { query = ""; search = false; keyboard?.hide() }) { Icon(Icons.Default.Close, "Закрыть поиск") }
                LaunchedEffect(Unit) { focus.requestFocus(); keyboard?.show() }
            } else {
                Text("Заметки", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                IconButton(onClick = { search = true }) { Icon(Icons.Default.Search, "Поиск заметок") }
                IconButton(onClick={menu=true},enabled=!busy && store.readable){ Icon(Icons.Default.MoreVert,"Экспорт и импорт") }
            }
        }
        val items = store.notes.filter { it.text.contains(query, true) || it.attachments.any { a -> a.name.contains(query,true) } }
            .sortedWith(compareByDescending<Note> { it.pinned }.thenByDescending { it.modified }.thenBy { it.id })
        if (items.isEmpty()) Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(if (!store.readable) "Не удалось прочитать заметки" else if (query.isNotBlank()) "Ничего не найдено" else "Нет заметок", color = colors.onSurfaceVariant)
        } else LazyVerticalGrid(columns = GridCells.Adaptive(330.dp), modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 12.dp)) {
            items(items, key = { it.id }) { note ->
                Card(onClick={ keyboard?.hide(); selected=note.id }, shape=RoundedCornerShape(14.dp), modifier=Modifier.fillMaxWidth(), border=BorderStroke(1.dp,colors.outlineVariant), colors=CardDefaults.cardColors(containerColor=colors.surfaceContainer)) {
                    Column(Modifier.fillMaxWidth().padding(horizontal=15.dp, vertical=13.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                        val isJson=remember(note.text){NoteJson.looksLikeJson(note.text)}
                        val lines=remember(note.text){ note.text.lineSequence().map{it.trim()}.filter{it.isNotEmpty()}.take(4).toList() }
                        val title=if(isJson) "JSON" else lines.firstOrNull() ?: note.attachments.firstOrNull()?.name.orEmpty()
                        val isLink=remember(title){ title.length in 1..2048 && android.util.Patterns.WEB_URL.matcher(title).matches() }
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                            Text(title,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold,maxLines=2,overflow=TextOverflow.Ellipsis,color=if(isLink) colors.primary else colors.onSurface,textDecoration=if(isLink) TextDecoration.Underline else TextDecoration.None)
                            if(note.pinned){ Spacer(Modifier.width(8.dp)); Icon(painterResource(R.drawable.ic_pin_filled),"Закреплено",Modifier.size(17.dp),tint=colors.primary) }
                        }
                        if(isJson){ val preview=remember(note.text,colors){jsonPreview(note.text,colors.background.luminance()<.45f)}; Text(preview,fontFamily=FontFamily.Monospace,style=MaterialTheme.typography.bodySmall,maxLines=3,overflow=TextOverflow.Ellipsis) }
                        else if(lines.size>1) Text(lines.drop(1).joinToString(" "),style=MaterialTheme.typography.bodyMedium,color=colors.onSurfaceVariant,maxLines=2,overflow=TextOverflow.Ellipsis)
                        if(note.attachments.isNotEmpty()){ val names=if(lines.isEmpty()) note.attachments.drop(1) else note.attachments; if(names.isNotEmpty()) Text(names.take(3).joinToString(", "){it.name},style=MaterialTheme.typography.bodySmall,color=colors.primary,maxLines=1,overflow=TextOverflow.Ellipsis) }
                        Text(dateLabel(note.modified),style=MaterialTheme.typography.labelSmall,color=colors.onSurfaceVariant)
                    }
                }
            }
        }
        SnackbarHost(snackbar)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Box(Modifier.fillMaxWidth().padding(vertical=10.dp), contentAlignment=Alignment.CenterEnd) {
            Button(onClick={ keyboard?.hide(); draftCreated=System.currentTimeMillis(); selected=Note(created=draftCreated).id }, enabled=store.readable && !busy, shape=RoundedCornerShape(14.dp), modifier=Modifier.heightIn(min=50.dp), contentPadding=PaddingValues(horizontal=18.dp, vertical=10.dp)) { Icon(Icons.Default.Add,null,Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text("Новая заметка") }
        }
    }
    if (menu) ModalBottomSheet(onDismissRequest = { menu = false }, containerColor = colors.surfaceContainerHigh) {
        val withFiles = store.notes.any { it.attachments.isNotEmpty() }
        MenuRow(if(withFiles) "Экспорт заметок (ZIP с файлами)" else "Экспорт заметок (JSON)", "↓") {
            menu = false
            if(withFiles) archivePicker.launch("Phantom-Notes.zip") else exportPicker.launch("Phantom-Notes.json")
        }
        MenuRow("Импорт заметок (JSON / ZIP)", "↑") { menu = false; importPicker.launch(arrayOf("application/json", "application/zip", "application/x-zip-compressed", "text/plain", "application/octet-stream")) }
        Spacer(Modifier.height(12.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NoteEditor(store: NotesStore, initial: Note, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val keyboard = LocalSoftwareKeyboardController.current
    val isNew = rememberSaveable { store.notes.none { it.id == initial.id } }
    var text by remember { mutableStateOf(initial.text) }
    var attached by remember { mutableStateOf(initial.attachments) }
    var pendingRemoval by remember { mutableStateOf<NoteAttachment?>(null) }
    var focusOnCreate by rememberSaveable { mutableStateOf(isNew) }
    var pinned by rememberSaveable { mutableStateOf(initial.pinned) }
    var modified by rememberSaveable { mutableLongStateOf(initial.modified) }
    var menu by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    val json = remember(text) { NoteJson.looksLikeJson(text) }
    val formatted = remember(text, json) { if (json) NoteJson.format(text) else null }
    fun persist(): Boolean {
        return try {
            // Clearing a draft does not create an empty note; an existing note can be deleted only after confirmation.
            if (text.isNotBlank() || attached.isNotEmpty()) store.save(initial.copy(text = text, pinned = pinned, modified = modified, attachments = attached))
            saveFailed = false
            true
        } catch (_: Exception) {
            saveFailed = true
            false
        }
    }
    fun edit(value: String) {
        if (text == value) return
        // A complete JSON paste into an empty note is presented as structured code immediately.
        text = if (text.isBlank() && value.length > 1 && NoteJson.looksLikeJson(value)) NoteJson.format(value) ?: value else value
        modified = maxOf(System.currentTimeMillis(), initial.created)
        persist()
    }
    fun finish() {
        if (text.isBlank() && attached.isEmpty() && store.notes.any { it.id == initial.id }) {
            keyboard?.hide()
            deleting = true
        } else if (persist()) { keyboard?.hide(); onBack() }
    }
    val attachPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if(uris.isNotEmpty()) {
            busy = true
            scope.launch {
                val copied = mutableListOf<NoteAttachment>()
                var failures = 0
                var committed = false
                val old = attached
                try {
                    for(uri in uris) {
                        try { copied += store.attachments.copy(uri) }
                        catch(e: CancellationException) { throw e }
                        catch(_: Exception) { failures++ }
                    }
                    attached = old + copied
                    modified = maxOf(System.currentTimeMillis(), initial.created)
                    committed = persist()
                    if(!committed) attached = old
                    if(failures > 0) context.noteToast("Не удалось прикрепить файлов: $failures")
                } finally {
                    if(!committed) copied.forEach(store.attachments::remove)
                    busy = false
                }
            }
        }
    }
    BackHandler { if(!busy) finish() }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().height(64.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = ::finish, enabled=!busy) { Icon(Icons.Default.ArrowBack, "Назад") }
            Text(if (isNew) "Новая запись" else "Заметка", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            IconButton(onClick = { pinned = !pinned; modified = maxOf(System.currentTimeMillis(), initial.created); persist() }) {
                Icon(painterResource(if (pinned) R.drawable.ic_pin_filled else R.drawable.ic_pin), if (pinned) "Открепить заметку" else "Закрепить заметку", tint = if (pinned) colors.primary else colors.onSurfaceVariant)
            }
        }
        Card(Modifier.weight(1f).fillMaxWidth(), shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = colors.surface)) {
            Column(Modifier.fillMaxSize().padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(dateLabel(initial.created), Modifier.weight(1f), color = colors.primary, style = MaterialTheme.typography.labelSmall)
                    if (json) Text("JSON", color = colors.primary, style = MaterialTheme.typography.labelSmall)
                }
                Spacer(Modifier.height(8.dp))
                AndroidView(factory = { ctx -> NoteEditText(ctx).also { view ->
                    if(focusOnCreate) {
                        focusOnCreate=false
                        view.doOnAttach {
                            view.post {
                                view.isFocusableInTouchMode=true
                                view.requestFocus()
                                view.postDelayed({
                                    if(view.isAttachedToWindow && view.hasFocus()) {
                                        androidx.core.view.ViewCompat.getWindowInsetsController(view)
                                            ?.show(androidx.core.view.WindowInsetsCompat.Type.ime())
                                        (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                                            .showSoftInput(view, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                                    }
                                }, 150)
                            }
                        }
                    }
                } }, modifier = Modifier.weight(1f).fillMaxWidth()
                    .clip(RoundedCornerShape(9.dp)).background(if (json) colors.background else colors.surface),
                    update = { view -> view.bind(text, json, colors.onSurface.toArgb(), colors.onSurfaceVariant.toArgb(), colors.primary.toArgb(), colors.background.luminance() < .45f, ::edit) })
                if(attached.isNotEmpty()) {
                    LazyRow(Modifier.fillMaxWidth().padding(top=8.dp), horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        items(attached, key={it.id}) { attachment ->
                            var actionMenu by remember { mutableStateOf(false) }
                            Card(shape=RoundedCornerShape(10.dp),colors=CardDefaults.cardColors(containerColor=colors.background)) {
                                Row(Modifier.width(210.dp).padding(start=10.dp), verticalAlignment=Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f).clickable {
                                        try { store.attachments.open(attachment) } catch(_:Exception) { context.noteToast("Не удалось открыть файл") }
                                    }.padding(vertical=8.dp)) {
                                        Text("📎  ${attachment.name}", maxLines=1,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodySmall)
                                        Text(android.text.format.Formatter.formatFileSize(context,attachment.size),style=MaterialTheme.typography.labelSmall,color=colors.onSurfaceVariant)
                                    }
                                    Box {
                                        IconButton(onClick={actionMenu=true}, enabled=!busy) { Icon(Icons.Default.MoreVert,"Действия файла") }
                                        DropdownMenu(expanded=actionMenu,onDismissRequest={actionMenu=false}) {
                                            DropdownMenuItem(text={Text("Открыть")},onClick={actionMenu=false;try {store.attachments.open(attachment)} catch(_:Exception){context.noteToast("Не удалось открыть файл")}})
                                            DropdownMenuItem(text={Text("Поделиться")},onClick={actionMenu=false;try {store.attachments.share(listOf(attachment))} catch(_:Exception){context.noteToast("Не удалось отправить файл")}})
                                            DropdownMenuItem(text={Text("Удалить вложение")},onClick={actionMenu=false;pendingRemoval=attachment})
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (json) {
                    HorizontalDivider(Modifier.padding(top = 10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (formatted != null) "✓ Корректный JSON" else "Ошибка синтаксиса", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
                            color = if (formatted != null) (if (colors.background.luminance() < .45f) Color(0xFF9ACDAE) else Color(0xFF286640)) else colors.error)
                        TextButton(enabled = formatted != null, onClick = { formatted?.let(::edit) }) { Text("Форматировать", style = MaterialTheme.typography.labelMedium) }
                    }
                }
            }
        }
        if (saveFailed) Text("Не удалось сохранить заметку. Повторите попытку.", color = colors.error, style = MaterialTheme.typography.bodySmall)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NoteActionButton("Меню заметки", onClick = { keyboard?.hide(); menu = true }, enabled = !busy) { Icon(Icons.Default.MoreVert, null) }
            Button(onClick = ::finish, enabled=!busy, modifier = Modifier.weight(1f).height(54.dp), shape = RoundedCornerShape(14.dp)) { Text("✓  Готово") }
            NoteActionButton("Копировать содержимое", onClick = {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Заметка", text))
                context.noteToast("Скопировано")
            }, enabled = text.isNotEmpty()) { Icon(painterResource(R.drawable.ic_copy), null) }
        }
    }
    fun send(format: String) {
        menu = false
        busy = true
        scope.launch {
            try { if (format == "text") shareNoteText(context, text) else shareNoteFile(context, text, format) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { context.noteToast("Не удалось отправить заметку") }
            finally { busy = false }
        }
    }
    if (menu) ModalBottomSheet(onDismissRequest = { menu = false }, containerColor = colors.surfaceContainerHigh) {
        MenuRow("Прикрепить файлы", "＋") { menu=false; attachPicker.launch(arrayOf("*/*")) }
        if(attached.isNotEmpty()) MenuRow("Поделиться вложениями", "↗") {
            menu=false
            try { store.attachments.share(attached,text) } catch(_:Exception){context.noteToast("Не удалось отправить файлы")}
        }
        if (text.isNotBlank()) {
            MenuRow("Поделиться текстом", "↗") { send("text") }
            MenuRow("Отправить как TXT", "▤") { send("txt") }
            MenuRow("Отправить как PDF", "▤") { send("pdf") }
            if (formatted != null) MenuRow("Отправить как JSON", "{}") { send("json") }
            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
        }
        if(store.notes.any { it.id == initial.id }) MenuRow("Удалить заметку", "×", danger = true) { menu = false; deleting = true }
        Spacer(Modifier.height(12.dp))
    }
    pendingRemoval?.let { attachment ->
        AlertDialog(onDismissRequest={pendingRemoval=null}, title={Text("Удалить вложение?")},
            text={Text(attachment.name)}, dismissButton={TextButton(onClick={pendingRemoval=null}){Text("Отмена")}},
            confirmButton={TextButton(onClick={
                val old=attached
                attached=old.filterNot{it.id==attachment.id}
                modified=maxOf(System.currentTimeMillis(),initial.created)
                try {
                    if(attached.isEmpty() && text.isBlank()) {store.delete(initial.id);onBack()}
                    else if(persist()) store.attachments.remove(attachment)
                    else attached=old
                } catch(_:Exception) {attached=old;context.noteToast("Не удалось удалить вложение")}
                pendingRemoval=null
            }){Text("Удалить")}})
    }
    if (deleting) AlertDialog(onDismissRequest = { deleting = false }, title = { Text("Удалить заметку?") },
        text = { Text("Запись будет удалена.") },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("Отмена") } },
        confirmButton = { TextButton(onClick = {
            try { store.delete(initial.id); keyboard?.hide(); onBack() }
            catch (_: Exception) { context.noteToast("Не удалось удалить заметку"); deleting = false }
        }) { Text("Удалить") } })
}

@Composable
private fun NoteActionButton(description: String, onClick: () -> Unit, enabled: Boolean = true, icon: @Composable () -> Unit) {
    FilledTonalIconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(54.dp), shape = RoundedCornerShape(14.dp),
        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer)) {
        Box(Modifier.semantics { contentDescription = description }, contentAlignment = Alignment.Center) { icon() }
    }
}


@Composable
private fun MenuRow(label: String, symbol: String, danger: Boolean = false, action: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clickable(onClick = action).heightIn(min = 50.dp).padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(symbol, Modifier.width(38.dp), color = if (danger) colors.error else colors.primary, style = MaterialTheme.typography.titleLarge)
        Text(label, color = if (danger) colors.error else colors.onSurface)
    }
}

private fun jsonPreview(value: String, dark: Boolean) = buildAnnotatedString {
    val preview = value.take(600)
    val tokenPattern = Regex(""""(?:\\.|[^"\\])*"|-?\b\d+(?:\.\d+)?(?:[eE][+-]?\d+)?|\b(?:true|false|null)\b""")
    var previous = 0
    tokenPattern.findAll(preview).forEach { match ->
        append(preview.substring(previous, match.range.first))
        val token = match.value
        val color = when {
            token.startsWith('"') && preview.substring(match.range.last + 1).trimStart().startsWith(':') -> if (dark) Color(0xFF91BAF1) else Color(0xFF215A9A)
            token.startsWith('"') -> if (dark) Color(0xFFA9D18E) else Color(0xFF366B27)
            token in setOf("true", "false", "null") -> if (dark) Color(0xFFD5A5EE) else Color(0xFF8540A7)
            else -> if (dark) Color(0xFFF2B77C) else Color(0xFF9B4E0B)
        }
        withStyle(SpanStyle(color = color)) { append(token) }
        previous = match.range.last + 1
    }
    append(preview.substring(previous))
    if (value.length > preview.length) append("…")
}
