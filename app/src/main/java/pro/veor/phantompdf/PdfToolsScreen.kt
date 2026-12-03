package pro.veor.phantompdf

import android.net.Uri
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import java.io.File
import kotlinx.coroutines.*

private enum class PdfOperation(val label: String) {
    Merge("Объединить PDF"),
    Pages("Организовать страницы"),
    Split("Разделить на файлы"),
    Protect("Установить пароль"),
    Unlock("Сохранить открытый PDF"),
    Form("Заполнить форму"),
    Signature("Подписать от руки"),
    Print("Печать PDF")
}

@Composable
fun PdfToolsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val engine = remember { PdfTools(context) }
    var operation by rememberSaveable { mutableStateOf<PdfOperation?>(null) }
    var sources by rememberSaveable(stateSaver = listSaver<List<Uri>, String>(
        save = { uris -> uris.map(Uri::toString) },
        restore = { values -> values.map(Uri::parse) }
    )) { mutableStateOf<List<Uri>>(emptyList()) }
    var pages by rememberSaveable(stateSaver = listSaver<List<PdfTools.Page>, String>(
        save = { values -> values.map { "${it.number}:${it.rotation}" } },
        restore = { strings -> strings.map { text ->
            PdfTools.Page(text.substringBefore(':').toInt(), text.substringAfter(':').toInt())
        } }
    )) { mutableStateOf<List<PdfTools.Page>>(emptyList()) }
    var formFields by remember { mutableStateOf<List<PdfTools.FormField>>(emptyList()) }
    var formValues by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var signaturePage by remember { mutableStateOf(1) }
    var signatureCount by remember { mutableStateOf(0) }
    var strokes by remember { mutableStateOf<List<List<PdfTools.InkPoint>>>(emptyList()) }
    var currentStroke by remember { mutableStateOf<List<PdfTools.InkPoint>>(emptyList()) }
    var password by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var hasError by remember { mutableStateOf(false) }
    var staged by rememberSaveable(stateSaver = Saver<File?, String>(
        save = { value -> value?.name ?: "" },
        restore = { name ->
            if (name.matches(Regex("pdf-tools-[0-9]+\\.(pdf|zip)"))) {
                File(context.cacheDir, name).takeIf(File::isFile)
            } else null
        }
    )) { mutableStateOf<File?>(null) }

    fun fail(e: Exception) {
        hasError = true
        message = when (e) {
            is InvalidPasswordException -> "Введите правильный пароль документа"
            is IllegalArgumentException, is IllegalStateException -> e.message ?: "Не удалось обработать документ"
            else -> "Не удалось обработать документ. Проверьте файл и свободное место."
        }
    }

    fun clearEditing() {
        pages = emptyList(); formFields = emptyList(); formValues = emptyMap()
        preview = null; signaturePage = 1; signatureCount = 0; strokes = emptyList(); currentStroke = emptyList()
    }

    fun reset() {
        operation = null; sources = emptyList(); clearEditing()
        password = ""; newPassword = ""; message = null; hasError = false
        staged?.delete(); staged = null
    }

    fun loadPages() {
        val uri = sources.firstOrNull() ?: return
        val key = password
        busy = true; message = null; pages = emptyList()
        scope.launch {
            try {
                val count = withContext(Dispatchers.IO) { engine.pageCount(uri, key) }
                pages = (1..count).map { PdfTools.Page(it) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { fail(e) }
            finally { busy = false }
        }
    }

    fun loadForm() {
        val uri = sources.firstOrNull() ?: return
        val key = password
        busy = true; message = null; formFields = emptyList(); formValues = emptyMap()
        scope.launch {
            try {
                formFields = withContext(Dispatchers.IO) { engine.supportedFormFields(uri, key) }
                formValues = formFields.associate { it.name to it.value }
            } catch(e: CancellationException) { throw e }
            catch(e: Exception) { fail(e) }
            finally { busy = false }
        }
    }

    fun loadSignaturePage(page: Int) {
        val uri = sources.firstOrNull() ?: return
        val key = password
        busy = true; message = null; preview = null; strokes = emptyList(); currentStroke = emptyList()
        scope.launch {
            try {
                val (count, bitmap) = withContext(Dispatchers.IO) {
                    val count = engine.pageCount(uri, key)
                    require(page in 1..count)
                    count to engine.pagePreview(uri, key, page)
                }
                signatureCount = count; signaturePage = page; preview = bitmap
            } catch(e: CancellationException) { throw e }
            catch(e: Exception) { fail(e) }
            finally { busy = false }
        }
    }

    val pickSingle = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            sources = listOf(uri); clearEditing(); message = null
            when(operation) {
                PdfOperation.Pages -> loadPages()
                PdfOperation.Form -> loadForm()
                PdfOperation.Signature -> loadSignaturePage(1)
                else -> Unit
            }
        }
    }
    val pickMultiple = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) { sources = uris.distinct(); message = null }
    }

    fun saveResult(uri: Uri?) {
        val result = staged ?: return
        if (uri == null) {
            result.delete(); staged = null
            return
        }
        if (uri in sources) {
            result.delete(); staged = null; hasError = true
            message = "Выберите другой файл. Исходный документ не будет перезаписан."
            return
        }
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "w")?.use { out ->
                        result.inputStream().use { input -> input.copyTo(out) }
                    } ?: error("Не удалось открыть выбранный файл")
                }
                hasError = false; message = "Готово. Исходные документы не изменены."
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { fail(e) }
            finally { result.delete(); staged = null; busy = false }
        }
    }
    val savePdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { saveResult(it) }
    val saveZip = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { saveResult(it) }

    fun execute() {
        val selected = operation ?: return
        val input = sources.toList()
        val plan = pages.toList()
        val key = password
        val outputPassword = newPassword
        val modifiedFields = formValues.filter { (name, value) -> formFields.firstOrNull { it.name == name }?.value != value }
        val page = signaturePage
        val ink = strokes.map { it.toList() }
        if (selected == PdfOperation.Print) {
            try { printPdf(context, input.single(), key) }
            catch(e: Exception) { fail(e) }
            return
        }
        busy = true; message = null
        scope.launch {
            var temporaryFile: File? = null
            try {
                val file = withContext(Dispatchers.IO) {
                    when (selected) {
                        PdfOperation.Merge -> engine.merge(input)
                        PdfOperation.Pages -> engine.rearrange(input.single(), plan, key)
                        PdfOperation.Split -> engine.split(input.single(), key)
                        PdfOperation.Protect -> engine.protect(input.single(), key, outputPassword)
                        PdfOperation.Unlock -> engine.unlockCopy(input.single(), key)
                        PdfOperation.Form -> engine.fillForm(input.single(), key, modifiedFields)
                        PdfOperation.Signature -> engine.signInk(input.single(), key, page, ink)
                        PdfOperation.Print -> error("Печать обрабатывается системой")
                    }.also { temporaryFile = it }
                }
                staged?.delete(); staged = file
                temporaryFile = null
                if (selected == PdfOperation.Split) saveZip.launch("PDF-страницы.zip")
                else savePdf.launch("PDF-Pro.pdf")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { staged?.delete(); staged = null; fail(e) }
            finally { temporaryFile?.delete(); busy = false }
        }
    }

    val locked = busy || staged != null
    BackHandler {
        if (!locked) { if (operation == null) onBack() else reset() }
    }
    val pending by rememberUpdatedState(staged)
    DisposableEffect(Unit) {
        onDispose {
            // The document picker can recreate the activity (e.g. rotation).
            // Keep the private staged result for that recreation only.
            var current: android.content.Context = context
            while (current is android.content.ContextWrapper && current !is android.app.Activity) {
                val next = current.baseContext
                if (next === current) break
                current = next
            }
            if ((current as? android.app.Activity)?.isChangingConfigurations != true) pending?.delete()
        }
    }

    Column(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { if (operation == null) onBack() else reset() }, enabled = !locked) { Text("‹ Назад") }
            Text(operation?.label ?: "Инструменты PDF", style = MaterialTheme.typography.titleLarge)
        }
        if (operation == null) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PdfOperation.values().forEach { option ->
                    FilledTonalButton(onClick = { operation = option; message = null }, modifier = Modifier.fillMaxWidth()) {
                        Text(option.label)
                    }
                }
                Text("Все операции выполняются локально. Исходные документы остаются без изменений.", style = MaterialTheme.typography.bodySmall)
            }
        } else {
            OutlinedButton(
                onClick = {
                    if (operation == PdfOperation.Merge) pickMultiple.launch(arrayOf("application/pdf"))
                    else pickSingle.launch(arrayOf("application/pdf"))
                },
                enabled = !locked,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (operation == PdfOperation.Merge) "Выбрать PDF-файлы" else "Выбрать PDF")
            }
            if (sources.isNotEmpty()) {
                Text("Выбрано: ${sources.size}", style = MaterialTheme.typography.bodySmall)
                if (operation != PdfOperation.Merge) {
                    OutlinedTextField(
                        value = password, onValueChange = { password = it; clearEditing() },
                        label = { Text("Пароль исходного файла (если нужен)") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        enabled = !locked, singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                when (operation) {
                    PdfOperation.Merge -> {
                        Text("Документы будут объединены в выбранном порядке. Защищённые PDF требуют предварительного открытия.", style = MaterialTheme.typography.bodySmall)
                        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            itemsIndexed(sources) { index, uri ->
                                val name = remember(uri) {
                                    runCatching {
                                        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                                            if (it.moveToFirst()) it.getString(0) else null
                                        }
                                    }.getOrNull() ?: "PDF ${index + 1}"
                                }
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(name, Modifier.weight(1f), maxLines = 2)
                                    TextButton(enabled = !locked && index > 0, onClick = { sources = sources.toMutableList().apply { add(index - 1, removeAt(index)) } }) { Text("↑") }
                                    TextButton(enabled = !locked && index < sources.lastIndex, onClick = { sources = sources.toMutableList().apply { add(index + 1, removeAt(index)) } }) { Text("↓") }
                                }
                            }
                        }
                    }
                    PdfOperation.Pages -> {
                        if (pages.isEmpty()) OutlinedButton(onClick = ::loadPages, enabled = !locked) { Text("Загрузить страницы") }
                        else {
                            Text("Порядок сверху вниз · поворот · исключение", style = MaterialTheme.typography.bodySmall)
                            Text("Сохраняется копия без пароля. Удаление страниц не предназначено для скрытия конфиденциальных данных.", style = MaterialTheme.typography.bodySmall)
                            TextButton(enabled = !locked, onClick = ::loadPages) { Text("Сбросить изменения") }
                            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                itemsIndexed(pages, key = { _, page -> page.number }) { index, page ->
                                    Card(Modifier.fillMaxWidth()) {
                                        Row(Modifier.padding(vertical = 4.dp, horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Column(Modifier.weight(1f)) {
                                                Text("Стр. ${page.number}")
                                                if (page.rotation != 0) Text("${page.rotation}°", style = MaterialTheme.typography.bodySmall)
                                            }
                                            TextButton(enabled = !locked && index > 0, contentPadding = PaddingValues(2.dp), onClick = {
                                                pages = pages.toMutableList().apply { add(index - 1, removeAt(index)) }
                                            }) { Text("↑") }
                                            TextButton(enabled = !locked && index < pages.lastIndex, contentPadding = PaddingValues(2.dp), onClick = {
                                                pages = pages.toMutableList().apply { add(index + 1, removeAt(index)) }
                                            }) { Text("↓") }
                                            TextButton(enabled = !locked, contentPadding = PaddingValues(2.dp), onClick = {
                                                pages = pages.toMutableList().apply { this[index] = page.copy(rotation = (page.rotation + 90) % 360) }
                                            }) { Text("↻") }
                                            TextButton(enabled = !locked && pages.size > 1, contentPadding = PaddingValues(2.dp), onClick = {
                                                pages = pages.filterNot { it.number == page.number }
                                            }) { Text("×") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    PdfOperation.Protect -> {
                        OutlinedTextField(
                            value = newPassword, onValueChange = { newPassword = it }, label = { Text("Новый пароль") },
                            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            enabled = !locked, singleLine = true, modifier = Modifier.fillMaxWidth()
                        )
                        Text("Сохранится новая копия с шифрованием AES-256. Не забудьте пароль.", style = MaterialTheme.typography.bodySmall)
                    }
                    PdfOperation.Split -> Text("Каждая страница будет сохранена отдельным PDF без пароля в ZIP-архиве. Скрытие конфиденциальных данных не гарантируется.", style = MaterialTheme.typography.bodySmall)
                    PdfOperation.Unlock -> Text("Сохранится новая копия без пароля, если указан пароль владельца.", style = MaterialTheme.typography.bodySmall)
                    PdfOperation.Form -> {
                        Text("Поддерживаются текстовые поля и флажки AcroForm. XFA и другие виды полей недоступны. Сохранится копия без пароля.", style = MaterialTheme.typography.bodySmall)
                        if (formFields.isEmpty()) OutlinedButton(onClick = ::loadForm, enabled = !locked) { Text("Загрузить поля") }
                        else LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            itemsIndexed(formFields, key = { _, value -> value.name }) { _, field ->
                                if(field.checkbox) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Checkbox(formValues[field.name] == "true", { formValues = formValues + (field.name to it.toString()) }, enabled = !locked)
                                        Text(field.label, Modifier.weight(1f))
                                    }
                                } else OutlinedTextField(
                                    value = formValues[field.name].orEmpty(), onValueChange = { formValues = formValues + (field.name to it) },
                                    label = { Text(field.label) }, enabled = !locked, modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                    PdfOperation.Signature -> {
                        Text("Нарисуйте подпись в нужном месте страницы. Это видимые чернила, не цифровая подпись.", style = MaterialTheme.typography.bodySmall)
                        val bitmap = preview
                        if(bitmap == null) OutlinedButton(onClick = { loadSignaturePage(signaturePage) }, enabled = !locked) { Text("Загрузить страницу") }
                        else {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                TextButton(enabled = !locked && signaturePage > 1 && strokes.isEmpty(), onClick = { loadSignaturePage(signaturePage-1) }) { Text("‹") }
                                Text("$signaturePage / $signatureCount", Modifier.weight(1f))
                                TextButton(enabled = !locked && signaturePage < signatureCount && strokes.isEmpty(), onClick = { loadSignaturePage(signaturePage+1) }) { Text("›") }
                                TextButton(enabled = !locked && strokes.isNotEmpty(), onClick = { strokes = strokes.dropLast(1) }) { Text("Отменить штрих") }
                            }
                            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                                val ratio = bitmap.width.toFloat() / bitmap.height
                                val width = minOf(maxWidth, maxHeight * ratio)
                                Box(Modifier.width(width).height(width / ratio)) {
                                    Image(bitmap.asImageBitmap(), contentDescription = "Предпросмотр PDF", modifier = Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                                    Canvas(Modifier.fillMaxSize().pointerInput(bitmap, locked) {
                                        if (locked) return@pointerInput
                                        fun point(offset: Offset) = PdfTools.InkPoint((offset.x / size.width).coerceIn(0f,1f), (offset.y / size.height).coerceIn(0f,1f))
                                        detectDragGestures(
                                            onDragStart = { offset -> currentStroke = listOf(point(offset)) },
                                            onDragEnd = { if(currentStroke.size > 1) strokes = strokes + listOf(currentStroke); currentStroke = emptyList() },
                                            onDragCancel = { currentStroke = emptyList() }
                                        ) { change, _ ->
                                            change.consume()
                                            currentStroke = currentStroke + point(change.position)
                                        }
                                    }) {
                                        (strokes + listOf(currentStroke)).forEach { stroke ->
                                            stroke.zipWithNext().forEach { (first, next) ->
                                                drawLine(Color(0xFF003880), Offset(first.x*size.width, first.y*size.height), Offset(next.x*size.width, next.y*size.height), strokeWidth=2.dp.toPx(), cap=StrokeCap.Round)
                                            }
                                        }
                                    }
                                }
                            }
                            Text("Перед сменой страницы отмените штрихи. Сохранится копия без пароля.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    PdfOperation.Print -> Text("Откроется системное окно печати, где можно выбрать принтер или сохранить страницы как PDF.", style = MaterialTheme.typography.bodySmall)
                    null -> Unit
                }
                if (operation != PdfOperation.Merge && operation != PdfOperation.Pages && operation != PdfOperation.Unlock && operation != PdfOperation.Protect) {
                    Text("Подписанные PDF не изменяются.", style = MaterialTheme.typography.bodySmall)
                }
                Button(
                    onClick = ::execute,
                    enabled = !locked && when(operation) {
                        PdfOperation.Merge -> sources.size >= 2
                        PdfOperation.Pages -> pages.isNotEmpty()
                        PdfOperation.Protect -> newPassword.isNotBlank()
                        PdfOperation.Unlock -> password.isNotEmpty()
                        PdfOperation.Split -> true
                        PdfOperation.Form -> formFields.isNotEmpty() && formFields.any { formValues[it.name] != it.value }
                        PdfOperation.Signature -> preview != null && strokes.any { it.size >= 2 }
                        PdfOperation.Print -> true
                        null -> false
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if(operation == PdfOperation.Print) "Открыть печать" else "Сохранить результат") }
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        message?.let { Text(it, color = if (hasError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) }
    }
}
