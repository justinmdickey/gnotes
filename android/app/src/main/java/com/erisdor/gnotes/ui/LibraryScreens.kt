package com.erisdor.gnotes.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.AppContainer
import com.erisdor.gnotes.data.GnotesException
import com.erisdor.gnotes.data.TrashLogic
import com.erisdor.gnotes.data.TreeLogic
import com.erisdor.gnotes.model.TagInfo
import com.erisdor.gnotes.model.TagNote
import com.erisdor.gnotes.model.TrashItem
import com.erisdor.gnotes.ui.nav.Routes
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SimpleScreen(title: String, actions: @Composable RowScope.() -> Unit = {}, content: @Composable () -> Unit) {
    val nav = LocalNavigator.current
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background, contentWindowInsets = WindowInsets(0),
        topBar = {
            Column {
                TopAppBar(
                    windowInsets = WindowInsets(0), colors = TopAppBarDefaults.topAppBarColors(containerColor = Gnotes.colors.headerbarBg),
                    navigationIcon = { IconButton(onClick = nav.back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                    title = { Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    actions = actions,
                )
                HorizontalDivider(color = Gnotes.colors.border)
            }
        },
    ) { pad -> Box(Modifier.padding(pad).fillMaxSize()) { content() } }
}

@Composable
fun TrashScreen(container: AppContainer) {
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<TrashItem>?>(null) }
    val haptics = rememberHaptics()
    var confirm by remember { mutableStateOf<TrashItem?>(null) }
    var confirmEmpty by remember { mutableStateOf(false) }
    suspend fun load() { try { items = container.tree.read { api, s -> api.trash(s) } } catch (e: GnotesException) { toast.show(e.message ?: "Couldn't load the trash", null, null); if (items == null) items = emptyList() } }
    LaunchedEffect(Unit) { load() }
    val now = remember { System.currentTimeMillis() }
    SimpleScreen("Trash", actions = { if (!items.isNullOrEmpty()) GTextButton(onClick = { confirmEmpty = true }) { Text("Empty trash", color = Gnotes.colors.destructive) } }) {
        val list = items
        when {
            list == null -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
            list.isEmpty() -> EmptyState("Trash is empty", "Deleted notes and notebooks stay here for 30 days.", GIcon["trash"])
            else -> LazyColumn {
                items(list, key = { it.resourceType + it.id }) { t ->
                    Row(rowMotion().fillMaxWidth().heightIn(min = 64.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Icon(if (t.resourceType == "notebook") FolderIcon else NoteIcon, null, tint = Gnotes.colors.dimFg, modifier = Modifier.size(24.dp))
                        Column(Modifier.weight(1f)) {
                            Text(TreeLogic.displayTitle(t.name), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(TrashLogic.label(t.purgeAt, now), color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodySmall)
                        }
                        GTextButton(onClick = { scope.launch { try { container.tree.change { api, s -> api.restore(s, t.resourceType, t.id) }; toast.show("“${TreeLogic.displayTitle(t.name)}” restored", null, null); load() } catch (e: GnotesException) { toast.show(e.message ?: "Couldn't restore that", null, null) } } }) { Text("Restore") }
                        IconButton(onClick = { confirm = t }) { GIconView("trash", tint = Gnotes.colors.destructive, desc = "Delete forever") }
                    }
                }
            }
        }
    }
    confirm?.let { t ->
        AlertDialog(
            onDismissRequest = { confirm = null }, title = { Text("Delete “${TreeLogic.displayTitle(t.name)}” forever?") }, text = { Text("It can't be restored.") },
            confirmButton = { GTextButton(onClick = { haptics.confirm(); confirm = null; scope.launch { try { container.tree.read { api, s -> api.deleteForever(s, t.resourceType, t.id) }; toast.show("“${TreeLogic.displayTitle(t.name)}” deleted forever", null, null); load() } catch (e: GnotesException) { toast.show(e.message ?: "Couldn't delete that", null, null) } } }) { Text("Delete forever", color = Gnotes.colors.destructive) } },
            dismissButton = { GTextButton(onClick = { confirm = null }, tone = Tone.Quiet) { Text("Cancel") } },
        )
    }
    if (confirmEmpty) AlertDialog(
        onDismissRequest = { confirmEmpty = false }, title = { Text("Empty trash?") }, text = { Text("All ${items?.size ?: 0} items in the trash will be deleted forever. This can't be undone.") },
        confirmButton = { GTextButton(onClick = { haptics.confirm(); confirmEmpty = false; scope.launch { try { container.tree.read { api, s -> api.emptyTrash(s) }; toast.show("Trash emptied", null, null); load() } catch (e: GnotesException) { toast.show(e.message ?: "Couldn't empty the trash", null, null) } } }) { Text("Empty trash", color = Gnotes.colors.destructive) } },
        dismissButton = { GTextButton(onClick = { confirmEmpty = false }, tone = Tone.Quiet) { Text("Cancel") } },
    )
}

@Composable
fun TagsScreen(container: AppContainer) {
    val nav = LocalNavigator.current
    var tags by remember { mutableStateOf<List<TagInfo>?>(null) }
    LaunchedEffect(Unit) { tags = try { container.tree.read { api, s -> api.tags(s) } } catch (e: GnotesException) { emptyList() } }
    SimpleScreen("Tags") {
        val list = tags
        when {
            list == null -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
            list.isEmpty() -> EmptyState("No tags yet", "Write #something in a note and it shows up here with its notes.", GIcon["tag"])
            else -> LazyColumn {
                items(list, key = { it.tag }) { t ->
                    Row(rowMotion().fillMaxWidth().clickable { nav.go(Routes.tag(t.tag)) }.heightIn(min = 52.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        GIconView("tag", tint = Gnotes.colors.accent)
                        Text(t.tag, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        Text("${t.count}", color = Gnotes.colors.dimFg)
                    }
                }
            }
        }
    }
}

@Composable
fun TagNotesScreen(container: AppContainer, tag: String, selectedNote: String?) {
    val nav = LocalNavigator.current
    var notes by remember { mutableStateOf<List<TagNote>?>(null) }
    LaunchedEffect(tag) { notes = try { container.tree.read { api, s -> api.tagNotes(s, tag) } } catch (e: GnotesException) { emptyList() } }
    SimpleScreen("#$tag") {
        val list = notes
        when {
            list == null -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
            list.isEmpty() -> EmptyState("No notes", "No note you can see holds #$tag.", GIcon["tag"])
            else -> LazyColumn {
                items(list, key = { it.id }) { n ->
                    Row(rowMotion().fillMaxWidth().clickable { nav.openNote(n.id) }.heightIn(min = 56.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Icon(NoteIcon, null, tint = Gnotes.colors.dimFg, modifier = Modifier.size(24.dp))
                        Text(TreeLogic.displayTitle(n.title), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
