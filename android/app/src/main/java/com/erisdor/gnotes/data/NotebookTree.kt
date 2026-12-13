package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.Notebook
import com.erisdor.gnotes.model.NoteSummary

enum class TreeSort {
    Name, Modified;

    companion object { fun of(s: String?) = entries.firstOrNull { it.name == s } ?: Name }
}

/** One visible line of the notebook tree. [depth] 0 is the top level. */
sealed interface TreeRow {
    val depth: Int
    val key: String

    data class Folder(val notebook: Notebook, override val depth: Int, val expanded: Boolean, val noteCount: Int, val hasChildren: Boolean) : TreeRow {
        override val key get() = "f" + notebook.id
    }

    data class Leaf(val note: NoteSummary, override val depth: Int) : TreeRow {
        override val key get() = "n" + note.id
    }
}

/** Turns the notebooks, notes and the set of open notebooks into the rows the tree screen draws; no Android imports. */
object NotebookTree {
    /**
     * Top level: notebooks, then your loose notes. Inside an open notebook: its notebooks, then its notes.
     * Name sort is alphabetical ignoring case; Modified puts pinned first, then newest change first (notebooks by their newest note).
     * A notebook is only entered once, so a bad parent loop cannot hang the list.
     */
    fun flatten(notebooks: List<Notebook>, notes: List<NoteSummary>, expanded: Set<String>, sort: TreeSort): List<TreeRow> {
        val kids = notebooks.groupBy { it.parentId }
        val inBook = notes.groupBy { it.notebookId }
        val latest = if (sort == TreeSort.Modified) latestChange(notebooks, notes) else emptyMap()
        val out = ArrayList<TreeRow>()
        val seen = HashSet<String>()

        fun folderOrder(l: List<Notebook>) = if (sort == TreeSort.Name) l.sortedBy { it.name.lowercase() } else l.sortedByDescending { latest[it.id] ?: 0L }
        fun noteOrder(l: List<NoteSummary>) =
            if (sort == TreeSort.Name) l.sortedBy { TreeLogic.displayTitle(it.title).lowercase() }
            else l.sortedWith(compareByDescending<NoteSummary> { it.pinned }.thenByDescending { it.updatedAt })

        fun walk(parent: String?, depth: Int) {
            for (nb in folderOrder(kids[parent].orEmpty())) {
                if (!seen.add(nb.id)) continue
                val open = nb.id in expanded
                val here = inBook[nb.id].orEmpty()
                out += TreeRow.Folder(nb, depth, open, TreeLogic.noteCount(notes, notebooks, nb.id), hasChildren = here.isNotEmpty() || kids[nb.id].orEmpty().isNotEmpty())
                if (open) {
                    walk(nb.id, depth + 1)
                    noteOrder(here).forEach { out += TreeRow.Leaf(it, depth + 1) }
                }
            }
        }
        walk(null, 0)
        val loose = TreeLogic.looseNotes(notes, notebooks)
        noteOrder(loose).forEach { out += TreeRow.Leaf(it, 0) }
        return out
    }

    /**
     * Where the centre + puts a new note while the Notes tree is showing: the notebook last tapped, if it is still open and you can write
     * to it; otherwise null, the top level as before.
     */
    fun newNoteTarget(notebooks: List<Notebook>, expanded: Set<String>, focus: String?): String? =
        focus?.takeIf { it in expanded }?.let { id -> notebooks.firstOrNull { it.id == id } }?.takeIf { it.canEdit }?.id

    /** "199 files, 24 folders" (singular when one). */
    fun footer(notebooks: List<Notebook>, notes: List<NoteSummary>): String {
        val f = notes.size; val d = notebooks.size
        return "$f ${if (f == 1) "file" else "files"}, $d ${if (d == 1) "folder" else "folders"}"
    }

    private fun latestChange(notebooks: List<Notebook>, notes: List<NoteSummary>): Map<String, Long> {
        val byId = notebooks.associateBy { it.id }
        val out = HashMap<String, Long>()
        for (n in notes) {
            var cur = n.notebookId?.let { byId[it] }
            var hops = 0
            while (cur != null && hops++ < 64) {
                if ((out[cur.id] ?: 0L) < n.updatedAt) out[cur.id] = n.updatedAt
                cur = cur.parentId?.let { byId[it] }
            }
        }
        return out
    }
}
