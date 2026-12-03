package pro.veor.phantompdf

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

fun shareNoteText(context: Context, text: String) {
    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }, "Поделиться текстом"))
}

suspend fun shareNoteFile(context: Context, text: String, format: String) {
    val file = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "note-shares").apply { mkdirs() }
        val expiry = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        dir.listFiles()?.filter { it.lastModified() < expiry }?.forEach { it.delete() }
        val target = File(dir, "${UUID.randomUUID()}.$format")
        try {
            when (format) {
                "txt" -> target.writeText(text, Charsets.UTF_8)
                "json" -> { require(NoteJson.format(text) != null); target.writeText(text, Charsets.UTF_8) }
                "pdf" -> writeNotePdf(target, text)
                else -> error("Неизвестный формат")
            }
            target
        } catch (e: Exception) { target.delete(); throw e }
    }
    val mime = when (format) { "pdf" -> "application/pdf"; "json" -> "application/json"; else -> "text/plain" }
    val uri = FileProvider.getUriForFile(context, context.packageName + ".updates", file, "Заметка.$format")
    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri("Заметка", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }, "Отправить как ${format.uppercase()}"))
}

internal fun writeNotePdf(file: File, text: String) {
    val pageWidth = 595; val pageHeight = 842; val margin = 45
    val paint = TextPaint(PaintFlags).apply { color = Color.BLACK; textSize = 12f }
    val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, pageWidth - margin * 2)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).build()
    val pdf = PdfDocument()
    try {
        var first = 0
        var pageNumber = 1
        while (first < layout.lineCount) {
            var end = first + 1
            val startY = layout.getLineTop(first)
            while (end < layout.lineCount && layout.getLineBottom(end) - startY <= pageHeight - margin * 2) end++
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber++).create())
            val canvas = page.canvas
            canvas.save()
            canvas.clipRect(margin, margin, pageWidth - margin, margin + layout.getLineBottom(end - 1) - startY)
            canvas.translate(margin.toFloat(), (margin - startY).toFloat())
            layout.draw(canvas)
            canvas.restore()
            pdf.finishPage(page)
            first = end
        }
        file.outputStream().use(pdf::writeTo)
    } finally { pdf.close() }
}
private const val PaintFlags = android.graphics.Paint.ANTI_ALIAS_FLAG
