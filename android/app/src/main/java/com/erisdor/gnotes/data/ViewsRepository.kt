package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.SavedView
import com.erisdor.gnotes.model.ViewQuery
import com.erisdor.gnotes.model.ViewRun
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonObject

/** The server calls a view needs; [AppContainer] wires them to the signed-in session. */
interface ViewsRemote {
    suspend fun list(): List<SavedView>
    suspend fun create(name: String, query: ViewQuery, layout: JsonObject): SavedView
    suspend fun update(id: String, name: String?, query: ViewQuery?, layout: JsonObject?): SavedView
    suspend fun delete(id: String)
    suspend fun run(query: ViewQuery, limit: Int, offset: Int): ViewRun
}

data class ViewsState(val list: List<SavedView> = emptyList(), val loaded: Boolean = false)

/** What you changed in a view and haven't saved: kept while you open a note from it and come back. */
data class ViewDraft(val query: ViewQuery, val layout: JsonObject)

/**
 * The saved views, kept in memory: asked for when the Notes list shows and when a view opens or changes (the phone has no live
 * connection, so it refetches on those moments). Views need a connection; nothing here is stored on the device.
 */
class ViewsRepository(private val remote: ViewsRemote) {
    private val _state = MutableStateFlow(ViewsState())
    val state: StateFlow<ViewsState> = _state
    private val drafts = HashMap<String, ViewDraft>()

    fun byId(id: String): SavedView? = _state.value.list.firstOrNull { it.id == id }

    /** Throws what the server said when it can't; the list stays as it was. */
    suspend fun refresh() {
        val l = remote.list()
        _state.value = ViewsState(l.sortedBy { it.position }, true)
    }

    suspend fun create(name: String, query: ViewQuery, layout: JsonObject): SavedView {
        val v = remote.create(name.trim(), query, layout)
        _state.update { ViewsState((it.list + v).sortedBy { x -> x.position }, true) }
        drafts.remove("new")
        return v
    }

    suspend fun update(id: String, name: String? = null, query: ViewQuery? = null, layout: JsonObject? = null): SavedView {
        val v = remote.update(id, name?.trim(), query, layout)
        _state.update { st -> st.copy(list = st.list.map { if (it.id == id) v.copy(count = it.count) else it }) }
        if (query != null || layout != null) drafts.remove(id)
        return v
    }

    suspend fun delete(id: String) {
        remote.delete(id)
        drafts.remove(id)
        _state.update { st -> st.copy(list = st.list.filterNot { it.id == id }) }
    }

    suspend fun run(query: ViewQuery, limit: Int = 200, offset: Int = 0): ViewRun = remote.run(query, limit, offset)

    fun draft(id: String): ViewDraft? = drafts[id]
    fun keepDraft(id: String, d: ViewDraft?) { if (d == null) drafts.remove(id) else drafts[id] = d }

    fun reset() { _state.value = ViewsState(); drafts.clear() }
}
