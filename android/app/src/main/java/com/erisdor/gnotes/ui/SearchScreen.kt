package com.erisdor.gnotes.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.AppContainer
import com.erisdor.gnotes.data.GnotesException
import com.erisdor.gnotes.data.SearchLogic
import com.erisdor.gnotes.data.TreeLogic
import com.erisdor.gnotes.model.SearchResult
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

/**
 * One plain search box. Words and meaning are both searched behind it (meaning only when the server has Semantic Search) and the answers
 * are merged by [SearchLogic.combine]; there is no mode to pick.
 */
@Composable
fun SearchScreen(container: AppContainer, selectedNote: String? = null, asTab: Boolean = false, account: @Composable () -> Unit = {}) {
    val nav = LocalNavigator.current
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<SearchResult>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableStateOf(0) }
    var semantic by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        if (!asTab) focus.requestFocus()
        semantic = try { container.tree.read { api, s -> api.features(s) }.semanticSearch } catch (e: GnotesException) { false }
    }
    LaunchedEffect(query, semantic, retry) {
        error = null
        if (!SearchLogic.worthSearching(query)) { results = emptyList(); busy = false; return@LaunchedEffect }
        busy = true
        delay(250)                                           // wait for the typing to pause
        val q = query.trim()
        try {
            coroutineScope {
                val words = async { runCatching { container.tree.read { api, s -> api.search(s, q) } } }
                val meaning = async { if (semantic) runCatching { container.tree.read { api, s -> api.searchMeaning(s, q) } } else Result.success(emptyList()) }
                val w = words.await(); val m = meaning.await()
                // Only when both fail is it an error; a missing half (Semantic Search not ready, a 409) just gives the words.
                if (w.isFailure && m.isFailure) throw (w.exceptionOrNull() as? GnotesException ?: GnotesException("Couldn't search"))
                results = SearchLogic.combine(q, w.getOrDefault(emptyList()), m.getOrDefault(emptyList()))
            }
        } catch (e: GnotesException) { error = e.message; results = emptyList() }
        busy = false
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(start = if (asTab) 16.dp else 0.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!asTab) IconButton(onClick = nav.back, Modifier.size(48.dp)) { androidx.compose.material3.Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            SearchField(query, { query = it }, "Search", Modifier.weight(1f), focus)
            if (asTab) Box(Modifier.padding(start = 4.dp)) { account() }
        }
        Box(Modifier.fillMaxSize()) {
            when {
                !SearchLogic.worthSearching(query) -> {}
                error != null -> EmptyState("Couldn't search", error ?: "", GIcon["offline"], "Try again") { retry++ }
                results.isEmpty() && !busy -> EmptyState("No results")
                else -> LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                    items(results, key = { it.note + (it.file ?: "") + it.source }) { r -> ResultRow(r, r.note == selectedNote) { nav.openNote(r.note) } }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter), color = Gnotes.colors.accentBg, trackColor = Gnotes.colors.hairline)
        }
    }
}

/** One result: the title, one snippet line with the matched words brighter, and "similar" at the end when only meaning found it. */
@Composable
private fun ResultRow(r: SearchResult, selected: Boolean, onClick: () -> Unit) {
    val (text, hits) = SearchLogic.flatten(r.snippet)
    val fg = Gnotes.colors.fg
    val styled: AnnotatedString = buildAnnotatedString {
        append(text)
        hits.forEach { addStyle(SpanStyle(color = fg, fontWeight = FontWeight.Medium), it.first, it.last + 1) }
    }
    ListRow(TreeLogic.displayTitle(r.title), subtitle = styled, trailing = if (r.source == "meaning") "similar" else null, selected = selected, onClick = onClick)
}
