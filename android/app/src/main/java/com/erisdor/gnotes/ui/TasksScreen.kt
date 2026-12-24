package com.erisdor.gnotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.AppContainer
import com.erisdor.gnotes.data.TasksLogic
import com.erisdor.gnotes.model.TaskItem
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TasksScreen(container: AppContainer, displayName: String, baseUrl: String, onSignOut: () -> Unit) {
    val nav = LocalNavigator.current
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    val st by container.tasks.state.collectAsState()
    val tree by container.tree.state.collectAsState()
    val today = remember { LocalDate.now() }
    var query by rememberSaveable { mutableStateOf("") }
    var picked by rememberSaveable { mutableStateOf(container.ui.tasksScope) }
    var showDone by rememberSaveable { mutableStateOf(false) }
    val pulling = rememberPulling()
    val haptics = rememberHaptics()
    var adding by remember { mutableStateOf(false) }
    // The clock, for Up Next: once a minute is as fine as its labels get.
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(30_000); now = LocalDateTime.now() } }
    // Reminders need the notification permission (Android 13+): ask the first time Tasks opens.
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val askNotify = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) askNotify.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        container.tasks.refresh()
    }
    RefreshOnForeground(container)
    // The first load says why on the page; later ones, with a list to look at, in a toast.
    var failed by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(st.error) { st.error?.let { if (st.loaded) toast.show(it, null, null) else failed = it; container.tasks.dismissError() } }

    val board = remember(st.items, tree.notebooks, tree.notes, picked, query, now) { TasksLogic.board(st.items, tree.notebooks, tree.notes, picked, query, now) }
    fun tick(t: TaskItem, done: Boolean) {
        scope.launch {
            val next = container.tasks.setDone(t, done)
            when {
                next != null -> toast.show("Next: ${TasksLogic.whenLabel(next, t.time, today).text}", null, null)
                done -> toast.show("Checked off", "Undo") { scope.launch { container.tasks.setDone(t, false) } }
            }
        }
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background, contentWindowInsets = WindowInsets(0),
        topBar = {
            Column(Modifier.background(Gnotes.colors.headerbarBg)) {
                AppHeader("Tasks", actions = { AccountMenu(displayName, baseUrl, container.updates, { nav.go(com.erisdor.gnotes.ui.nav.Routes.SETTINGS) }, onSignOut) })
                TasksLogic.counts(st.items, today).takeIf { it.isNotEmpty() }?.let { Text(it, Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp), color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodySmall) }
                SearchField(query, { query = it }, "Search tasks", Modifier.padding(horizontal = GnotesTokens.Space.xl).padding(bottom = GnotesTokens.Space.md))
                if (board.scopes.isNotEmpty()) LazyRow(
                    contentPadding = PaddingValues(horizontal = GnotesTokens.Space.xl), horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md),
                    modifier = Modifier.padding(bottom = GnotesTokens.Space.md),
                ) {
                    items(board.scopes, key = { it.id }) { s -> Pill(s.label, board.showing == s.id) { picked = s.id; container.ui.tasksScope = s.id } }
                }
            }
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { adding = true }, modifier = Modifier.liftForToast(), containerColor = Gnotes.colors.accentBg, contentColor = Gnotes.colors.accentFg) { GIconView("plus", desc = "New task") }
        },
    ) { pad ->
        PullToRefreshBox(isRefreshing = pulling.active, onRefresh = { haptics.pull(); scope.launch { pulling.run { container.tasks.refresh() } } }, modifier = Modifier.padding(pad).fillMaxSize()) {
            when {
                !st.loaded && failed != null -> EmptyState("Couldn't load your tasks", failed!!, GIcon["offline"], "Try again") { failed = null; scope.launch { container.tasks.refresh() } }
                !st.loaded -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp) }
                board.isEmpty && query.isNotBlank() -> EmptyState("No results", "No open task has “${query.trim()}”.", GIcon["search"])
                board.isEmpty -> EmptyState("Nothing to do", "Checkboxes in your notes show up here. Type “- [ ]” in a note, or add one with +.", GIcon["checklist"])
                else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                    if (board.upNext.isNotEmpty()) {
                        item(key = "h:next") { SectionHeader("Up next", rowMotion()) }
                        itemsIndexed(board.upNext, key = { _, it -> "n" + it.key }) { i, t -> TaskRow(t, TasksLogic.nextLabel(t, now), { nav.openNote(t.note) }, rowMotion().groupRow(i, board.upNext.size)) { tick(t, it) } }
                    }
                    board.sections.forEach { sec ->
                        item(key = "h:" + sec.key) { SectionHeader(sec.label, rowMotion()) }
                        itemsIndexed(sec.items, key = { _, it -> sec.key + it.key }) { i, t -> TaskRow(t, t.due?.let { TasksLogic.whenLabel(it, t.time, today) }, { nav.openNote(t.note) }, rowMotion().groupRow(i, sec.items.size)) { tick(t, it) } }
                    }
                    if (board.done.isNotEmpty()) {
                        item(key = "done") {
                            GTextButton(onClick = { showDone = !showDone }, Modifier.padding(horizontal = GroupMargin, vertical = GnotesTokens.Space.lg)) {
                                Text(if (showDone) "Hide done" else "Show ${board.done.size} done")
                            }
                        }
                        if (showDone) itemsIndexed(board.done, key = { _, it -> "d" + it.key }) { i, t -> TaskRow(t, null, { nav.openNote(t.note) }, rowMotion().groupRow(i, board.done.size)) { tick(t, it) } }
                    }
                }
            }
        }
    }
    if (adding) AddTaskSheet(onDismiss = { adding = false }) { text, due, time, repeat ->
        scope.launch {
            try { container.tasks.add(text, due, time, repeat); toast.show("Added to Inbox", null, null) }
            catch (e: Exception) { toast.show(e.message ?: "Couldn't add the task", null, null) }
        }
    }
}

/** A choice chip: a 34 dp pill with a hairline outline; the one that is on is filled blue. */
@Composable
fun Pill(label: String, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick, shape = androidx.compose.foundation.shape.CircleShape, modifier = modifier.heightIn(min = 34.dp),
        color = if (on) Gnotes.colors.accentBg else androidx.compose.ui.graphics.Color.Transparent, contentColor = if (on) Gnotes.colors.accentFg else Gnotes.colors.dimFg,
        border = if (on) null else androidx.compose.foundation.BorderStroke(1.dp, Gnotes.colors.border),
    ) {
        Box(Modifier.padding(horizontal = 14.dp), Alignment.Center) { Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, maxLines = 1) }
    }
}

@Composable
private fun TaskRow(t: TaskItem, due: TasksLogic.Label?, onOpen: () -> Unit, modifier: Modifier = Modifier, onTick: (Boolean) -> Unit) {
    val haptics = rememberHaptics()
    Row(modifier.fillMaxWidth().clickable(onClick = onOpen).heightIn(min = GnotesTokens.Size.row).padding(end = GnotesTokens.Space.xl), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(GnotesTokens.Size.row, GnotesTokens.Size.touch)
                .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Checkbox) { haptics.toggle(!t.done); onTick(!t.done) }
                .semantics { contentDescription = if (t.done) "Done, tap to reopen" else "Check off" },
            Alignment.Center,
        ) { TickBox(t.done) }
        Column(Modifier.weight(1f).padding(vertical = GnotesTokens.Space.md)) {
            Text(
                com.erisdor.gnotes.data.TreeRepository.stripMarks(t.text), style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = if (t.done) Gnotes.colors.dimFg else Gnotes.colors.fg, textDecoration = if (t.done) TextDecoration.LineThrough else null,
            )
            val sub = listOfNotNull(t.title.ifBlank { "New note" }, t.column).joinToString(" › ") + (t.repeat?.let { " · " + TasksLogic.repeatLabel(it) } ?: "")
            Text(sub, color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (due != null && due.text.isNotEmpty()) {
            val color = when (due.tone) { TasksLogic.Tone.Late -> Gnotes.colors.destructive; TasksLogic.Tone.Today, TasksLogic.Tone.Soon -> Gnotes.colors.accent; else -> Gnotes.colors.dimFg }
            Row(Modifier.padding(start = GnotesTokens.Space.md), horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.xs), verticalAlignment = Alignment.CenterVertically) {
                if (t.time != null) GIconView("bell", tint = color, size = 14)
                Text(due.text, color = color, style = MaterialTheme.typography.bodySmall, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun AddTaskSheet(onDismiss: () -> Unit, onAdd: (String, String?, String?, String?) -> Unit) {
    val today = remember { LocalDate.now() }
    var text by remember { mutableStateOf("") }
    var date by remember { mutableStateOf<LocalDate?>(null) }
    /** Which Due chip is on: none, today, tomorrow, weekend, next week or pick. */
    var due by remember { mutableStateOf("none") }
    var time by remember { mutableStateOf<LocalTime?>(null) }
    var remind by remember { mutableStateOf("none") }
    var repeat by remember { mutableStateOf<String?>(null) }
    var pickDate by remember { mutableStateOf(false) }
    var pickTime by remember { mutableStateOf(false) }
    val is24 = android.text.format.DateFormat.is24HourFormat(androidx.compose.ui.platform.LocalContext.current)
    fun clock(t: LocalTime) = t.format(java.time.format.DateTimeFormatter.ofPattern(if (is24) "HH:mm" else "h:mm a"))
    @Composable fun Chips(title: String, content: @Composable FlowRowScope.() -> Unit) {
        Column(verticalArrangement = Arrangement.spacedBy(GnotesTokens.Space.sm)) {
            Text(title, color = Gnotes.colors.dimFg, style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md), verticalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md), content = content)
        }
    }
    GSheet(onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = GnotesTokens.Space.xl2).padding(bottom = GnotesTokens.Space.xl2), verticalArrangement = Arrangement.spacedBy(GnotesTokens.Space.xl)) {
            Text("New task", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), placeholder = { Text("What needs doing?") }, singleLine = true)
            Chips("Due") {
                Pill("No date", due == "none") { due = "none"; date = null; time = null; remind = "none"; repeat = null }
                listOf("today" to "Today", "tomorrow" to "Tomorrow", "weekend" to "Weekend", "next week" to "Next week").forEach { (id, label) ->
                    Pill(label, due == id) { due = id; date = TasksLogic.quickDue(id, today) }
                }
                Pill(if (due == "pick" && date != null) date!!.format(java.time.format.DateTimeFormatter.ofPattern("MMM d")) else "Pick a date…", due == "pick") { pickDate = true }
            }
            Chips("Remind me") {
                Pill("No time", remind == "none") { remind = "none"; time = null }
                listOf(10 to "In 10 minutes", 30 to "In 30 minutes", 60 to "In 1 hour").forEach { (min, label) ->
                    Pill(label, remind == "in$min") {
                        val at = LocalDateTime.now().plusMinutes(min.toLong()).withSecond(0).withNano(0)
                        remind = "in$min"; time = at.toLocalTime(); date = at.toLocalDate(); due = if (at.toLocalDate() == today) "today" else "tomorrow"
                    }
                }
                Pill(if (remind == "at" && time != null) clock(time!!) else "At a time…", remind == "at") { pickTime = true }
            }
            Chips("Repeat") {
                Pill("Never", repeat == null) { repeat = null }
                TasksLogic.REPEATS.forEach { r -> Pill(TasksLogic.repeatLabel(r), repeat == r) { repeat = r; if (date == null) { date = today; due = "today" } } }
            }
            Text("Goes to your Inbox note.", color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodyMedium)
            Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md)) {
                GTextButton(onClick = onDismiss, tone = Tone.Quiet) { Text("Cancel") }
                Button(onClick = { onAdd(text.trim(), date?.toString(), time?.let { "%02d:%02d".format(it.hour, it.minute) }, repeat); onDismiss() }, enabled = text.isNotBlank()) { Text("Add") }
            }
        }
    }
    if (pickDate) {
        val s = rememberDatePickerState()
        DatePickerDialog(
            onDismissRequest = { pickDate = false },
            confirmButton = { GTextButton(onClick = { s.selectedDateMillis?.let { date = Instant.ofEpochMilli(it).atOffset(ZoneOffset.UTC).toLocalDate(); due = "pick" }; pickDate = false }) { Text("Set") } },
            dismissButton = { GTextButton(onClick = { pickDate = false }, tone = Tone.Quiet) { Text("Cancel") } },
        ) { DatePicker(s) }
    }
    if (pickTime) {
        val s = rememberTimePickerState(is24Hour = is24)
        AlertDialog(
            onDismissRequest = { pickTime = false },
            confirmButton = { GTextButton(onClick = { time = LocalTime.of(s.hour, s.minute); remind = "at"; if (date == null) { date = today; due = "today" }; pickTime = false }) { Text("Set") } },
            dismissButton = { GTextButton(onClick = { pickTime = false }, tone = Tone.Quiet) { Text("Cancel") } },
            text = { TimePicker(s) },
        )
    }
}
