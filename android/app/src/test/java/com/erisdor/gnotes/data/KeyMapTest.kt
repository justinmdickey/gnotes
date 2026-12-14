package com.erisdor.gnotes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The key mapping of [KeyMap], one case per entry of the issue's table plus keys that must stay with the field or the system. */
class KeyMapTest {
    private fun c(cmd: EditorCommand?, ctrl: Boolean = false, shift: Boolean = false, key: String) =
        assertEquals(cmd, KeyMap.editorCommand(ctrl, shift, key))

    @Test fun undoRedo() {
        c(EditorCommand.Undo, ctrl = true, key = "z")
        c(EditorCommand.Redo, ctrl = true, shift = true, key = "z")
        c(EditorCommand.Redo, ctrl = true, key = "y")
    }

    @Test fun indentOutdent() {
        c(EditorCommand.Indent, key = "tab")
        c(EditorCommand.Outdent, shift = true, key = "tab")
    }

    @Test fun inlineMarks() {
        c(EditorCommand.Bold, ctrl = true, key = "b")
        c(EditorCommand.Italic, ctrl = true, key = "i")
        c(EditorCommand.Strike, ctrl = true, shift = true, key = "x")
    }

    @Test fun blockStyles() {
        c(EditorCommand.Title, ctrl = true, shift = true, key = "t")
        c(EditorCommand.Heading, ctrl = true, shift = true, key = "h")
        c(EditorCommand.Subheading, ctrl = true, shift = true, key = "j")
        c(EditorCommand.Body, ctrl = true, shift = true, key = "b")
        c(EditorCommand.Checklist, ctrl = true, shift = true, key = "l")
        c(EditorCommand.Numbered, ctrl = true, shift = true, key = "7")
        c(EditorCommand.Bulleted, ctrl = true, shift = true, key = "8")
    }

    @Test fun unmappedKeysStayWithTheField() {
        assertNull("plain b types a b", KeyMap.editorCommand(false, false, "b"))
        assertNull("Ctrl+Shift+Q is nothing", KeyMap.editorCommand(true, true, "q"))
        assertNull("Ctrl+Tab is not indent", KeyMap.editorCommand(true, false, "tab"))
        // Shift alone and Ctrl alone on a mapped letter are no command either.
        assertNull(KeyMap.editorCommand(false, true, "z"))
        assertNull(KeyMap.editorCommand(true, false, "x"))
    }
}
