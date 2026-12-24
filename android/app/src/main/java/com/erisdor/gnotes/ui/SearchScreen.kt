package com.erisdor.gnotes.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
    // The box and its answers outlive the screen's own state: turning the phone rebuilds the screen, and the search must still be there.
    val model: SearchModel = androidx.lifecycle.viewmodel.compose.viewModel(key = if (asTab) "search-tab" else "search-page")
    val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
    // A search page that is closed is forgotten; one that is only being turned (a configuration change) is kept.
    DisposableEffect(model) { onDispose { if (!asTab && activity?.isChangingConfigurations != true) model.clear() } }
    val query = model.query
    val results = model.results
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by rememberSaveable { mutableStateOf(0) }
    val semantic = model.semantic
    val focus = remember { FocusRequester() }
    val tree by container.tree.state.collectAsState()
    val books = remember(tree) { val n = tree.notebooks.associate { it.id to it.name }; tree.notes.associate { it.id to (n[it.notebookId] ?: "") } }

    LaunchedEffect(Unit) {
        if (!asTab) focus.requestFocus()
        if (!model.semanticKnown) {
            model.semantic = try { container.tree.read { api, s -> api.features(s) }.semanticSearch } catch (e: GnotesException) { false }
            model.semanticKnown = true
        }
    }
    LaunchedEffect(query, semantic, retry) {
        error = null
        if (!SearchLogic.worthSearching(query)) { model.answer(query, semantic, retry, emptyList()); busy = false; return@LaunchedEffect }
        if (model.isAnswered(query, semantic, retry)) { busy = false; return@LaunchedEffect }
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
                model.answer(query, semantic, retry, SearchLogic.combine(q, w.getOrDefault(emptyList()), m.getOrDefault(emptyList())))
            }
        } catch (e: GnotesException) { error = e.message; model.results = emptyList() }
        busy = false
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(start = if (asTab) 16.dp else 0.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!asTab) IconButton(onClick = nav.back, Modifier.size(48.dp)) { androidx.compose.material3.Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            SearchField(query, { model.query = it }, "Search", Modifier.weight(1f), focus)
            if (asTab) Box(Modifier.padding(start = 4.dp)) { account() }
        }
        if (asTab) SyncLine()
        Box(Modifier.fillMaxSize()) {
            when {
                !SearchLogic.worthSearching(query) -> {}
                error != null -> EmptyState("Couldn't search", error ?: "", GIcon["offline"], "Try again") { retry++ }
                results.isEmpty() && !busy -> EmptyState("No results")
                else -> LazyColumn(contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)) {
                    itemsIndexed(results, key = { _, it -> it.note + (it.file ?: "") + it.source }) { i, r -> ResultRow(r, books[r.note].orEmpty(), r.note == selectedNote, i, results.size, rowMotion()) { container.findHint[r.note] = query.trim(); nav.openNote(r.note) } }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter), color = Gnotes.colors.accentBg, trackColor = Gnotes.colors.hairline)
        }
    }
}

/** One result: the title, then a muted line with the matching words in the text (highlighted a little) and the notebook; "similar" at the end when only meaning found it. */
@Composable
private fun ResultRow(r: SearchResult, notebook: String, selected: Boolean, index: Int, count: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val title = TreeLogic.displayTitle(r.title)
    val (raw, hits) = SearchLogic.flatten(r.snippet).let { SearchLogic.plain(it.first, it.second) }
    // A snippet that is just the title again says nothing.
    val repeat = raw.trim().trimStart('#', ' ').equals(title.trim(), ignoreCase = true)
    val fg = Gnotes.colors.fg
    val prefix = if (notebook.isNotEmpty()) "$notebook  \u00b7  " else ""
    val styled: AnnotatedString = buildAnnotatedString {
        append(prefix)
        if (!repeat) {
            val body = raw.trim(); val lead = raw.length - raw.trimStart().length
            append(body)
            hits.forEach { h -> val x = (h.first - lead).coerceAtLeast(0); val y = (h.last + 1 - lead).coerceAtMost(body.length); if (y > x) addStyle(SpanStyle(color = fg.copy(alpha = 0.85f), fontWeight = FontWeight.Medium), prefix.length + x, prefix.length + y) }
        } else if (prefix.isNotEmpty()) { /* just the notebook */ }
    }
    ListRow(title, modifier, subtitle = AnnotatedString(styled.text.removeSuffix("  \u00b7  "), styled.spanStyles).takeIf { it.isNotEmpty() }, trailing = if (r.source == "meaning") "similar" else null, selected = selected, index = index, count = count, onClick = onClick)
}
