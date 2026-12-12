package com.erisdor.gnotes.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.data.EmojiList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A compact emoji picker: a search field over a grid of the phone's own emoji, found by name ("taco", "heart eyes"). Tapping one puts it at the caret. */
@Composable
fun EmojiSheet(onPick: (String) -> Unit, onDismiss: () -> Unit) {
    var all by remember { mutableStateOf<List<EmojiList.Emoji>?>(null) }
    LaunchedEffect(Unit) { all = withContext(Dispatchers.Default) { EmojiList.all } }
    var query by remember { mutableStateOf("") }
    val shown = remember(all, query) { all?.let { EmojiList.search(it, query) }.orEmpty() }
    GSheet(onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp).height(340.dp)) {
            OutlinedTextField(
                query, { query = it }, singleLine = true, placeholder = { Text("Search emoji") },
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Search emoji" },
            )
            Spacer(Modifier.height(8.dp))
            when {
                all == null -> Text("Loading…", color = Gnotes.colors.dimFg)
                shown.isEmpty() -> Text("No emoji match “$query”", color = Gnotes.colors.dimFg, modifier = Modifier.padding(8.dp))
                else -> LazyVerticalGrid(GridCells.Adaptive(44.dp), Modifier.fillMaxSize()) {
                    items(shown, key = { it.text }) { e ->
                        Box(
                            Modifier.size(44.dp).clickable(role = Role.Button) { onPick(e.text) }.semantics { contentDescription = e.name },
                            Alignment.Center,
                        ) { Text(e.text, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge.copy(fontSize = androidx.compose.ui.unit.TextUnit(26f, androidx.compose.ui.unit.TextUnitType.Sp))) }
                    }
                }
            }
        }
    }
}
