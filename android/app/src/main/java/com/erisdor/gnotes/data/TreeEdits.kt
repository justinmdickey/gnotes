package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.NoteSummary

/** Pure state-edit helpers for the note list, used by [TreeRepository] for optimistic trash and pin. */
object TreeEdits {
    /** Removes the note with [id] from [notes], returning the new list and the original [IndexedValue] (or null if not found). */
    fun removeNote(notes: List<NoteSummary>, id: String): Pair<List<NoteSummary>, IndexedValue<NoteSummary>?> {
        val idx = notes.indexOfFirst { it.id == id }
        if (idx < 0) return notes to null
        val info = IndexedValue(idx, notes[idx])
        return notes.toMutableList().also { it.removeAt(idx) } to info
    }

    /** Restores a removed note at its old index (clamped), skipping if the id is already present. */
    fun restoreNote(notes: List<NoteSummary>, removed: IndexedValue<NoteSummary>): List<NoteSummary> {
        if (notes.any { it.id == removed.value.id }) return notes
        val idx = removed.index.coerceIn(0, notes.size)
        return notes.toMutableList().also { it.add(idx, removed.value) }
    }

    /** Sets [pinned] on the note with [id]; returns a new list (or the same list if not found). */
    fun setPinned(notes: List<NoteSummary>, id: String, pinned: Boolean): List<NoteSummary> {
        val idx = notes.indexOfFirst { it.id == id }
        if (idx < 0) return notes
        return notes.toMutableList().also { it[idx] = it[idx].copy(pinned = pinned) }
    }
}
