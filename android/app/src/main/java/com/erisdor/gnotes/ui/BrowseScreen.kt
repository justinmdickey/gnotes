package com.erisdor.gnotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.BuildConfig
import com.erisdor.gnotes.data.TreeLogic
import com.erisdor.gnotes.update.UpdateManager
import com.erisdor.gnotes.update.UpdateState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowseScreen(
    vm: BrowseViewModel, folder: String?, displayName: String, baseUrl: String,
    onBack: () -> Unit, onOpenFolder: (String) -> Unit, onOpenNote: (String) -> Unit, onSignOut: () -> Unit,
    updates: UpdateManager,
) {
    val tree by vm.tree.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.refresh() }          // show what we have, refresh behind it
    LaunchedEffect(tree.error) { tree.error?.let { snackbar.showSnackbar(it); vm.dismissError() } }

    val crumbs = TreeLogic.crumbs(tree.notebooks, folder)
    val folders = TreeLogic.folders(tree.notebooks, folder)
    val notes = TreeLogic.notes(tree.notes, folder)
    var menu by remember { mutableStateOf(false) }
    var newBook by remember { mutableStateOf(false) }
    var showUpdates by remember { mutableStateOf(false) }
    val updateState by updates.state.collectAsState()
    val title = crumbs.lastOrNull()?.name ?: "Notes"

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0),
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Gnotes.colors.headerbarBg),
                navigationIcon = {
                    if (folder != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                title = {
                    Column {
                        Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (crumbs.isNotEmpty()) {
                            Text(
                                (listOf("Notes") + crumbs.dropLast(1).map { it.name }).joinToString(" › "),
                                color = Gnotes.colors.accent, style = MaterialTheme.typography.bodySmall,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                actions = {
                    TextButton(onClick = { newBook = true }) { Text("New notebook", color = Gnotes.colors.accent) }
                    Box {
                        Avatar(displayName, onClick = { menu = true })
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Column { Text(displayName); Text(baseUrl, style = MaterialTheme.typography.bodySmall, color = Gnotes.colors.dimFg) } }, onClick = { menu = false }, enabled = false)
                            DropdownMenuItem(
                                text = { Text(if (updateState is UpdateState.Available) "Update available" else "Check for updates") },
                                onClick = { menu = false; showUpdates = true; updates.checkNow() },
                            )
                            DropdownMenuItem(text = { Text("Sign out") }, onClick = { menu = false; onSignOut() })
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                },
            )
            HorizontalDivider(color = Gnotes.colors.border)
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { vm.newNote(folder, onCreated = onOpenNote, onError = { /* shown by the snackbar below */ }) },
                containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary,
            ) { Icon(Icons.Filled.Add, "New note") }
        },
    ) { pad ->
        PullToRefreshBox(isRefreshing = tree.refreshing, onRefresh = vm::refresh, modifier = Modifier.padding(pad).fillMaxSize()) {
            if (!tree.loaded && tree.refreshing) {
                Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
            } else if (folders.isEmpty() && notes.isEmpty()) {
                EmptyState(if (folder == null) "No notes yet" else "Nothing in here yet", "Tap + to write a note.")
            } else {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 88.dp)) {
                    items(folders, key = { "f" + it.id }) { nb ->
                        FolderRow(nb.name, TreeLogic.noteCount(tree.notes, tree.notebooks, nb.id), shared = nb.owner.isNotEmpty() && nb.owner != displayName) {
                            onOpenFolder(nb.id)
                        }
                    }
                    if (folders.isNotEmpty() && notes.isNotEmpty()) item { HorizontalDivider(Modifier.padding(vertical = 4.dp), color = Gnotes.colors.border) }
                    items(notes, key = { "n" + it.id }) { n ->
                        NoteRow(TreeLogic.displayTitle(n.title), n.preview, n.pinned, shared = n.owner.isNotEmpty() && n.owner != displayName) { onOpenNote(n.id) }
                    }
                }
            }
        }
    }

    if (showUpdates) UpdateDialog(updates, onDismiss = { showUpdates = false })

    if (newBook) NameDialog("New notebook", onDismiss = { newBook = false }) { name ->
        newBook = false
        vm.newNotebook(name, folder, onError = { })
    }
}

@Composable
private fun Avatar(name: String, onClick: () -> Unit) {
    Box(
        Modifier.size(40.dp).clip(CircleShape).background(Gnotes.colors.accentBg).clickable(onClick = onClick),
        Alignment.Center,
    ) { Text(name.firstOrNull()?.uppercase() ?: "?", color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.titleMedium) }
}

@Composable
private fun FolderRow(name: String, count: Int, shared: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(FolderIcon, null, tint = Gnotes.colors.accent, modifier = Modifier.size(24.dp))
        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (shared) Text("Shared", color = Gnotes.colors.shared, style = MaterialTheme.typography.bodySmall)
        Text("$count", color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodyMedium)
        Icon(ChevronIcon, null, tint = Gnotes.colors.dimFg, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun NoteRow(title: String, preview: String, pinned: Boolean, shared: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(NoteIcon, null, tint = Gnotes.colors.dimFg, modifier = Modifier.size(24.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (preview.isNotBlank()) Text(preview, color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (shared) Text("Shared", color = Gnotes.colors.shared, style = MaterialTheme.typography.bodySmall)
        if (pinned) Text("Pinned", color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun EmptyState(title: String, body: String) {
    Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Icon(NoteIcon, null, tint = Gnotes.colors.dimFg, modifier = Modifier.size(64.dp))
        Spacer(Modifier.height(12.dp))
        Text(title, style = MaterialTheme.typography.titleLarge)
        Text(body, color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun NameDialog(title: String, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = { OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") }) },
        confirmButton = { TextButton(onClick = { onOk(name) }, enabled = name.isNotBlank()) { Text("Create") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
