package pro.veor.phantompdf

import java.io.File
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

internal const val OFFICE_FILE_LIMIT = 32L * 1024 * 1024
internal const val LEGACY_OFFICE_FILE_LIMIT = 16L * 1024 * 1024
internal const val OFFICE_ENTRY_LIMIT = 32L * 1024 * 1024
internal const val OFFICE_INFLATED_LIMIT = 96L * 1024 * 1024
internal const val OFFICE_ENTRY_COUNT_LIMIT = 4096

internal fun officeExtension(name: String): String? =
    name.substringAfterLast('.', "").lowercase(Locale.ROOT).takeIf { it in officeMimeMap.values }

internal fun officeExtensionForMime(mime: String?): String? =
    officeMimeMap[mime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)]

private val officeMimeMap = linkedMapOf(
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
    "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx",
    "application/vnd.oasis.opendocument.text" to "odt",
    "application/vnd.oasis.opendocument.spreadsheet" to "ods",
    "application/vnd.oasis.opendocument.presentation" to "odp",
    "application/msword" to "doc",
    "application/vnd.ms-excel" to "xls",
    "application/vnd.ms-powerpoint" to "ppt"
)
internal val officeMimeTypes get() = officeMimeMap.keys.toTypedArray()

/**
 * Independent preflight before browser/WASM parsing. Never extracts entries to disk.
 * Reads actual inflated bytes, not just claimed central-directory metadata.
 * Call off the UI thread. Fails closed on encrypted, unsupported or corrupt entries.
 */
internal fun validateOfficeArchive(file: File, format: String) {
    require(format in officeMimeMap.values && file.isFile && file.length() in 1..OFFICE_FILE_LIMIT) {
        "Неподдерживаемый формат или слишком большой документ"
    }
    if (format in setOf("doc","xls","ppt")) {
        // CFB-only Office 97–2003; earlier binary formats are unsupported.
        require(file.length() in 1024L..LEGACY_OFFICE_FILE_LIMIT) { "Слишком большой или повреждённый старый документ" }
        val header=ByteArray(512)
        java.io.DataInputStream(file.inputStream()).use { it.readFully(header) }
        val signature=byteArrayOf(0xd0.toByte(),0xcf.toByte(),0x11,0xe0.toByte(),0xa1.toByte(),0xb1.toByte(),0x1a,0xe1.toByte())
        require(header.copyOfRange(0,8).contentEquals(signature)) { "Неверный старый формат Office" }
        val b=java.nio.ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val version=b.getShort(26).toInt() and 0xffff
        val sectorShift=b.getShort(30).toInt() and 0xffff
        require((b.getShort(28).toInt() and 0xffff)==0xfffe &&
            ((version==3 && sectorShift==9)||(version==4 && sectorShift==12)) &&
            (b.getShort(32).toInt() and 0xffff)==6 &&
            file.length()%(1L shl sectorShift)==0L) { "Некорректная структура старого документа Office" }
        // Chromium Worker + upstream bounded CFB parser validates stream graph and
        // rejects encrypted or unsupported content. No extraction or macros.
        return
    }
    ZipFile(file).use { zip ->
        val names = HashSet<String>()
        var total = 0L
        var count = 0
        val buffer = ByteArray(16 * 1024)
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            val name = entry.name
            require(++count <= OFFICE_ENTRY_COUNT_LIMIT) { "Слишком много элементов в документе" }
            require(name.length in 1..1024 && name.none { it == '\u0000' || it == '\\' } &&
                !name.startsWith('/') && !name.contains(':') &&
                name.split('/').dropLast(if (name.endsWith('/')) 1 else 0).none { it.isEmpty() || it == "." || it == ".." } &&
                names.add(name)) { "Некорректная структура документа" }
            require(entry.method == ZipEntry.STORED || entry.method == ZipEntry.DEFLATED) { "Неподдерживаемое сжатие документа" }
            require(entry.size in 0..OFFICE_ENTRY_LIMIT && entry.compressedSize >= 0) { "Элемент документа слишком большой" }
            require(total + entry.size <= OFFICE_INFLATED_LIMIT) { "Размер распакованного документа превышает лимит" }
            var actual = 0L
            val crc = java.util.zip.CRC32()
            zip.getInputStream(entry).use { input ->
                while (true) {
                    val n = input.read(buffer)
                    if (n == -1) break
                    actual += n
                    require(actual <= OFFICE_ENTRY_LIMIT && total + actual <= OFFICE_INFLATED_LIMIT) { "Размер распакованного документа превышает лимит" }
                    crc.update(buffer,0,n)
                }
            }
            require(actual == entry.size && crc.value == entry.crc) { "Повреждённый документ" }
            total += actual
        }
        when (format) {
            "docx" -> require("[Content_Types].xml" in names && "word/document.xml" in names)
            "xlsx" -> require("[Content_Types].xml" in names && "xl/workbook.xml" in names)
            "pptx" -> require("[Content_Types].xml" in names && "ppt/presentation.xml" in names)
            "odt", "ods", "odp" -> {
                require("content.xml" in names && "mimetype" in names && "META-INF/manifest.xml" in names)
                val declared=zip.getEntry("mimetype")
                require(declared.size in 1..128)
                val mime=zip.getInputStream(declared).bufferedReader(Charsets.US_ASCII).use { it.readText() }
                require(officeExtensionForMime(mime)==format) { "Неверный тип OpenDocument" }
                val manifest=zip.getEntry("META-INF/manifest.xml")
                require(manifest.size in 1L..(2L*1024*1024))
                val manifestXml=zip.getInputStream(manifest).bufferedReader(Charsets.UTF_8).use { it.readText() }
                require(!manifestXml.replace("\u0000","").contains("encryption-data",ignoreCase=true)) {
                    "Зашифрованные документы OpenDocument не поддерживаются"
                }
            }
        }
    }
}
