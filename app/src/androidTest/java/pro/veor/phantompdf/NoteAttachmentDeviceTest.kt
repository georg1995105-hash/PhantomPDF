package pro.veor.phantompdf

import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class NoteAttachmentDeviceTest {
    @Test fun shareMultipleFilesIntoNotesAndRestoreBackup() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val dir = File(context.cacheDir, "note-shares").apply { mkdirs() }
        val token = UUID.randomUUID().toString()
        val files = listOf(File(dir, "$token.png"), File(dir, "$token.mp4"), File(dir, "$token.bin"))
        val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        try { files[0].outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        finally { bitmap.recycle() }
        // These two files exercise byte-preserving transport; no decoding or transcoding is required.
        files[1].writeBytes(byteArrayOf(0, 0, 0, 20, 102, 116, 121, 112))
        files[2].writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6))
        val uris = files.map { FileProvider.getUriForFile(context, context.packageName + ".updates", it) }
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            setClassName(context.packageName, context.packageName + ".ShareToNotes")
            type = "*/*"
            putExtra(Intent.EXTRA_TEXT, token)
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            clipData = ClipData.newRawUri("Files", uris.first()).also { clip -> uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) } }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        try {
            context.startActivity(intent)
            assertTrue("Shared note editor did not open", device.wait(Until.hasObject(By.text("Заметка")), 15000))
            lateinit var saved: Note
            instrumentation.runOnMainSync {
                saved = NotesStore(context).notes.first { it.text == token }
                assertEquals(files.map { it.name }, saved.attachments.map { it.name })
                assertEquals(files.map { it.length() }, saved.attachments.map { it.size })
                assertEquals(listOf("image/png", "video/mp4", "application/octet-stream"), saved.attachments.map { it.mime })
            }
            val archive = java.io.ByteArrayOutputStream()
            val store = NotesStore(context)
            store.attachments.writeArchive(listOf(saved), archive)
            instrumentation.runOnMainSync { NotesStore(context).delete(saved.id) }
            val (restored, created) = store.attachments.readArchive(archive.toByteArray().inputStream())
            assertEquals(listOf(saved), restored)
            assertEquals(3, created.size)
            assertTrue(restored.flatMap { it.attachments }.all(store.attachments::exists))
            instrumentation.runOnMainSync {
                val current = NotesStore(context)
                assertEquals(1, current.import(restored).added)
                assertEquals(0, current.import(restored).added)
                current.delete(saved.id)
            }
        } finally {
            instrumentation.runOnMainSync {
                val current = NotesStore(context)
                current.notes.firstOrNull { it.text == token }?.let { current.delete(it.id) }
            }
            files.forEach { it.delete() }
        }
    }
}
