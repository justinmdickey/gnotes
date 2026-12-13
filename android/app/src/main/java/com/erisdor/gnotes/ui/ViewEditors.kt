package com.erisdor.gnotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.AppContainer
import com.erisdor.gnotes.data.*
import com.erisdor.gnotes.model.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

// The pieces a view's filter bar opens: the condition editor, the columns list, the chips themselves.

/** A chip on the filter bar: a pill on the button colour; [onClick] null makes the plain label for a split chip's half. */
@Composable
fun ViewChip(onClick: () -> Unit, modifier: Modifier = Modifier, accent: Boolean = false, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier.heightIn(min = 44.dp).clip(CircleShape).background(Gnotes.colors.buttonBg).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) { CompositionLocalProvider(LocalContentColor provides if (accent) Gnotes.colors.accent else Gnotes.colors.fg) { content() } }
}

/** "Time is under **30 min**": the words, then the value in bold. */
fun sentence(prefix: String, value: String?) = buildAnnotatedString {
    append(prefix)
    if (!value.isNullOrEmpty()) { append(" "); withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(value) } }
}

@Composable
fun ChipText(text: androidx.compose.ui.text.AnnotatedString, modifier: Modifier = Modifier) =
    Text(text, modifier, fontSize = GnotesTokens.Text.md, lineHeight = GnotesTokens.Text.mdLine, maxLines = 1, overflow = TextOverflow.Ellipsis)

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun CondSheet(
    container: AppContainer, field: ViewField, start: CondDraft, notebooks: List<Notebook>, existing: Boolean,
    onDone: (ViewCond) -> Unit, onDismiss: () -> Unit,
) {
    val c = Gnotes.colors
    var d by remember { mutableStateOf(start) }
    var error by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(false) }
    var pickDate by remember { mutableStateOf(false) }
    var tags by remember { mutableStateOf<List<String>>(emptyList()) }
    val tree by container.tree.state.collectAsState()
    LaunchedEffect(field.kind) {
        if (field.kind == "tag") try { tags = container.tree.read { a, s -> a.tags(s) }.map { it.tag } } catch (_: GnotesException) {}
    }
    val label = "${field.name} filter"
    GSheet(onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = GnotesTokens.Space.xl2).padding(bottom = GnotesTokens.Space.xl2), verticalArrangement = Arrangement.spacedBy(GnotesTokens.Space.xl)) {
            Text(label, style = MaterialTheme.typography.titleLarge)
            Column(verticalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md)) {
                Text("Condition", color = c.dimFg, style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md), verticalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md)) {
                    ViewsLogic.opsFor(field.kind).forEach { op -> Pill(ViewsLogic.opWord(op), d.op == op) { d = d.copy(op = op); error = null } }
                }
            }
            if (ViewsLogic.needsValue(d.op)) when (field.kind) {
                "text", "title" -> OutlinedTextField(d.text, { d = d.copy(text = it.take(500)) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Value") })
                "number", "rating" -> OutlinedTextField(d.text, { d = d.copy(text = it) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Value") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                "date", "updated" -> Column(verticalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md)) {
                    Text("When", color = c.dimFg, style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md), verticalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md)) {
                        Pill("A date", d.mode == "on") { d = d.copy(mode = "on") }
                        Pill("Today", d.mode == "today") { d = d.copy(mode = "today") }
                        Pill("Days from today", d.mode == "days") { d = d.copy(mode = "days") }
                    }
                    if (d.mode == "on") OutlinedButton(onClick = { pickDate = true }) { Text(if (d.date.isNotBlank()) PropsLogic.formatDate(d.date) else "Choose a date…") }
                    if (d.mode == "days") {
                        OutlinedTextField(d.days.toString(), { v -> val n = v.toIntOrNull(); if (n != null) d = d.copy(days = n.coerceIn(-36500, 36500)) else if (v.isEmpty()) d = d.copy(days = 0) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Days from today") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        Text("Negative for days ago.", color = c.dimFg, style = MaterialTheme.typography.bodySmall)
                    }
                }
                "choice" -> Column {
                    Text("Options", color = c.dimFg, style = MaterialTheme.typography.labelMedium)
                    field.prop?.options.orEmpty().forEach { o ->
                        val on = o.id in d.choices
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Checkbox) { d = d.copy(choices = if (on) d.choices - o.id else d.choices + o.id) }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Checkbox(on, onCheckedChange = null); OptionPill(o)
                        }
                    }
                }
                "link" -> OutlinedButton(onClick = { picking = true }) {
                    Text(d.ref?.let { id -> tree.notes.firstOrNull { it.id == id }?.title?.ifBlank { "New note" } ?: "A note" } ?: "Choose a note…", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                "tag" -> Column(verticalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md)) {
                    OutlinedTextField(d.text, { d = d.copy(text = it) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Tag") }, placeholder = { Text("work") })
                    if (tags.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md), verticalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md)) {
                        tags.take(12).forEach { t -> Pill("#$t", d.text.trim().removePrefix("#").lowercase() == t) { d = d.copy(text = t) } }
                    }
                }
                "notebook" -> Column {
                    Text("Includes the notebooks inside it.", color = c.dimFg, style = MaterialTheme.typography.bodySmall)
                    notebooks.sortedBy { TasksLogic.place(notebooks, it.id).joinToString(" › ").lowercase() }.forEach { nb ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.RadioButton) { d = d.copy(ref = nb.id) }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            RadioButton(d.ref == nb.id, onClick = null); Text(TasksLogic.place(notebooks, nb.id).joinToString(" › "), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                "pinned" -> Column {
                    listOf(true to "Pinned", false to "Not pinned").forEach { (v, l) ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.RadioButton) { d = d.copy(flag = v) }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            RadioButton(d.flag == v, onClick = null); Text(l, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
            error?.let { Text(it, color = c.destructive, style = MaterialTheme.typography.bodyMedium) }
            Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md)) {
                GTextButton(onClick = onDismiss, tone = Tone.Quiet) { Text("Cancel") }
                Button(onClick = {
                    val b = ViewsLogic.build(field, d)
                    if (b.cond != null) onDone(b.cond) else error = b.error
                }) { Text(if (existing) "Done" else "Add") }
            }
        }
    }
    if (picking) LinkPickerSheet(container, "", emptySet(), onPick = { d = d.copy(ref = it.id) }, onDismiss = { picking = false })
    if (pickDate) {
        val start0 = runCatching { LocalDate.parse(d.date).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()
        val ds = rememberDatePickerState(initialSelectedDateMillis = start0)
        DatePickerDialog(
            onDismissRequest = { pickDate = false },
            confirmButton = { GTextButton(onClick = { ds.selectedDateMillis?.let { ms -> d = d.copy(date = Instant.ofEpochMilli(ms).atOffset(ZoneOffset.UTC).toLocalDate().toString()) }; pickDate = false }) { Text("Set") } },
            dismissButton = { GTextButton(onClick = { pickDate = false }, tone = Tone.Quiet) { Text("Cancel") } },
        ) { DatePicker(ds) }
    }
}

/** The Columns list: tick what the table shows. The title is always first. */
@Composable
fun ColumnsSheet(type: NoteType?, layout: kotlinx.serialization.json.JsonObject, onChange: (kotlinx.serialization.json.JsonObject) -> Unit, onToast: (String) -> Unit, onDismiss: () -> Unit) {
    val c = Gnotes.colors
    GSheet(onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = GnotesTokens.Space.xl2).padding(bottom = GnotesTokens.Space.xl2)) {
            Text("Columns", style = MaterialTheme.typography.titleLarge)
            Text("The title is always first.", color = c.dimFg, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp))
            val chosen = ViewsLogic.columnIds(layout)
            ViewsLogic.allColumns(type).forEach { col ->
                val on = col.id in chosen
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Checkbox) { ViewsLogic.toggleColumn(layout, type, col.id)?.let(onChange) ?: onToast("A table has at most 12 columns") }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Checkbox(on, onCheckedChange = null); Text(col.name, style = MaterialTheme.typography.bodyLarge)
                }
            }
            Row(Modifier.align(Alignment.End).padding(top = 12.dp)) { Button(onClick = onDismiss) { Text("Done") } }
        }
    }
}
