package com.erisdor.gnotes.ui

import androidx.compose.runtime.staticCompositionLocalOf
import com.erisdor.gnotes.AppContainer
import com.erisdor.gnotes.data.AttachLogic
import com.erisdor.gnotes.data.GnotesException
import com.erisdor.gnotes.data.LaunchAction
import com.erisdor.gnotes.data.LaunchActions
import com.erisdor.gnotes.data.TodayNote
import com.erisdor.gnotes.model.NoteSummary
import com.erisdor.gnotes.model.Notebook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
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

    fun hideTasks(n: NoteSummary, hide: Boolean) = run("Couldn't change that") {
        c.tree.change { api, s -> api.hideTasks(s, n.id, hide) }
    }

    fun pin(n: NoteSummary) = run("Couldn't pin that") {
        c.tree.pin(n.id, !n.pinned)
    }

    /** Moves a note you own to the trash, with an Undo that restores it. */
    private val trashing = java.util.Collections.synchronizedSet(HashSet<String>())

    fun trash(n: NoteSummary) {
        // A swipe can confirm twice; the second call would answer "Not found" and hide the Undo.
        if (c.tree.state.value.notes.none { it.id == n.id } || !trashing.add(n.id)) return
        run("Couldn't move that to the trash") {
            var job: Job? = null
            toast.show("Note moved to trash", "Undo") { run("Couldn't restore that") { job?.join(); restore("note", n.id) } }
            coroutineScope {
                job = launch { try { c.tree.trash(n.id) } finally { trashing.remove(n.id) } }
            }
        }
    }

    fun trashNotebook(nb: Notebook) = run("Couldn't move that to the trash") {
        c.tree.change { api, s -> api.deleteNotebook(s, nb.id) }
        toast.show("“${nb.name}” moved to trash", "Undo") { restore("notebook", nb.id) }
    }

    /** Trashes the note that is open; the screen has already left it. */
    fun trashOpen(id: String) = run("Couldn't move that to the trash") {
        c.tree.trash(id)
        toast.show("Note moved to trash", "Undo") { restore("note", id) }
    }

    fun restore(kind: String, id: String) = run("Couldn't restore that") {
        c.tree.change { api, s -> api.restore(s, kind, id) }
    }

    fun move(kind: String, id: String, to: String?) = run("Couldn't move that") {
        val st = c.tree.state.value
        val from = if (kind == "note") st.notes.firstOrNull { it.id == id }?.notebookId else st.notebooks.firstOrNull { it.id == id }?.parentId
        c.tree.change { api, s -> if (kind == "note") api.moveNote(s, id, to) else api.moveNotebook(s, id, to) }
        val name = to?.let { t -> st.notebooks.firstOrNull { it.id == t }?.name } ?: "Notes"
        toast.show("Moved to $name", "Undo") { run("Couldn't move that back") { c.tree.change { api, s -> if (kind == "note") api.moveNote(s, id, from) else api.moveNotebook(s, id, from) } } }
    }

    /**
     * Opens the editor on the tap. The note is made on the server in the background by the editor ([com.erisdor.gnotes.data.NoteEditor]'s
     * `create`), and the lists refresh behind it; nothing here waits for the network.
     */
    fun newNote(folder: String?, typeId: String? = null, onCreated: (String) -> Unit) {
        val draft = com.erisdor.gnotes.data.DraftNotes.newId()
        c.drafts[draft] = {
            val n = c.tree.createNoteNow(folder, typeId)
            c.appScope.launch { runCatching { c.tree.refresh() } }
            n
        }
        onCreated(draft)
    }

    /** A file shared in from another app, already read. */
    class SharedFile(val name: String, val mime: String, val data: ByteArray)

    /** Text and pictures shared from another app become one new top-level note; a picture that fails is skipped and said so. */
    fun shareIn(a: LaunchAction.Share, read: suspend (String) -> SharedFile?, onOpen: (String) -> Unit) = run("Couldn't save the shared note") {
        val note = c.tree.createNote(null, LaunchActions.noteText(a.subject, a.text, a.images.size))
        var failed = 0
        val lines = a.images.mapNotNull { u ->
            val line = runCatching {
                val f = read(u) ?: error("unreadable")
                val m = c.tree.read { api, s -> api.upload(s, note.id, f.name, f.mime, f.data) }
                AttachLogic.embedLine("Photo", m.id, false)
            }.getOrNull()
            if (line == null) failed++
            line
        }
        if (lines.isNotEmpty()) c.tree.save(note.id, LaunchActions.withEmbeds(note.text, lines), note.version)
        if (failed > 0) toast.show(if (failed == 1) "One picture couldn't be added" else "$failed pictures couldn't be added", null, null)
        withContext(Dispatchers.Main) { onOpen(note.id) }
    }

    fun newNotebook(name: String, parent: String?) = run("Couldn't make the notebook") { c.tree.createNotebook(name, parent) }

    fun renameNotebook(id: String, name: String) = run("Couldn't rename that") { c.tree.change { api, s -> api.renameNotebook(s, id, name) } }

    /** Opens today's note in the "Daily" notebook, making either when missing, as the web's Today does. */
    fun openToday(onOpen: (String) -> Unit, today: LocalDate = LocalDate.now()) = run("Couldn't open today's note") {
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
        val id = nb?.id ?: throw GnotesException("Couldn't open today's note")
        val existing = c.tree.state.value.notes.firstOrNull { it.notebookId == id && it.owner == nb.owner && it.title == title }
        val noteId = existing?.id ?: c.tree.createNote(id, TodayNote.starterText(title)).id
        // Today's note opens to be written in: caret in the body under the date, keyboard up.
        c.bodyFocus.add(noteId)
        withContext(Dispatchers.Main) { onOpen(noteId) }
    }
}

val LocalOps = staticCompositionLocalOf<Ops> { error("no Ops") }
