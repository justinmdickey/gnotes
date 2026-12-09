package com.erisdor.gnotes.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.erisdor.gnotes.AppContainer
import com.erisdor.gnotes.data.GnotesException
import com.erisdor.gnotes.data.NoteEditor
import com.erisdor.gnotes.data.TreeState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class BrowseViewModel(private val c: AppContainer) : ViewModel() {
    val tree: StateFlow<TreeState> = c.tree.state

    fun refresh() { viewModelScope.launch { c.tree.refresh() } }
    fun dismissError() = c.tree.dismissError()

    /** Makes a note in [folder] and hands back its id, or reports the failure through [onError]. */
    fun newNote(folder: String?, onCreated: (String) -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            try { onCreated(c.tree.createNote(folder).id) } catch (e: GnotesException) { onError(e.message ?: "Couldn't make the note.") }
        }
    }

    fun newNotebook(name: String, parent: String?, onError: (String) -> Unit) {
        viewModelScope.launch {
            try { c.tree.createNotebook(name, parent) } catch (e: GnotesException) { onError(e.message ?: "Couldn't make the notebook.") }
        }
    }
}

class NoteViewModel(private val c: AppContainer, private val id: String) : ViewModel() {
    val editor = NoteEditor(c.appScope, id, load = { c.tree.load(it) }, save = { i, t, v -> c.tree.save(i, t, v) })
    val state get() = editor.state
    val trashError = MutableStateFlow<String?>(null)

    init { viewModelScope.launch { editor.open() } }

    fun retry() { viewModelScope.launch { editor.open() } }
    fun trash(onDone: () -> Unit) {
        editor.flush()
        viewModelScope.launch {
            try { c.tree.trash(id); onDone() } catch (e: GnotesException) { trashError.value = e.message }
        }
    }

    override fun onCleared() { editor.flush() }
}
