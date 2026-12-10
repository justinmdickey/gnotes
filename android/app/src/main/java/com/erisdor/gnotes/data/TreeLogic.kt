package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.Notebook
import com.erisdor.gnotes.model.NoteSummary

/** Folder arithmetic for the lists; no Android imports. `null` is the top level. */
object TreeLogic {
    fun folders(notebooks: List<Notebook>, parent: String?): List<Notebook> =
        notebooks.filter { it.parentId == parent }.sortedBy { it.name.lowercase() }

    /** Pinned first, then the server's order (newest change first). */
    fun notes(notes: List<NoteSummary>, folder: String?): List<NoteSummary> =
        notes.filter { it.notebookId == folder }.sortedByDescending { it.pinned }

    /** Your own notes that sit in no notebook (none set, or one that no longer exists): they show at the top level, as on the web. */
    fun looseNotes(notes: List<NoteSummary>, notebooks: List<Notebook>): List<NoteSummary> {
        val ids = notebooks.map { it.id }.toSet()
        return notes.filter { it.role == "owner" && (it.notebookId == null || it.notebookId !in ids) }.sortedByDescending { it.pinned }
    }

    /** The chain from the top level down to [id], inclusive. Empty for the top level or an unknown id. */
    fun crumbs(notebooks: List<Notebook>, id: String?): List<Notebook> {
        val byId = notebooks.associateBy { it.id }
        val out = ArrayDeque<Notebook>()
        var cur = id?.let { byId[it] }
        while (cur != null && out.size < 64 && out.none { it.id == cur!!.id }) {
            out.addFirst(cur)
            cur = cur.parentId?.let { byId[it] }
        }
        return out.toList()
    }

    fun noteCount(notes: List<NoteSummary>, notebooks: List<Notebook>, folder: String): Int {
        val ids = mutableSetOf(folder)
        var grew = true
        while (grew) grew = notebooks.filter { it.parentId in ids }.any { ids.add(it.id) }
        return notes.count { it.notebookId in ids }
    }

    fun displayTitle(title: String) = title.ifBlank { "New note" }
}
