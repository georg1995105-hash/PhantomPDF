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
    val pinned: Boolean = false
)

data class NoteImport(val added: Int, val existing: Int, val conflicts: Int)
object NoteBackup {
    fun encode(notes: List<Note>): String = JSONObject().put("format", "phantom-notes")
        .put("version", 1).put("notes", JSONArray().apply {
            notes.forEach { note ->
                put(JSONObject().put("id", note.id).put("text", note.text)
                    .put("created", note.created).put("modified", note.modified).put("pinned", note.pinned))
            }
        }).toString()

    fun decode(raw: String): List<Note> {
        require(NoteJson.format(raw) != null) { "Некорректный JSON" }
        val root = JSONObject(raw)
        require(root.get("format") == "phantom-notes" && root.get("version") == 1)
        val items = root.getJSONArray("notes")
        require(items.length() <= 50000)
        val ids = HashSet<String>()
        return List(items.length()) { i ->
            val entry = items.getJSONObject(i)
            val id = entry.get("id") as? String ?: error("Некорректный ID")
            require(id.length in 1..128 && ids.add(id))
            val text = entry.get("text") as? String ?: error("Некорректный текст")
            require(text.isNotBlank())
            fun time(key: String): Long {
                val number = entry.get(key)
                require(number is Int || number is Long)
                return (number as Number).toLong().also { require(it > 0) }
            }
            val created = time("created")
            val modified = time("modified")
            require(modified >= created)
            val pinned = entry.get("pinned") as? Boolean ?: error("Некорректное закрепление")
            Note(id, text, created, modified, pinned)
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
        if (note.text.isBlank()) return
        if (notes.firstOrNull { it.id == note.id } == note) return
        write(notes.filterNot { it.id == note.id } + note)
    }

    fun delete(id: String) {
        if (notes.any { it.id == id }) write(notes.filterNot { it.id == id })
    }

    fun export(): String {
        check(readable)
        return NoteBackup.encode(notes)
    }

    fun import(imported: List<Note>): NoteImport {
        val (next, result) = NoteBackup.merge(notes, imported)
        if (result.added > 0) write(next)
        return result
    }
}
