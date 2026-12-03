package pro.veor.phantompdf

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Build
import android.text.Html
import android.util.Xml
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.zip.ZipFile
import kotlin.math.max

/**
 * Formats for which a real, offline viewer is implemented. Electronic books
 * intentionally use a text reading mode, not a full typesetting engine.
 */
enum class OtherDocumentKind(val extensions: Set<String>, val types: Set<String>) {
    TXT(setOf("txt"), setOf("text/plain")),
    RTF(setOf("rtf"), setOf("application/rtf", "text/rtf", "application/x-rtf")),
    CSV(setOf("csv", "tsv"), setOf("text/csv", "application/csv", "text/tab-separated-values")),
    IMAGE(setOf("jpg", "jpeg", "png", "webp", "heic", "heif"), setOf("image/jpeg", "image/png", "image/webp", "image/heic", "image/heif", "image/heic-sequence", "image/heif-sequence")),
    EPUB(setOf("epub"), setOf("application/epub+zip")),
    FB2(setOf("fb2"), setOf("application/x-fictionbook+xml", "application/fictionbook+xml", "application/x-fictionbook"));

    companion object {
        val mimeTypes: Array<String> get() = entries.flatMap { it.types }.distinct().toTypedArray()
        fun detect(name: String, mime: String? = null): OtherDocumentKind? {
            val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            if (extension == "pdf") return null
            val known = entries.firstOrNull { extension in it.extensions }
            if (known != null) return known
            // Do not misidentify a named unsupported Office file as plain text.
            if (extension in setOf("doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "zip")) return null
            val normalized = mime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
            return entries.firstOrNull { normalized in it.types }
        }
    }
}

internal const val VIEWER_TEXT_LIMIT = 8 * 1024 * 1024

internal fun readBounded(input: InputStream, limit: Int = VIEWER_TEXT_LIMIT): ByteArray =
    input.use {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16384)
        while (true) {
            val count = it.read(buffer)
            if (count == -1) break
            require(out.size() + count <= limit) { "Текстовый документ слишком большой для безопасного просмотра" }
            out.write(buffer, 0, count)
        }
        out.toByteArray()
    }

internal fun decodeDocumentText(bytes: ByteArray): String {
    if (bytes.size >= 3 && bytes[0] == 0xef.toByte() && bytes[1] == 0xbb.toByte() && bytes[2] == 0xbf.toByte())
        return bytes.copyOfRange(3, bytes.size).toString(Charsets.UTF_8)
    if (bytes.size >= 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte())
        return bytes.copyOfRange(2, bytes.size).toString(Charsets.UTF_16LE)
    if (bytes.size >= 2 && bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte())
        return bytes.copyOfRange(2, bytes.size).toString(Charsets.UTF_16BE)
    return try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: java.nio.charset.CharacterCodingException) {
        bytes.toString(CharsetForLegacyRussian)
    }
}

private val CharsetForLegacyRussian = java.nio.charset.Charset.forName("windows-1251")

/** RFC 4180 style escaped quotes and embedded line breaks, with strict resource limits. */
internal fun parseDocumentCsv(text: String, delimiterHint: Char? = null): List<List<String>> {
    if (text.isEmpty()) return emptyList()
    val delimiter = delimiterHint ?: guessCsvDelimiter(text)
    val rows = mutableListOf<List<String>>()
    val row = mutableListOf<String>()
    val field = StringBuilder()
    var quoted = false
    var position = 0
    fun finishField() {
        require(row.size < 128) { "Таблица содержит более 128 столбцов" }
        row += field.toString()
        field.setLength(0)
    }
    fun finishRow() {
        finishField()
        require(rows.size < 20000) { "Таблица содержит более 20 000 строк" }
        rows += row.toList()
        row.clear()
    }
    while (position < text.length) {
        val ch = text[position++]
        when {
            quoted && ch == '"' && position < text.length && text[position] == '"' -> { field.append('"'); position++ }
            quoted && ch == '"' -> quoted = false
            quoted -> field.append(ch)
            ch == '"' && field.isEmpty() -> quoted = true
            ch == delimiter -> finishField()
            ch == '\n' -> finishRow()
            ch == '\r' -> { if (position < text.length && text[position] == '\n') position++; finishRow() }
            else -> field.append(ch)
        }
        require(field.length <= 65536) { "Слишком длинная ячейка таблицы" }
    }
    require(!quoted) { "Незакрытая кавычка в CSV" }
    if (field.isNotEmpty() || row.isNotEmpty() || text.last() !in listOf('\n', '\r')) finishRow()
    return rows
}

private fun guessCsvDelimiter(text: String): Char {
    val counts = linkedMapOf(',' to 0, ';' to 0, '\t' to 0)
    var quoted = false
    for (ch in text.take(65536)) {
        if (ch == '"') quoted = !quoted
        if (!quoted && ch in listOf('\r', '\n')) break
        if (!quoted && counts.containsKey(ch)) counts[ch] = counts.getValue(ch) + 1
    }
    return counts.maxByOrNull { it.value }?.key ?: ','
}

private sealed interface OtherContent {
    data class Reading(val paragraphs: List<String>, val simplifiedBook: Boolean = false) : OtherContent
    data class Table(val rows: List<List<String>>) : OtherContent
    data class Picture(val bitmap: Bitmap) : OtherContent
}

private fun splitForReading(text: String): List<String> {
    val result = ArrayList<String>()
    fun add(value: String) {
        require(result.size < 100000) { "Слишком много строк для безопасного просмотра" }
        result.add(value)
    }
    var start = 0
    var index = 0
    while (index < text.length) {
        val ch = text[index]
        if (ch == '\r' || ch == '\n') {
            add(text.substring(start, index))
            if (ch == '\r' && index + 1 < text.length && text[index + 1] == '\n') index++
            start = ++index
        } else {
            index++
            if (index - start >= 1800 && !Character.isHighSurrogate(text[index - 1])) {
                add(text.substring(start, index))
                start = index
            }
        }
    }
    if (start < text.length || result.isEmpty()) add(text.substring(start))
    return result
}

private fun decodeLocalImage(file: File): Bitmap {
    // ImageDecoder normalizes EXIF orientation and supports HEIF on capable devices.
    if (Build.VERSION.SDK_INT >= 28) {
        val decoded = runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                val width = info.size.width
                val height = info.size.height
                var sample = 1
                while (max(width / sample, height / sample) > 4096 ||
                    (width.toLong() / sample) * (height.toLong() / sample) > 12_000_000) sample *= 2
                decoder.setTargetSampleSize(sample)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }.getOrNull()
        if (decoded != null) return decoded
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Этот формат изображения не поддерживается устройством" }
    var sample = 1
    while (max(bounds.outWidth / sample, bounds.outHeight / sample) > 4096 ||
        (bounds.outWidth.toLong() / sample) * (bounds.outHeight.toLong() / sample) > 12_000_000) sample *= 2
    val bitmap = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }) ?: error("Не удалось декодировать изображение")
    val orientation = runCatching {
        ExifInterface(file.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    val matrix = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
        }
    }
    if (matrix.isIdentity) return bitmap
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        .also { if (it !== bitmap) bitmap.recycle() }
}

private fun parser(input: InputStream): XmlPullParser = Xml.newPullParser().apply {
    setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
    setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
    setInput(input, null)
}

private fun fb2Reading(file: File): List<String> {
    val bytes = readBounded(file.inputStream())
    val text = StringBuilder()
    val p = parser(bytes.inputStream())
    var bodyDepth = -1
    while (p.eventType != XmlPullParser.END_DOCUMENT) {
        when (p.eventType) {
            XmlPullParser.START_TAG -> if (p.name == "body" && bodyDepth == -1) bodyDepth = p.depth
            XmlPullParser.TEXT -> if (bodyDepth != -1) text.append(p.text)
            XmlPullParser.END_TAG -> {
                if (bodyDepth != -1 && p.name in setOf("p", "v", "title", "subtitle", "empty-line")) text.append('\n')
                if (p.name == "body" && p.depth == bodyDepth) bodyDepth = -1
            }
        }
        p.next()
    }
    require(text.isNotBlank()) { "В книге не найден текст" }
    return splitForReading(text.toString())
}

private fun zipRelative(base: String, relative: String): String {
    val raw = java.net.URLDecoder.decode(relative.substringBefore('#').substringBefore('?').replace("+", "%2B"), "UTF-8")
    require(!raw.startsWith('/') && !raw.contains(':') && !raw.contains('\\')) { "Недопустимый путь в EPUB" }
    val parts = mutableListOf<String>()
    (base + raw).split('/').forEach { part ->
        when (part) {
            "", "." -> Unit
            ".." -> { require(parts.isNotEmpty()) { "Недопустимый путь в EPUB" }; parts.removeAt(parts.lastIndex) }
            else -> parts.add(part)
        }
    }
    return parts.joinToString("/")
}

private fun epubReading(file: File): List<String> {
    require(file.length() <= 256L * 1024 * 1024) { "Файл EPUB слишком большой" }
    return ZipFile(file).use { zip ->
    fun entry(path: String, limit: Int = VIEWER_TEXT_LIMIT): ByteArray {
        val item = zip.getEntry(path) ?: error("В книге отсутствует необходимый файл")
        return readBounded(zip.getInputStream(item), limit)
    }
    val container = parser(entry("META-INF/container.xml", 512 * 1024).inputStream())
    var rootPath: String? = null
    while (container.eventType != XmlPullParser.END_DOCUMENT) {
        if (container.eventType == XmlPullParser.START_TAG && container.name == "rootfile") {
            rootPath = container.getAttributeValue(null, "full-path")
            break
        }
        container.next()
    }
    val packagePath = zipRelative("", rootPath ?: error("Не найдена структура EPUB"))
    val base = packagePath.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
    val p = parser(entry(packagePath, 2 * 1024 * 1024).inputStream())
    val manifest = mutableMapOf<String, String>()
    val spine = mutableListOf<String>()
    while (p.eventType != XmlPullParser.END_DOCUMENT) {
        if (p.eventType == XmlPullParser.START_TAG) when (p.name) {
            "item" -> {
                val id = p.getAttributeValue(null, "id")
                val href = p.getAttributeValue(null, "href")
                val media = p.getAttributeValue(null, "media-type")
                if (id != null && href != null && media in listOf("application/xhtml+xml", "text/html")) manifest[id] = href
            }
            "itemref" -> if (p.getAttributeValue(null, "linear") != "no") p.getAttributeValue(null, "idref")?.let(spine::add)
        }
        p.next()
    }
    require(spine.size <= 500) { "Слишком много разделов EPUB" }
    val chapters = mutableListOf<String>()
    var remaining = VIEWER_TEXT_LIMIT
    for (id in spine) {
        val href = manifest[id] ?: continue
        val bytes = entry(zipRelative(base, href), remaining)
        remaining -= bytes.size
        val html = decodeDocumentText(bytes)
        // Html is parsed to plain text only. No WebView, network, JS or image fetching.
        val stripped = html.replace(Regex("(?is)<(script|style|head)\\b[^>]*>.*?</\\1\\s*>"), "")
        @Suppress("DEPRECATION")
        val text = Html.fromHtml(stripped).toString().trim()
        if (text.isNotEmpty()) chapters += text
    }
    require(chapters.isNotEmpty()) { "В книге не найден доступный текст" }
    splitForReading(chapters.joinToString("\n\n"))
    }
}

private suspend fun openOtherContent(file: File, kind: OtherDocumentKind): OtherContent = withContext(Dispatchers.IO) {
    require(file.isFile) { "Файл больше недоступен" }
    when (kind) {
        OtherDocumentKind.TXT -> OtherContent.Reading(splitForReading(decodeDocumentText(readBounded(file.inputStream()))))
        OtherDocumentKind.RTF -> OtherContent.Reading(splitForReading(parseRtfText(readBounded(file.inputStream()))), true)
        OtherDocumentKind.CSV -> OtherContent.Table(parseDocumentCsv(decodeDocumentText(readBounded(file.inputStream())), if (file.extension.equals("tsv", true)) '\t' else null))
        OtherDocumentKind.IMAGE -> OtherContent.Picture(decodeLocalImage(file))
        OtherDocumentKind.EPUB -> OtherContent.Reading(epubReading(file), true)
        OtherDocumentKind.FB2 -> OtherContent.Reading(fb2Reading(file), true)
    }
}

@Composable
fun OtherDocumentScreen(file: File, name: String, kind: OtherDocumentKind, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    var content by remember(file, kind) { mutableStateOf<OtherContent?>(null) }
    var error by remember(file, kind) { mutableStateOf<String?>(null) }
    var fontSize by rememberSaveable { mutableStateOf(16) }
    LaunchedEffect(file, kind) {
        try { content = openOtherContent(file, kind) }
        catch (e: CancellationException) { throw e }
        catch (e: IllegalArgumentException) { error = e.message ?: "Не удалось открыть документ" }
        catch (_: Exception) { error = "Не удалось открыть документ. Проверьте формат, целостность файла и отсутствие защиты." }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Назад") }
            Column(Modifier.weight(1f)) {
                Text(name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (kind in listOf(OtherDocumentKind.EPUB, OtherDocumentKind.FB2)) "Текстовый режим книги" else if (kind == OtherDocumentKind.RTF) "RTF · текстовый режим" else kind.name, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (content is OtherContent.Reading) {
                TextButton(onClick = { fontSize = (fontSize - 2).coerceAtLeast(12) }) { Text("А−") }
                TextButton(onClick = { fontSize = (fontSize + 2).coerceAtMost(32) }) { Text("А+") }
            }
        }
        HorizontalDivider()
        val loaded = content
        when {
            error != null -> Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
            }
            loaded == null -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            loaded is OtherContent.Reading -> Column(Modifier.weight(1f)) {
                if (loaded.simplifiedBook) Text("Текстовый режим: исходная вёрстка и иллюстрации не отображаются.", Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
                    items(loaded.paragraphs) { paragraph ->
                        SelectionContainer { Text(paragraph.ifEmpty { " " }, fontSize = fontSize.sp, lineHeight = (fontSize * 1.45f).sp) }
                    }
                }
            }
            loaded is OtherContent.Table -> CsvTable(loaded.rows, Modifier.weight(1f))
            loaded is OtherContent.Picture -> PictureViewer(loaded.bitmap, Modifier.weight(1f))
        }
    }
}

@Composable
private fun CsvTable(rows: List<List<String>>, modifier: Modifier = Modifier) {
    val columns = rows.maxOfOrNull { it.size } ?: 0
    if (columns == 0) {
        Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Text("Пустая таблица") }
        return
    }
    val horizontal = rememberScrollState()
    Column(modifier.fillMaxWidth()) {
        Text("${rows.size} строк · $columns столбцов", Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(Modifier.fillMaxSize().horizontalScroll(horizontal)) {
            items(rows.size) { index ->
                Row {
                    Text((index + 1).toString(), Modifier.width(62.dp).background(MaterialTheme.colorScheme.surfaceVariant).padding(8.dp), style = MaterialTheme.typography.bodySmall)
                    repeat(columns) { column ->
                        Column(Modifier.width(144.dp).padding(horizontal = 6.dp, vertical = 8.dp)) {
                            SelectionContainer {
                                Text(rows[index].getOrElse(column) { "" }, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun PictureViewer(bitmap: Bitmap, modifier: Modifier = Modifier) {
    var scale by rememberSaveable { mutableStateOf(1f) }
    var position by remember { mutableStateOf(Offset.Zero) }
    val gestures = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 5f)
        position = if (scale <= 1f) Offset.Zero else position + pan
    }
    Column(modifier.fillMaxWidth()) {
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().transformable(gestures), contentAlignment = Alignment.Center) {
            Image(bitmap.asImageBitmap(), "Изображение", Modifier.fillMaxSize().graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = position.x.coerceIn(-(scale - 1f) * size.width / 2f, (scale - 1f) * size.width / 2f)
                translationY = position.y.coerceIn(-(scale - 1f) * size.height / 2f, (scale - 1f) * size.height / 2f)
            }, contentScale = ContentScale.Fit)
        }
        Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { scale = (scale / 1.25f).coerceAtLeast(1f); position = Offset.Zero }) { Text("−") }
            TextButton(onClick = { scale = 1f; position = Offset.Zero }) { Text("${(scale * 100).toInt()}%") }
            TextButton(onClick = { scale = (scale * 1.25f).coerceAtMost(5f) }) { Text("+") }
        }
    }
}
