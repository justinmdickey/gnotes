package com.erisdor.gnotes.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.AppContainer
import com.erisdor.gnotes.data.NoteGroups
import com.erisdor.gnotes.data.TreeLogic
import com.erisdor.gnotes.model.NoteSummary
import com.erisdor.gnotes.model.Notebook
import com.erisdor.gnotes.ui.nav.Routes
import com.erisdor.gnotes.update.UpdateManager
import kotlinx.coroutines.launch
import java.time.LocalDate

/** Which list a [NoteListScreen] shows. */
sealed interface Place {
    data class Folder(val id: String?) : Place
    data object Recent : Place
    data object SharedWithYou : Place
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoteListScreen(
    container: AppContainer, place: Place, displayName: String, baseUrl: String, updates: UpdateManager,
    onSignOut: () -> Unit, selectedNote: String? = null,
) {
    val nav = LocalNavigator.current
    val ops = LocalOps.current
    val toast = LocalToast.current
    val tree by container.tree.state.collectAsState()
    val scope = rememberCoroutineScope()
    val pulling = rememberPulling()
    LaunchedEffect(Unit) { container.tree.refresh(); container.foregroundRefresh.mark() }          // show what we have, refresh behind it
    RefreshOnForeground(container)
    val views by container.views.state.collectAsState()
    val allTypes by container.types.types.collectAsState()
    var viewsOffline by remember { mutableStateOf(false) }
    // Views and types are only asked for on the root list, where the Views group is.
    LaunchedEffect(place) {
        if (place is Place.Folder && place.id == null) {
            try { container.types.refresh(); container.views.refresh(); viewsOffline = false } catch (_: com.erisdor.gnotes.data.GnotesException) { viewsOffline = true }
        }
    }
    var fabMenu by remember { mutableStateOf(false) }
    var addingTask by remember { mutableStateOf(false) }
    LaunchedEffect(tree.error) { tree.error?.let { toast.show(it, null, null); container.tree.dismissError() } }

    val today = remember { LocalDate.now() }
    val folder = (place as? Place.Folder)?.id
    val crumbs = TreeLogic.crumbs(tree.notebooks, folder)
    val folders = if (place is Place.Folder) TreeLogic.folders(tree.notebooks, folder) else emptyList()
    val sharedRoots = if (place is Place.SharedWithYou) sharedRootsOf(tree.notebooks, tree.notes, displayName) else Pair(emptyList(), emptyList())
    val notes = when (place) {
        is Place.Folder -> TreeLogic.notes(tree.notes, folder)
        Place.Recent -> tree.notes.sortedByDescending { it.updatedAt }
        Place.SharedWithYou -> sharedRoots.second
    }
    val shownFolders = if (place is Place.SharedWithYou) sharedRoots.first else folders
    val title = when (place) {
        is Place.Folder -> crumbs.lastOrNull()?.name ?: "Notes"
        Place.Recent -> "Recent"
        Place.SharedWithYou -> "Shared"
    }
    val subtitle = if (place is Place.Folder && crumbs.isNotEmpty()) (listOf("Notes") + crumbs.dropLast(1).map { it.name }).joinToString(" › ") else null
    val isRoot = place is Place.Folder && folder == null
    var sheet by remember { mutableStateOf<Pair<String, List<SheetAction>>?>(null) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            Column {
                TopAppBar(
                    windowInsets = WindowInsets(0),
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Gnotes.colors.headerbarBg),
                    navigationIcon = {
                        if (place is Place.Recent || (place is Place.Folder && folder != null)) IconButton(onClick = nav.back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                    },
                    title = {
                        Column {
                            Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (subtitle != null) Text(subtitle, color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    },
                    actions = {
                        IconButton(onClick = { nav.go(Routes.SEARCH) }) { GIconView("search", desc = "Search") }
                        if (place is Place.Folder) {
                            IconButton(onClick = { nav.showDialog(DialogSpec.NewNotebook(folder)) }) { GIconView("newfolder", desc = "New notebook") }
                            if (folder != null) crumbs.lastOrNull()?.let { nb ->
                                IconButton(onClick = { sheet = nb.name to notebookActions(nb, nav, ops) }) { GIconView("more", desc = "Notebook actions") }
                            }
                        }
                        AccountMenu(displayName, baseUrl, updates, onSettings = { nav.go(Routes.SETTINGS) }, onSignOut = onSignOut)
                        Spacer(Modifier.width(8.dp))
                    },
                )
                HorizontalDivider(color = Gnotes.colors.border)
            }
        },
        floatingActionButton = {
            if (place !is Place.SharedWithYou) NewFab(onClick = { ops.newNote(folder, onCreated = nav.openNote) }, onHold = { fabMenu = true }, modifier = Modifier.liftForToast())
        },
    ) { pad ->
        PullToRefreshBox(isRefreshing = pulling.active, onRefresh = { scope.launch { pulling.run { container.tree.refresh() } } }, modifier = Modifier.padding(pad).fillMaxSize()) {
            if (!tree.loaded && tree.refreshing) {
                Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
            } else if (shownFolders.isEmpty() && notes.isEmpty() && !isRoot) {
                when (place) {
                    Place.SharedWithYou -> EmptyState("Nothing shared yet", "Notes and notebooks you share, and ones people share with you, show up here.", GIcon["people"])
                    Place.Recent -> EmptyState("No notes yet", "Notes you write or open show up here, newest first.", GIcon["clock"])
                    else -> EmptyState("Empty notebook", "Nothing here yet.", GIcon["folder"])
                }
            } else {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                    if (isRoot) {
                        viewsGroup(views.list, allTypes.any { it.mine && !it.deleted }, viewsOffline, onNew = { nav.go(Routes.NEW_VIEW) }) { v -> container.views.keepDraft(v.id, null); nav.go(Routes.view(v.id)) }
                        item {
                            PlaceRow("calendar", "Today", "Open today's note") { ops.openToday(nav.openNote) }
                        }
                    }
                    items(shownFolders, key = { "f" + it.id }) { nb ->
                        FolderRow(
                            nb.name, TreeLogic.noteCount(tree.notes, tree.notebooks, nb.id),
                            shared = nb.shared || nb.owner != displayName,
                            onClick = { nav.openFolder(nb.id) },
                            onLongClick = { sheet = nb.name to notebookActions(nb, nav, ops) },
                        )
                    }
                    if (shownFolders.isNotEmpty() && notes.isNotEmpty()) item { HorizontalDivider(Modifier.padding(vertical = 4.dp), color = Gnotes.colors.border) }
                    if (place is Place.Recent) {
                        NoteGroups.group(notes, today).forEach { (label, group) ->
                            item(key = "h$label") { SectionHeader(label) }
                            items(group, key = { "n" + it.id }) { n -> NoteRowSwipe(n, displayName, today, selectedNote == n.id, ops, nav, tree.notebooks, wherePath(tree.notebooks, n.notebookId)) { sheet = it } }
                        }
                    } else {
                        items(notes, key = { "n" + it.id }) { n -> NoteRowSwipe(n, displayName, today, selectedNote == n.id, ops, nav, tree.notebooks, if (place is Place.SharedWithYou) wherePath(tree.notebooks, n.notebookId) else null) { sheet = it } }
                    }
                    if (isRoot) {
                        item { HorizontalDivider(Modifier.padding(vertical = 4.dp), color = Gnotes.colors.border) }
                        item { PlaceRow("clock", "Recent", "Every note, newest first") { nav.go(Routes.RECENT) } }
                        item { PlaceRow("tag", "Tags", "Notes by #tag") { nav.go(Routes.TAGS) } }
                        item { PlaceRow("trash", "Trash", "Kept for 30 days") { nav.go(Routes.TRASH) } }
                    }
                }
            }
        }
    }
    sheet?.let { (t, actions) -> ActionsSheet(t, actions, onDismiss = { sheet = null }) }
    // Holding + offers what else can be made here, as the web's + does.
    if (fabMenu) ActionsSheet("New", listOf(
        SheetAction(GIcon["compose"], "New note") { ops.newNote(folder, onCreated = nav.openNote) },
        SheetAction(GIcon["newfolder"], "New notebook") { nav.showDialog(DialogSpec.NewNotebook(folder)) },
        SheetAction(GIcon["checklist"], "New task") { addingTask = true },
    ), onDismiss = { fabMenu = false })
    if (addingTask) AddTaskSheet(onDismiss = { addingTask = false }) { text, due, time, repeat ->
        scope.launch {
            try { container.tasks.add(text, due, time, repeat); toast.show("Added to Inbox", null, null) }
            catch (e: Exception) { toast.show(e.message ?: "Couldn't add the task", null, null) }
        }
    }
}

/** The round blue + of the Notes list: a tap makes a note, holding it offers a notebook or a task as well. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NewFab(onClick: () -> Unit, onHold: () -> Unit, modifier: Modifier = Modifier) {
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    Surface(
        modifier = modifier.size(GnotesTokens.Size.fabSize), shape = androidx.compose.foundation.shape.RoundedCornerShape(GnotesTokens.Radius.lg),
        color = Gnotes.colors.accentBg, contentColor = Gnotes.colors.accentFg, shadowElevation = 6.dp,
    ) {
        Box(
            Modifier.fillMaxSize().combinedClickable(
                onClick = onClick, onLongClick = { haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); onHold() },
                onClickLabel = "New note", onLongClickLabel = "More new items", role = androidx.compose.ui.semantics.Role.Button,
            ),
            Alignment.Center,
        ) { GIconView("plus", desc = "New note") }
    }
}

/** The Views group at the top of the root list: a row per view with its count, or one "New view" row when there is a type but no view. */
private fun androidx.compose.foundation.lazy.LazyListScope.viewsGroup(
    list: List<com.erisdor.gnotes.model.SavedView>, hasType: Boolean, offline: Boolean, onNew: () -> Unit, onOpen: (com.erisdor.gnotes.model.SavedView) -> Unit,
) {
    if (list.isEmpty() && !hasType) return
    item(key = "views-head") {
        Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            SectionHeader("Views", Modifier.weight(1f))
            if (hasType) IconButton(onClick = onNew, Modifier.padding(top = 8.dp)) { GIconView("plus", tint = Gnotes.colors.accent, size = 20, desc = "New view") }
        }
    }
    items(list, key = { "v" + it.id }) { v ->
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).then(if (offline) Modifier.alpha(0.5f) else Modifier).clickable(onClick = { onOpen(v) }).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            GIconView("table", tint = Gnotes.colors.accent)
            Text(v.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            v.count?.let { Text("$it", color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodyMedium) }
            Icon(ChevronIcon, null, tint = Gnotes.colors.dimFg, modifier = Modifier.size(16.dp))
        }
    }
    if (list.isEmpty()) item(key = "views-new") { PlaceRow("table", "New view", "A saved question about one type of note", onNew) }
    item(key = "views-rule") { HorizontalDivider(Modifier.padding(vertical = 4.dp), color = Gnotes.colors.border) }
}

/** Where a note is, for a row in Recent or Shared: "Notes › Kitchen › Pantry". */
private fun wherePath(notebooks: List<Notebook>, id: String?) = (listOf("Notes") + com.erisdor.gnotes.data.TasksLogic.place(notebooks, id)).joinToString(" › ")

/** What's shared with you: notebooks and notes you don't own whose parent you can't see, so they show at the top of Shared. */
fun sharedRootsOf(notebooks: List<Notebook>, notes: List<NoteSummary>, me: String): Pair<List<Notebook>, List<NoteSummary>> {
    val byId = notebooks.associateBy { it.id }
    val foreign = notebooks.filter { it.owner != me && (it.parentId == null || byId[it.parentId]?.owner == me || byId[it.parentId] == null) }
    val looseNotes = notes.filter { it.owner != me && (it.notebookId == null || byId[it.notebookId] == null || byId[it.notebookId]?.owner == me) }
    return foreign.sortedBy { it.name.lowercase() } to looseNotes
}

private fun notebookActions(nb: Notebook, nav: Navigator, ops: Ops): List<SheetAction> = buildList {
    add(SheetAction(GIcon["download"], "Export") { nav.showDialog(DialogSpec.Export(nb.id, nb.name)) })
    if (nb.role == "owner") {
        add(SheetAction(GIcon["move"], "Move to…") { nav.showDialog(DialogSpec.Move("notebook", nb.id, nb.name)) })
        add(SheetAction(GIcon["rename"], "Rename…") { nav.showDialog(DialogSpec.RenameNotebook(nb.id, nb.name)) })
        add(SheetAction(GIcon["share"], "Share…") { nav.showDialog(DialogSpec.Share("notebook", nb.id, nb.name)) })
        add(SheetAction(GIcon["trash"], "Move to trash", destructive = true) { ops.trashNotebook(nb) })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NoteRowSwipe(
    n: NoteSummary, me: String, today: LocalDate, selected: Boolean, ops: Ops, nav: Navigator, notebooks: List<Notebook>,
    where: String? = null, openSheet: (Pair<String, List<SheetAction>>) -> Unit,
) {
    val canTrash = n.role == "owner"
    val state = rememberSwipeToDismissBoxState(confirmValueChange = { v ->
        when (v) {
            SwipeToDismissBoxValue.StartToEnd -> { ops.pin(n); false }
            SwipeToDismissBoxValue.EndToStart -> { if (canTrash) ops.trash(n); false }
            else -> false
        }
    })
    SwipeToDismissBox(
        state = state,
        enableDismissFromEndToStart = canTrash,
        backgroundContent = {
            val toStart = state.dismissDirection == SwipeToDismissBoxValue.EndToStart
            Box(
                Modifier.fillMaxSize().background(if (toStart) Gnotes.colors.destructiveBg else Gnotes.colors.accentBg).padding(horizontal = 24.dp),
                contentAlignment = if (toStart) Alignment.CenterEnd else Alignment.CenterStart,
            ) { GIconView(if (toStart) "trash" else "pin", tint = androidx.compose.ui.graphics.Color.White) }
        },
    ) {
        NoteRow(
            n, me, today, selected, where,
            onClick = { nav.openNote(n.id) },
            onLongClick = {
                openSheet(TreeLogic.displayTitle(n.title) to buildList {
                    add(SheetAction(GIcon["pin"], if (n.pinned) "Unpin" else "Pin") { ops.pin(n) })
                    if (n.canEdit) add(SheetAction(GIcon["move"], "Move to…") { nav.showDialog(DialogSpec.Move("note", n.id, n.title)) })
                    if (n.canEdit) add(SheetAction(GIcon["share"], "Share…") { nav.showDialog(DialogSpec.Share("note", n.id, n.title)) })
                    if (n.role == "owner") add(SheetAction(GIcon["trash"], "Move to trash", destructive = true) { ops.trash(n) })
                })
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NoteRow(n: NoteSummary, me: String, today: LocalDate, selected: Boolean, where: String?, onClick: () -> Unit, onLongClick: () -> Unit) {
    val shared = n.shared || n.owner != me
    Row(
        Modifier.fillMaxWidth().background(if (selected) Gnotes.colors.accentSoft.compositeOver(MaterialTheme.colorScheme.background) else MaterialTheme.colorScheme.background)
            .heightIn(min = 64.dp).combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(NoteIcon, null, tint = Gnotes.colors.dimFg, modifier = Modifier.size(24.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(GnotesTokens.Space.xs2)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.sm)) {
                if (n.pinned) GIconView("pin", tint = Gnotes.colors.accent, size = 16, desc = "Pinned")
                Text(TreeLogic.displayTitle(n.title), Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (shared) GIconView("person", tint = Gnotes.colors.shared, size = 14, desc = "Shared")
            }
            Text(
                if (n.owner != me && n.owner.isNotBlank()) n.owner else com.erisdor.gnotes.data.TreeRepository.stripMarks(n.preview).ifBlank { "No additional text" },
                color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (where != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.xs)) {
                GIconView("folder", tint = Gnotes.colors.dimFg, size = 12)
                Text(where, color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Text(NoteGroups.whenLabel(n.updatedAt, today), color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodySmall)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderRow(name: String, count: Int, shared: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(FolderIcon, null, tint = Gnotes.colors.accent, modifier = Modifier.size(24.dp))
        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (shared) GIconView("person", tint = Gnotes.colors.shared, size = 14, desc = "Shared")
        Text("$count", color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodyMedium)
        Icon(ChevronIcon, null, tint = Gnotes.colors.dimFg, modifier = Modifier.size(16.dp))
    }
}

/** A row that isn't a notebook (Today, Recent, Tags, Trash): an icon, a name, what it is. */
@Composable
fun PlaceRow(icon: String, name: String, hint: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        GIconView(icon, tint = Gnotes.colors.dimFg)
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge)
            Text(hint, color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodySmall)
        }
        Icon(ChevronIcon, null, tint = Gnotes.colors.dimFg, modifier = Modifier.size(16.dp))
    }
}
