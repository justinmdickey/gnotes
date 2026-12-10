package com.erisdor.gnotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.data.ViewsLogic
import com.erisdor.gnotes.model.PropDef
import com.erisdor.gnotes.model.PropOption
import com.erisdor.gnotes.model.ViewRow
import com.erisdor.gnotes.model.ViewRun

// A board: a view's notes as cards in one column per option of a choice property (spec: properties-and-views.md, Phase 4).
// Columns scroll sideways, cards move with their menu ("Move to") and a column's foot makes a new note of the type.

/** What the board needs from the screen: how to open, move and make notes. */
class BoardActions(
    val canMove: (ViewRow) -> Boolean,
    val onMove: (ViewRow, String?) -> Unit,
    /** Null when you can't make notes of this type. */
    val onNew: ((String?) -> Unit)?,
    val onOpen: (String) -> Unit,
)

/** The columns, [colW] wide each, in a row that bleeds to the page edges inside a [pageW] wide page. */
@Composable
fun BoardColumns(rows: List<ViewRow>, run: ViewRun, type: com.erisdor.gnotes.model.NoteType, group: PropDef, cardProps: List<PropDef>, pageW: Dp, colW: Dp, actions: BoardActions) {
    val cols = remember(rows, group) { ViewsLogic.boardColumns(rows, group) }
    val moves = remember(group) { group.options }
    val today = remember { java.time.LocalDate.now() }
    Row(
        Modifier.requiredWidth(pageW).horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp).semantics { contentDescription = "${group.name} board" },
        horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.lg), verticalAlignment = Alignment.Top,
    ) {
        cols.forEach { col ->
            BoardColumn(col, type.name, colW, actions.onNew?.let { n -> { n(col.id) } }) {
                col.rows.forEach { row ->
                    BoardCardView(ViewsLogic.boardCard(row, cardProps, run, today), moves, col.id, actions.canMove(row), onMove = { actions.onMove(row, it) }) { actions.onOpen(row.id) }
                }
            }
        }
    }
}

@Composable
private fun BoardColumn(col: ViewsLogic.BoardColumn, typeName: String, width: Dp, onNew: (() -> Unit)?, cards: @Composable ColumnScope.() -> Unit) {
    val c = Gnotes.colors
    Column(
        Modifier.width(width).clip(RoundedCornerShape(GnotesTokens.Radius.lg)).background(c.hover).padding(GnotesTokens.Space.md).semantics { contentDescription = "${col.label}, ${col.rows.size}" },
        verticalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md),
    ) {
        Row(Modifier.padding(start = 4.dp, top = 4.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md)) {
            OptionPill(PropOption("", col.label, col.style))
            Text(col.rows.size.toString(), color = c.dimFg, fontSize = GnotesTokens.Text.md)
        }
        cards()
        if (onNew != null) Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(GnotesTokens.Radius.md)).clickable(role = Role.Button, onClickLabel = "New ${typeName.lowercase()} in ${col.label}") { onNew() }.padding(horizontal = GnotesTokens.Space.lg),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md),
        ) {
            GIconView("plus", tint = c.accent, size = 14)
            Text("New $typeName", color = c.accent, fontSize = GnotesTokens.Text.md, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun BoardCardView(card: ViewsLogic.BoardCard, options: List<PropOption>, current: String?, movable: Boolean, onMove: (String?) -> Unit, onOpen: () -> Unit) {
    val c = Gnotes.colors
    var menu by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(GnotesTokens.Radius.md)
    Box(Modifier.fillMaxWidth().clip(shape).background(c.cardBg).border(1.dp, c.border, shape).clickable(role = Role.Button, onClick = onOpen)) {
        Column(Modifier.fillMaxWidth().padding(start = GnotesTokens.Space.lg, top = GnotesTokens.Space.lg, bottom = GnotesTokens.Space.lg, end = if (movable) 44.dp else GnotesTokens.Space.lg), verticalArrangement = Arrangement.spacedBy(GnotesTokens.Space.xs)) {
            Text(card.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
            card.lead?.let { Text(it, color = c.dimFg, fontSize = GnotesTokens.Text.sm, lineHeight = GnotesTokens.Text.smLine, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            if (card.stars != null || card.foot.isNotEmpty()) {
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md), verticalArrangement = Arrangement.spacedBy(GnotesTokens.Space.xs), itemVerticalAlignment = Alignment.CenterVertically) {
                    card.stars?.let { StarsText(it) }
                    card.foot.forEach { Text(it, color = c.dimFg, fontSize = GnotesTokens.Text.sm, lineHeight = GnotesTokens.Text.smLine) }
                }
            }
        }
        if (movable) Box(Modifier.align(Alignment.TopEnd)) {
            Box(Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = "Card menu") { menu = true }.semantics { contentDescription = "Move ${card.title}" }, Alignment.Center) { GIconView("more", size = 20) }
            DropdownMenu(menu, { menu = false }) {
                options.forEach { o ->
                    DropdownMenuItem(
                        text = { Text("Move to ${o.label}") }, trailingIcon = if (o.id == current) ({ GIconView("check", tint = c.accent, size = 18) }) else null,
                        onClick = { menu = false; if (o.id != current) onMove(o.id) },
                    )
                }
            }
        }
    }
}

/** The Table / Board switch: a pill with the chosen side raised, as on the web. */
@Composable
fun LayoutSwitch(board: Boolean, canBoard: Boolean, onPick: (Boolean) -> Unit) {
    val c = Gnotes.colors
    Row(Modifier.height(44.dp).clip(CircleShape).background(c.buttonBg).padding(4.dp).semantics { contentDescription = "Layout" }, verticalAlignment = Alignment.CenterVertically) {
        @Composable fun side(label: String, on: Boolean, enabled: Boolean, pick: () -> Unit) {
            Box(
                Modifier.fillMaxHeight().clip(CircleShape).then(if (on) Modifier.background(c.cardBg, CircleShape).border(1.dp, c.border, CircleShape) else Modifier)
                    .clickable(enabled = enabled, role = Role.Tab, onClickLabel = label) { pick() }.padding(horizontal = 14.dp).semantics { selected = on },
                Alignment.Center,
            ) { Text(label, fontSize = GnotesTokens.Text.md, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, color = if (enabled) c.fg else c.dimFg.copy(alpha = 0.5f)) }
        }
        side("Table", !board, true) { onPick(false) }
        side("Board", board, canBoard) { onPick(true) }
    }
}
