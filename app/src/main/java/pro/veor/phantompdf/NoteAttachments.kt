package pro.veor.phantompdf

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class NoteAttachment(val id: String, val name: String, val mime: String, val size: Long, val sha256: String)
class IncomingNote(val text: String, val uris: List<Uri>, val mime: String?)

class NoteAttachments(private val context: Context) {
    private val directory = File(context.filesDir, "note-attachments").apply { mkdirs() }
    private fun file(id: String, name: String): File {
        require(id.matches(Regex("[a-f0-9-]{36}")))
        val extension = name.substringAfterLast('.', "").takeIf { it.matches(Regex("[A-Za-z0-9]{1,16}")) }
        return File(directory, id + (extension?.let { ".$it" } ?: ""))
    }
    private fun file(attachment: NoteAttachment) = file(attachment.id, attachment.name)
    private fun safeName(name: String) = name.map { if (it == '/' || it == '\\' || it.isISOControl()) '_' else it }.joinToString("").take(180).ifBlank { "Файл" }
    private fun digest(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    suspend fun copy(uri: Uri, fallbackMime: String? = null): NoteAttachment = withContext(Dispatchers.IO) {
        require(uri.scheme == "content") { "Нужна ссылка на файл" }
        val resolver = context.contentResolver
        val name = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull()
        val mime = (runCatching { resolver.getType(uri) }.getOrNull() ?: fallbackMime)
            ?.takeIf { it.length in 1..200 && it.contains('/') && !it.contains('*') } ?: "application/octet-stream"
        val id = UUID.randomUUID().toString()
        val temp = File.createTempFile("import-", ".tmp", directory)
        val md = MessageDigest.getInstance("SHA-256")
        try {
            val count = resolver.openInputStream(uri)?.use { input ->
                temp.outputStream().use { output ->
                    val buf = ByteArray(65536)
                    var count = 0L
                    while (true) {
                        ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n); md.update(buf, 0, n); count += n
                    }
                    count
                }
            } ?: error("Файл недоступен")
            val attachment = NoteAttachment(id, safeName(name ?: uri.lastPathSegment ?: "Файл"), mime, count, digest(md.digest()))
            check(temp.renameTo(file(attachment)))
            attachment
        } finally { temp.delete() }
    }

    fun remove(attachment: NoteAttachment) { file(attachment).delete() }
    fun exists(attachment: NoteAttachment): Boolean = file(attachment).let { it.isFile && it.length() == attachment.size }
    private fun uri(attachment: NoteAttachment): Uri {
        check(exists(attachment))
        return FileProvider.getUriForFile(context, context.packageName + ".updates", file(attachment), attachment.name)
    }
    fun open(attachment: NoteAttachment) {
        val uri = uri(attachment)
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(uri, attachment.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Открыть файл").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    fun share(attachments: List<NoteAttachment>, text: String = "") {
        require(attachments.isNotEmpty())
        val uris = attachments.map(::uri)
        val type = attachments.map { it.mime }.distinct().singleOrNull() ?: "*/*"
        val intent = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
            this.type = type
            if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris.first())
            else putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            if (text.isNotBlank()) putExtra(Intent.EXTRA_TEXT, text)
            clipData = ClipData.newRawUri("Вложения заметки", uris.first()).also { clip ->
                uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Поделиться вложениями").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Binary data stays binary; ZIP avoids loading large videos into memory or expanding them as Base64. */
    fun writeArchive(notes: List<Note>, output: OutputStream) {
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("notes.json"))
            zip.write(NoteBackup.encode(notes).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            notes.flatMap { it.attachments }.distinctBy { it.id }.forEach { attachment ->
                check(exists(attachment)) { "Вложение недоступно" }
                zip.putNextEntry(ZipEntry("files/${attachment.id}"))
                file(attachment).inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    fun readArchive(input: InputStream): Pair<List<Note>, List<NoteAttachment>> {
        val created = mutableListOf<NoteAttachment>()
        try {
            ZipInputStream(input).use { zip ->
                require(zip.nextEntry?.name == "notes.json")
                val notes = NoteBackup.decode(readNoteMetadata(zip))
                zip.closeEntry()
                val expected = notes.flatMap { it.attachments }.associateBy { it.id }
                val seen = HashSet<String>()
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val id = entry.name.removePrefix("files/")
                    require(entry.name == "files/$id" && !entry.isDirectory && seen.add(id))
                    val attachment = requireNotNull(expected[id])
                    val target = file(attachment)
                    val temp = File.createTempFile("restore-", ".tmp", directory)
                    try {
                        val md = MessageDigest.getInstance("SHA-256")
                        var total = 0L
                        temp.outputStream().use { output ->
                            val buf = ByteArray(65536)
                            while (true) {
                                val n = zip.read(buf)
                                if (n < 0) break
                                total += n
                                require(total <= attachment.size)
                                output.write(buf, 0, n); md.update(buf, 0, n)
                            }
                        }
                        require(total == attachment.size && digest(md.digest()) == attachment.sha256)
                        if (target.exists()) {
                            require(target.length() == attachment.size)
                            val existingMd = MessageDigest.getInstance("SHA-256")
                            target.inputStream().use { stream ->
                                val buf = ByteArray(65536)
                                while (true) { val n = stream.read(buf); if (n < 0) break; existingMd.update(buf, 0, n) }
                            }
                            require(digest(existingMd.digest()) == attachment.sha256)
                        } else {
                            check(temp.renameTo(target))
                            created.add(attachment)
                        }
                    } finally { temp.delete() }
                    zip.closeEntry()
                }
                require(seen == expected.keys)
                return notes to created
            }
        } catch (e: Exception) {
            created.forEach(::remove)
            throw e
        }
    }
}

internal fun readNoteMetadata(input: InputStream): String {
    val output = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        require(output.size() + n <= 16 * 1024 * 1024)
        output.write(buf, 0, n)
    }
    return output.toString("UTF-8")
}
