package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.TaskItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.time.LocalDate

data class TasksState(val items: List<TaskItem> = emptyList(), val loaded: Boolean = false, val refreshing: Boolean = false, val error: String? = null)

/** Every checkbox in every note you can see (the server's task index), ticked and added through the app's own routes. */
class TasksRepository(
    private val tree: TreeRepository, private val today: () -> LocalDate = { LocalDate.now() },
    /** Called with the fresh task list after every load: the reminders hook in here. */
    var onLoaded: (List<TaskItem>) -> Unit = {},
) {
    private val _state = MutableStateFlow(TasksState())
    val state: StateFlow<TasksState> = _state

    fun reset() { _state.value = TasksState() }

    suspend fun refresh() {
        _state.update { it.copy(refreshing = true) }
        try {
            val items = tree.read { api, s -> api.tasks(s) }
            _state.value = TasksState(items, loaded = true)
            onLoaded(items)
        } catch (e: GnotesException) {
            _state.update { it.copy(refreshing = false, error = e.message) }
        }
    }

    fun dismissError() = _state.update { it.copy(error = null) }

    /**
     * Ticks or unticks [t]. The row changes at once; a failure (the line changed under it: 409) puts it back and reloads.
     * A repeating task stays open and moves to its next date, so it comes back from the server as `next`.
     */
    suspend fun setDone(t: TaskItem, done: Boolean): String? {
        _state.update { st -> st.copy(items = st.items.map { if (it.key == t.key) it.copy(done = done) else it }) }
        return try {
            val r = tree.read { api, s -> api.toggleTask(s, t, done, today().toString()) }
            if (r.next != null) refresh()
            r.next
        } catch (e: GnotesException) {
            _state.update { st -> st.copy(items = st.items.map { if (it.key == t.key) it.copy(done = !done) else it }, error = e.message) }
            refresh()
            null
        }
    }

    suspend fun add(text: String, due: String?, time: String?, repeat: String?) {
        tree.read { api, s -> api.addTask(s, text.trim(), due, if (due != null) time else null, if (due != null) repeat else null) }
        refresh()
    }
}
