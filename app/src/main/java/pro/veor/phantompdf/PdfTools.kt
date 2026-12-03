package pro.veor.phantompdf

import android.content.Context
import android.net.Uri
import android.graphics.Bitmap
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Local PDF operations. All methods are blocking; invoke on Dispatchers.IO.
 *  Sources are read-only and results are staged in the private cache.
 *  Callers own the returned temporary files and must delete them after use.
 */
class PdfTools(private val context: Context) {
    data class Page(val number: Int, val rotation: Int = 0) {
        init {
            require(number >= 1 && rotation % 90 == 0)
        }
    }
    data class FormField(val name: String, val label: String, val value: String, val checkbox: Boolean)
    data class InkPoint(val x: Float, val y: Float)

    fun supportedFormFields(source: Uri, password: String = ""): List<FormField> = read(source, password) { document ->
        requireAssemble(document)
        val form = document.documentCatalog.acroForm ?: throw IllegalArgumentException("В PDF нет заполняемой формы")
        require(!form.hasXFA()) { "Формы XFA не поддерживаются" }
        form.fieldTree.mapNotNull { field ->
            if (field.isReadOnly) null else when (field) {
                is PDTextField -> FormField(field.fullyQualifiedName, field.alternateFieldName ?: field.fullyQualifiedName, field.valueAsString, false)
                is PDCheckBox -> FormField(field.fullyQualifiedName, field.alternateFieldName ?: field.fullyQualifiedName, field.isChecked.toString(), true)
                else -> null
            }
        }.also { require(it.isNotEmpty()) { "Не найдены доступные текстовые поля и флажки AcroForm" } }
    }

    /** Edit basic AcroForm text and checkbox fields; keep all other fields unchanged. */
    fun fillForm(source: Uri, password: String, values: Map<String, String>): File = staged { output ->
        read(source, password) { document ->
            requireAssemble(document)
            val form = document.documentCatalog.acroForm ?: error("В PDF нет заполняемой формы")
            require(!form.hasXFA()) { "Формы XFA не поддерживаются" }
            require(values.isNotEmpty())
            val originalNeedAppearances = form.needAppearances
            form.needAppearances = false
            var fallbackFont: PDType0Font? = null
            values.forEach { (name, value) ->
                val field = form.getField(name) ?: error("Поле формы не найдено")
                require(!field.isReadOnly) { "Поле формы нельзя изменить" }
                when (field) {
                    is PDTextField -> {
                        if (value != field.valueAsString) {
                            // PDF default Helvetica may not encode Cyrillic. Embed a local fallback
                            // font only when needed and retain the existing field's text size.
                            if (value.any { it.code > 127 }) {
                                val font = fallbackFont ?: run {
                                    val local = listOf("/system/fonts/Roboto-Regular.ttf", "/system/fonts/NotoSans-Regular.ttf")
                                        .map(::File).firstOrNull { it.isFile }
                                        ?: error("Не найден системный шрифт для выбранного текста")
                                    local.inputStream().use { PDType0Font.load(document, it, false) }.also { fallbackFont = it }
                                }
                                val resources = form.defaultResources ?: PDResources().also { form.defaultResources = it }
                                val alias = COSName.getPDFName("PDFProFormFont")
                                resources.put(alias, font)
                                val da = field.defaultAppearance.orEmpty()
                                val size = Regex("/[^ ]+ +([0-9.]+) +Tf").find(da)?.groupValues?.get(1) ?: "0"
                                field.defaultAppearance = "/PDFProFormFont $size Tf 0 g"
                            }
                            field.setValue(value)
                        }
                    }
                    is PDCheckBox -> when (value) {
                        "true" -> field.check()
                        "false" -> field.unCheck()
                        else -> error("Некорректное значение флажка")
                    }
                    else -> error("Этот тип поля не поддерживается")
                }
            }
            form.needAppearances = originalNeedAppearances
            document.isAllSecurityToBeRemoved = true
            document.save(output)
        }
    }

    fun pagePreview(source: Uri, password: String, page: Int): Bitmap {
        // Use the native PDFium platform renderer, not PDFBox's optional JPX codec.
        val temp = staged { output ->
            read(source, password) { document ->
                requireAssemble(document)
                require(page in 1..document.numberOfPages)
                document.isAllSecurityToBeRemoved = true
                document.save(output)
            }
        }
        return try { PdfPreviewSession(temp).use { it.render(page - 1, 1200) } }
        finally { temp.delete() }
    }

    /** Draw visible vector ink on the page. This is not a digital signature. */
    fun signInk(source: Uri, password: String, page: Int, strokes: List<List<InkPoint>>): File = staged { output ->
        require(strokes.any { it.size >= 2 }) { "Нарисуйте подпись" }
        require(strokes.flatten().all { it.x.isFinite() && it.y.isFinite() && it.x in 0f..1f && it.y in 0f..1f })
        read(source, password) { document ->
            requireAssemble(document)
            require(page in 1..document.numberOfPages)
            val target = document.getPage(page - 1)
            val box = target.cropBox
            val rotation = (target.rotation % 360 + 360) % 360
            fun coordinates(point: InkPoint): Pair<Float, Float> {
                val (x, y) = when (rotation) {
                    90 -> point.y to point.x
                    180 -> (1f - point.x) to point.y
                    270 -> (1f - point.y) to (1f - point.x)
                    else -> point.x to (1f - point.y)
                }
                return box.lowerLeftX + x * box.width to box.lowerLeftY + y * box.height
            }
            PDPageContentStream(document, target, PDPageContentStream.AppendMode.APPEND, true, true).use { stream ->
                stream.setStrokingColor(0f, 0.22f, 0.50f)
                stream.setLineWidth(1.5f)
                stream.setLineCapStyle(1)
                stream.setLineJoinStyle(1)
                strokes.filter { it.size >= 2 }.forEach { stroke ->
                    val first = coordinates(stroke.first())
                    stream.moveTo(first.first, first.second)
                    stroke.drop(1).forEach { point ->
                        val (x, y) = coordinates(point)
                        stream.lineTo(x, y)
                    }
                    stream.stroke()
                }
            }
            document.isAllSecurityToBeRemoved = true
            document.save(output)
        }
    }

    fun printPageCount(source: Uri, password: String): Int = read(source, password) { document ->
        require(document.currentAccessPermission.canPrint()) { "Печать запрещена владельцем документа" }
        document.numberOfPages
    }

    fun printCopy(source: Uri, password: String, selectedPages: List<Int>): File = staged { output ->
        read(source, password) { document ->
            require(document.currentAccessPermission.canPrint()) { "Печать запрещена владельцем документа" }
            require(selectedPages.isNotEmpty() && selectedPages.all { it in 0 until document.numberOfPages })
            if (selectedPages == (0 until document.numberOfPages).toList()) {
                document.isAllSecurityToBeRemoved = true
                document.save(output)
            } else {
                PDDocument(memory()).use { result ->
                    selectedPages.forEach { index ->
                        val original = document.getPage(index)
                        val page = result.importPage(original)
                        page.resources = original.resources
                    }
                    result.save(output)
                }
            }
        }
    }

    init {
        PDFBoxResourceLoader.init(context.applicationContext)
    }

    private fun memory() = MemoryUsageSetting.setupTempFileOnly().setTempDir(context.cacheDir)

    private fun <T> read(uri: Uri, password: String = "", action: (PDDocument) -> T): T {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("Документ недоступен")
        return input.use { stream ->
            PDDocument.load(stream, password, memory()).use(action)
        }
    }

    private fun requireAssemble(document: PDDocument) {
        require(document.currentAccessPermission.isOwnerPermission) {
            "Пароль владельца необходим для изменения этого документа"
        }
        require(document.signatureDictionaries.isEmpty()) {
            "Документ подписан цифровой подписью. Изменение нарушит её действительность."
        }
    }

    private fun staged(suffix: String = ".pdf", write: (File) -> Unit): File {
        val file = File.createTempFile("pdf-tools-", suffix, context.cacheDir)
        try {
            write(file)
            check(file.length() > 0) { "Пустой результат" }
            return file
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
    }

    fun pageCount(uri: Uri, password: String = ""): Int = read(uri, password) { it.numberOfPages }

    fun merge(sources: List<Uri>): File {
        require(sources.size >= 2) { "Выберите минимум два документа" }
        return staged { file ->
            PDDocument(memory()).use { output ->
                val merge = PDFMergerUtility()
                sources.forEach { uri ->
                    read(uri) { input ->
                        requireAssemble(input)
                        merge.appendDocument(output, input)
                    }
                }
                check(output.numberOfPages > 0) { "Нет страниц" }
                output.save(file)
            }
        }
    }

    /** Keep, reorder or rotate chosen pages without rendering them to images. */
    fun rearrange(source: Uri, pages: List<Page>, password: String = ""): File =
        staged { output ->
            read(source, password) { input ->
                requireAssemble(input)
                require(pages.isNotEmpty() && pages.all { it.number <= input.numberOfPages }) {
                    "Выберите страницы документа"
                }
                require(pages.map { it.number }.toSet().size == pages.size) {
                    "Одна страница не должна повторяться"
                }
                // Reuse the original PDF page tree to retain text and resources.
                val originals = (0 until input.numberOfPages).map(input::getPage)
                // Materialize values inherited from nested parents before rebuilding the tree.
                originals.forEach { page ->
                    val rotation = page.rotation
                    page.resources = page.resources
                    page.mediaBox = page.mediaBox
                    page.cropBox = page.cropBox
                    page.rotation = rotation
                }
                originals.forEach { input.pages.remove(it) }
                pages.forEach { selection ->
                    val page = originals[selection.number - 1]
                    page.rotation = ((page.rotation + selection.rotation) % 360 + 360) % 360
                    input.addPage(page)
                }
                input.isAllSecurityToBeRemoved = true
                input.save(output)
            }
        }

    /** Export one independent PDF per page in a single archive. */
    fun split(source: Uri, password: String = ""): File =
        staged(".zip") { output ->
            read(source, password) { input ->
                requireAssemble(input)
                require(input.numberOfPages > 0) { "Нет страниц" }
                ZipOutputStream(output.outputStream().buffered()).use { zip ->
                    for (index in 0 until input.numberOfPages) {
                        PDDocument(memory()).use { single ->
                            // importPage retains the native page content.
                            val original = input.getPage(index)
                            val page = single.importPage(original)
                            // Inherited resources must be made explicit when moving between trees.
                            page.resources = original.resources
                            val singleFile = File.createTempFile("pdf-page-", ".pdf", context.cacheDir)
                            try {
                                single.save(singleFile)
                                zip.putNextEntry(ZipEntry("page-%04d.pdf".format(index + 1)))
                                singleFile.inputStream().use { it.copyTo(zip) }
                                zip.closeEntry()
                            } finally {
                                singleFile.delete()
                            }
                        }
                    }
                }
            }
        }

    fun protect(source: Uri, password: String, newPassword: String): File {
        require(newPassword.isNotBlank()) { "Введите новый пароль" }
        return staged { output ->
            read(source, password) { document ->
                requireAssemble(document)
                // Same owner/user password means the user retains full control.
                val policy = StandardProtectionPolicy(newPassword, newPassword, AccessPermission())
                policy.encryptionKeyLength = 256
                policy.setPreferAES(true)
                document.protect(policy)
                document.save(output)
            }
        }
    }

    /** Creates an explicitly requested decrypted copy; never strips a user-only password's restrictions. */
    fun unlockCopy(source: Uri, password: String): File = staged { output ->
        read(source, password) { document ->
            require(document.isEncrypted) { "Документ не защищён паролем" }
            require(document.currentAccessPermission.isOwnerPermission) {
                "Для сохранения открытой копии нужен пароль владельца"
            }
            requireAssemble(document)
            document.isAllSecurityToBeRemoved = true
            document.save(output)
        }
    }
}
