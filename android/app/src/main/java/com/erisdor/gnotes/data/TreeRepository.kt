package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.Note
import com.erisdor.gnotes.model.Notebook
import com.erisdor.gnotes.model.NoteSummary
import com.erisdor.gnotes.model.Session
import com.erisdor.gnotes.model.SharedRoot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

data class TreeState(
    val notebooks: List<Notebook> = emptyList(),
    val notes: List<NoteSummary> = emptyList(),
    val shared: List<SharedRoot> = emptyList(),
    val loaded: Boolean = false,
    val refreshing: Boolean = false,
    val error: String? = null,
)

/** Every notebook and note you can see, kept in memory: shown at once, refreshed in the background. */
class TreeRepository(
    private val api: GnotesApi,
    private val app: AppApi,
    private val session: () -> Session?,
    private val onUnauthorized: () -> Unit,
    /** Told after each call whether the server could be reached (false only for a failed connection or a gateway error). */
    private val onReach: (Boolean) -> Unit = {},
    /** The copy on disk: the lists come from it at once on a cold start, and it is all there is while offline. */
    private val cache: OfflineCache? = null,
) {
    private val _state = MutableStateFlow(TreeState())
    val state: StateFlow<TreeState> = _state

    fun reset() { _state.value = TreeState() }

    suspend fun refresh() {
        val s = session() ?: return
        // First look after the app started: show the last copy right away, then ask the server.
        if (!_state.value.loaded) cache?.tree()?.let { c -> _state.value = TreeState(c.notebooks, c.notes, c.shared, loaded = true, refreshing = true) }
        _state.update { it.copy(refreshing = true) }
        try {
            val t = app.tree(s)
            _state.value = TreeState(t.notebooks, t.notes, t.shared, loaded = true)
            onReach(true)
            cache?.putTree(t)
        } catch (e: GnotesException) {
            if (e.unauthorized) onUnauthorized()
            val unreachable = SyncMonitor.isUnreachable(e)
            onReach(!unreachable)
            // Out of reach with a copy on screen: the offline line already says so, and a toast on every refresh would only nag.
            _state.update { it.copy(refreshing = false, error = if (unreachable && it.loaded) null else e.message) }
        }
    }

    /** The note as last read or saved on this phone, for opening it with no connection. */
    fun cached(noteId: String): Note? = cache?.note(noteId)

    fun dismissError() = _state.update { it.copy(error = null) }

    suspend fun createNote(notebookId: String?, text: String = "", typeId: String? = null): Note = guarded { api.createNote(it, notebookId, text, typeId) }.also { refreshQuietly() }

    /**
     * Makes the note and shows it in the lists at once, without waiting for a full tree fetch (the caller refreshes behind it).
     * An empty note has no title or preview yet; the first save fills them in.
     */
    suspend fun createNoteNow(notebookId: String?, typeId: String? = null): Note = guarded { api.createNote(it, notebookId, "", typeId) }.also { n ->
        _state.update { st ->
            if (st.notes.any { it.id == n.id }) st
            else st.copy(notes = st.notes + NoteSummary(id = n.id, notebookId = n.notebookId, title = n.title, owner = n.owner, role = n.role, updatedAt = System.currentTimeMillis(), pinned = n.pinned, typeId = n.type?.id))
        }
    }

    suspend fun createNotebook(name: String, parentId: String?): String =
        guarded { app.createNotebook(it, name.trim(), parentId) }.also { refreshQuietly() }

    suspend fun trash(noteId: String) {
        val (newNotes, removed) = TreeEdits.removeNote(_state.value.notes, noteId)
        if (removed == null) return
        _state.value = _state.value.copy(notes = newNotes)
        try {
            guarded { api.trashNote(it, noteId) }
            cache?.remove(noteId)
        } catch (e: GnotesException) {
            _state.update { st -> st.copy(notes = TreeEdits.restoreNote(st.notes, removed)) }
            throw e
        }
    }

    suspend fun pin(noteId: String, pinned: Boolean) {
        _state.update { st -> st.copy(notes = TreeEdits.setPinned(st.notes, noteId, pinned)) }
        try {
            guarded { app.pin(it, noteId, pinned) }
        } catch (e: GnotesException) {
            _state.update { st -> st.copy(notes = TreeEdits.setPinned(st.notes, noteId, !pinned)) }
            throw e
        }
    }

    /** Removes an untouched new note for good: trashed then deleted from the trash, so it leaves no trace and no toast. */
    suspend fun discard(noteId: String) {
        guarded { api.trashNote(it, noteId) }
        try { guarded { app.deleteForever(it, "note", noteId) } } catch (_: GnotesException) { /* stays in the trash, purged by the server in time */ }
        cache?.remove(noteId)
        _state.update { st -> st.copy(notes = st.notes.filterNot { it.id == noteId }) }
    }

    /** Runs a change on the app's own routes, then refreshes the lists. Unauthorized answers sign the app out. */
    suspend fun <T> change(block: suspend (AppApi, Session) -> T): T = guarded { block(app, it) }.also { refreshQuietly() }

    /** Same, for a read: no refresh. */
    suspend fun <T> read(block: suspend (AppApi, Session) -> T): T = guarded { block(app, it) }

    suspend fun load(noteId: String): Note = guarded { api.note(it, noteId) }.also { cache?.putNote(it) }

    suspend fun save(noteId: String, text: String, version: String): Note =
        guarded { api.saveNote(it, noteId, text, version) }.also { n ->
            cache?.putNote(n)
            // Keep the lists' title and preview in step without a round trip.
            _state.update { st ->
                st.copy(notes = st.notes.map { if (it.id == n.id) it.copy(title = n.title, preview = previewOf(n.text), updatedAt = System.currentTimeMillis()) else it })
            }
        }

    suspend fun setType(noteId: String, typeId: String?): Note =
        guarded { api.setType(it, noteId, typeId) }.also { n -> cache?.putNote(n); _state.update { st -> st.copy(notes = st.notes.map { if (it.id == n.id) it.copy(typeId = n.type?.id) else it }) } }

    suspend fun setProps(noteId: String, props: Map<String, kotlinx.serialization.json.JsonElement>): Note = guarded { api.setProps(it, noteId, props) }.also { cache?.putNote(it) }

    private suspend fun refreshQuietly() = try { refresh() } catch (_: Exception) {}

    private suspend fun <T> guarded(block: suspend (Session) -> T): T {
        val s = session() ?: throw GnotesException("You were signed out. Sign in again.", unauthorized = true)
        try {
            return block(s).also { onReach(true) }
        } catch (e: GnotesException) {
            onReach(!SyncMonitor.isUnreachable(e))
            if (e.unauthorized) onUnauthorized()
            throw e
        }
    }

    companion object {
        /** The line after the title, as the server's preview does. */
        fun previewOf(text: String): String =
            stripMarks(text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.drop(1).firstOrNull().orEmpty()).take(140)

        private val MARKS = listOf(
            Regex("^(#{1,6}\\s+|>\\s?|[-*+]\\s+\\[[ xX]\\]\\s+|[-*+]\\s+|\\d+[.)]\\s+)+") to "",
            Regex("!?\\[([^\\]]*)]\\([^)]*\\)") to "$1",
            Regex("\\[\\[([^\\]]*)]]") to "$1",
            Regex("(\\*\\*|__|~~|[*_`])") to "",
        )
        /** A list preview reads as plain words: no heading, list, checkbox, bold, code or link marks. */
        fun stripMarks(line: String, today: java.time.LocalDate = java.time.LocalDate.now()): String =
            MARKS.fold(line) { acc, (re, to) -> re.replace(acc, to) }.let { DUE.replace(it) { m -> TasksLogic.writtenLabel(m.groupValues[1], today).text } }.trim()

        private val DUE = Regex("(?<![\\S])@(\\d{4}-\\d{2}-\\d{2}(?: (?:[01]\\d|2[0-3]):[0-5]\\d)?(?: every (?:day|weekday|week|month))?)(?![\\p{L}\\p{N}])")
    }
}
