package com.erisdor.gnotes.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.erisdor.gnotes.model.SearchResult

/**
 * What the search box holds: the words typed, the answers and whether Semantic Search is there. It lives in a ViewModel, so turning the
 * phone (which makes a new screen) keeps all of it, and the answers are not asked for again when they are already here.
 */
class SearchModel : ViewModel() {
    var query by mutableStateOf("")
    var results by mutableStateOf<List<SearchResult>>(emptyList())
    var semantic by mutableStateOf(false)
    /** Whether [semantic] has been asked of the server yet. */
    var semanticKnown = false
    /** The question [results] answers, so the same one is not asked twice. */
    private var answered: String? = null

    private fun key(q: String, semantic: Boolean, retry: Int) = "$semantic|$retry|${q.trim()}"

    fun isAnswered(q: String, semantic: Boolean, retry: Int) = answered == key(q, semantic, retry)

    fun answer(q: String, semantic: Boolean, retry: Int, list: List<SearchResult>) { results = list; answered = key(q, semantic, retry) }

    /** Back to an empty box (a search page that was closed). */
    fun clear() { query = ""; results = emptyList(); answered = null }
}
