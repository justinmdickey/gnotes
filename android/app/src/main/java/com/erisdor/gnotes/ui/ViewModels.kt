package com.erisdor.gnotes.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.erisdor.gnotes.AppContainer
import com.erisdor.gnotes.data.DraftNotes
import com.erisdor.gnotes.data.GnotesException
import com.erisdor.gnotes.data.NoteEditor
import com.erisdor.gnotes.data.TreeState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class NoteViewModel(val container: AppContainer, private val id: String) : ViewModel() {
    private val create = if (DraftNotes.isDraft(id)) container.drafts[id] ?: { throw GnotesException("This note wasn't saved before the app closed") } else null
    val editor = NoteEditor(container.appScope, id, load = { container.tree.load(it) }, save = { i, t, v -> container.tree.save(i, t, v) },
        saveType = { i, t -> container.tree.setType(i, t) }, saveProps = { i, p -> container.tree.setProps(i, p) }, create = create,
        onWaiting = { w -> container.sync.waiting(this, w) }, cached = { container.tree.cached(it) }, remove = { container.tree.discard(it) })
    /** The note's id; a local draft id until a note being made has been made on the server. */
    val noteId: String get() = editor.state.value.id.ifEmpty { id }
    val state get() = editor.state
    val trashError = MutableStateFlow<String?>(null)

    init {
        viewModelScope.launch {
            // The same note closed a moment ago may still be saving: read it only after, or it would show the text from before.
            container.settling.remove(id)?.let { runCatching { kotlinx.coroutines.withTimeoutOrNull(SETTLE_MS) { it.settle() } } }
            editor.open()
            while (true) { delay(POLL_MS); editor.poll() }
        }
    }

    /** The note with this title (case aside), for `[[wiki links]]`. */
    fun noteIdByTitle(title: String): String? = container.tree.state.value.notes.firstOrNull { it.title.equals(title.trim(), ignoreCase = true) }?.id

    fun retry() { viewModelScope.launch { editor.open() } }
    fun trash(onDone: () -> Unit) {
        editor.flush()
        viewModelScope.launch {
            try { container.tree.trash(noteId); onDone() } catch (e: GnotesException) { trashError.value = e.message }
        }
    }

    /** Leaving the note (back, switching away, the app stopping): an untouched new note vanishes. */
    fun discardIfEmpty() { container.appScope.launch { editor.discardIfUntouched() } }

    override fun onCleared() {
        discardIfEmpty()
        editor.flush()
        if (editor.unsaved) container.settling[noteId] = editor
    }

    companion object { const val POLL_MS = 8_000L; const val SETTLE_MS = 3_000L }
}
