package com.erisdor.gnotes.ui

import androidx.compose.runtime.staticCompositionLocalOf
import com.erisdor.gnotes.AppContainer
import com.erisdor.gnotes.data.GnotesException
import com.erisdor.gnotes.data.TodayNote
import com.erisdor.gnotes.model.NoteSummary
import com.erisdor.gnotes.model.Notebook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

/** Things a row or a menu does to notes and notebooks. They run on the app's scope, so leaving a screen doesn't cancel them. */
class Ops(private val c: AppContainer, private val toast: Toaster) {
    private fun run(failure: String, block: suspend () -> Unit) {
        c.appScope.launch {
            try { block() } catch (e: GnotesException) { toast.show(e.message ?: failure, null, null) }
        }
    }

    fun pin(n: NoteSummary) = run("Couldn't pin that.") {
        c.tree.change { api, s -> api.pin(s, n.id, !n.pinned) }
    }

    /** Moves a note you own to the trash, with an Undo that restores it. */
    private val trashing = java.util.Collections.synchronizedSet(HashSet<String>())

    fun trash(n: NoteSummary) {
        // A swipe can confirm twice; the second call would answer "Not found" and hide the Undo.
        if (c.tree.state.value.notes.none { it.id == n.id } || !trashing.add(n.id)) return
        run("Couldn't move that to the trash.") {
            try { c.tree.trash(n.id) } finally { trashing.remove(n.id) }
            toast.show("Moved to trash", "Undo") { restore("note", n.id) }
        }
    }

    fun trashNotebook(nb: Notebook) = run("Couldn't move that to the trash.") {
        c.tree.change { api, s -> api.deleteNotebook(s, nb.id) }
        toast.show("Notebook moved to trash", "Undo") { restore("notebook", nb.id) }
    }

    fun restore(kind: String, id: String) = run("Couldn't restore that.") {
        c.tree.change { api, s -> api.restore(s, kind, id) }
    }

    fun move(kind: String, id: String, to: String?) = run("Couldn't move that.") {
        c.tree.change { api, s -> if (kind == "note") api.moveNote(s, id, to) else api.moveNotebook(s, id, to) }
        toast.show("Moved", null, null)
    }

    fun newNote(folder: String?, onCreated: (String) -> Unit) = run("Couldn't make the note.") {
        val id = c.tree.createNote(folder).id
        withContext(Dispatchers.Main) { onCreated(id) }
    }

    fun newNotebook(name: String, parent: String?) = run("Couldn't make the notebook.") { c.tree.createNotebook(name, parent) }

    fun renameNotebook(id: String, name: String) = run("Couldn't rename that.") { c.tree.change { api, s -> api.renameNotebook(s, id, name) } }

    /** Opens today's note in the "Daily" notebook, making either when missing, as the web's Today does. */
    fun openToday(onOpen: (String) -> Unit, today: LocalDate = LocalDate.now()) = run("Couldn't open today's note.") {
        val title = TodayNote.title(today)
        if (!c.tree.state.value.loaded) c.tree.refresh()
        // The picked notebook can change on another device: ask the server, and fall back to the default when offline.
        val picked = runCatching { c.tree.read { api, s -> api.me(s) }.dailyNotebookId }.getOrNull()
        fun daily() = TodayNote.notebook(picked, c.tree.state.value.notebooks)
        var nb = daily()
        if (nb == null) {
            c.tree.createNotebook(TodayNote.NOTEBOOK, null)
            nb = daily()
        }
        val id = nb?.id ?: throw GnotesException("Couldn't open today's note.")
        val existing = c.tree.state.value.notes.firstOrNull { it.notebookId == id && it.owner == nb.owner && it.title == title }
        val noteId = existing?.id ?: c.tree.createNote(id, TodayNote.starterText(title)).id
        withContext(Dispatchers.Main) { onOpen(noteId) }
    }
}

val LocalOps = staticCompositionLocalOf<Ops> { error("no Ops") }
