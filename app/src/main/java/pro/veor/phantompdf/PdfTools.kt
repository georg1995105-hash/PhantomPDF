package pro.veor.phantompdf

import android.content.Context
import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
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
