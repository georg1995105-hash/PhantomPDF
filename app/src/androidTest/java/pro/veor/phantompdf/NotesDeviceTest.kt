package pro.veor.phantompdf

import android.content.Context
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class NotesDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)

    @Test fun storageRoundTripAndMerge() {
        instrumentation.runOnMainSync {
            val store = NotesStore(context)
            val id = UUID.randomUUID().toString()
            val note = Note(id = id, text = "{\"nested\":[1,true,null]}", created = 1000, modified = 2000, pinned = true)
            store.save(note)
            try {
                val reopened = NotesStore(context)
                assertEquals(note, reopened.notes.first { it.id == id })
                val backup = NoteBackup.decode(reopened.export())
                assertTrue(backup.contains(note))
                assertEquals(0, reopened.import(listOf(note)).added)
                assertEquals(1, reopened.import(listOf(note.copy(text = "different"))).conflicts)
                assertEquals(note, reopened.notes.first { it.id == id })
                val before = reopened.notes.size
                reopened.save(Note(text = " "))
                assertEquals(before, reopened.notes.size)
                assertTrue(runCatching { NoteBackup.decode("{\"format\":\"phantom-notes\",\"version\":1,\"notes\":[{}]}") }.isFailure)
            } finally { NotesStore(context).delete(id) }
        }
    }

    @Test fun createEditReopenAndDeleteThroughUi() {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        fun click(text: String) {
            val target = device.wait(Until.findObject(By.text(text)), 12000)
            assertNotNull("Missing UI: $text", target)
            target.click()
        }
        click("Заметки")
        click("Новая заметка")
        val editor = device.wait(Until.findObject(By.clazz("android.widget.EditText")), 12000)
        assertNotNull(editor)
        val value = "{\"hello\":true,\"number\":123}"
        editor.text = value
        device.waitForIdle()
        assertTrue(device.wait(Until.hasObject(By.text("✓ Корректный JSON")), 10000))
        click("Форматировать")
        device.pressBack() // dismiss IME if open
        if (device.hasObject(By.textContains("Готово"))) device.findObject(By.textContains("Готово")).click()
        assertTrue(device.wait(Until.hasObject(By.text("Заметки")),10000))
        val saved = NotesStore(context).notes.first { it.text.contains("\"hello\"") }
        assertTrue(saved.text.contains("\n"))
        assertTrue(saved.text.contains("123"))
        instrumentation.runOnMainSync { NotesStore(context).delete(saved.id) }
    }
}
