package com.erisdor.gnotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.AppContainer
import com.erisdor.gnotes.data.*
import com.erisdor.gnotes.model.*
import com.erisdor.gnotes.ui.nav.Routes
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * A saved view (or `v:new`, one not saved yet): a sentence under its name, filter chips, a state bar, then the notes it lists as
 * cards on a phone and a table on a tablet. Spec: properties-and-views.md, Phase 3. Everything needs a connection.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ViewScreen(container: AppContainer, id: String) {
    val c = Gnotes.colors
    val nav = LocalNavigator.current
    val toast = LocalToast.current
    val ops = LocalOps.current
    val repo = container.views
    val scope = rememberCoroutineScope()
    val pulling = rememberPulling()
    val haptics = rememberHaptics()
    val vs by repo.state.collectAsState()
    val allTypes by container.types.types.collectAsState()
    val typesLoaded by container.types.loaded.collectAsState()
    val tree by container.tree.state.collectAsState()
    val isNew = id == "new"
    val saved = vs.list.firstOrNull { it.id == id }

    // What is being worked on: what is saved, plus whatever was changed here and not saved yet.
    var query by remember(id) { mutableStateOf(repo.draft(id)?.query) }
    var layout by remember(id) { mutableStateOf(repo.draft(id)?.layout) }
    val edited = saved != null && query != null && layout != null && (!ViewsLogic.sameQuery(query!!, saved.query) || layout != saved.layout)

    LaunchedEffect(id) {
        try { container.types.refresh(); repo.refresh() } catch (_: GnotesException) { /* offline: the list in memory stays */ }
    }
    val firstType = remember(allTypes) { PropsLogic.pickable(allTypes, null).firstOrNull() }
    LaunchedEffect(saved, firstType, typesLoaded) {
        if (isNew) {
            if (query == null && firstType != null) { query = ViewsLogic.newQuery(firstType); layout = ViewsLogic.defaultLayout(firstType) }
        } else if (saved != null && (query == null || !edited)) { query = saved.query; layout = saved.layout }
    }
    LaunchedEffect(query, layout, edited) {
        val q = query; val l = layout
        repo.keepDraft(id, if (q != null && l != null && (isNew || edited)) ViewDraft(q, l) else null)
    }

    val type = allTypes.firstOrNull { it.id == query?.typeId }
    val fields = remember(type) { ViewsLogic.fields(type) }
    val name = if (isNew) "New view" else saved?.name.orEmpty()
    val board = layout?.let { ViewsLogic.isBoard(it) } == true
    val choiceProps = remember(type) { ViewsLogic.choiceProps(type) }
    var lastColumns by remember(id) { mutableStateOf<List<String>?>(null) }

    // The result: a page of rows at a time.
    var run by remember(id) { mutableStateOf<ViewRun?>(null) }
    var rows by remember(id) { mutableStateOf<List<ViewRow>>(emptyList()) }
    var stale by remember(id) { mutableStateOf(false) }
    var loading by remember(id) { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }

    suspend fun load(more: Boolean) {
        val q = query ?: return
        loading = true
        try {
            val offset = if (more) rows.size else 0
            val r = repo.run(q, if (more) 200 else if (board) 500 else 200, offset)
            run = r; rows = if (more) rows + r.rows else r.rows; stale = false
        } catch (e: GnotesException) {
            if (e.unauthorized) return
            if (e.status == 0) stale = true else toast.show(e.message ?: "Couldn't run the view", null, null)
        } finally { loading = false }
    }
    // Every change to the question runs it at once.
    LaunchedEffect(query, tick, typesLoaded, board) { if (query != null && typesLoaded) load(false) }

    var typeMenu by remember { mutableStateOf(false) }
    var addMenu by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<CondDraft?>(null) }
    var naming by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var columnsOpen by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val showTitle by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 160 } }
    val missing = !isNew && vs.loaded && saved == null

    fun fail(e: GnotesException) = toast.show(e.message ?: "Couldn't save the view", null, null)

    fun saveView() {
        val q = query ?: return; val l = layout ?: return
        if (isNew) { naming = "save"; return }
        scope.launch {
            busy = true
            try { repo.update(id, query = q, layout = l); toast.show("View saved", null, null); runCatching { repo.refresh() } } catch (e: GnotesException) { fail(e) } finally { busy = false }
        }
    }

    fun submitName(nm: String) {
        val kind = naming ?: return
        val q = query ?: return; val l = layout ?: return
        naming = null
        scope.launch {
            busy = true
            try {
                if (kind == "rename") repo.update(id, name = nm)
                else {
                    val v = repo.create(nm.take(60), q, l)
                    if (!isNew) repo.keepDraft(id, null)
                    toast.show("View saved", null, null)
                    runCatching { repo.refresh() }
                    nav.replace(Routes.view(v.id))
                }
            } catch (e: GnotesException) { fail(e) } finally { busy = false }
        }
    }

    fun makeNote() {
        val q = query ?: return; val t = type ?: return
        ops.newNote(ViewsLogic.newNoteNotebook(q, tree.notebooks), t.id, nav.openNote)
    }

    fun setKind(toBoard: Boolean) {
        val l = layout ?: return
        if (toBoard == ViewsLogic.isBoard(l)) return
        if (toBoard) {
            val g = choiceProps.firstOrNull() ?: return
            lastColumns = ViewsLogic.columnIds(l); layout = ViewsLogic.boardLayout(g.id)
        } else { layout = ViewsLogic.tableLayout(type, lastColumns); lastColumns = null }
    }

    /** The card moves at once and snaps back with a toast when the write fails. */
    fun moveCard(row: ViewRow, option: String?, group: PropDef) {
        if (stale) { toast.show("Needs a connection", null, null); return }
        val before = rows
        rows = ViewsLogic.withValue(rows, row.id, group, option)
        scope.launch {
            try {
                container.tree.setProps(row.id, mapOf(group.id to (option?.let { JsonPrimitive(it) } ?: JsonNull)))
                load(false)
            } catch (e: GnotesException) {
                rows = before
                toast.show(if (e.status != 0 && !e.message.isNullOrBlank()) e.message!! else "Couldn't move the card", null, null)
            }
        }
    }

    /** A note made from a column: typed, with the column's option set. Over REST, so it needs a connection. */
    fun newInColumn(option: String?, group: PropDef) {
        val q = query ?: return; val t = type ?: return
        if (stale) { toast.show("Needs a connection", null, null); return }
        scope.launch {
            try {
                val n = container.tree.createNote(ViewsLogic.newNoteNotebook(q, tree.notebooks), typeId = t.id)
                if (option != null) container.tree.setProps(n.id, mapOf(group.id to JsonPrimitive(option)))
                nav.openNote(n.id)
            } catch (e: GnotesException) { if (!e.unauthorized) toast.show(e.message ?: "Couldn't make the note", null, null) }
        }
    }

    fun openEditor(fieldId: String, at: Int?) {
        val f = fields.firstOrNull { it.id == fieldId } ?: return
        val q = query ?: return
        if (at == null && q.conds.size >= ViewsLogic.MAX_CONDS) { toast.show("A view has at most ${ViewsLogic.MAX_CONDS} conditions", null, null); return }
        editing = ViewsLogic.draftFor(f, at?.let { q.conds[it] }, at, tree.notebooks.firstOrNull { it.role == "owner" }?.id)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            Column {
                TopAppBar(
                    windowInsets = WindowInsets(0),
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = c.headerbarBg),
                    navigationIcon = { IconButton(onClick = nav.back) { GIconView("back", desc = "Back to Notes") } },
                    title = { if (showTitle) Text(name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    actions = {
                        if (type != null) LayoutSwitch(board, choiceProps.isNotEmpty()) { setKind(it) }
                        Spacer(Modifier.width(8.dp))
                        if (type?.mine == true) Box(
                            Modifier.size(44.dp).clip(RoundedCornerShape(GnotesTokens.Radius.md)).background(c.accentBg).clickable(role = Role.Button, onClickLabel = "New ${type.name.lowercase()}") { makeNote() }
                                .semantics { contentDescription = "New ${type.name.lowercase()}" },
                            Alignment.Center,
                        ) { GIconView("compose", tint = c.accentFg, size = 22) }
                        Box {
                            IconButton(onClick = { moreMenu = true }) { GIconView("more", desc = "View menu") }
                            GMenu(moreMenu, { moreMenu = false }) {
                                if (!isNew) DropdownMenuItem(text = { Text("Rename…") }, leadingIcon = { GIconView("rename", size = 20) }, onClick = { moreMenu = false; naming = "rename" })
                                if (!board) DropdownMenuItem(text = { Text("Columns…") }, leadingIcon = { GIconView("table", size = 20) }, onClick = { moreMenu = false; columnsOpen = true })
                                if (!isNew) DropdownMenuItem(text = { Text("Delete view", color = c.destructive) }, leadingIcon = { GIconView("trash", tint = c.destructive, size = 20) }, onClick = { moreMenu = false; deleting = true })
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                    },
                )
                HorizontalDivider(color = c.border)
            }
        },
    ) { pad ->
        BoxWithConstraints(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            val pageW = minOf(maxWidth, 1000.dp)
            val boxW = pageW - 32.dp
            val wide = boxW >= CARD_MAX_WIDTH
            val table = wide && !board
            PullToRefreshBox(isRefreshing = pulling.active, onRefresh = { haptics.pull(); tick++; scope.launch { pulling.run { runCatching { repo.refresh() } } } }, modifier = Modifier.width(pageW).fillMaxHeight()) {
                when {
                    missing -> EmptyState("No such view", "It may have been deleted on another device.", GIcon["table"], "Back to Notes") { nav.back() }
                    query == null -> {
                        if (isNew && typesLoaded && firstType == null) EmptyState("Make a type first", "A view lists the notes of one type, like Recipe or Book. Add a type from a note's Type menu.", GIcon["table"])
                        else Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                    }
                    else -> {
                        val q = query!!; val l = layout ?: ViewsLogic.defaultLayout(type)
                        val cols = remember(l, type, rows) { ViewsLogic.columns(l, type, rows) }
                        val r = run
                        val today = remember { java.time.LocalDate.now() }
                        val hs = rememberScrollState()
                        val tw = titleWidth(boxW, cols)
                        val cards = remember(rows, cols, run, tree.notebooks) { if (r == null) emptyList() else rows.map { ViewsLogic.card(it, cols, r, tree.notebooks, today) } }
                        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp)) {
                            item("hero") {
                                Column(Modifier.padding(top = 12.dp, bottom = 12.dp)) {
                                    Text("Views", color = c.dimFg, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                                    Text(name, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(if (r != null && type != null) ViewsLogic.countLine(r, type.name) else " ", color = c.dimFg, style = MaterialTheme.typography.bodyLarge)
                                }
                            }
                            item("filters") {
                                val sortChip: @Composable () -> Unit = {
                                    Box {
                                        ViewChip({ sortMenu = true }) { ChipText(sentence("Sort:", ViewsLogic.sortLabel(q, fields))) }
                                        GMenu(sortMenu, { sortMenu = false }) {
                                            val check: @Composable (Boolean) -> (@Composable () -> Unit)? = { on -> if (on) ({ GIconView("check", tint = c.accent, size = 18) }) else null }
                                            DropdownMenuItem(text = { Text(ViewsLogic.NEWEST) }, trailingIcon = check(q.sort.isEmpty()), onClick = { sortMenu = false; query = q.copy(sort = emptyList()) })
                                            ViewsLogic.sortable(fields).forEach { f ->
                                                listOf("asc", "desc").forEach { dir ->
                                                    DropdownMenuItem(
                                                        text = { Text("${f.name}: ${ViewsLogic.sortWord(f, dir)}") }, trailingIcon = check(q.sort.firstOrNull()?.let { it.field == f.id && it.dir == dir } == true),
                                                        onClick = { sortMenu = false; query = q.copy(sort = listOf(ViewSort(f.id, dir))) },
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                                Row(Modifier.padding(bottom = 4.dp), verticalAlignment = Alignment.Top) {
                                    FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Box {
                                            ViewChip({ typeMenu = true }) {
                                                if (type != null) GIconView(typeIconName(type.icon), size = 16)
                                                ChipText(sentence("Type is", type?.name ?: "gone"))
                                            }
                                            GMenu(typeMenu, { typeMenu = false }) {
                                                allTypes.filter { !it.deleted }.forEach { t ->
                                                    DropdownMenuItem(
                                                        text = { Text(t.name) }, leadingIcon = { GIconView(typeIconName(t.icon), size = 18) },
                                                        trailingIcon = if (t.id == q.typeId) ({ GIconView("check", tint = c.accent, size = 18) }) else null,
                                                        onClick = { typeMenu = false; if (t.id != q.typeId) { query = ViewsLogic.changeType(q, t); layout = ViewsLogic.defaultLayout(t) } },
                                                    )
                                                }
                                            }
                                        }
                                        q.conds.forEachIndexed { i, cond ->
                                            val f = fields.firstOrNull { it.id == cond.field } ?: return@forEachIndexed
                                            val value = if (ViewsLogic.needsValue(cond.op)) ViewsLogic.valueText(f, cond, r?.links.orEmpty(), tree.notebooks, noteTitle = { n -> tree.notes.firstOrNull { it.id == n }?.title }) else null
                                            Row(Modifier.heightIn(min = 44.dp).clip(CircleShape).background(c.buttonBg), verticalAlignment = Alignment.CenterVertically) {
                                                Box(Modifier.heightIn(min = 44.dp).clickable(role = Role.Button, onClickLabel = "Change ${f.name} condition") { openEditor(cond.field, i) }.padding(start = 16.dp, end = 4.dp), Alignment.CenterStart) {
                                                    ChipText(sentence("${f.name} ${ViewsLogic.opWord(cond.op)}", value), Modifier.widthIn(max = 260.dp))
                                                }
                                                Box(Modifier.size(44.dp).clickable(role = Role.Button, onClickLabel = "Remove ${f.name} condition") { query = q.copy(conds = q.conds.filterIndexed { j, _ -> j != i }) }, Alignment.Center) {
                                                    GIconView("close", tint = c.dimFg, size = 14, desc = "Remove ${f.name} condition")
                                                }
                                            }
                                        }
                                        Box {
                                            ViewChip({ addMenu = true }, accent = true) { GIconView("plus", tint = c.accent, size = 14); Text("Filter", fontSize = GnotesTokens.Text.md, fontWeight = FontWeight.SemiBold) }
                                            GMenu(addMenu, { addMenu = false }) {
                                                fields.forEach { f -> DropdownMenuItem(text = { Text(f.name) }, onClick = { addMenu = false; openEditor(f.id, null) }) }
                                            }
                                        }
                                        if (board) layout?.let { l -> ViewsLogic.groupProp(l, type) }?.let { g ->
                                            var groupMenu by remember { mutableStateOf(false) }
                                            Box {
                                                ViewChip({ groupMenu = true }) { ChipText(sentence("Group by:", g.name)) }
                                                GMenu(groupMenu, { groupMenu = false }) {
                                                    choiceProps.forEach { p ->
                                                        DropdownMenuItem(text = { Text(p.name) }, trailingIcon = if (p.id == g.id) ({ GIconView("check", tint = c.accent, size = 18) }) else null,
                                                            onClick = { groupMenu = false; layout = ViewsLogic.boardLayout(p.id) })
                                                    }
                                                }
                                            }
                                        }
                                        if (!table) sortChip()
                                    }
                                    if (table) { Spacer(Modifier.width(8.dp)); sortChip() }
                                }
                            }
                            if (r != null && r.ignored.isNotEmpty()) item("ignored") {
                                Text(if (r.ignored.size == 1) "A property this view used was removed, so one condition or sort is skipped." else "Properties this view used were removed, so some conditions or sorts are skipped.", color = c.dimFg, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp))
                            }
                            item("state") {
                                Row(Modifier.fillMaxWidth().heightIn(min = if (isNew || edited) 48.dp else 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    when {
                                        isNew -> { Text("Not saved yet", color = c.dimFg, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f)); Button(onClick = { saveView() }, enabled = !busy) { Text("Save view") } }
                                        edited -> {
                                            Text("Edited", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                                            OutlinedButton(onClick = { naming = "saveas" }, enabled = !busy) { Text("Save as new…") }
                                            Button(onClick = { saveView() }, enabled = !busy) { Text("Save view") }
                                        }
                                        else -> Spacer(Modifier.weight(1f))
                                    }
                                }
                                if (stale) Text("Offline, showing the last result", color = c.dimFg, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 8.dp))
                            }
                            when {
                                r == null -> item("loading") { Text(if (stale) "Offline" else "Loading…", color = c.dimFg, modifier = Modifier.padding(vertical = 24.dp)) }
                                rows.isEmpty() -> item("empty") {
                                    Box(Modifier.fillMaxWidth().height(340.dp)) {
                                        if (r.typeTotal == 0) EmptyState("No notes match", "You have no ${type?.name?.lowercase().orEmpty()} notes yet.", GIcon["table"])
                                        else EmptyState("No notes match", "Nothing fits these filters.", GIcon["table"], if (q.conds.isNotEmpty()) "Clear filters" else null) { query = q.copy(conds = emptyList()) }
                                    }
                                }
                                board -> {
                                    val g = ViewsLogic.groupProp(l, type)
                                    if (g == null || type == null) item("nogroup") {
                                        Box(Modifier.fillMaxWidth().height(340.dp)) { EmptyState("Nothing to Group By", "The property this board grouped by was removed.", GIcon["table"], "Show as a table") { setKind(false) } }
                                    } else {
                                        val actions = BoardActions(
                                            canMove = { row -> !stale && ViewsLogic.canMove(row, tree.notes, tree.notebooks) },
                                            onMove = { row, o -> moveCard(row, o, g) },
                                            onNew = if (type.mine) ({ o -> newInColumn(o, g) }) else null,
                                            onOpen = { nav.openNote(it) },
                                        )
                                        val hint: @Composable (Modifier) -> Unit = { m -> Text(ViewsLogic.boardHint(type.name, g, narrow = true /* Android has no drag yet; Move to is the only way on every width */), color = c.dimFg, fontSize = GnotesTokens.Text.sm, lineHeight = GnotesTokens.Text.smLine, modifier = m) }
                                        if (!wide) item("hint") { hint(Modifier.padding(bottom = 8.dp)) }
                                        item("board") {
                                            val n = ViewsLogic.boardColumns(rows, g).size
                                            val colW = if (!wide) pageW * 0.85f else maxOf(260.dp, (boxW - 12.dp * (n - 1)) / n)
                                            BoardColumns(rows, r, type, g, ViewsLogic.cardProps(l, type, g), pageW, colW, actions)
                                        }
                                        if (wide) item("hint") { hint(Modifier.padding(top = 12.dp)) }
                                    }
                                }
                                table -> {
                                    item("head") { ViewTableHeader(cols, tw, hs) }
                                    itemsIndexed(rows, key = { _, row -> row.id }) { i, row ->
                                        ViewTableRow(row, TreeLogic.displayTitle(row.title), cols, { col -> ViewsLogic.cells(row, col, r, tree.notebooks, today) }, tw, hs, last = i == rows.lastIndex) { nav.openNote(row.id) }
                                    }
                                }
                                else -> {
                                    itemsIndexed(cards, key = { _, card -> card.id }) { i, card -> ViewCardSlice(card, first = i == 0, last = i == cards.lastIndex) { nav.openNote(card.id) } }
                                }
                            }
                            if (r != null && r.total > rows.size) item("more") { LoadMoreRow { scope.launch { load(true) } } }
                        }
                    }
                }
            }
        }
    }

    editing?.let { d ->
        val f = fields.firstOrNull { it.id == d.field }
        if (f != null) CondSheet(container, f, d, tree.notebooks, existing = d.at != null, onDone = { cond ->
            val q = query
            if (q != null) ViewsLogic.withCond(q, d.at, cond)?.let { query = it } ?: toast.show("A view has at most ${ViewsLogic.MAX_CONDS} conditions", null, null)
            editing = null
        }, onDismiss = { editing = null })
    }
    if (columnsOpen) layout?.let { l -> ColumnsSheet(type, l, { layout = it }, { toast.show(it, null, null) }) { columnsOpen = false } }
    naming?.let { kind ->
        NameDialog(
            when (kind) { "rename" -> "Rename view"; "saveas" -> "Save as new view"; else -> "Save view" },
            initial = when (kind) { "rename" -> name; "saveas" -> "$name copy"; else -> "" },
            confirm = if (kind == "rename") "Rename" else "Save", onDismiss = { naming = null },
        ) { submitName(it) }
    }
    if (deleting) AlertDialog(
        onDismissRequest = { deleting = false }, title = { Text("Delete “$name”?") },
        text = { Text("The view goes away. The notes it lists stay where they are.") },
        confirmButton = { GTextButton(onClick = { deleting = false; scope.launch { try { repo.delete(id); nav.back() } catch (e: GnotesException) { fail(e) } } }) { Text("Delete view", color = c.destructive) } },
        dismissButton = { GTextButton(onClick = { deleting = false }, tone = Tone.Quiet) { Text("Cancel") } },
    )
}
