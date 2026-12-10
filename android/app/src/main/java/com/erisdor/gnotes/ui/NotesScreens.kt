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
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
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
    LaunchedEffect(tree.error) { tree.error?.let { toast.show(it, null, null); container.tree.dismissError() } }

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
        place is Place.Folder -> if (isRoot) emptyList() else TreeLogic.notes(tree.notes, folder)
        else -> sharedRoots.second
    }
    val shownFolders = when { showRecent -> emptyList(); place is Place.SharedWithYou -> sharedRoots.first; else -> folders }
    val title = when (place) {
        is Place.Folder -> crumbs.lastOrNull()?.name ?: "Notes"
        Place.Recent -> "Recent"
        Place.SharedWithYou -> "Shared"
    }
    var sheet by remember { mutableStateOf<Pair<String, List<SheetAction>>?>(null) }
    val scribeTab = container.ui.scribe
    val here = crumbs.lastOrNull()

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        AppHeader(title, onBack = if (place is Place.Recent || (place is Place.Folder && folder != null)) nav.back else null) {
            if (!scribeTab) HeaderIcon("search", "Search") { nav.go(Routes.SEARCH) }
            AccountMenu(displayName, baseUrl, updates, onSettings = { nav.go(Routes.SETTINGS) }, onSignOut = onSignOut) { close ->
                if (place is Place.Folder) DropdownMenuItem(text = { Text("New notebook…") }, onClick = { close(); nav.showDialog(DialogSpec.NewNotebook(folder)) })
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
            PullToRefreshBox(isRefreshing = pulling.active, onRefresh = { scope.launch { pulling.run { container.tree.refresh() } } }, modifier = Modifier.fillMaxSize()) {
                if (!tree.loaded && tree.refreshing) {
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
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                        if (isRoot && !recent) {
                            item { ListRow("Today", leadingIcon = "calendar", trailing = remember { today.format(java.time.format.DateTimeFormatter.ofPattern("EEE d")) }) { ops.openToday(nav.openNote) } }
                        }
                        items(shownFolders, key = { "f" + it.id }) { nb ->
                            ListRow(
                                nb.name, leadingIcon = if (isRoot) "folder" else null, trailing = "${TreeLogic.noteCount(tree.notes, tree.notebooks, nb.id)}",
                                trailingIcon = if (nb.shared || nb.owner != displayName) "person" else null,
                                onLongClick = { sheet = nb.name to notebookActions(nb, nav, ops) }, onClick = { nav.openFolder(nb.id) },
                            )
                        }
                        if (isRoot && !recent) viewsGroup(views.list, allTypes.any { it.mine && !it.deleted }, viewsOffline, onNew = { nav.go(Routes.NEW_VIEW) }) { v -> container.views.keepDraft(v.id, null); nav.go(Routes.view(v.id)) }
                        if (showRecent) {
                            NoteGroups.group(notes, today).forEach { (label, group) ->
                                item(key = "h$label") { SectionHeader(label) }
                                items(group, key = { "n" + it.id }) { n -> NoteRowSwipe(n, displayName, today, selectedNote == n.id, ops, nav, place is Place.SharedWithYou) { sheet = it } }
                            }
                        } else {
                            items(notes, key = { "n" + it.id }) { n -> NoteRowSwipe(n, displayName, today, selectedNote == n.id, ops, nav, place is Place.SharedWithYou) { sheet = it } }
                        }
                    }
                }
            }
        }
        if (place !is Place.SharedWithYou) ComposeBar(onClick = { ops.newNote(folder, onCreated = nav.openNote) }, modifier = Modifier.liftForToast())
    }
    sheet?.let { (t, actions) -> ActionsSheet(t, actions, onDismiss = { sheet = null }) }
}

/** The 48 dp "New note" bar above the tab bar: raised plate, blue plus. */
@Composable
private fun ComposeBar(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(8.dp).height(48.dp).clip(RoundedCornerShape(10.dp)).background(Gnotes.colors.raised).clickable(onClickLabel = "New note", role = androidx.compose.ui.semantics.Role.Button, onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        GIconView("plus", tint = Gnotes.colors.accent)
        Text("New note", color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp))
    }
}

/** The Views group under the notebooks: a row per view with its count, or one "New view" row when there is a type but no view. */
private fun androidx.compose.foundation.lazy.LazyListScope.viewsGroup(
    list: List<com.erisdor.gnotes.model.SavedView>, hasType: Boolean, offline: Boolean, onNew: () -> Unit, onOpen: (com.erisdor.gnotes.model.SavedView) -> Unit,
) {
    if (list.isEmpty() && !hasType) return
    item(key = "views-head") { SectionHeader("Views") }
    items(list, key = { "v" + it.id }) { v ->
        ListRow(v.name, Modifier.then(if (offline) Modifier.alpha(0.5f) else Modifier), leadingIcon = "table", trailing = v.count?.toString()) { onOpen(v) }
    }
    if (list.isEmpty()) item(key = "views-new") { ListRow("New view", leadingIcon = "plus") { onNew() } }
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
    n: NoteSummary, me: String, today: LocalDate, selected: Boolean, ops: Ops, nav: Navigator, showOwner: Boolean, openSheet: (Pair<String, List<SheetAction>>) -> Unit,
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
                Modifier.fillMaxSize().background(if (toStart) Gnotes.colors.destructiveBg else Gnotes.colors.raised).padding(horizontal = 24.dp),
                contentAlignment = if (toStart) Alignment.CenterEnd else Alignment.CenterStart,
            ) { GIconView(if (toStart) "trash" else "pin", tint = if (toStart) Color.White else Gnotes.colors.accent) }
        },
    ) {
        val shared = n.shared || n.owner != me
        ListRow(
            TreeLogic.displayTitle(n.title),
            Modifier.background(MaterialTheme.colorScheme.background),
            subtitle = AnnotatedString(
                if (showOwner && n.owner != me && n.owner.isNotBlank()) n.owner else com.erisdor.gnotes.data.TreeRepository.stripMarks(n.preview),
            ),
            trailing = NoteGroups.whenLabel(n.updatedAt, today),
            trailingIcon = if (n.pinned) "pin" else if (shared) "person" else null,
            selected = selected,
            onLongClick = {
                openSheet(TreeLogic.displayTitle(n.title) to buildList {
                    add(SheetAction(GIcon["pin"], if (n.pinned) "Unpin" else "Pin") { ops.pin(n) })
                    if (n.canEdit) add(SheetAction(GIcon["move"], "Move to…") { nav.showDialog(DialogSpec.Move("note", n.id, n.title)) })
                    if (n.canEdit) add(SheetAction(GIcon["share"], "Share…") { nav.showDialog(DialogSpec.Share("note", n.id, n.title)) })
                    if (n.role == "owner") add(SheetAction(GIcon["trash"], "Move to trash", destructive = true) { ops.trash(n) })
                })
            },
            onClick = { nav.openNote(n.id) },
        )
    }
}
