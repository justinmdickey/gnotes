package com.erisdor.gnotes.data

/**
 * Hardware keyboard shortcuts in the note editor, the same keys as the web (web/src/lib/format.ts's formatKeymap) and the Linux
 * client (gtk/src/ui/editor.rs's key()). [key] is a lower-case key name: a letter, a digit or "tab". Pure, so it is tested on the JVM.
 */
enum class EditorCommand { Undo, Redo, Indent, Outdent, Bold, Italic, Strike, Title, Heading, Subheading, Body, Checklist, Numbered, Bulleted }

object KeyMap {
    /** The command [ctrl]/[shift] hold down for [key], or null for anything the editor leaves to the field or the system. */
    fun editorCommand(ctrl: Boolean, shift: Boolean, key: String): EditorCommand? = when {
        key == "tab" && !ctrl -> if (shift) EditorCommand.Outdent else EditorCommand.Indent
        key == "z" && ctrl && !shift -> EditorCommand.Undo
        key == "y" && ctrl -> EditorCommand.Redo
        key == "z" && ctrl && shift -> EditorCommand.Redo
        key == "b" && ctrl && !shift -> EditorCommand.Bold
        key == "i" && ctrl && !shift -> EditorCommand.Italic
        key == "x" && ctrl && shift -> EditorCommand.Strike
        key == "t" && ctrl && shift -> EditorCommand.Title
        key == "h" && ctrl && shift -> EditorCommand.Heading
        key == "j" && ctrl && shift -> EditorCommand.Subheading
        key == "b" && ctrl && shift -> EditorCommand.Body
        key == "l" && ctrl && shift -> EditorCommand.Checklist
        key == "7" && ctrl && shift -> EditorCommand.Numbered
        key == "8" && ctrl && shift -> EditorCommand.Bulleted
        else -> null
    }
}
