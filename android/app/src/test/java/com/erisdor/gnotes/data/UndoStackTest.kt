package com.erisdor.gnotes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class UndoStackTest {
    @Test fun typingInOneBurstIsOneStep() {
        val u = UndoStack("a")
        u.changed("ab", 1000); u.changed("abc", 1100); u.changed("abcd", 1200)
        assertEquals("a", u.undo())
        assertNull(u.undo())
    }

    @Test fun aPauseStartsANewStep() {
        val u = UndoStack("a")
        u.changed("ab", 1000); u.changed("abc", 5000)
        assertEquals("ab", u.undo()); assertEquals("a", u.undo())
    }

    @Test fun structuralChangesAlwaysStartAStep() {
        val u = UndoStack("a")
        u.changed("ab", 1000); u.changed("ab\n\nc", 1100, structural = true)
        assertEquals("ab", u.undo())
    }

    @Test fun redoReplaysAndANewEditClearsIt() {
        val u = UndoStack("a")
        u.changed("ab", 1000); u.changed("abc", 5000)
        val back = u.undo()!!; u.changed(back, 6000)          // the editor reports the restored text
        assertEquals("abc", u.redo()); u.changed("abc", 6100)
        u.undo(); u.changed("ab", 7000)
        u.changed("abX", 20000)
        assertFalse(u.canRedo)
    }
}
