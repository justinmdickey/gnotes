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
import androidx.compose.ui.draw.clip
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
fun AskScreen(container: AppContainer, selectedNote: String?, account: @Composable () -> Unit = {}) {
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
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 16.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Scribe", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    if (turns.isNotEmpty()) IconButton(onClick = { chat.clear() }, enabled = !busy) { GIconView("newchat", desc = "New chat") }
                    IconButton(onClick = { nav.go(com.erisdor.gnotes.ui.nav.Routes.SEARCH) }) { GIconView("search", desc = "Search") }
                    account()
                }
                HorizontalDivider(color = Gnotes.colors.border)
            }
        }
        SyncLine()
        if (turns.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(Modifier.padding(GnotesTokens.Space.xl3), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md)) {
                    Box(Modifier.size(72.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Gnotes.colors.accentSoft), Alignment.Center) { GIconView("sparkle", tint = Gnotes.colors.accent, size = 32) }
                    Spacer(Modifier.height(GnotesTokens.Space.xs))
                    Text("Scribe", style = MaterialTheme.typography.titleLarge, fontWeight = androidx.compose.ui.text.font.FontWeight.ExtraBold)
                    Text("Scribe reads your notes to answer, and can add to them if you let it.", color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodyLarge, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    Spacer(Modifier.height(GnotesTokens.Space.xs))
                    for (e in listOf("Where is my garage note?", "What's due this week?", "Add milk to Groceries")) Pill(e, false) { chat.send(e) }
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
            Column {
                HorizontalDivider(color = Gnotes.colors.border)
                Row(Modifier.fillMaxWidth().padding(horizontal = GnotesTokens.Space.lg, vertical = GnotesTokens.Space.md).imePadding(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md)) {
                    val c = Gnotes.colors
                    androidx.compose.foundation.text.BasicTextField(
                        input, { input = it }, Modifier.weight(1f).heightIn(min = 44.dp).clip(RoundedCornerShape(22.dp)).background(c.entryBg).padding(horizontal = 16.dp, vertical = 11.dp),
                        maxLines = 4, textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.fg), cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accentBg),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send, capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences), keyboardActions = KeyboardActions(onSend = { send() }),
                    ) { inner ->
                        Box { if (input.isEmpty()) Text(if (turns.isEmpty()) "Ask or tell Scribe…" else "Ask a follow-up…", color = c.dimFg, style = MaterialTheme.typography.bodyLarge); inner() }
                    }
                    val can = input.isNotBlank() && !busy
                    Box(
                        Modifier.size(44.dp).clip(androidx.compose.foundation.shape.CircleShape).background(if (can) c.accentBg else c.buttonBg).clickable(enabled = can, onClick = ::send),
                        Alignment.Center,
                    ) { GIconView("send", tint = if (can) c.accentFg else c.dimFg, size = 20, desc = "Send") }
                }
            }
        }
    }
}

@Composable
private fun TurnView(index: Int, t: AskTurn, streaming: Boolean, openNote: (String) -> Unit, undo: (AskAction) -> Unit) {
    if (t.role == "user") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Surface(color = Gnotes.colors.accentSoft, shape = RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp), modifier = Modifier.widthIn(max = 300.dp)) {
                Text(t.text, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), color = Gnotes.colors.fg, style = MaterialTheme.typography.bodyLarge, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
            }
        }
        return
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            t.error != null -> Text(t.error, color = MaterialTheme.colorScheme.error)
            t.text.isBlank() && streaming && t.actions.isEmpty() -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Text(t.sources?.notes?.size?.takeIf { it > 0 }?.let { "Reading $it ${if (it == 1) "note" else "notes"}…" } ?: "Thinking…", color = Gnotes.colors.dimFg)
            }
            t.text.isNotBlank() -> MarkdownText(t.text)
            t.finished && t.sources?.notes.orEmpty().isNotEmpty() -> Text("Your notes don't seem to say. These came closest:", color = Gnotes.colors.dimFg)
            t.finished && t.actions.isEmpty() -> Text("Nothing in your notes matches that. Try asking another way.", color = Gnotes.colors.dimFg)
        }
        if (t.text.isNotBlank() && !streaming) Text("Written by AI from your notes. It can get things wrong.", color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodySmall)
        for (a in t.actions) ActionCard(a, openNote, undo)
        val notes = t.sources?.notes.orEmpty().let { all -> if (t.cited.isEmpty() || t.text.isBlank()) all else all.filter { it.n in t.cited } }
        for (n in notes) {
            Surface(color = Gnotes.colors.cardBg, shape = MaterialTheme.shapes.medium, border = androidx.compose.foundation.BorderStroke(1.dp, Gnotes.colors.border), modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable { openNote(n.note) }) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text("[${n.n}] " + n.title.ifBlank { "New note" }, style = MaterialTheme.typography.labelLarge, color = Gnotes.colors.accent)
                    val snip = n.snippet.joinToString("") { it.text }
                    if (snip.isNotBlank()) Text(snip, style = MaterialTheme.typography.bodySmall, color = Gnotes.colors.dimFg, maxLines = 2)
                }
            }
        }
    }
}

@Composable
private fun ActionCard(a: AskAction, openNote: (String) -> Unit, undo: (AskAction) -> Unit) {
    Surface(color = Gnotes.colors.viewBg, shape = MaterialTheme.shapes.medium, border = androidx.compose.foundation.BorderStroke(1.dp, Gnotes.colors.border), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GIconView(actionIcon(a.kind), tint = Gnotes.colors.dimFg, size = 20)
            Column(Modifier.weight(1f).clickable(enabled = !a.kind.startsWith("notebook_") && a.note.isNotBlank()) { openNote(a.note) }.padding(vertical = 6.dp)) {
                Text(a.title.ifBlank { "New note" }, style = MaterialTheme.typography.labelLarge)
                if (a.text.isNotBlank()) Text(a.text, style = MaterialTheme.typography.bodySmall, color = Gnotes.colors.dimFg, maxLines = 2)
            }
            GTextButton(onClick = { undo(a) }) { Text("Undo", color = Gnotes.colors.accent) }
        }
    }
}
