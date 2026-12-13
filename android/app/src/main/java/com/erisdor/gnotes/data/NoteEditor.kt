package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.Note
import com.erisdor.gnotes.model.PropertyValue
import com.erisdor.gnotes.model.TypeRef
import kotlinx.serialization.json.JsonElement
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
    /** The note's id; for a note being made it is the local draft id until the server has answered (see [DraftNotes]). */
    val id: String = "",
    val loading: Boolean = true,
    val error: String? = null,
    val canEdit: Boolean = true,
    val text: String = "",
    /** Bumped when [text] was replaced from outside the keyboard (the first load, or edits merged in by the server). */
    val revision: Int = 0,
    val dirty: Boolean = false,
    val saveFailed: Boolean = false,
    /** Set when the server refused the save for good (the note is gone, access was withdrawn, the key stopped working); no retry follows. */
    val saveBlocked: SaveBlock? = null,
    /** The note's type and every property of it, as last read or as just changed here. */
    val type: TypeRef? = null,
    val properties: List<PropertyValue> = emptyList(),
    /** Set when a type or property change was refused; the screen shows it once and calls [NoteEditor.clearPropsError]. */
    val propsError: String? = null,
)

/** Why a save will never succeed by trying again. */
enum class SaveBlock { Gone, SignedOut }

/** The one line under the title for the state of saving, or null when there is nothing to say. */
object EditorStatus {
    const val CANT_SAVE_GONE = "Can't save: this note was deleted or you no longer have access"
    const val CANT_SAVE_SIGNED_OUT = "Can't save: you were signed out. Sign in again."

    /**
     * [offlineLine] is true while the offline / "can't reach the server" line is showing under the header. It already says the
     * typing is waiting, so a failed save adds nothing here (no red text, no spinner); only a refusal (signed out, gone) still does.
     */
    fun text(st: EditorState, offlineLine: Boolean = false): String? = when {
        st.saveBlocked == SaveBlock.Gone -> CANT_SAVE_GONE
        st.saveBlocked == SaveBlock.SignedOut -> CANT_SAVE_SIGNED_OUT
        quiet(st, offlineLine) -> null
        st.saveFailed -> "Couldn't save, trying again…"
        st.dirty -> "Saving…"
        !st.canEdit -> "View only"
        else -> null
    }

    /** A save that keeps failing only because the device or server is out of reach, with the line under the header saying so. */
    fun quiet(st: EditorState, offlineLine: Boolean) = offlineLine && st.saveFailed && st.saveBlocked == null

    fun isError(st: EditorState, offlineLine: Boolean = false) = st.saveBlocked != null || (st.saveFailed && !offlineLine)
}

/**
 * One open note: loads it, saves typing a moment after it stops, and sends the `version` it was based on so the server
 * merges edits made elsewhere in the meantime. Pure Kotlin so it can be tested with a fake server.
 */
class NoteEditor(
    private val scope: CoroutineScope,
    noteId: String,
    private val load: suspend (String) -> Note,
    private val save: suspend (id: String, text: String, version: String) -> Note,
    private val debounceMs: Long = 700,
    private val retryMs: Long = 4000,
    private val saveType: suspend (id: String, typeId: String?) -> Note = { _, _ -> throw GnotesException("Types aren't available here") },
    private val saveProps: suspend (id: String, props: Map<String, JsonElement>) -> Note = { _, _ -> throw GnotesException("Properties aren't available here") },
    /** Set for a note that doesn't exist on the server yet: the editor opens empty at once and this runs in the background. */
    private val create: (suspend () -> Note)? = null,
    /** Told when typing starts or stops waiting on a save that keeps failing (feeds the offline line). */
    private val onWaiting: (Boolean) -> Unit = {},
    /** The copy of the note kept on this phone (text and the version it was read at), if there is one: shown at once, then refreshed. */
    private val cached: suspend (String) -> Note? = { null },
    /** Removes a note made here from the server for good (no trash, no toast); used by [discardIfUntouched]. */
    private val remove: suspend (String) -> Unit = {},
) {
    private val _state = MutableStateFlow(EditorState(id = noteId))
    private var noteId = noteId
    private var created = create == null
    /** True for a note made in this session; it stays so after a discard, because typing again makes the note afresh. */
    private val isNew = create != null
    /** Set by any change from the user (typing, an AI result, a type or property); an untouched new note is thrown away on leaving. */
    private var touched = false
    private var discarded = false
    private var creating = false
    val state: StateFlow<EditorState> = _state
    private var version = ""
    /** The server's text at [version]: what typing was based on. A save the server can't place is merged against it here. */
    private var baseText = ""
    private var versionRefused = false
    private var pending: Job? = null
    private val lock = Mutex()

    /** Makes the note on the server (once), keeping its id and version for the saves that follow. */
    private suspend fun ensureCreated() {
        if (created) return
        lock.withLock {
            if (created || discarded) return
            val n = create!!()
            noteId = n.id; version = n.version; created = true
            _state.update { it.copy(id = n.id, canEdit = n.canEdit, type = n.type ?: it.type) }
        }
    }

    suspend fun open() {
        if (create != null) {
            // A new note: no wait for the server. Typing is kept and saved once the note exists.
            _state.update { it.copy(loading = false, error = null, canEdit = true, revision = it.revision + 1) }
            startCreating()
            return
        }
        val copy = cached(noteId)
        if (copy != null) {
            // Opened before: show the last copy now, no waiting on the network. [version] stays the copy's own, so typing on top of it is
            // saved against the text it was written on and the server merges whatever happened since.
            version = copy.version; baseText = copy.text
            _state.update { it.copy(loading = false, error = null, canEdit = copy.canEdit, text = copy.text, revision = it.revision + 1, dirty = false, type = copy.type, properties = copy.properties) }
        } else _state.update { it.copy(loading = true, error = null) }
        try {
            val asked = propsEpoch
            val n0 = load(noteId)
            lock.withLock {
                // A property changed while this read was on its way: the read predates it, so keep what is on screen.
                val n = if (propsEpoch != asked || propsPending > 0) n0.copy(type = _state.value.type, properties = _state.value.properties) else n0
                if (copy != null && _state.value.dirty) {
                    // Typed while the refresh was on its way: leave text and version as a pair, the save merges on the server.
                    _state.update { it.copy(canEdit = n.canEdit, type = n.type, properties = n.properties) }
                } else {
                    version = n.version; baseText = n.text
                    _state.update {
                        if (copy != null && n.text == it.text) it.copy(canEdit = n.canEdit, type = n.type, properties = n.properties)
                        else it.copy(loading = false, canEdit = n.canEdit, text = n.text, revision = it.revision + 1, dirty = false, type = n.type, properties = n.properties)
                    }
                }
            }
        } catch (e: GnotesException) {
            // Offline with a copy on screen: carry on with it (the line under the header says why it may be old). Never invent an error.
            if (copy == null || e.unauthorized || e.status == 401 || e.status == 403 || e.status == 404) {
                if (copy != null && (e.status == 403 || e.status == 404)) _state.update { it.copy(saveBlocked = SaveBlock.Gone) }
                else _state.update { it.copy(loading = false, error = e.message) }
            }
        }
    }

    /** Makes the note on the server in the background, retrying until it exists (or the note is discarded). */
    private fun startCreating() {
        if (creating || created) return
        creating = true
        scope.launch {
            withContext(NonCancellable) {
                try {
                    while (!created && !discarded) {
                        try { ensureCreated() } catch (e: GnotesException) {
                            if (e.unauthorized || e.status == 401) { _state.update { it.copy(saveBlocked = SaveBlock.SignedOut) }; return@withContext }
                            _state.update { it.copy(saveFailed = true) }; report(); delay(retryMs)
                        }
                    }
                    if (created) {
                        _state.update { it.copy(saveFailed = false) }; report()
                        if (_state.value.dirty) schedule(0)
                    }
                } finally { creating = false }
            }
        }
    }

    private fun touch() {
        touched = true
        if (isNew && discarded) { discarded = false; startCreating() }
    }

    /**
     * Leaving a note that was made in this session and never touched (no typing, type or property): it is removed instead of left
     * as an empty note. Not yet on the server (offline) it is just dropped. A note that existed before, or one with any content, is kept.
     * After this the editor makes the note again if the user comes back and types. Returns true when something was discarded.
     */
    suspend fun discardIfUntouched(): Boolean {
        if (!isNew || touched || discarded) return false
        val st = _state.value
        if (st.text.isNotBlank() || st.dirty) return false
        return lock.withLock {
            if (touched || _state.value.text.isNotBlank()) return@withLock false
            pending?.cancel()
            discarded = true
            if (created) {
                val id = noteId
                try { remove(id) } catch (_: GnotesException) { /* leave it; an empty note is better than a lost one */ discarded = false; return@withLock false }
                created = false
                _state.update { it.copy(id = id) }
            }
            true
        }
    }

    fun edit(text: String) {
        if (!_state.value.canEdit || text == _state.value.text) return
        touch()
        _state.update { it.copy(text = text, dirty = true) }
        schedule(debounceMs)
    }

    /** Puts new text in the note from outside the keyboard (an AI result), shown at once and saved like typing. */
    fun replace(text: String) {
        if (!_state.value.canEdit || text == _state.value.text) return
        touch()
        _state.update { it.copy(text = text, dirty = true, revision = it.revision + 1) }
        schedule(debounceMs)
    }

    /**
     * Picks up edits made elsewhere (the web, another phone) while this note is open and untouched. Live co-editing needs a Loro
     * client (see android/docs/PARITY.md and docs/design/PARITY.md); until then a clean note re-reads itself on a timer. Never replaces text that has unsaved typing.
     */
    suspend fun poll() = lock.withLock {
        val cur = _state.value
        if (!created || cur.loading || cur.error != null || cur.dirty || pending?.isActive == true) return
        try {
            val asked = propsEpoch
            val n = load(noteId)
            // Type and properties are separate from the text: pick up changes from elsewhere unless one of ours is on its way
            // (or went out while this read was: it predates the change).
            if (propsPending == 0 && propsEpoch == asked && (n.type != _state.value.type || n.properties != _state.value.properties)) {
                _state.update { it.copy(type = n.type, properties = n.properties) }
            }
            if (n.version != version && !_state.value.dirty) {
                version = n.version; baseText = n.text
                if (n.text != _state.value.text) _state.update { it.copy(text = n.text, revision = it.revision + 1, canEdit = n.canEdit) }
            }
        } catch (_: GnotesException) { /* try again next tick */ }
    }

    private var propsPending = 0
    /** Counts our own property edits, so a read that started before one can tell it is out of date. */
    @Volatile private var propsEpoch = 0
    private val propsLock = Mutex()

    fun clearPropsError() = _state.update { it.copy(propsError = null) }

    /** Gives the note a type, or none with null. It shows at once; a refusal puts the note back as the server has it. */
    fun setType(typeId: String?, ref: TypeRef?) {
        if (!_state.value.canEdit || ref?.id == _state.value.type?.id) return
        touch()
        propsEpoch++
        _state.update { it.copy(type = ref, properties = if (ref == null) emptyList() else it.properties) }
        sendProps { saveType(noteId, typeId) }
    }

    /** Changes one property; the new value shows at once and goes to the server in order with the other changes. */
    fun setProperty(change: PropChange) {
        if (!_state.value.canEdit) return
        touch()
        propsEpoch++
        _state.update { st -> st.copy(properties = st.properties.map { if (it.id == change.shown.id) change.shown else it }) }
        sendProps { saveProps(noteId, mapOf(change.shown.id to change.send)) }
    }

    private fun sendProps(call: suspend () -> Note) {
        propsPending++
        scope.launch {
            withContext(NonCancellable) {
                propsLock.withLock {
                    try {
                        val n = call()
                        propsPending--
                        if (propsPending == 0) _state.update { it.copy(type = n.type, properties = n.properties) }
                    } catch (e: GnotesException) {
                        propsPending--
                        _state.update { it.copy(propsError = e.message ?: "Couldn't save that") }
                        if (propsPending == 0) try { val n = load(noteId); _state.update { it.copy(type = n.type, properties = n.properties) } } catch (_: GnotesException) {}
                    }
                }
            }
        }
    }

    /** Saves now (leaving the note, the app going to the background). */
    fun flush() { schedule(0) }

    /** Waits for a save that is under way or about to start (after [flush]); returns at once when there is none. */
    suspend fun settle() {
        // Offline or failing: the retry could take long; don't hold the next open hostage to it.
        if (_state.value.saveFailed) return
        pending?.join()
    }

    /** True while typing is waiting to be sent. */
    val unsaved: Boolean get() = _state.value.dirty

    private fun schedule(after: Long) {
        pending?.cancel()
        pending = scope.launch {
            delay(after)
            withContext(NonCancellable) { saveNow() }
        }
    }

    private var lastWaiting = false
    private fun report() {
        val w = _state.value.let { it.dirty && it.saveFailed }
        if (w != lastWaiting) { lastWaiting = w; onWaiting(w) }
    }

    private suspend fun saveNow() = lock.withLock {
        val sent = _state.value
        if (!sent.dirty) return
        if (!created) { startCreating(); return }  // the creating loop saves once the note exists
        try { saveOnce(sent) } finally { report() }
    }

    private suspend fun saveOnce(sent: EditorState) {
        try {
            val n = save(noteId, sent.text, version)
            version = n.version; baseText = n.text; versionRefused = false
            var rebased = false
            _state.update { cur ->
                if (cur.text == sent.text) {
                    // Nothing typed meanwhile: take the server's merge if edits from elsewhere came in.
                    if (n.text != sent.text) cur.copy(text = n.text, revision = cur.revision + 1, dirty = false, saveFailed = false, saveBlocked = null)
                    else cur.copy(dirty = false, saveFailed = false, saveBlocked = null)
                } else {
                    // Typed during the save. The server's text holds what we sent plus other writers' edits, and the next save is
                    // diffed against its version, so the text must hold those edits too or that save would delete them. Lay the
                    // typing (sent -> now) on top of the server's text. Still dirty: the typing is not saved yet.
                    val merged = TextMerge.merge(sent.text, cur.text, n.text)
                    rebased = merged != cur.text
                    cur.copy(text = merged, revision = if (rebased) cur.revision + 1 else cur.revision, saveFailed = false, saveBlocked = null)
                }
            }
        } catch (e: GnotesException) {
            // 400: the server doesn't know the version the typing was based on (a copy kept while offline, then the server was rebuilt
            // or the history trimmed). Read the note as it is now and lay the typing on top of it here: three-way, so nothing typed
            // and nothing from elsewhere is lost, and the next save is diffed against a version the server has. Once per save.
            if (e.status == 400 && !versionRefused) {
                versionRefused = true
                try {
                    val n = load(noteId)
                    val cur = _state.value
                    val merged = TextMerge.merge(baseText, cur.text, n.text)
                    version = n.version; baseText = n.text
                    _state.update { it.copy(text = merged, revision = if (merged != cur.text) it.revision + 1 else it.revision, saveFailed = false, type = n.type ?: it.type) }
                    schedule(0)
                    return
                } catch (_: GnotesException) { /* fall through: treated like any failed save */ }
            }
            // 401, 403 and 404 are answers, not hiccups: asking again changes nothing, so say so and stop (typing tries once more).
            val block = when { e.unauthorized || e.status == 401 -> SaveBlock.SignedOut; e.status == 403 || e.status == 404 -> SaveBlock.Gone; else -> null }
            if (block != null) _state.update { it.copy(saveFailed = false, saveBlocked = block) }
            else { _state.update { it.copy(saveFailed = true) }; schedule(retryMs) }
        }
    }
}
