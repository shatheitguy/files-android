package com.files.shatheitguy.ui

import com.files.shatheitguy.data.PdfIds
import com.files.shatheitguy.data.PdfItem
import com.files.shatheitguy.data.Pt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorModelTest {
    private fun note(text: String) = PdfItem.Note(PdfIds.next(), 0, Pt(10f, 10f), text)

    @Test
    fun undoRedoAndDirty() {
        val m = EditorModel()
        val loaded = note("from file")
        m.load(listOf(loaded), emptyList())
        assertFalse(m.dirty)
        assertFalse(m.canUndo)

        val added = note("new")
        m.add(added)
        m.replace(loaded.copy(text = "edited"))
        m.setField("name", "Jane")
        assertTrue(m.dirty)
        assertEquals(listOf("edited", "new"), m.items.map { (it as PdfItem.Note).text })

        m.undo() // field
        assertEquals(emptyMap<String, String>(), m.fields)
        m.undo() // edit
        assertEquals("from file", (m.items[0] as PdfItem.Note).text)
        m.undo() // add
        assertEquals(listOf(loaded), m.items)
        assertFalse(m.dirty)
        assertFalse(m.canUndo)

        m.redo(); m.redo()
        assertEquals(listOf("edited", "new"), m.items.map { (it as PdfItem.Note).text })
        assertTrue(m.canRedo)

        // A new change drops the redo history.
        m.remove(added.id)
        assertFalse(m.canRedo)
        assertEquals(1, m.items.size)

        m.discard()
        assertEquals(listOf(loaded), m.items)
        assertFalse(m.dirty)
    }
}
