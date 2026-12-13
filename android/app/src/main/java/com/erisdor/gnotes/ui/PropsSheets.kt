package com.erisdor.gnotes.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.AppContainer
import com.erisdor.gnotes.data.GnotesException
import com.erisdor.gnotes.data.LinkRef
import com.erisdor.gnotes.data.PropsLogic
import com.erisdor.gnotes.model.NoteType
import com.erisdor.gnotes.model.Notebook
import kotlinx.coroutines.launch

/**
 * "Note type": No type and your types as a list of radio rows, Add starter types when you have none, and, for the owner of the
 * notebook the note is in, a box that makes new notes there start as this type. Use applies both.
 */
@Composable
fun TypePickerSheet(
    container: AppContainer, currentId: String?, notebook: Notebook?, isOwner: Boolean, onUse: (NoteType?) -> Unit, onDismiss: () -> Unit,
) {
    val c = Gnotes.colors
    val all by container.types.types.collectAsState()
    val loaded by container.types.loaded.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { container.types.refresh() }
    val list = remember(all, currentId) { PropsLogic.pickable(all, currentId) }
    var choice by remember { mutableStateOf(currentId) }
    val chosen = list.firstOrNull { it.id == choice }
    val canDefault = isOwner && notebook != null && notebook.role == "owner" && chosen != null
    val defaultNow = chosen != null && notebook?.defaultTypeId == chosen.id
    var asDefault by remember(choice) { mutableStateOf<Boolean?>(null) }
    val wantDefault = asDefault ?: defaultNow
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val starters = remember(all) { listOf("Book", "Recipe", "Plant").any { n -> all.any { it.mine && !it.deleted && it.name == n } } }
    val unchanged = choice == currentId && wantDefault == defaultNow

    GSheet(onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text("Note type", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(8.dp))
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                TypeRow(null, "No type", "A plain note, as now", choice == null) { choice = null }
                list.forEach { t -> TypeRow(t.icon, t.name, PropsLogic.propSummary(t), choice == t.id) { choice = t.id } }
                if (!loaded && list.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 12.dp))
            }
            if (isOwner && loaded && !starters) {
                GTextButton(enabled = !busy, onClick = {
                    busy = true; error = null
                    scope.launch { try { container.types.addStarters() } catch (e: GnotesException) { error = e.message } finally { busy = false } }
                }) { GIconView("plus", tint = c.accent, size = 16); Spacer(Modifier.width(6.dp)); Text("Add starter types") }
            }
            if (canDefault && notebook != null && chosen != null) {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Checkbox) { asDefault = !wantDefault }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(wantDefault, null, Modifier.padding(end = 12.dp))
                    Spacer(Modifier.width(2.dp)); Text("New notes in ${notebook.name} start as a ${chosen.name}", style = MaterialTheme.typography.bodyMedium)
                }
            }
            error?.let { Text(it, color = c.destructive, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 4.dp)) }
            val hint = buildString {
                append("The note's text stays as it is.")
                if (chosen != null && choice != currentId) append(" ${chosen.name} adds ${chosen.properties.size} empty ${if (chosen.properties.size == 1) "property" else "properties"} above it.")
            }
            Text(hint, color = c.dimFg, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                GTextButton(onClick = onDismiss, tone = Tone.Quiet) { Text("Cancel") }
                Button(enabled = !unchanged && !busy, colors = ButtonDefaults.buttonColors(disabledContainerColor = c.buttonBg, disabledContentColor = c.dimFg), onClick = {
                    scope.launch {
                        if (canDefault && notebook != null && chosen != null && wantDefault != defaultNow) {
                            busy = true
                            try { container.tree.change { api, s -> api.setDefaultType(s, notebook.id, if (wantDefault) chosen.id else null) } }
                            catch (e: GnotesException) { error = e.message; busy = false; return@launch }
                            busy = false
                        }
                        if (choice != currentId) onUse(chosen)
                        onDismiss()
                    }
                }) { Text(if (chosen == null) "Use no type" else "Use ${chosen.name}") }
            }
        }
    }
}

@Composable
private fun TypeRow(icon: String?, name: String, sub: String, selected: Boolean, onClick: () -> Unit) {
    val c = Gnotes.colors
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.RadioButton, onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick = null)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (icon != null) GIconView(typeIconName(icon), tint = c.accent, size = 16)
                Text(name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            }
            if (sub.isNotEmpty()) Text(sub, color = c.dimFg, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Pick a note for a link property: your notes by title, never this note or one already linked. */
@Composable
fun LinkPickerSheet(container: AppContainer, selfId: String, taken: Set<String>, onPick: (LinkRef) -> Unit, onDismiss: () -> Unit) {
    val tree by container.tree.state.collectAsState()
    var q by remember { mutableStateOf("") }
    val rows = remember(tree.notes, q) { PropsLogic.linkCandidates(tree.notes.map { it.id to it.title }, selfId, taken, q) }
    GSheet(onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text("Link a note", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(12.dp))
            SearchField(q, { q = it }, "Search notes")
            Spacer(Modifier.height(8.dp))
            if (rows.isEmpty()) Text("No note matches.", color = Gnotes.colors.dimFg, modifier = Modifier.padding(vertical = 12.dp))
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(rows, key = { it.first }) { (id, title) ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button) { onPick(LinkRef(id, title)); onDismiss() }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        GIconView("note", tint = Gnotes.colors.dimFg)
                        Text(title.ifBlank { "New Note" }, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
