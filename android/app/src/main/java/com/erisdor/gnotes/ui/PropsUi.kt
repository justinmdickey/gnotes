package com.erisdor.gnotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import kotlinx.coroutines.launch
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.data.LinkRef
import com.erisdor.gnotes.data.PropChange
import com.erisdor.gnotes.data.PropsLogic
import com.erisdor.gnotes.model.*
import java.time.Instant
import java.time.ZoneOffset

// The properties of a typed note (DESIGN-SYSTEM 6.3, "Properties of a typed note"): the type chip, the collapsed one-line
// summary, the grid, the editors per kind, the type picker and Linked by Property. Logic lives in data/PropsLogic.kt.

/** The note pane is this wide or wider (dp): the type and properties move to a 340 dp panel beside the text. */
val PANEL_MIN_WIDTH = 1040.dp
val PANEL_WIDTH = 340.dp
private val LABEL_WIDTH = 104.dp

/** A type icon the server names; `person` there is `person_type` here, and an unknown name draws as a plain note. */
fun typeIconName(name: String): String = when {
    name == "person" -> "person_type"
    name in setOf("note", "book", "recipe", "car", "plant", "person_type", "place", "project", "money", "health", "home", "star") -> name
    else -> "note"
}

private fun kindIcon(kind: String) = when (kind) {
    "text" -> "kind_text"; "number" -> "kind_number"; "date" -> "calendar"; "daterange" -> "kind_daterange"; "choice" -> "kind_choice"; "rating" -> "star"; else -> "link"
}

/** Everything the properties UI needs from the open note; the screen builds it, the composables only draw it. */
class PropsHost(
    val noteId: String,
    val type: TypeRef?,
    /** The type's definition (options, units); null until the types are loaded or when the type is someone else's and gone. */
    val def: NoteType?,
    val values: List<PropertyValue>,
    val canEdit: Boolean,
    val relations: List<RelationGroup>,
    val onChange: (PropChange) -> Unit,
    val onPickType: () -> Unit,
    val onOpenNote: (String) -> Unit,
    val onPickLink: (PropertyValue) -> Unit,
    val onToast: (String) -> Unit,
    /** Adds a property to the type (name, kind, multi); null when the type is not yours; returns the server's words on a refusal. */
    val onAddProperty: (suspend (String, String, Boolean) -> String?)? = null,
)

/** The grid is drawn for a typed note whose type is still there. */
fun PropsHost.hasGrid() = type != null && def?.deleted != true

// ---- the head above the title -------------------------------------------------------------------------------------------

/** The type chip and, for a typed note, the one-line summary; tapping the summary opens the grid below it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PropsHead(host: PropsHost, open: Boolean, onToggle: () -> Unit) {
    val c = Gnotes.colors
    Column(Modifier.fillMaxWidth()) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md), verticalArrangement = Arrangement.spacedBy(GnotesTokens.Space.xs), itemVerticalAlignment = Alignment.CenterVertically) {
            TypeChip(host.type, host.canEdit, host.onPickType)
            if (host.hasGrid()) {
                val chips = PropsLogic.summary(host.values, host.def?.properties.orEmpty())
                // One item, so FlowRow moves the whole line under the chip when it does not fit beside it (never half of it).
                Row(
                    Modifier.heightIn(min = 48.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = if (open) "Hide properties" else "Show properties", onClick = onToggle)
                        .padding(horizontal = GnotesTokens.Space.md).semantics { contentDescription = if (open) "Hide properties" else "Show properties" },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.sm),
                ) {
                    if (open) Text("Hide properties", color = c.dimFg, style = MaterialTheme.typography.bodyMedium)
                    else {
                        chips.forEach { ch ->
                            Text(
                                ch.text, Modifier.clip(CircleShape).background(c.buttonBg).padding(horizontal = 10.dp, vertical = 2.dp),
                                color = c.fg, fontSize = GnotesTokens.Text.xs, lineHeight = GnotesTokens.Text.xsLine, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (chips.isEmpty()) Text("Properties", color = c.dimFg, style = MaterialTheme.typography.bodyMedium)
                    }
                    GIconView(if (open) "chevron_up" else "expand", tint = c.dimFg, size = 14)
                }
            }
        }
    }
}

/** "No type" or the type's icon and name, with a chevron when the person can change it. */
@Composable
fun TypeChip(type: TypeRef?, canEdit: Boolean, onClick: () -> Unit) {
    val c = Gnotes.colors
    if (type == null) return
    val label = type?.name ?: "No type"
    val base = Modifier.heightIn(min = 48.dp).clip(CircleShape)
    Row(
        (if (canEdit) base.clickable(role = Role.Button, onClickLabel = "Change the note type", onClick = onClick) else base)
            .semantics { contentDescription = "Note type: $label" }
            .padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.clip(CircleShape).background(c.buttonBg).padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            GIconView(typeIconName(type?.icon ?: "note"), tint = if (type != null) c.accent else c.dimFg, size = 14)
            Text(label, color = if (type != null) c.fg else c.dimFg, fontSize = GnotesTokens.Text.sm, lineHeight = GnotesTokens.Text.smLine, fontWeight = FontWeight.SemiBold, maxLines = 1)
            if (canEdit) GIconView("expand", tint = c.dimFg, size = 12)
        }
    }
}

// ---- the grid -----------------------------------------------------------------------------------------------------------

/** The two-column grid: names in a 104 dp column, values filling the rest. [panel] drops the hint beside empty stars. */
@Composable
fun PropGrid(host: PropsHost, panel: Boolean = false, modifier: Modifier = Modifier) {
    val c = Gnotes.colors
    val defs = host.def?.properties.orEmpty()
    Column(modifier.fillMaxWidth()) {
        host.values.forEach { v ->
            val d = defs.firstOrNull { it.id == v.id }
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.Top) {
                Row(Modifier.width(LABEL_WIDTH).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md)) {
                    GIconView(kindIcon(v.kind), tint = c.dimFg, size = 14)
                    Text(v.name, color = c.dimFg, fontSize = GnotesTokens.Text.sm, lineHeight = GnotesTokens.Text.smLine, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Box(Modifier.weight(1f).heightIn(min = 48.dp).padding(start = GnotesTokens.Space.md), contentAlignment = Alignment.CenterStart) {
                    PropValueEditor(host, v, d, panel)
                }
            }
        }
        host.onAddProperty?.let { AddPropertyRow(it) }
    }
}

private val ADD_KINDS = listOf("text" to "Text", "number" to "Number", "date" to "Date", "daterange" to "Date range", "choice" to "Choice", "rating" to "Rating", "link" to "Link to a note")

/** "Add property": a name and a kind, added to the type for every note that uses it (the web's add popover). */
@Composable
private fun AddPropertyRow(add: suspend (String, String, Boolean) -> String?) {
    val c = Gnotes.colors
    var open by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf("text") }
    var multi by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Row(Modifier.heightIn(min = 48.dp).clip(CircleShape).clickable(role = Role.Button) { open = true }.padding(end = GnotesTokens.Space.md), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md)) {
        GIconView("plus", tint = c.dimFg, size = 14); Text("Add property", color = c.dimFg, fontSize = GnotesTokens.Text.sm)
    }
    if (open) AlertDialog(
        onDismissRequest = { if (!busy) open = false },
        title = { Text("Add property") },
        text = {
            Column {
                OutlinedTextField(name, { name = it.take(40) }, singleLine = true, label = { Text("Name") }, modifier = Modifier.fillMaxWidth())
                ADD_KINDS.forEach { (k, label) ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.RadioButton) { kind = k }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(kind == k, onClick = null); Spacer(Modifier.width(12.dp)); GIconView(kindIcon(k), tint = c.dimFg, size = 16); Spacer(Modifier.width(8.dp)); Text(label)
                    }
                }
                if (kind == "link") Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Checkbox) { multi = !multi }, verticalAlignment = Alignment.CenterVertically) { Checkbox(multi, { multi = it }); Text("Can hold several notes") }
                error?.let { Text(it, color = c.destructive, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            GTextButton(enabled = name.isNotBlank() && !busy, onClick = {
                busy = true; error = null
                scope.launch { val e = add(name, kind, multi); busy = false; if (e == null) { open = false; name = ""; kind = "text"; multi = false } else error = e }
            }) { Text("Add") }
        },
        dismissButton = { GTextButton(enabled = !busy, onClick = { open = false }, tone = Tone.Quiet) { Text("Cancel") } },
    )
}

@Composable
private fun Empty() = Text("Empty", color = Gnotes.colors.dimFg, style = MaterialTheme.typography.bodyLarge)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PropValueEditor(host: PropsHost, v: PropertyValue, d: PropDef?, panel: Boolean) {
    val c = Gnotes.colors
    val edit = host.canEdit
    when (v.kind) {
        "text" -> if (edit) TextEditor(v.name, PropsLogic.text(v).orEmpty(), KeyboardType.Text, { s -> PropsLogic.setText(v, s)?.let(host.onChange) })
            else PropsLogic.text(v)?.let { Text(it, style = MaterialTheme.typography.bodyLarge) } ?: Empty()
        "number" -> {
            val n = PropsLogic.number(v)
            if (edit) NumberEditor(v.name, n, d, host.onToast) { PropsLogic.setNumber(v, it)?.let(host.onChange) }
            else if (n != null) Text(PropsLogic.formatNumber(n, d), style = MaterialTheme.typography.bodyLarge) else Empty()
        }
        "date" -> {
            val iso = PropsLogic.text(v)
            var picking by remember { mutableStateOf(false) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val shown = iso?.let { PropsLogic.formatDate(it) }
                val base = Modifier.heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically)
                Box(if (edit) base.clickable(role = Role.Button, onClickLabel = "Choose a date") { picking = true }.semantics { contentDescription = "${v.name}: choose a date" } else base, contentAlignment = Alignment.CenterStart) {
                    if (shown != null) Text(shown, style = MaterialTheme.typography.bodyLarge) else Empty()
                }
                if (edit && iso != null) IconButton(onClick = { PropsLogic.setDate(v, null)?.let(host.onChange) }, Modifier.size(48.dp)) { GIconView("close", tint = c.dimFg, size = 14, desc = "Clear ${v.name}") }
            }
            if (picking) {
                val start = iso?.let { runCatching { java.time.LocalDate.parse(it).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull() }
                val ds = rememberDatePickerState(initialSelectedDateMillis = start)
                DatePickerDialog(
                    onDismissRequest = { picking = false },
                    confirmButton = { GTextButton(onClick = { ds.selectedDateMillis?.let { ms -> PropsLogic.setDate(v, Instant.ofEpochMilli(ms).atOffset(ZoneOffset.UTC).toLocalDate().toString())?.let(host.onChange) }; picking = false }) { Text("Set") } },
                    dismissButton = { GTextButton(onClick = { picking = false }, tone = Tone.Quiet) { Text("Cancel") } },
                ) { DatePicker(ds) }
            }
        }
        "daterange" -> {
            val r = PropsLogic.range(v)
            var picking by remember { mutableStateOf(false) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val shown = PropsLogic.formatRange(r)
                val base = Modifier.heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically)
                Box(if (edit) base.clickable(role = Role.Button, onClickLabel = "Choose dates") { picking = true }.semantics { contentDescription = "${v.name}: choose dates" } else base, contentAlignment = Alignment.CenterStart) {
                    if (shown != null) Text(shown, style = MaterialTheme.typography.bodyLarge) else Empty()
                }
                if (edit && !r.isEmpty) IconButton(onClick = { PropsLogic.setDateRange(v, null, null)?.let(host.onChange) }, Modifier.size(48.dp)) { GIconView("close", tint = c.dimFg, size = 14, desc = "Clear ${v.name}") }
            }
            if (picking) {
                fun ms(iso: String?) = iso?.let { runCatching { java.time.LocalDate.parse(it).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull() }
                fun day(ms: Long?) = ms?.let { Instant.ofEpochMilli(it).atOffset(ZoneOffset.UTC).toLocalDate().toString() }
                val ds = rememberDateRangePickerState(initialSelectedStartDateMillis = ms(r.start), initialSelectedEndDateMillis = ms(r.end), initialDisplayedMonthMillis = ms(r.start ?: r.end))
                DatePickerDialog(
                    onDismissRequest = { picking = false },
                    confirmButton = { GTextButton(onClick = { PropsLogic.setDateRange(v, day(ds.selectedStartDateMillis), day(ds.selectedEndDateMillis))?.let(host.onChange); picking = false }) { Text("Set") } },
                    dismissButton = {
                        Row {
                            if (ds.selectedEndDateMillis != null) GTextButton(onClick = { ds.setSelection(ds.selectedStartDateMillis, null) }, tone = Tone.Quiet) { Text("Clear finish") }
                            GTextButton(onClick = { picking = false }, tone = Tone.Quiet) { Text("Cancel") }
                        }
                    },
                ) { DateRangePicker(ds, Modifier.weight(1f, fill = false), title = null, showModeToggle = false) }
            }
        }
        "choice" -> {
            val opt = d?.options?.firstOrNull { it.id == v.optionId } ?: PropsLogic.text(v)?.let { PropOption(v.optionId.orEmpty(), it, "plain") }
            var menu by remember { mutableStateOf(false) }
            Box {
                Box(
                    Modifier.heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically).then(if (edit && d != null) Modifier.clickable(role = Role.DropdownList, onClickLabel = "Choose") { menu = true } else Modifier)
                        .semantics { contentDescription = "${v.name}: choose" },
                    contentAlignment = Alignment.CenterStart,
                ) { if (opt != null) OptionPill(opt) else Empty() }
                if (edit && d != null) GMenu(menu, { menu = false }) {
                    d.options.forEach { o ->
                        DropdownMenuItem(
                            text = { OptionPill(o) }, onClick = { menu = false; PropsLogic.setChoice(v, d, o.id)?.let(host.onChange) },
                            trailingIcon = { if (o.id == v.optionId) GIconView("check", tint = c.accent, size = 18) },
                        )
                    }
                    if (opt != null) DropdownMenuItem(text = { Text("None", color = c.dimFg) }, onClick = { menu = false; PropsLogic.setChoice(v, d, null)?.let(host.onChange) })
                }
            }
        }
        "rating" -> {
            val r = PropsLogic.rating(v)
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(verticalArrangement = Arrangement.Center, itemVerticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.offset(x = (if (panel) -8 else -14).dp).semantics { contentDescription = "${v.name}: ${if (r == 0) "not rated" else "$r of 5"}" }) {
                    (1..5).forEach { n ->
                        val lit = n <= r
                        Box(
                            Modifier.size(width = if (panel) 34.dp else 48.dp, height = 48.dp).then(if (edit) Modifier.clickable(role = Role.RadioButton, onClickLabel = "$n ${if (n == 1) "star" else "stars"}") { PropsLogic.setRating(v, n)?.let(host.onChange) } else Modifier),
                            contentAlignment = Alignment.Center,
                        ) { GIconView(if (lit) "star_filled" else "star", tint = if (lit) c.fg else c.active, size = 20) }
                    }
                }
            }
        }
        "link" -> LinkEditor(host, v, d)
        else -> Text(PropsLogic.display(v, d) ?: "", color = c.dimFg)
    }
}

@Composable
fun OptionPill(o: PropOption) {
    val c = Gnotes.colors
    val (bg, fg) = when (o.style) { "accent" -> c.accentSoft to c.accent; "strong" -> c.fg to c.viewBg; else -> c.buttonBg to c.fg }
    Text(o.label, Modifier.clip(CircleShape).background(bg).padding(horizontal = 10.dp, vertical = 3.dp), color = fg, fontSize = GnotesTokens.Text.sm, lineHeight = GnotesTokens.Text.smLine, fontWeight = FontWeight.SemiBold, maxLines = 1)
}

/** One line of text saved when it loses focus or on Done. */
@Composable
private fun TextEditor(name: String, value: String, keyboard: KeyboardType, commit: (String) -> Unit, modifier: Modifier = Modifier) {
    val c = Gnotes.colors
    var text by remember(value) { mutableStateOf(value) }
    var focused by remember { mutableStateOf(false) }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    BasicTextField(
        text, { text = it.take(PropsLogic.TEXT_MAX).replace("\n", " ") },
        modifier.fillMaxWidth().heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically)
            .onFocusChanged { if (focused && !it.isFocused) commit(text); focused = it.isFocused }
            .semantics { contentDescription = name },
        singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.fg), cursorBrush = SolidColor(c.accentBg),
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { commit(text); focusManager.clearFocus() }),
        decorationBox = { inner -> Box(contentAlignment = Alignment.CenterStart) { if (text.isEmpty()) Empty(); inner() } },
    )
}

@Composable
private fun NumberEditor(name: String, value: Double?, def: PropDef?, toast: (String) -> Unit, commit: (Double?) -> Unit) {
    val c = Gnotes.colors
    // Shows the formatted number (with its unit) at rest and the bare number while typing, as the web does.
    var text by remember(value) { mutableStateOf(value?.let { PropsLogic.formatNumber(it, def) }.orEmpty()) }
    var focused by remember { mutableStateOf(false) }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    fun done() {
        val t = text.trim()
        if (t.isEmpty()) commit(null)
        else PropsLogic.parseNumber(t)?.let(commit) ?: run { toast("That isn't a number"); text = value?.let { PropsLogic.formatNumber(it, def) }.orEmpty() }
    }
    BasicTextField(
        text, { text = it },
        Modifier.fillMaxWidth().heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically)
            .onFocusChanged {
                if (it.isFocused && !focused) text = value?.let { n -> if (n % 1.0 == 0.0) n.toLong().toString() else n.toString() }.orEmpty()
                if (focused && !it.isFocused) { done(); }
                focused = it.isFocused
            }
            .semantics { contentDescription = name },
        singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.fg), cursorBrush = SolidColor(c.accentBg),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
        decorationBox = { inner -> Box(contentAlignment = Alignment.CenterStart) { if (text.isEmpty()) Empty(); inner() } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LinkEditor(host: PropsHost, v: PropertyValue, d: PropDef?) {
    val c = Gnotes.colors
    val links = PropsLogic.links(v)
    val multi = d?.multi ?: v.multi
    FlowRow(horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.sm), verticalArrangement = Arrangement.spacedBy(GnotesTokens.Space.xs), itemVerticalAlignment = Alignment.CenterVertically) {
        links.forEach { l ->
            val pillR = with(androidx.compose.ui.platform.LocalDensity.current) { GnotesTokens.Radius.md.toPx() }
            Row(Modifier.heightIn(min = 48.dp).drawBehind { drawRoundRect(c.buttonBg, androidx.compose.ui.geometry.Offset(0f, (size.height - 32.dp.toPx()) / 2), androidx.compose.ui.geometry.Size(size.width, 32.dp.toPx()), androidx.compose.ui.geometry.CornerRadius(pillR)) }, verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "Open") { host.onOpenNote(l.id) }.padding(start = 10.dp, end = if (host.canEdit) 4.dp else 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    GIconView("note", tint = c.dimFg, size = 14)
                    Text(l.title.ifBlank { "New Note" }, fontSize = GnotesTokens.Text.sm, lineHeight = GnotesTokens.Text.smLine, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp))
                }
                if (host.canEdit) Box(Modifier.size(48.dp).clickable(role = Role.Button, onClickLabel = "Remove") { PropsLogic.setLinks(v, d, links - l)?.let(host.onChange) }, Alignment.Center) { GIconView("close", tint = c.dimFg, size = 12, desc = "Remove ${l.title}") }
            }
        }
        if (host.canEdit && (multi || links.isEmpty())) {
            if (multi) Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = "Link a note") { host.onPickLink(v) }.semantics { contentDescription = "Add a note to ${v.name}" }, Alignment.Center) { GIconView("plus", tint = c.dimFg, size = 16) }
            else Box(Modifier.heightIn(min = 48.dp).clickable(role = Role.Button) { host.onPickLink(v) }.semantics { contentDescription = "${v.name}: choose a note" }, Alignment.CenterStart) { Empty() }
        } else if (links.isEmpty()) Empty()
    }
}

// ---- Linked by Property -------------------------------------------------------------------------------------------------

/** Notes whose link properties point at this one, a group per type and property. */
@Composable
fun RelationsBlock(groups: List<RelationGroup>, notebookName: (String?) -> String, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    if (groups.isEmpty()) return
    val c = Gnotes.colors
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.padding(top = GnotesTokens.Space.sm, bottom = GnotesTokens.Space.xs), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md)) {
            GIconView("link", tint = c.dimFg, size = 14)
            Text("Linked by property", color = c.dimFg, fontSize = GnotesTokens.Text.sm, lineHeight = GnotesTokens.Text.smLine, fontWeight = FontWeight.SemiBold)
        }
        groups.forEach { g ->
            Text("${g.typeName} · ${g.propName}", color = c.dimFg, fontSize = GnotesTokens.Text.xs, lineHeight = GnotesTokens.Text.xsLine, modifier = Modifier.padding(top = GnotesTokens.Space.sm, bottom = 2.dp))
            g.notes.forEach { n ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "Open") { onOpen(n.id) }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(n.title.ifBlank { "New Note" }, Modifier.weight(1f, fill = false), color = c.accent, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val nb = notebookName(n.notebookId)
                    if (nb.isNotEmpty()) Text(nb, Modifier.padding(start = 12.dp), color = c.dimFg, fontSize = GnotesTokens.Text.sm, maxLines = 1)
                }
            }
        }
    }
}

// ---- the wide panel -----------------------------------------------------------------------------------------------------

/** The 340 dp panel beside the note: the type (its picker), the grid, then Linked by property under a rule. */
@Composable
fun PropsPanel(host: PropsHost, notebookName: (String?) -> String, modifier: Modifier = Modifier) {
    val c = Gnotes.colors
    Row(modifier.width(PANEL_WIDTH).fillMaxHeight().background(c.sidebarBg)) {
        VerticalDivider(color = c.border)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = GnotesTokens.Space.xl, vertical = GnotesTokens.Space.lg)) {
            if (host.hasGrid() && host.type != null) {
                val base = Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(GnotesTokens.Radius.sm))
                Row(
                    (if (host.canEdit) base.clickable(role = Role.Button, onClickLabel = "Change the note type", onClick = host.onPickType) else base).semantics { contentDescription = "Note type: ${host.type.name}" },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md),
                ) {
                    GIconView(typeIconName(host.type.icon), size = 16)
                    Text(host.type.name, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (host.canEdit) GIconView("expand", tint = c.dimFg, size = 12)
                }
                PropGrid(host, panel = true)
                if (host.relations.isNotEmpty()) { Spacer(Modifier.height(GnotesTokens.Space.xl)); HorizontalDivider(color = c.border); Spacer(Modifier.height(GnotesTokens.Space.xl)) }
            } else if (host.type == null && host.canEdit) {
                TypeChip(null, true, host.onPickType)
            }
            RelationsBlock(host.relations, notebookName, host.onOpenNote)
        }
    }
}
