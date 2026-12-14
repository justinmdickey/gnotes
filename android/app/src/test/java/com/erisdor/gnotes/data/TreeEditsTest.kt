package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.NoteSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TreeEditsTest {
    private val notes = listOf(
        NoteSummary("a", null, "Alpha"),
        NoteSummary("b", null, "Beta"),
        NoteSummary("c", null, "Charlie", pinned = true),
        NoteSummary("d", null, "Delta"),
    )

    @Test fun removeThenRestoreReturnsOriginalList() {
        val (removed, info) = TreeEdits.removeNote(notes, "b")
        assertEquals(3, removed.size)
        assertNull(removed.find { it.id == "b" })
        assertNotNull(info)
        assertEquals(1, info!!.index)
        assertEquals("b", info.value.id)
        val restored = TreeEdits.restoreNote(removed, info)
        assertEquals(notes, restored)
    }

    @Test fun restoreSkipsDuplicate() {
        val (removed, info) = TreeEdits.removeNote(notes, "b")
        // Simulate "b" already being present (e.g. from a server refresh)
        val withB = removed + NoteSummary("b", null, "Beta")
        val restored = TreeEdits.restoreNote(withB, info!!)
        // Should not duplicate — stays at 4 items
        assertEquals(4, restored.size)
        assertEquals(1, restored.count { it.id == "b" })
    }

    @Test fun removeUnknownIdReturnsSameListAndNull() {
        val (result, info) = TreeEdits.removeNote(notes, "zzz")
        assertEquals(notes, result)
        assertNull(info)
    }

    @Test fun setPinnedChangesOnlyThatNote() {
        val result = TreeEdits.setPinned(notes, "a", true)
        assertEquals(4, result.size)
        assertEquals(true, result[0].pinned)
        assertEquals(false, result[1].pinned)
        assertEquals(true, result[2].pinned) // was already true
        assertEquals(false, result[3].pinned)
    }

    @Test fun setPinnedUnknownIdReturnsSameList() {
        val result = TreeEdits.setPinned(notes, "zzz", true)
        assertEquals(notes, result)
    }

    @Test fun removeFirstNoteRestoresAtBeginning() {
        val (removed, info) = TreeEdits.removeNote(notes, "a")
        assertEquals(0, info!!.index)
        val restored = TreeEdits.restoreNote(removed, info)
        assertEquals(notes, restored)
    }

    @Test fun removeLastNoteRestoresAtEnd() {
        val (removed, info) = TreeEdits.removeNote(notes, "d")
        assertEquals(3, info!!.index)
        val restored = TreeEdits.restoreNote(removed, info)
        assertEquals(notes, restored)
    }
}
