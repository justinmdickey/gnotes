package com.erisdor.gnotes.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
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
import java.time.LocalTime
import java.time.ZoneOffset

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TasksScreen(container: AppContainer, displayName: String, baseUrl: String, onSignOut: () -> Unit) {
    val nav = LocalNavigator.current
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    val st by container.tasks.state.collectAsState()
    val today = remember { LocalDate.now() }
    var query by rememberSaveable { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    // Reminders need the notification permission (Android 13+): ask the first time Tasks opens.
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val askNotify = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) askNotify.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        container.tasks.refresh()
    }
    LaunchedEffect(st.error) { st.error?.let { toast.show(it, null, null); container.tasks.dismissError() } }

    val groups = TasksLogic.grouped(st.items, today, query)
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background, contentWindowInsets = WindowInsets(0),
        topBar = {
            Column {
                TopAppBar(
                    windowInsets = WindowInsets(0), colors = TopAppBarDefaults.topAppBarColors(containerColor = Gnotes.colors.headerbarBg),
                    title = {
                        Column {
                            Text("Tasks", style = MaterialTheme.typography.titleLarge)
                            val line = TasksLogic.counts(st.items, today)
                            if (line.isNotEmpty()) Text(line, color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodySmall)
                        }
                    },
                    actions = { Avatar(displayName) { nav.go(com.erisdor.gnotes.ui.nav.Routes.SETTINGS) }; Spacer(Modifier.width(8.dp)) },
                )
                OutlinedTextField(
                    query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), singleLine = true,
                    placeholder = { Text("Filter tasks") }, shape = MaterialTheme.shapes.extraLarge,
                )
                HorizontalDivider(color = Gnotes.colors.border)
            }
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { adding = true }, containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) {
                Icon(Icons.Filled.Add, "New task")
            }
        },
    ) { pad ->
        PullToRefreshBox(isRefreshing = st.refreshing, onRefresh = { scope.launch { container.tasks.refresh() } }, modifier = Modifier.padding(pad).fillMaxSize()) {
            if (st.loaded && groups.isEmpty()) {
                EmptyState(if (query.isBlank()) "Nothing to do" else "No matching tasks", "Checkboxes in your notes show up here. Tap + to add one to your Inbox.", GIcon["checklist"])
            } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                groups.forEach { (bucket, tasks) ->
                    item(key = "h${bucket.name}") { SectionHeader(bucket.label) }
                    items(tasks, key = { it.key }) { t ->
                        TaskRow(t, today, onOpen = { nav.openNote(t.note) }, onTick = { done ->
                            scope.launch {
                                val next = container.tasks.setDone(t, done)
                                when {
                                    next != null -> toast.show("Repeats: next ${TasksLogic.dueLabel(next, today).text}", null, null)
                                    done -> toast.show("Done", "Undo") { scope.launch { container.tasks.setDone(t, false) } }
                                }
                            }
                        })
                    }
                }
            }
        }
    }
    if (adding) AddTaskSheet(onDismiss = { adding = false }) { text, due, time, repeat ->
        scope.launch { try { container.tasks.add(text, due, time, repeat); toast.show("Added to Inbox", null, null) } catch (e: Exception) { toast.show(e.message ?: "Couldn't add the task.", null, null) } }
    }
}

@Composable
private fun TaskRow(t: TaskItem, today: LocalDate, onOpen: () -> Unit, onTick: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onOpen).heightIn(min = 56.dp).padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(t.done, onTick)
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(
                t.text, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                textDecoration = if (t.done) TextDecoration.LineThrough else null,
            )
            val sub = listOfNotNull(t.title.takeIf { it.isNotBlank() }).joinToString()
            if (sub.isNotEmpty()) Text(sub, color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodySmall, maxLines = 1)
        }
        if (t.due != null) {
            val l = TasksLogic.whenLabel(t.due, t.time, today)
            val color = when (l.tone) { TasksLogic.Tone.Late -> Gnotes.colors.destructive; TasksLogic.Tone.Today -> Gnotes.colors.accent; else -> Gnotes.colors.dimFg }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (t.time != null) GIconView("bell", tint = color, size = 14)
                if (t.repeat != null) GIconView("repeat", tint = color, size = 14)
                Text(l.text, color = color, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddTaskSheet(onDismiss: () -> Unit, onAdd: (String, String?, String?, String?) -> Unit) {
    var text by remember { mutableStateOf("") }
    var date by remember { mutableStateOf<String?>(null) }
    var time by remember { mutableStateOf<String?>(null) }
    var repeat by remember { mutableStateOf<String?>(null) }
    var pickDate by remember { mutableStateOf(false) }
    var pickTime by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("New task", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text("What needs doing?") }, singleLine = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = { pickDate = true }, label = { Text(date ?: "Date") }, leadingIcon = { GIconView("calendar", size = 18) })
                AssistChip(onClick = { pickTime = true }, label = { Text(time ?: "Time") }, enabled = date != null, leadingIcon = { GIconView("bell", size = 18) })
            }
            if (date != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TasksLogic.REPEATS.forEach { r -> FilterChip(repeat == r, { repeat = if (repeat == r) null else r }, label = { Text(r) }) }
            }
            Button(onClick = { onAdd(text, date, time, repeat); onDismiss() }, enabled = text.isNotBlank(), modifier = Modifier.align(Alignment.End)) { Text("Add") }
        }
    }
    if (pickDate) {
        val s = rememberDatePickerState()
        DatePickerDialog(
            onDismissRequest = { pickDate = false },
            confirmButton = { TextButton(onClick = { s.selectedDateMillis?.let { date = Instant.ofEpochMilli(it).atOffset(ZoneOffset.UTC).toLocalDate().toString() }; pickDate = false }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { date = null; time = null; repeat = null; pickDate = false }) { Text("Clear") } },
        ) { DatePicker(s) }
    }
    if (pickTime) {
        val s = rememberTimePickerState(is24Hour = true)
        AlertDialog(
            onDismissRequest = { pickTime = false },
            confirmButton = { TextButton(onClick = { time = LocalTime.of(s.hour, s.minute).toString(); pickTime = false }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { time = null; pickTime = false }) { Text("No time") } },
            text = { TimePicker(s) },
        )
    }
}
