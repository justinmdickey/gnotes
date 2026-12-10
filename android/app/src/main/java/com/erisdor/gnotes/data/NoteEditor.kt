package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.Note
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class EditorState(
    val loading: Boolean = true,
    val error: String? = null,
    val canEdit: Boolean = true,
    val text: String = "",
    /** Bumped when [text] was replaced from outside the keyboard (the first load, or edits merged in by the server). */
    val revision: Int = 0,
    val dirty: Boolean = false,
    val saveFailed: Boolean = false,
)

/**
 * One open note: loads it, saves typing a moment after it stops, and sends the `version` it was based on so the server
 * merges edits made elsewhere in the meantime. Pure Kotlin so it can be tested with a fake server.
 */
class NoteEditor(
    private val scope: CoroutineScope,
    private val noteId: String,
    private val load: suspend (String) -> Note,
    private val save: suspend (id: String, text: String, version: String) -> Note,
    private val debounceMs: Long = 700,
    private val retryMs: Long = 4000,
) {
    private val _state = MutableStateFlow(EditorState())
    val state: StateFlow<EditorState> = _state
    private var version = ""
    private var pending: Job? = null
    private val lock = Mutex()

    suspend fun open() {
        _state.update { it.copy(loading = true, error = null) }
        try {
            val n = load(noteId)
            version = n.version
            _state.update { it.copy(loading = false, canEdit = n.canEdit, text = n.text, revision = it.revision + 1, dirty = false) }
        } catch (e: GnotesException) {
            _state.update { it.copy(loading = false, error = e.message) }
        }
    }

    fun edit(text: String) {
        if (!_state.value.canEdit || text == _state.value.text) return
        _state.update { it.copy(text = text, dirty = true) }
        schedule(debounceMs)
    }

    /** Puts new text in the note from outside the keyboard (an AI result), shown at once and saved like typing. */
    fun replace(text: String) {
        if (!_state.value.canEdit || text == _state.value.text) return
        _state.update { it.copy(text = text, dirty = true, revision = it.revision + 1) }
        schedule(debounceMs)
    }

    /**
     * Picks up edits made elsewhere (the web, another phone) while this note is open and untouched. Live co-editing needs a Loro
     * client (see docs/PARITY.md); until then a clean note re-reads itself on a timer. Never replaces text that has unsaved typing.
     */
    suspend fun poll() = lock.withLock {
        val cur = _state.value
        if (cur.loading || cur.error != null || cur.dirty || pending?.isActive == true) return
        try {
            val n = load(noteId)
            if (n.version != version && !_state.value.dirty) {
                version = n.version
                if (n.text != _state.value.text) _state.update { it.copy(text = n.text, revision = it.revision + 1, canEdit = n.canEdit) }
            }
        } catch (_: GnotesException) { /* try again next tick */ }
    }

    /** Saves now (leaving the note, the app going to the background). */
    fun flush() { schedule(0) }

    private fun schedule(after: Long) {
        pending?.cancel()
        pending = scope.launch {
            delay(after)
            withContext(NonCancellable) { saveNow() }
        }
    }

    private suspend fun saveNow() = lock.withLock {
        val sent = _state.value
        if (!sent.dirty) return
        try {
            val n = save(noteId, sent.text, version)
            version = n.version
            _state.update { cur ->
                if (cur.text == sent.text) {
                    // Nothing typed meanwhile: take the server's merge if edits from elsewhere came in.
                    if (n.text != sent.text) cur.copy(text = n.text, revision = cur.revision + 1, dirty = false, saveFailed = false)
                    else cur.copy(dirty = false, saveFailed = false)
                } else cur.copy(saveFailed = false)
            }
        } catch (e: GnotesException) {
            _state.update { it.copy(saveFailed = true) }
            if (!e.unauthorized && e.status != 403 && e.status != 404) schedule(retryMs)
        }
    }
}
