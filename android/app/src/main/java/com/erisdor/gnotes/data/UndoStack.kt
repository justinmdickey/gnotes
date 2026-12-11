package com.erisdor.gnotes.data

/**
 * Undo for one open note: snapshots of the whole text, so it works across blocks. Typing is grouped (a snapshot is kept when the writer
 * paused for [pauseMs]); a structural change (Enter, Backspace joining blocks, a style change) always starts a new step.
 */
class UndoStack(initial: String, private val pauseMs: Long = 900, private val limit: Int = 200) {
    private val undo = ArrayDeque<String>()
    private val redo = ArrayDeque<String>()
    private var current = initial
    private var lastPush = Long.MIN_VALUE / 2
    private var suppress = false

    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()

    /** The note's text is now [text], at time [now] (ms). [structural] starts a new step even if the last change was a moment ago. */
    fun changed(text: String, now: Long, structural: Boolean = false) {
        if (text == current) return
        if (suppress) suppress = false
        else {
            if (structural || now - lastPush > pauseMs || undo.isEmpty()) { undo.addLast(current); if (undo.size > limit) undo.removeFirst() }
            lastPush = now
            redo.clear()
        }
        current = text
    }

    /** The text to go back to, or null. The next [changed] call (for that text) is not a new step. */
    fun undo(): String? {
        val t = undo.removeLastOrNull() ?: return null
        redo.addLast(current); suppress = true; lastPush = Long.MIN_VALUE / 2
        return t
    }

    fun redo(): String? {
        val t = redo.removeLastOrNull() ?: return null
        undo.addLast(current); suppress = true; lastPush = Long.MIN_VALUE / 2
        return t
    }
}
