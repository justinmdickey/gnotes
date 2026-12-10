package com.erisdor.gnotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.AppContainer
import com.erisdor.gnotes.data.AskTurn
import com.erisdor.gnotes.model.AskAction
import kotlinx.coroutines.launch

/** What a Scribe change is called on the card: the icon the web uses for it. */
internal fun actionIcon(kind: String) = when (kind) {
    "created" -> "note"; "appended" -> "plus"; "task_added" -> "checklist"; "task_done" -> "check"; "replaced" -> "rename"
    "moved" -> "move"; "trashed" -> "trash"; "notebook_created" -> "newfolder"; "notebook_renamed" -> "rename"; "notebook_moved" -> "move"
    else -> "sparkle"
}

/** The Scribe tab: ask about your notes, and let it add to them, with a card and an Undo for everything it changes. */
@Composable
fun AskScreen(container: AppContainer, selectedNote: String?) {
    val nav = LocalNavigator.current
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    val chat = container.askChat
    val turns by chat.turns.collectAsState()
    val busy by chat.busy.collectAsState()
    var input by rememberSaveable { mutableStateOf("") }
    val list = rememberLazyListState()
    LaunchedEffect(turns.size, turns.lastOrNull()?.text) { if (turns.isNotEmpty()) list.animateScrollToItem(turns.size - 1) }
    fun send() { if (input.isNotBlank() && !busy) { chat.send(input); input = "" } }

    Column(Modifier.fillMaxSize()) {
        Surface(color = Gnotes.colors.headerbarBg) {
            Column {
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Scribe", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    IconButton(onClick = { nav.go(com.erisdor.gnotes.ui.nav.Routes.SEARCH) }) { GIconView("search", desc = "Find by meaning") }
                    if (turns.isNotEmpty()) IconButton(onClick = { chat.clear() }, enabled = !busy) { GIconView("newchat", desc = "New chat") }
                }
                HorizontalDivider(color = Gnotes.colors.border)
            }
        }
        if (turns.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    GIconView("sparkle", tint = Gnotes.colors.accent, size = 40)
                    Text("Ask about your notes", style = MaterialTheme.typography.titleMedium)
                    Text("Scribe searches and reads your notes to answer. Depending on your setting it can also add to them.", color = Gnotes.colors.dimFg)
                    for (e in listOf("Where is my garage note?", "What's due this week?", "Add milk to Groceries")) {
                        SuggestionChip(onClick = { chat.send(e) }, label = { Text(e) })
                    }
                }
            }
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(turns.size) { i -> TurnView(i, turns[i], busy && i == turns.lastIndex, nav.openNote) { a ->
                    scope.launch { chat.undoAction(i, a)?.let { toast.show(it, null, null) } }
                } }
            }
        }
        Surface(color = Gnotes.colors.headerbarBg) {
            Row(Modifier.fillMaxWidth().padding(8.dp).imePadding(), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    input, { input = it }, Modifier.weight(1f), placeholder = { Text("Ask Scribe") }, maxLines = 4,
                    shape = MaterialTheme.shapes.extraLarge,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { send() }),
                )
                IconButton(onClick = ::send, enabled = input.isNotBlank() && !busy) { GIconView("send", tint = if (input.isNotBlank() && !busy) Gnotes.colors.accent else Gnotes.colors.dimFg, desc = "Send") }
            }
        }
    }
}

@Composable
private fun TurnView(index: Int, t: AskTurn, streaming: Boolean, openNote: (String) -> Unit, undo: (AskAction) -> Unit) {
    if (t.role == "user") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Surface(color = Gnotes.colors.accentBg, shape = RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp), modifier = Modifier.widthIn(max = 300.dp)) {
                Text(t.text, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), color = androidx.compose.ui.graphics.Color.White)
            }
        }
        return
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            t.error != null -> Text(t.error, color = MaterialTheme.colorScheme.error)
            t.text.isBlank() && streaming && t.actions.isEmpty() -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Text(if (t.sources == null) "Looking through your notes…" else "Writing…", color = Gnotes.colors.dimFg)
            }
            t.text.isNotBlank() -> Text(t.text, style = MaterialTheme.typography.bodyLarge)
            t.finished && t.sources?.notes.orEmpty().isNotEmpty() -> Text("Your notes don't seem to say. These came closest:", color = Gnotes.colors.dimFg)
            t.finished && t.actions.isEmpty() -> Text("Nothing in your notes matches that. Try asking another way.", color = Gnotes.colors.dimFg)
        }
        for (a in t.actions) ActionCard(a, openNote, undo)
        val notes = t.sources?.notes.orEmpty().let { all -> if (t.cited.isEmpty() || t.text.isBlank()) all else all.filter { it.n in t.cited } }
        for (n in notes) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().clickable { openNote(n.note) }) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text("[${n.n}] " + n.title.ifBlank { "Untitled" }, style = MaterialTheme.typography.labelLarge, color = Gnotes.colors.accent)
                    val snip = n.snippet.joinToString("") { it.text }
                    if (snip.isNotBlank()) Text(snip, style = MaterialTheme.typography.bodySmall, color = Gnotes.colors.dimFg, maxLines = 2)
                }
            }
        }
    }
}

@Composable
private fun ActionCard(a: AskAction, openNote: (String) -> Unit, undo: (AskAction) -> Unit) {
    Surface(color = Gnotes.colors.shared.copy(alpha = 0.2f), shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GIconView(actionIcon(a.kind), size = 20)
            Column(Modifier.weight(1f).clickable(enabled = !a.kind.startsWith("notebook_") && a.note.isNotBlank()) { openNote(a.note) }.padding(vertical = 6.dp)) {
                Text(a.title.ifBlank { "New note" }, style = MaterialTheme.typography.labelLarge)
                if (a.text.isNotBlank()) Text(a.text, style = MaterialTheme.typography.bodySmall, color = Gnotes.colors.dimFg, maxLines = 2)
            }
            TextButton(onClick = { undo(a) }) { Text("Undo") }
        }
    }
}
