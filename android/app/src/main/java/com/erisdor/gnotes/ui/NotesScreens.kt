package com.erisdor.gnotes.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.runtime.saveable.rememberSaveable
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
    val haptics = rememberHaptics()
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
    // The first load says why on the page; later ones, with a list to look at, in a toast.
    var failed by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(tree.error) { tree.error?.let { if (tree.loaded) toast.show(it, null, null) else failed = it; container.tree.dismissError() } }

    val today = remember { LocalDate.now() }
    val folder = (place as? Place.Folder)?.id
    val crumbs = TreeLogic.crumbs(tree.notebooks, folder)
    val folders = if (place is Place.Folder) TreeLogic.folders(tree.notebooks, folder) else emptyList()
    val sharedRoots = if (place is Place.SharedWithYou) sharedRootsOf(tree.notebooks, tree.notes, displayName) else Pair(emptyList(), emptyList())
    val isRoot = place is Place.Folder && folder == null
    // The app opens to Notebooks; Recent is one chip away. Not remembered: the next start is Notebooks again.
    var recent by rememberSaveable { mutableStateOf(false) }
    val showRecent = place is Place.Recent || (isRoot && recent)
    val notes = when {
        showRecent -> tree.notes.sortedByDescending { it.updatedAt }
        place is Place.Folder -> if (isRoot) (if (recent) emptyList() else TreeLogic.looseNotes(tree.notes, tree.notebooks)) else TreeLogic.notes(tree.notes, folder)
        else -> sharedRoots.second
    }
    val shownFolders = when { showRecent -> emptyList(); place is Place.SharedWithYou -> sharedRoots.first; else -> folders }
    val title = when (place) {
        is Place.Folder -> crumbs.lastOrNull()?.name ?: "Notes"
        Place.Recent -> "Recent"
        Place.SharedWithYou -> "Shared"
    }
    var sheet by remember { mutableStateOf<Pair<String, List<SheetAction>>?>(null) }
    // Tree view: one scrolling tree of notebooks (the default); the drill-down below stays one menu tap away.
    val ui = container.ui
    var treeView by remember { mutableStateOf(ui.treeView) }
    var expanded by remember { mutableStateOf(ui.treeExpanded) }
    var treeSort by remember { mutableStateOf(ui.treeSort) }
    var focus by remember { mutableStateOf(ui.treeFocus) }
    val treeMode = isRoot && !recent && treeView
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val focusId = focus?.takeIf { f -> tree.notebooks.any { it.id == f } }
    val treeRows = remember(tree.notebooks, tree.notes, expanded, treeSort, treeMode) {
        if (treeMode) com.erisdor.gnotes.data.NotebookTree.flatten(tree.notebooks, tree.notes, expanded, treeSort) else emptyList()
    }
    SideEffect { ui.treeNewTarget = if (treeMode) com.erisdor.gnotes.data.NotebookTree.newNoteTarget(tree.notebooks, expanded, focusId) else null }
    DisposableEffect(Unit) { onDispose { ui.treeNewTarget = null } }
    fun setExpanded(v: Set<String>) { expanded = v; ui.treeExpanded = v }
    fun focusOn(id: String?) { focus = id; ui.treeFocus = id }
    val scribeTab = container.ui.scribe
    val here = crumbs.lastOrNull()

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        AppHeader(title, onBack = if (place is Place.Recent || (place is Place.Folder && folder != null)) nav.back else null) {
            if (!scribeTab) HeaderIcon("search", "Search") { nav.go(Routes.SEARCH) }
            AccountMenu(displayName, baseUrl, updates, onSettings = { nav.go(Routes.SETTINGS) }, onSignOut = onSignOut) { close ->
                if (place is Place.Folder) DropdownMenuItem(text = { Text("New notebook…") }, onClick = { close(); nav.showDialog(DialogSpec.NewNotebook(folder)) })
                if (isRoot && !recent) DropdownMenuItem(
                    text = { Text(if (treeView) "Show as list" else "Show as tree") },
                    onClick = { close(); treeView = !treeView; ui.treeView = treeView },
                )
                if (isRoot) {
                    DropdownMenuItem(text = { Text("Tags") }, onClick = { close(); nav.go(Routes.TAGS) })
                    DropdownMenuItem(text = { Text("Trash") }, onClick = { close(); nav.go(Routes.TRASH) })
                }
                if (here != null) notebookActions(here, nav, ops).forEach { a ->
                    DropdownMenuItem(text = { Text(a.label, color = if (a.destructive) Gnotes.colors.destructive else Color.Unspecified) }, onClick = { close(); a.onClick() })
                }
            }
        }
        if (isRoot) Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Recent", recent) { recent = true }
            Pill("Notebooks", !recent) { recent = false }
        }
        Box(Modifier.weight(1f)) {
            PullToRefreshBox(isRefreshing = pulling.active, onRefresh = { haptics.pull(); scope.launch { pulling.run { container.tree.refresh() } } }, modifier = Modifier.fillMaxSize()) {
                // One group: the notebooks, then the notes.
                val inGroup = shownFolders.size + notes.size
                if (!tree.loaded && failed != null) {
                    EmptyState("Couldn't load your notes", failed!!, GIcon["offline"], "Try again") { failed = null; scope.launch { container.tree.refresh() } }
                } else if (!tree.loaded && tree.refreshing) {
                    Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                } else if (shownFolders.isEmpty() && notes.isEmpty() && !isRoot) {
                    when (place) {
                        Place.SharedWithYou -> EmptyState("Nothing shared yet")
                        Place.Recent -> EmptyState("No notes yet")
                        else -> EmptyState("Empty notebook")
                    }
                } else if (showRecent && notes.isEmpty()) {
                    EmptyState("No notes yet")
                } else {
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 6.dp, bottom = 16.dp)) {
                        if (isRoot && !recent) {
                            item { ListRow("Today", Modifier.padding(bottom = 12.dp), leadingIcon = "calendar", trailing = remember { today.format(java.time.format.DateTimeFormatter.ofPattern("EEE d")) }) { ops.openToday(nav.openNote) } }
                        }
                        if (treeMode) notebookTreeItems(
                            treeRows, com.erisdor.gnotes.data.NotebookTree.footer(tree.notebooks, tree.notes), focusId, selectedNote,
                            onFolder = { nb ->
                                val open = nb.id !in expanded
                                setExpanded(if (open) expanded + nb.id else expanded - nb.id)
                                focusOn(nb.id)
                                if (open) haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                            },
                            onNewNote = { nb -> focusOn(nb.id); setExpanded(expanded + nb.id); ops.newNote(nb.id) { nav.openNote(it) } },
                            onFolderMenu = { nb ->
                                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                sheet = nb.name to (treeFolderActions(nb, nav, ops) { focusOn(nb.id); setExpanded(expanded + nb.id) } + notebookActions(nb, nav, ops))
                            },
                            onNote = { nav.openNote(it.id) },
                            onNoteMenu = { n ->
                                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                sheet = TreeLogic.displayTitle(n.title) to noteActions(n, ops, nav)
                            },
                        )
                        if (!treeMode) itemsIndexed(shownFolders, key = { _, it -> "f" + it.id }) { i, nb ->
                            ListRow(
                                nb.name, rowMotion(), leadingIcon = if (isRoot) "folder" else null, trailing = "${TreeLogic.noteCount(tree.notes, tree.notebooks, nb.id)}",
                                trailingIcon = if (nb.shared || nb.owner != displayName) "person" else null,
                                chevron = true, index = i, count = inGroup,
                                onLongClick = { sheet = nb.name to notebookActions(nb, nav, ops) }, onClick = { nav.openFolder(nb.id) },
                            )
                        }
                        if (isRoot && !recent && !treeMode) itemsIndexed(notes, key = { _, it -> "n" + it.id }) { i, n -> NoteRowSwipe(n, displayName, today, selectedNote == n.id, ops, nav, false, shownFolders.size + i, inGroup, rowMotion()) { sheet = it } }
                        if (isRoot && !recent) viewsGroup(views.list, allTypes.any { it.mine && !it.deleted }, viewsOffline, onNew = { nav.go(Routes.NEW_VIEW) }) { v -> container.views.keepDraft(v.id, null); nav.go(Routes.view(v.id)) }
                        if (showRecent) {
                            NoteGroups.group(notes, today).forEach { (label, group) ->
                                item(key = "h$label") { SectionHeader(label, rowMotion()) }
                                itemsIndexed(group, key = { _, it -> "n" + it.id }) { i, n -> NoteRowSwipe(n, displayName, today, selectedNote == n.id, ops, nav, place is Place.SharedWithYou, i, group.size, rowMotion()) { sheet = it } }
                            }
                        } else if (!isRoot) {
                            itemsIndexed(notes, key = { _, it -> "n" + it.id }) { i, n -> NoteRowSwipe(n, displayName, today, selectedNote == n.id, ops, nav, place is Place.SharedWithYou, shownFolders.size + i, inGroup, rowMotion()) { sheet = it } }
                        }
                    }
                }
            }
        }
        if (treeMode) TreeStrip(
            treeSort,
            onNewNote = { ops.newNote(focusId) { nav.openNote(it) } },
            onNewNotebook = { nav.showDialog(DialogSpec.NewNotebook(focusId)); focusId?.let { setExpanded(expanded + it) } },
            onSort = { treeSort = it; ui.treeSort = it },
            onCollapseAll = { setExpanded(emptySet()) },
        )
    }
    sheet?.let { (t, actions) -> ActionsSheet(t, actions, onDismiss = { sheet = null }) }
}

/** The Views group under the notebooks: a row per view with its count, or one "New view" row when there is a type but no view. */
private fun androidx.compose.foundation.lazy.LazyListScope.viewsGroup(
    list: List<com.erisdor.gnotes.model.SavedView>, hasType: Boolean, offline: Boolean, onNew: () -> Unit, onOpen: (com.erisdor.gnotes.model.SavedView) -> Unit,
) {
    if (list.isEmpty() && !hasType) return
    item(key = "views-head") { SectionHeader("Views") }
    itemsIndexed(list, key = { _, it -> "v" + it.id }) { i, v ->
        ListRow(v.name, rowMotion().then(if (offline) Modifier.alpha(0.5f) else Modifier), leadingIcon = "table", trailing = v.count?.toString(), chevron = true, index = i, count = list.size) { onOpen(v) }
    }
    if (list.isEmpty()) item(key = "views-new") { ListRow("New view", rowMotion(), leadingIcon = "plus") { onNew() } }
}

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
    n: NoteSummary, me: String, today: LocalDate, selected: Boolean, ops: Ops, nav: Navigator, showOwner: Boolean, index: Int, count: Int,
    modifier: Modifier = Modifier, openSheet: (Pair<String, List<SheetAction>>) -> Unit,
) {
    val canTrash = n.role == "owner"
    val haptics = rememberHaptics()
    val state = rememberSwipeToDismissBoxState(confirmValueChange = { v ->
        when (v) {
            SwipeToDismissBoxValue.StartToEnd -> { haptics.confirm(); ops.pin(n); false }
            SwipeToDismissBoxValue.EndToStart -> { if (canTrash) { haptics.confirm(); ops.trash(n) }; false }
            else -> false
        }
    })
    SwipeToDismissBox(
        modifier = modifier,
        state = state,
        enableDismissFromEndToStart = canTrash,
        backgroundContent = {
            // The row sits over this and does not hide it while at rest, so it is drawn only mid-swipe.
            if (state.dismissDirection == SwipeToDismissBoxValue.Settled) return@SwipeToDismissBox
            val toStart = state.dismissDirection == SwipeToDismissBoxValue.EndToStart
            Box(
                Modifier.fillMaxSize().padding(horizontal = GroupMargin).clip(groupShape(index, count)).background(if (toStart) Gnotes.colors.destructiveBg else Gnotes.colors.raised).padding(horizontal = 24.dp),
                contentAlignment = if (toStart) Alignment.CenterEnd else Alignment.CenterStart,
            ) { GIconView(if (toStart) "trash" else "pin", tint = if (toStart) Gnotes.colors.onDestructive else Gnotes.colors.accent) }
        },
    ) {
        val shared = n.shared || n.owner != me
        ListRow(
            TreeLogic.displayTitle(n.title),
            subtitle = AnnotatedString(
                if (showOwner && n.owner != me && n.owner.isNotBlank()) n.owner else com.erisdor.gnotes.data.TreeRepository.stripMarks(n.preview),
            ),
            trailing = NoteGroups.whenLabel(n.updatedAt, today),
            trailingIcon = if (n.pinned) "pin" else if (shared) "person" else null,
            selected = selected, index = index, count = count,
            onLongClick = {
                openSheet(TreeLogic.displayTitle(n.title) to noteActions(n, ops, nav))
            },
            onClick = { nav.openNote(n.id) },
        )
    }
}

private fun noteActions(n: NoteSummary, ops: Ops, nav: Navigator): List<SheetAction> = buildList {
    add(SheetAction(GIcon["pin"], if (n.pinned) "Unpin" else "Pin") { ops.pin(n) })
    if (n.canEdit) add(SheetAction(GIcon["move"], "Move to…") { nav.showDialog(DialogSpec.Move("note", n.id, n.title)) })
    if (n.canEdit) add(SheetAction(GIcon["share"], "Share…") { nav.showDialog(DialogSpec.Share("note", n.id, n.title)) })
    if (n.role == "owner") add(SheetAction(GIcon["trash"], "Move to trash", destructive = true) { ops.trash(n) })
}

/** What a tree notebook's long-press adds on top of [notebookActions]: make something inside it, or open it as a page. */
private fun treeFolderActions(nb: Notebook, nav: Navigator, ops: Ops, reveal: () -> Unit): List<SheetAction> = buildList {
    add(SheetAction(GIcon["compose"], "New note") { reveal(); ops.newNote(nb.id) { nav.openNote(it) } })
    add(SheetAction(GIcon["newfolder"], "New notebook…") { reveal(); nav.showDialog(DialogSpec.NewNotebook(nb.id)) })
    add(SheetAction(GIcon["folder"], "Open as page") { nav.openFolder(nb.id) })
}
