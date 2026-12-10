package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.NoteType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The note types you can see, kept in memory: asked for when a typed note opens or the picker does, and again after a change. */
class TypesRepository(private val fetch: suspend () -> List<NoteType>, private val starters: suspend () -> List<NoteType>,
    private val adder: suspend (NoteType, String, String, Boolean) -> Unit = { _, _, _, _ -> }) {
    private val _types = MutableStateFlow<List<NoteType>>(emptyList())
    val types: StateFlow<List<NoteType>> = _types
    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded
    private val lock = Mutex()

    fun byId(id: String?): NoteType? = if (id == null) null else _types.value.firstOrNull { it.id == id }

    suspend fun refresh() = lock.withLock {
        try { _types.value = fetch(); _loaded.value = true } catch (_: GnotesException) { /* keep what we had */ }
    }

    /** Makes the starter types (Book, Recipe, Plant) and reloads the list; throws what the server said when it can't. */
    suspend fun addStarters() { starters(); lock.withLock { _types.value = fetch(); _loaded.value = true } }

    /** Adds a property to [type] and reloads; throws what the server said when it can't. */
    suspend fun addProperty(type: NoteType, name: String, kind: String, multi: Boolean) {
        adder(type, name, kind, multi); lock.withLock { _types.value = fetch(); _loaded.value = true }
    }

    fun reset() { _types.value = emptyList(); _loaded.value = false }
}
