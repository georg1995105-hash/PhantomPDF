package pro.veor.phantompdf

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import java.io.File
import kotlinx.coroutines.*

/** Opens the Android print dialog; selected page ranges are emitted as an independent PDF. */
fun printPdf(context: Context, source: Uri, password: String) {
    val manager = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager
        ?: error("Служба печати недоступна")
    val tools = PdfTools(context.applicationContext)
    manager.print("PDF Pro", object : PrintDocumentAdapter() {
        private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
        private var count = 0

        override fun onLayout(
            oldAttributes: PrintAttributes?, newAttributes: PrintAttributes?,
            cancellationSignal: CancellationSignal, callback: LayoutResultCallback, extras: Bundle?
        ) {
            scope.launch {
                try {
                    count = withContext(Dispatchers.IO) { tools.printPageCount(source, password) }
                    if (cancellationSignal.isCanceled) callback.onLayoutCancelled()
                    else callback.onLayoutFinished(
                        PrintDocumentInfo.Builder("PDF Pro.pdf")
                            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                            .setPageCount(count).build(), oldAttributes != newAttributes
                    )
                } catch (_: CancellationException) { callback.onLayoutCancelled() }
                catch (_: Exception) { callback.onLayoutFailed("Не удалось открыть PDF для печати") }
            }
        }

        override fun onWrite(
            pages: Array<PageRange>, destination: ParcelFileDescriptor,
            cancellationSignal: CancellationSignal, callback: WriteResultCallback
        ) {
            scope.launch {
                try {
                    val selected = (0 until count).filter { index -> pages.any { index in it.start..it.end } }
                    require(selected.isNotEmpty())
                    withContext(Dispatchers.IO) {
                        var output: File? = null
                        try {
                            val file = tools.printCopy(source, password, selected)
                            output = file
                            ParcelFileDescriptor.AutoCloseOutputStream(destination).use { stream ->
                                file.inputStream().use { input ->
                                    val buffer = ByteArray(64 * 1024)
                                    while (true) {
                                        if (cancellationSignal.isCanceled) throw CancellationException()
                                        coroutineContext.ensureActive()
                                        val read = input.read(buffer)
                                        if (read < 0) break
                                        stream.write(buffer, 0, read)
                                    }
                                }
                            }
                        } finally {
                            output?.delete()
                            runCatching { destination.close() }
                        }
                    }
                    if (cancellationSignal.isCanceled) callback.onWriteCancelled()
                    else callback.onWriteFinished(pages)
                } catch (_: CancellationException) { runCatching { destination.close() }; callback.onWriteCancelled() }
                catch (_: Exception) { runCatching { destination.close() }; callback.onWriteFailed("Не удалось подготовить PDF для печати") }
            }
        }

        override fun onFinish() {
            scope.cancel()
        }
    }, PrintAttributes.Builder().build())
}
