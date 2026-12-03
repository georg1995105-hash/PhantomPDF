package pro.veor.phantompdf

import android.content.Context
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class Note(
    val id: String = UUID.randomUUID().toString(),
    val text: String = "",
    val created: Long = System.currentTimeMillis(),
    val modified: Long = created,
    val pinned: Boolean = false,
    val attachments: List<NoteAttachment> = emptyList()
)

data class NoteImport(val added: Int, val existing: Int, val conflicts: Int)
object NoteBackup {
    fun encode(notes: List<Note>): String = JSONObject().put("format", "phantom-notes")
        .put("version", 1).put("notes", JSONArray().apply {
            notes.forEach { note ->
                put(JSONObject().put("id", note.id).put("text", note.text)
                    .put("created", note.created).put("modified", note.modified).put("pinned", note.pinned)
                    .put("attachments", JSONArray().apply { note.attachments.forEach { a -> put(JSONObject().put("id",a.id).put("name",a.name).put("mime",a.mime).put("size",a.size).put("sha256",a.sha256)) } }))
            }
        }).toString()

    fun decode(raw: String): List<Note> {
        require(NoteJson.format(raw) != null) { "Некорректный JSON" }
        val root = JSONObject(raw)
        require(root.get("format") == "phantom-notes" && root.get("version") == 1)
        val items = root.getJSONArray("notes")
        require(items.length() <= 50000)
        val ids = HashSet<String>()
        val attachmentIds = HashSet<String>()
        return List(items.length()) { i ->
            val entry = items.getJSONObject(i)
            val id = entry.get("id") as? String ?: error("Некорректный ID")
            require(id.length in 1..128 && ids.add(id))
            val text = entry.get("text") as? String ?: error("Некорректный текст")
            val attachmentArray = entry.optJSONArray("attachments") ?: JSONArray()
            require(attachmentArray.length() <= 10000)
            val attachments = List(attachmentArray.length()) { index ->
                val a = attachmentArray.getJSONObject(index)
                val attachmentId = a.getString("id")
                val name = a.getString("name")
                val mime = a.getString("mime")
                val size = a.getLong("size")
                val sha = a.getString("sha256")
                require(attachmentId.matches(Regex("[a-f0-9-]{36}")) && attachmentIds.add(attachmentId))
                require(name.length in 1..180 && '/' !in name && '\\' !in name && name.none { it.isISOControl() })
                require(mime.length in 1..200 && mime.contains('/') && size >= 0 && sha.matches(Regex("[a-f0-9]{64}")))
                NoteAttachment(attachmentId,name,mime,size,sha)
            }
            require(text.isNotBlank() || attachments.isNotEmpty())
            fun time(key: String): Long {
                val number = entry.get(key)
                require(number is Int || number is Long)
                return (number as Number).toLong().also { require(it > 0) }
            }
            val created = time("created")
            val modified = time("modified")
            require(modified >= created)
            val pinned = entry.get("pinned") as? Boolean ?: error("Некорректное закрепление")
            Note(id, text, created, modified, pinned, attachments)
        }
    }

    /** Never replace an existing note. Report conflicting IDs rather than silently losing either version. */
    fun merge(current: List<Note>, imported: List<Note>): Pair<List<Note>, NoteImport> {
        val byId = current.associateBy { it.id }.toMutableMap()
        var added = 0; var existing = 0; var conflicts = 0
        imported.forEach { note ->
            val old = byId[note.id]
            when {
                old == null -> { byId[note.id] = note; added++ }
                old == note -> existing++
                else -> conflicts++
            }
        }
        return byId.values.toList() to NoteImport(added, existing, conflicts)
    }
}

class NotesStore(context: Context) {
    val attachments = NoteAttachments(context)
    private val file = AtomicFile(File(context.filesDir, "notes-v1.json"))
    private val initial = runCatching { if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) NoteBackup.decode(file.readFully().toString(Charsets.UTF_8)) else emptyList() }
    var notes by mutableStateOf(initial.getOrDefault(emptyList()))
        private set
    val readable = initial.isSuccess

    private fun write(next: List<Note>) {
        check(readable) { "Не удалось прочитать хранилище заметок" }
        val bytes = NoteBackup.encode(next).toByteArray(Charsets.UTF_8)
        val stream = file.startWrite()
        try { stream.write(bytes); file.finishWrite(stream) }
        catch (e: Exception) { file.failWrite(stream); throw e }
        notes = next
    }

    fun save(note: Note) {
        if (note.text.isBlank() && note.attachments.isEmpty()) return
        if (notes.firstOrNull { it.id == note.id } == note) return
        write(notes.filterNot { it.id == note.id } + note)
    }

    fun delete(id: String) {
        val old = notes.firstOrNull { it.id == id } ?: return
        write(notes.filterNot { it.id == id })
        old.attachments.forEach { if (notes.none { n -> n.attachments.any { a -> a.id == it.id } }) attachments.remove(it) }
    }

    fun export(): String {
        check(readable)
        return NoteBackup.encode(notes)
    }

    fun import(imported: List<Note>): NoteImport {
        val (next, result) = NoteBackup.merge(notes, imported)
        val files = next.flatMap { it.attachments }
        require(files.map { it.id }.toSet().size == files.size)
        require(imported.flatMap { it.attachments }.all(attachments::exists))
        if (result.added > 0) write(next)
        return result
    }
}
