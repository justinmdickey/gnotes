package com.erisdor.gnotes.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.data.Kanban

/**
 * A ```kanban block drawn as a board: a column per `## Name`, a card per list line, scrolling sideways. [src] is the block's own Markdown (fences
 * included) and every change calls [onChange] with the whole block, rewritten by [Kanban] in the smallest way. The reading view and the block
 * editor draw the same composable. Tap a card to edit it, hold it for Move to / Delete, tap a task's box to tick it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun KanbanBoard(src: String, editable: Boolean, startEditing: Pair<Int, Int>? = null, onChange: ((String) -> String) -> Unit) {
    val c = Gnotes.colors
    val board = remember(src) { Kanban.parse(src) }
    var editing by remember { mutableStateOf(startEditing) }
    var renaming by remember { mutableStateOf<Int?>(null) }
    val colW: Dp = minOf((LocalConfiguration.current.screenWidthDp * 0.8f).dp, 280.dp)
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).semantics { contentDescription = "Kanban board" },
        horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.lg), verticalAlignment = Alignment.Top,
    ) {
        board.columns.forEachIndexed { ci, col ->
            Column(
                Modifier.width(colW).clip(RoundedCornerShape(GnotesTokens.Radius.lg)).background(c.raised).border(1.dp, c.hairline, RoundedCornerShape(GnotesTokens.Radius.lg)).padding(GnotesTokens.Space.md),
                verticalArrangement = Arrangement.spacedBy(GnotesTokens.Space.sm),
            ) {
                Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md)) {
                    Box(Modifier.weight(1f)) {
                        if (editable && renaming == ci) InlineField(
                            col.title, MdType.body.copy(fontWeight = FontWeight.Bold, color = c.fg), "Column name",
                            onText = { onChange { s -> Kanban.setTitle(s, ci, it) } }, onNext = { renaming = null }, onBlur = { if (renaming == ci) renaming = null },
                        ) else Text(
                            col.title.ifBlank { "Untitled" }, Modifier.fillMaxWidth().heightIn(min = 36.dp).then(if (editable) Modifier.clickable(role = Role.Button, onClickLabel = "Rename column") { renaming = ci } else Modifier).padding(vertical = 6.dp),
                            style = MdType.body.copy(fontWeight = FontWeight.Bold), color = if (col.title.isBlank()) c.dimFg else c.fg,
                        )
                    }
                    Text(col.cards.size.toString(), color = c.dimFg, fontSize = GnotesTokens.Text.md, modifier = Modifier.padding(end = 6.dp))
                }
                col.cards.forEachIndexed { ki, card ->
                    CardView(
                        card, ci, ki, board, editable, isEditing = editing == (ci to ki),
                        onEdit = { editing = ci to ki },
                        onText = { onChange { s -> Kanban.setCard(s, ci, ki, it) } },
                        onTick = { onChange { s -> Kanban.toggle(s, ci, ki) } },
                        onNext = { val a = Kanban.addCard(src, ci, ki); onChange { s -> Kanban.addCard(s, ci, ki).src }; editing = ci to a.index },
                        onBlur = { text ->
                            if (editing == (ci to ki)) editing = null
                            // A card left empty goes away (checked against the board as it is now, so a second report does nothing).
                            if (text.isBlank() && card.text.isBlank()) {
                                editing?.let { (ec, ek) -> if (ec == ci && ek > ki) editing = ec to ek - 1 }
                                onChange { s -> Kanban.deleteCard(s, ci, ki) }
                            }
                        },
                        onMove = { to -> onChange { s -> Kanban.moveCard(s, ci, ki, to, (Kanban.parse(s).columns.getOrNull(to)?.cards?.size ?: 0)) } },
                        onDelete = { onChange { s -> Kanban.deleteCard(s, ci, ki) } },
                    )
                }
                if (editable) Row(
                    Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(GnotesTokens.Radius.md))
                        .clickable(role = Role.Button, onClickLabel = "Add card to ${col.title}") { val a = Kanban.addCard(src, ci); onChange { s -> Kanban.addCard(s, ci).src }; editing = ci to a.index }
                        .padding(horizontal = GnotesTokens.Space.lg),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md),
                ) {
                    GIconView("plus", tint = c.accent, size = 14)
                    Text("Add card", color = c.accent, fontSize = GnotesTokens.Text.md, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        if (editable) Row(
            Modifier.width(if (board.columns.isEmpty()) colW else 160.dp).heightIn(min = 52.dp).clip(RoundedCornerShape(GnotesTokens.Radius.lg)).border(1.dp, c.hairline, RoundedCornerShape(GnotesTokens.Radius.lg))
                .clickable(role = Role.Button, onClickLabel = "Add column") { onChange { s -> Kanban.addColumn(s) }; renaming = board.columns.size }
                .padding(horizontal = GnotesTokens.Space.lg),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md),
        ) {
            GIconView("plus", tint = c.accent, size = 14)
            Text("Add column", color = c.accent, fontSize = GnotesTokens.Text.md, fontWeight = FontWeight.SemiBold)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CardView(
    card: Kanban.Card, ci: Int, ki: Int, board: Kanban.Board, editable: Boolean, isEditing: Boolean,
    onEdit: () -> Unit, onText: (String) -> Unit, onTick: () -> Unit, onNext: () -> Unit, onBlur: (String) -> Unit, onMove: (Int) -> Unit, onDelete: () -> Unit,
) {
    val c = Gnotes.colors
    val haptics = rememberHaptics()
    var menu by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(GnotesTokens.Radius.md)
    val done = card.done == true
    Box(
        Modifier.fillMaxWidth().clip(shape).background(c.cardBg).border(1.dp, c.border, shape).semantics { contentDescription = "Card" }
            .then(if (editable && !isEditing) Modifier.combinedClickable(role = Role.Button, onClickLabel = "Edit card", onLongClickLabel = "Card menu", onLongClick = { haptics.hold(); menu = true }, onClick = onEdit) else Modifier),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = GnotesTokens.Space.lg, vertical = GnotesTokens.Space.md), verticalAlignment = Alignment.Top) {
            if (card.done != null) Box(
                Modifier.width(31.dp).heightIn(min = 30.dp)
                    .then(if (editable) Modifier.clickable(role = Role.Checkbox, onClickLabel = if (done) "Reopen" else "Mark done", onClick = { haptics.toggle(!done); onTick() }) else Modifier),
                Alignment.CenterStart,
            ) { TickBox(done, c) }
            val style = MdType.body.copy(textDecoration = if (done) TextDecoration.LineThrough else null, color = if (done) c.dimFg else c.fg)
            Box(Modifier.weight(1f).heightIn(min = 30.dp), Alignment.CenterStart) {
                if (isEditing) InlineField(card.text, style, "Card text", onText = onText, onNext = { if (card.text.isNotBlank()) onNext() else onBlur(card.text) }, onBlur = onBlur)
                else Text(card.text, style = style)
            }
        }
        GMenu(menu, { menu = false }) {
            val others = board.columns.withIndex().filter { it.index != ci }
            if (others.isNotEmpty()) {
                Text("Move to", Modifier.padding(horizontal = 16.dp, vertical = 6.dp), color = c.dimFg, fontSize = GnotesTokens.Text.sm)
                others.forEach { (i, col) ->
                    DropdownMenuItem(text = { Text("Move to ▸ ${col.title.ifBlank { "Untitled" }}") }, onClick = { menu = false; onMove(i) })
                }
            }
            DropdownMenuItem(text = { Text("Delete card", color = c.destructive) }, onClick = { menu = false; onDelete() })
        }
    }
}

/** A one-line text field that takes focus when it appears, reports every change, and reports when focus leaves it. */
@Composable
private fun InlineField(
    text: String, style: androidx.compose.ui.text.TextStyle, label: String,
    onText: (String) -> Unit, onNext: () -> Unit, onBlur: (String) -> Unit,
) {
    var value by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    var had by remember { mutableStateOf(false) }
    val fr = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { fr.requestFocus() } }
    LaunchedEffect(text) { if (!had && text != value.text) value = value.copy(text = text, selection = TextRange(text.length)) }
    BasicTextField(
        value = value,
        onValueChange = { v ->
            val t = v.text.replace("\n", " ")
            value = v.copy(text = t)
            if (t != text) onText(t)
        },
        modifier = Modifier.fillMaxWidth().focusRequester(fr).semantics { contentDescription = label }.onFocusChanged {
            if (it.isFocused) had = true else if (had) { had = false; onBlur(value.text) }
        },
        textStyle = style,
        cursorBrush = SolidColor(Gnotes.colors.accentBg),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        keyboardActions = KeyboardActions(onNext = { onNext() }),
    )
}
