package com.erisdor.gnotes.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.AppContainer
import com.erisdor.gnotes.data.GnotesException
import com.erisdor.gnotes.data.SearchLogic
import com.erisdor.gnotes.data.TreeLogic
import com.erisdor.gnotes.model.SearchResult
import kotlinx.coroutines.delay

@Composable
fun SearchScreen(container: AppContainer, selectedNote: String? = null) {
    val nav = LocalNavigator.current
    var query by rememberSaveable { mutableStateOf("") }
    var meaning by rememberSaveable { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<SearchResult>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var semantic by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        focus.requestFocus()
        semantic = try { container.tree.read { api, s -> api.features(s) }.semanticSearch } catch (e: GnotesException) { false }
    }
    LaunchedEffect(query, meaning) {
        error = null
        if (!SearchLogic.worthSearching(query)) { results = emptyList(); busy = false; return@LaunchedEffect }
        busy = true
        delay(250)                                           // wait for the typing to pause
        try {
            val words = container.tree.read { api, s -> api.search(s, query.trim()) }
            results = if (meaning) SearchLogic.merge(words, container.tree.read { api, s -> api.searchMeaning(s, query.trim()) }) else words
        } catch (e: GnotesException) { error = e.message; results = emptyList() }
        busy = false
    }

    Column(Modifier.fillMaxSize()) {
        Surface(color = Gnotes.colors.headerbarBg) {
            Column {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = nav.back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                    OutlinedTextField(
                        query, { query = it }, Modifier.weight(1f).focusRequester(focus), singleLine = true,
                        placeholder = { Text(if (meaning) "Search by meaning" else "Search notes") },
                        trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, "Clear") } },
                        shape = MaterialTheme.shapes.extraLarge,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                if (semantic) Row(Modifier.padding(start = 16.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!meaning, { meaning = false }, label = { Text("Words") })
                    FilterChip(meaning, { meaning = true }, label = { Text("Words + meaning") })
                }
                HorizontalDivider(color = Gnotes.colors.border)
            }
        }
        Box(Modifier.fillMaxSize()) {
            when {
                !SearchLogic.worthSearching(query) -> EmptyState("Search your notes", "Type a word or two. Titles and text are searched.", GIcon["search"])
                error != null -> EmptyState("Search failed", error ?: "", GIcon["search"])
                results.isEmpty() && !busy -> EmptyState("No matches", "Nothing found for “${query.trim()}”.", GIcon["search"])
                else -> LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                    items(results, key = { it.note + (it.file ?: "") + it.source }) { r -> ResultRow(r, r.note == selectedNote) { nav.openNote(r.note) } }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
        }
    }
}

@Composable
private fun ResultRow(r: SearchResult, selected: Boolean, onClick: () -> Unit) {
    val (text, hits) = SearchLogic.flatten(r.snippet)
    val hitColor = Gnotes.colors.accent
    val styled: AnnotatedString = buildAnnotatedString {
        append(text)
        hits.forEach { addStyle(SpanStyle(color = hitColor, fontWeight = FontWeight.Bold), it.first, it.last + 1) }
    }
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(TreeLogic.displayTitle(r.title), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false))
            if (r.source == "meaning") Text("similar", color = Gnotes.colors.dimFg, style = MaterialTheme.typography.labelSmall)
        }
        if (text.isNotBlank()) Text(styled, color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}
