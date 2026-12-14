package com.erisdor.gnotes.ui

import com.erisdor.gnotes.ui.settings.SettingsScreen
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.Alignment
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.erisdor.gnotes.AppContainer
import com.erisdor.gnotes.SessionState
import com.erisdor.gnotes.data.LaunchAction
import com.erisdor.gnotes.ui.nav.NavStack
import com.erisdor.gnotes.ui.nav.Routes
import com.erisdor.gnotes.ui.nav.Tab
import kotlinx.coroutines.launch

@Composable
fun GnotesRoot(container: AppContainer) {
    val session by container.session.collectAsState()
    LaunchedEffect(Unit) { container.restore() }
    when (val s = session) {
        SessionState.Loading -> Box(Modifier.fillMaxSize())
        SessionState.SignedOut -> {
            val bars = LocalBarTint.current
            SideEffect { bars.top = null; bars.bottom = null }
            val asked by container.launch.collectAsState()
            val join = asked as? LaunchAction.Join
            if (join != null) JoinScreen(container, join) { container.launch.value = null } else SignInScreen(container)
        }
        is SessionState.SignedIn -> SignedInHost(container, s.session.displayName, s.session.baseUrl)
    }
}

private fun tabIcon(t: Tab) = when (t) { Tab.Notes -> "folder"; Tab.Tasks -> "checklist"; Tab.Ask -> "sparkle"; Tab.Search -> "search"; Tab.Shared -> "people" }

@Composable
private fun SignedInHost(container: AppContainer, displayName: String, baseUrl: String) {
    var stackText by rememberSaveable { mutableStateOf(NavStack().encode()) }
    val stack = NavStack.decode(stackText)
    fun set(s: NavStack) { stackText = s.encode() }
    val tree by container.tree.state.collectAsState()
    val features by container.features.collectAsState()
    // Whether the server has Scribe is remembered, so the third tab doesn't flip from Search to Scribe on every start.
    var ask by remember { mutableStateOf(container.ui.scribe) }
    LaunchedEffect(Unit) { container.loadFeatures() }
    LaunchedEffect(features) { if (features.version.isNotEmpty() || features.ask) { ask = features.ask; container.ui.scribe = features.ask } }
    val tabs = Tab.shown(ask)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var dialog by remember { mutableStateOf<DialogSpec?>(null) }

    val toaster = remember {
        Toaster { message, label, action ->
            scope.launch {
                // One at a time; about 3 seconds, 5 with an action (6.9).
                snackbar.currentSnackbarData?.dismiss()
                val r = kotlinx.coroutines.withTimeoutOrNull(if (label != null) 5000L else 3000L) { snackbar.showSnackbar(message, label, duration = SnackbarDuration.Indefinite) }
                if (r == SnackbarResult.ActionPerformed) action?.invoke()
            }
        }
    }
    val ops = remember { Ops(container, toaster) }
    val nav = Navigator(
        openNote = { set(stack.openNote(it)) },
        openFolder = { set(stack.push(Routes.folder(it))) },
        go = { set(stack.push(it)) },
        back = { set(stack.pop()) },
        switchTab = { set(stack.switchTo(it)) },
        showDialog = { dialog = it },
        replace = { set(stack.replaceTop(it)) },
    )
    BackHandler(enabled = stack.canPop) { set(stack.pop()) }

    val context = androidx.compose.ui.platform.LocalContext.current
    val asked by container.launch.collectAsState()
    LaunchedEffect(asked) {
        val a = asked ?: return@LaunchedEffect
        // Take it exactly once, even if two screens see it at the same moment.
        if (!container.launch.compareAndSet(a, null)) return@LaunchedEffect
        when (a) {
            LaunchAction.NewNote -> ops.newNote(null) { set(stack.openNote(it)) }
            LaunchAction.Today -> ops.openToday({ set(stack.openNote(it)) })
            is LaunchAction.Join -> toaster.show("Sign out first to join with an invite", null, null)
            is LaunchAction.Share -> ops.shareIn(a, { readShared(context, it) }) { set(stack.openNote(it)) }
        }
    }

    // The third tab changed under us (Scribe was set up or taken away): go to the one that is there now.
    LaunchedEffect(tabs) { if (stack.tab !in tabs) set(stack.switchTo(if (stack.tab == Tab.Search) Tab.Ask else if (stack.tab == Tab.Ask) Tab.Search else Tab.Notes)) }

    val listRoute = stack.items.lastOrNull { !Routes.isNote(it) } ?: Routes.NOTES
    val top = stack.top
    val activeTab = stack.tab
    val imeUp = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    // Each screen keeps its scroll place and typed text while it is on a stack, and forgets them once it is left for good.
    val keep = rememberSaveableStateHolder()
    var kept by remember { mutableStateOf(setOf<String>()) }
    LaunchedEffect(stackText) {
        val gone = kept.filterNot { stack.holds(it) }
        gone.forEach { keep.removeState(it) }
        kept = kept - gone.toSet() + stack.items
    }
    // Which way the next screen comes in: deeper slides in from the right, back slides out to it, another place fades through.
    var shownDepth by remember { mutableStateOf(stack.items.size) }
    var shownTab by remember { mutableStateOf(stack.tab) }
    val motion = when {
        stack.tab != shownTab -> 0
        stack.items.size > shownDepth -> 1
        stack.items.size < shownDepth -> -1
        else -> 0
    }
    SideEffect { shownDepth = stack.items.size; shownTab = stack.tab }

    val toastShowing = remember { derivedStateOf { snackbar.currentSnackbarData != null } }
    // One tap, a new note in the notebook you are in; it opens at once.
    // On the Notes tree it files into the open notebook you last tapped, else the top level.
    fun newNote() = ops.newNote(Routes.folderId(top) ?: if (top == Routes.NOTES) container.ui.treeNewTarget else null) { set(stack.openNote(it)) }
    // A hardware keyboard: Ctrl+N makes a note, Ctrl+K opens Search, the place the header's search icon goes to.
    val findHook = remember { FindHook() }
    fun appKey(ev: androidx.compose.ui.input.key.KeyEvent): Boolean {
        if (ev.type != KeyEventType.KeyDown || !ev.isCtrlPressed) return false
        return when (ev.key) {
            Key.N -> { newNote(); true }
            Key.K -> { set(stack.push(Routes.SEARCH)); true }
            Key.F -> findHook.onFind?.let { it(); true } ?: false
            else -> false
        }
    }
    val syncState by container.sync.state.collectAsState()
    val sync = remember(syncState) { SyncUi(com.erisdor.gnotes.data.SyncLine.text(syncState)) { scope.launch { runCatching { container.tree.refresh() } } } }
    CompositionLocalProvider(LocalNavigator provides nav, LocalToast provides toaster, LocalOps provides ops, LocalToastShowing provides toastShowing, LocalFindHook provides findHook, LocalSync provides sync) {
        // Key events only reach a focused node: the root takes focus so Ctrl+N and Ctrl+K work before anything has been tapped.
        val rootFocus = remember { androidx.compose.ui.focus.FocusRequester() }
        LaunchedEffect(Unit) { runCatching { rootFocus.requestFocus() } }
        BoxWithConstraints(Modifier.fillMaxSize().focusRequester(rootFocus).focusable().onPreviewKeyEvent { ev -> appKey(ev) }) {
            val wide = maxWidth >= 840.dp
            // The bar stays for a place and the lists under it; a note, Settings and Search are full screens of their own.
            val showBar = Routes.tabOf(top) != null && !imeUp
            val bars = LocalBarTint.current
            val barColor = Gnotes.colors.headerbarBg
            val pageColor = if (Routes.isNote(top)) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.background
            SideEffect { bars.top = barColor; bars.bottom = if (!wide && showBar) barColor else pageColor }
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = WindowInsets(0),
                snackbarHost = { SnackbarHost(snackbar) },
                bottomBar = { AnimatedVisibility(visible = !wide && showBar, enter = slideInVertically(tween(GnotesTokens.Motion.fastMs, easing = GnotesTokens.Motion.easeOut)) { it } + fadeIn(tween(GnotesTokens.Motion.fastMs)), exit = if (imeUp) ExitTransition.None else slideOutVertically(tween(GnotesTokens.Motion.fastMs, easing = GnotesTokens.Motion.easeOut)) { it } + fadeOut(tween(GnotesTokens.Motion.fastMs))) {
                    TabBar(tabs, activeTab, onTab = { set(stack.switchTo(it)) }, onNew = { newNote() })
                } },
            ) { pad ->
                Row(Modifier.padding(pad).fillMaxSize()) {
                    // A view takes the whole width (a table needs it); a note opened from it replaces it, and Back returns.
                    val viewWide = wide && Routes.isView(listRoute)
                    if (wide) {
                        NavigationRail(containerColor = Gnotes.colors.headerbarBg, windowInsets = WindowInsets(0)) {
                            Spacer(Modifier.height(8.dp))
                            NewNoteButton(onClick = { newNote() }); Spacer(Modifier.height(8.dp))
                            tabs.forEach { t ->
                                NavigationRailItem(
                                    selected = activeTab == t, onClick = { set(stack.switchTo(t)) },
                                    icon = { GIconView(tabIcon(t)) }, label = { Text(t.label) }, alwaysShowLabel = true, colors = NavigationRailItemDefaults.colors(
                                        selectedIconColor = Gnotes.colors.accent, selectedTextColor = Gnotes.colors.accent, indicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                                        unselectedIconColor = Gnotes.colors.dimFg, unselectedTextColor = Gnotes.colors.dimFg,
                                    ),
                                )
                            }
                        }
                        VerticalDivider(color = Gnotes.colors.hairline)
                        if (viewWide) {
                            Box(Modifier.weight(1f).fillMaxHeight()) {
                                if (Routes.isNote(top)) key(top) { NoteHost(container, top) }
                                else keep.SaveableStateProvider(listRoute) { Destination(container, listRoute, displayName, baseUrl, null) }
                            }
                        } else {
                        Box(Modifier.width(380.dp).fillMaxHeight()) {
                            keep.SaveableStateProvider(listRoute) {
                                Destination(container, listRoute, displayName, baseUrl, selectedNote = if (Routes.isNote(top)) Routes.noteId(top) else null)
                            }
                        }
                        VerticalDivider(color = Gnotes.colors.hairline)
                        Box(Modifier.weight(1f).fillMaxHeight()) {
                            if (Routes.isNote(top)) key(top) { NoteHost(container, top, showBack = false) }
                            else EmptyState("No note selected")
                        }
                        }
                    } else {
                        AnimatedContent(
                            targetState = top, modifier = Modifier.fillMaxSize(), label = "screen",
                            transitionSpec = { ScreenMotion.spec(motion) },
                        ) { route ->
                            keep.SaveableStateProvider(route) {
                                if (Routes.isNote(route)) NoteHost(container, route) else Destination(container, route, displayName, baseUrl, null)
                            }
                        }
                    }
                }
            }
        }
        DialogHost(container, dialog, tree.notebooks, tree.notes, ops, onDismiss = { dialog = null })
    }
}

/** The bottom bar, as the web's: Notes, Tasks, a raised blue + in the middle, then the rest. 64 dp, a hairline on top, the selected icon and label in the accent. */
@Composable
private fun TabBar(tabs: List<Tab>, active: Tab?, onTab: (Tab) -> Unit, onNew: () -> Unit) {
    val c = Gnotes.colors
    Column(Modifier.background(c.headerbarBg)) {
        HorizontalDivider(color = c.hairline)
        Row(Modifier.fillMaxWidth().height(64.dp)) {
            tabs.forEachIndexed { i, t ->
                if (i == tabs.size / 2) Box(Modifier.weight(1f).fillMaxHeight(), Alignment.Center) { NewNoteButton(onClick = onNew) }
                val on = active == t
                val tint = if (on) c.accent else c.dimFg
                Column(
                    Modifier.weight(1f).fillMaxHeight().selectable(selected = on, onClick = { onTab(t) }, role = androidx.compose.ui.semantics.Role.Tab),
                    Arrangement.Center, Alignment.CenterHorizontally,
                ) {
                    GIconView(tabIcon(t), tint = tint, size = 24)
                    Text(t.label, color = tint, style = MaterialTheme.typography.labelMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
}

/** The New note button: an accent pill with an on-accent plus, the web's centre tab. */
@Composable
private fun NewNoteButton(onClick: () -> Unit) {
    Box(
        Modifier.size(width = 56.dp, height = 34.dp).clip(RoundedCornerShape(50)).background(Gnotes.colors.accentBg)
            .clickable(onClickLabel = "New note", role = androidx.compose.ui.semantics.Role.Button, onClick = onClick),
        Alignment.Center,
    ) { GIconView("plus", tint = Gnotes.colors.accentFg, size = 26, desc = "New note") }
}

@Composable
private fun NoteHost(container: AppContainer, route: String, showBack: Boolean = true) {
    val nav = LocalNavigator.current
    val id = Routes.noteId(route)
    // The note's model lives exactly as long as its screen: leaving the note saves it and stops its refresh timer.
    val store = remember(route) { ViewModelStore() }
    DisposableEffect(store) { onDispose { store.clear() } }
    val owner = remember(store) { object : ViewModelStoreOwner { override val viewModelStore = store } }
    CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
        val vm: NoteViewModel = viewModel(key = route, factory = viewModelFactory { initializer { NoteViewModel(container, id) } })
        NoteScreen(vm, onBack = nav.back, onTrashed = nav.back, showBack = showBack)
    }
}

@Composable
private fun Destination(container: AppContainer, route: String, displayName: String, baseUrl: String, selectedNote: String?) {
    val scope = rememberCoroutineScope()
    val signOut: () -> Unit = { scope.launch { container.signOut() } }
    val nav = LocalNavigator.current
    val place = when {
        route == Routes.SETTINGS -> { SettingsScreen(container, displayName, baseUrl, signOut); return }
        route == Routes.TRASH -> { TrashScreen(container); return }
        route == Routes.TAGS -> { TagsScreen(container); return }
        Routes.isView(route) -> { ViewScreen(container, Routes.viewId(route)); return }
        route.startsWith("tag:") -> { TagNotesScreen(container, route.removePrefix("tag:"), selectedNote); return }
        route == Routes.TASKS -> { TasksScreen(container, displayName, baseUrl, signOut); return }
        route == Routes.ASK -> { AskScreen(container, selectedNote) { AccountMenu(displayName, baseUrl, container.updates, { nav.go(Routes.SETTINGS) }, signOut) }; return }
        route == Routes.SEARCH -> { SearchScreen(container, selectedNote); return }
        route == Routes.FIND -> { SearchScreen(container, selectedNote, asTab = true) { AccountMenu(displayName, baseUrl, container.updates, { nav.go(Routes.SETTINGS) }, signOut) }; return }
        route == Routes.RECENT -> Place.Recent
        route == Routes.SHARED -> Place.SharedWithYou
        else -> Place.Folder(Routes.folderId(route))
    }
    NoteListScreen(container, place, displayName, baseUrl, container.updates, signOut, selectedNote)
}

@Composable
private fun DialogHost(
    container: AppContainer, spec: DialogSpec?, notebooks: List<com.erisdor.gnotes.model.Notebook>,
    notes: List<com.erisdor.gnotes.model.NoteSummary>, ops: Ops, onDismiss: () -> Unit,
) {
    when (spec) {
        null -> {}
        is DialogSpec.NewNotebook -> NameDialog("New notebook", onDismiss = onDismiss) { ops.newNotebook(it, spec.parent); onDismiss() }
        is DialogSpec.RenameNotebook -> NameDialog("Rename notebook", spec.name, "Rename", onDismiss) { ops.renameNotebook(spec.id, it); onDismiss() }
        is DialogSpec.Move -> {
            val parent = if (spec.kind == "note") notes.firstOrNull { it.id == spec.id }?.notebookId else notebooks.firstOrNull { it.id == spec.id }?.parentId
            MoveSheet(spec, notebooks, parent, onDismiss) { to -> ops.move(spec.kind, spec.id, to) }
        }
        is DialogSpec.Share -> ShareSheet(container, spec, onDismiss)
        is DialogSpec.TodayNotebook -> TodayNotebookSheet(container, notebooks, onDismiss)
        is DialogSpec.Export -> ExportRunner(container, spec.id, spec.name, onDismiss)
    }
}

/** Reads a picture another app shared, off the main thread. */
private suspend fun readShared(context: android.content.Context, address: String): Ops.SharedFile? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    val uri = android.net.Uri.parse(address)
    val resolver = context.contentResolver
    var name = "Photo"
    resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) name = it.getString(0) ?: name }
    val data = resolver.openInputStream(uri)?.use { it.readBytes() } ?: return@withContext null
    Ops.SharedFile(name, resolver.getType(uri) ?: "image/jpeg", data)
}

/** The open note screen's "find in note" action, so Ctrl+F reaches it from the app root before any line has focus (#101). */
class FindHook { var onFind: (() -> Unit)? = null }
val LocalFindHook = compositionLocalOf { FindHook() }

/** True while a toast is up; floating + buttons rise out of its way instead of sitting under it. */
val LocalToastShowing = compositionLocalOf<State<Boolean>> { mutableStateOf(false) }

/** Lifts a floating button above the toast (about its height) and drops it back when the toast goes. */
@Composable
fun Modifier.liftForToast(): Modifier {
    val lift by animateDpAsState(if (LocalToastShowing.current.value) 64.dp else 0.dp, animationSpec = tween(GnotesTokens.Motion.fastMs, easing = GnotesTokens.Motion.easeOut), label = "toast lift")
    return this.offset(y = -lift)
}
