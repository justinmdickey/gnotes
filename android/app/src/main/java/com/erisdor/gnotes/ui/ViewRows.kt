package com.erisdor.gnotes.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.data.ViewCard
import com.erisdor.gnotes.data.ViewCell
import com.erisdor.gnotes.data.ViewColumn
import com.erisdor.gnotes.model.ViewRow

// The rows of a view: one outlined box made of slices, so a long list can stay lazy. Cards below 560 dp, a table above
// (the same width rule as the web's container query). Logic is in data/ViewsLogic.kt.

/** The width (dp) under which a view's rows are cards. */
val CARD_MAX_WIDTH = 560.dp

/**
 * One piece of the outlined box: draws the side lines, the rounded top on the first slice and the rounded bottom on the last,
 * and a rule above every slice but the first. A tap opens the row.
 */
@Composable
private fun Slice(first: Boolean, last: Boolean, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val c = Gnotes.colors
    val r = GroupRadius
    val shape = RoundedCornerShape(topStart = if (first) r else 0.dp, topEnd = if (first) r else 0.dp, bottomStart = if (last) r else 0.dp, bottomEnd = if (last) r else 0.dp)
    Box(
        modifier.fillMaxWidth().clip(shape).background(c.cardBg).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .drawBehind {
                val w = size.width; val h = size.height; val rr = r.toPx(); val sw = 1.dp.toPx(); val half = sw / 2
                val p = Path()
                // Left side up, across the top (rounded when first), down the right side, and the bottom (rounded when last).
                if (first) { p.moveTo(half, h); p.lineTo(half, rr); p.arcTo(Rect(half, half, half + 2 * (rr - half), half + 2 * (rr - half)), 180f, 90f, false); p.lineTo(w - rr, half); p.arcTo(Rect(w - half - 2 * (rr - half), half, w - half, half + 2 * (rr - half)), 270f, 90f, false); p.lineTo(w - half, h) }
                else { p.moveTo(half, 0f); p.lineTo(half, h); p.moveTo(w - half, 0f); p.lineTo(w - half, h) }
                drawPath(p, c.border, style = Stroke(sw))
                if (last) {
                    val b = Path()
                    b.moveTo(half, h - rr); b.arcTo(Rect(half, h - half - 2 * (rr - half), half + 2 * (rr - half), h - half), 180f, -90f, false); b.lineTo(w - rr, h - half)
                    b.arcTo(Rect(w - half - 2 * (rr - half), h - half - 2 * (rr - half), w - half, h - half), 90f, -90f, false)
                    drawPath(b, c.border, style = Stroke(sw))
                }
                if (!first) drawLine(c.border, Offset(0f, half), Offset(w, half), sw)
            },
    ) { content() }
}

@Composable
fun StarsText(n: Int, modifier: Modifier = Modifier) {
    Text("★".repeat(n), modifier.semantics { contentDescription = "$n of 5" }, color = Gnotes.colors.fg, fontSize = GnotesTokens.Text.md, lineHeight = GnotesTokens.Text.mdLine, maxLines = 1)
}

@Composable
private fun TagPill(text: String) {
    val c = Gnotes.colors
    Text(text, Modifier.clip(CircleShape).background(c.accentSoft).padding(horizontal = 8.dp, vertical = 2.dp), color = c.accent, fontSize = GnotesTokens.Text.xs, lineHeight = GnotesTokens.Text.xsLine, fontWeight = FontWeight.SemiBold, maxLines = 1)
}

/** The first slice of a phone list sits under the filter bar; [first] and [last] say where this card is in the box. */
@Composable
fun ViewCardSlice(card: ViewCard, first: Boolean, last: Boolean, onOpen: () -> Unit) {
    val c = Gnotes.colors
    Slice(first, last, onClick = onOpen) {
        Column(Modifier.padding(horizontal = GnotesTokens.Space.xl, vertical = GnotesTokens.Space.lg), verticalArrangement = Arrangement.spacedBy(GnotesTokens.Space.xs)) {
            Text(card.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (card.meta.isNotEmpty()) Text(card.meta.joinToString("  ·  "), color = c.dimFg, fontSize = GnotesTokens.Text.sm, lineHeight = GnotesTokens.Text.smLine)
            if (card.extras.isNotEmpty()) {
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(Modifier.padding(top = GnotesTokens.Space.xs), horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.md), verticalArrangement = Arrangement.spacedBy(GnotesTokens.Space.xs), itemVerticalAlignment = Alignment.CenterVertically) {
                    card.extras.forEach { x ->
                        when (x) {
                            is ViewCell.Choice -> OptionPill(x.option)
                            is ViewCell.Stars -> StarsText(x.n)
                            is ViewCell.Tag -> TagPill(x.text)
                            is ViewCell.Number -> Text(buildAnnotatedString { withStyle(SpanStyle(color = c.dimFg, fontSize = GnotesTokens.Text.xs)) { append(x.label + " ") }; append(x.text) }, fontSize = GnotesTokens.Text.sm)
                            is ViewCell.Meta -> {}
                        }
                    }
                }
            }
        }
    }
}

/** The width a column takes in the table, in dp. The title takes what is left, at least [TITLE_MIN]. */
fun columnWidth(c: ViewColumn): Dp = when (c.kind) {
    "choice" -> 124.dp; "rating" -> 112.dp; "number" -> 104.dp; "date", "updated" -> 108.dp; "daterange" -> 168.dp
    "tags" -> 150.dp; "notebook" -> 170.dp; else -> 180.dp
}
val TITLE_MIN = 220.dp

/** The title column's width for a table [avail] wide holding [cols]; the table scrolls sideways when this is [TITLE_MIN]. */
fun titleWidth(avail: Dp, cols: List<ViewColumn>): Dp = maxOf(TITLE_MIN, avail - cols.fold(0.dp) { a, c -> a + columnWidth(c) })

@Composable
fun ViewTableHeader(cols: List<ViewColumn>, title: Dp, scroll: ScrollState) {
    Slice(true, false) {
        Row(Modifier.horizontalScroll(scroll).heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            Cell(title, false) { HeadText("Title") }
            cols.forEach { c -> Cell(columnWidth(c), c.kind == "number" || c.kind == "rating") { HeadText(c.name, right = c.kind == "number" || c.kind == "rating") } }
        }
    }
}

@Composable
private fun HeadText(t: String, right: Boolean = false) =
    Text(t, color = Gnotes.colors.dimFg, fontSize = GnotesTokens.Text.xs, lineHeight = GnotesTokens.Text.xsLine, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = if (right) TextAlign.End else TextAlign.Start, modifier = if (right) Modifier.fillMaxWidth() else Modifier)

@Composable
private fun Cell(w: Dp, right: Boolean, content: @Composable () -> Unit) {
    Box(Modifier.width(w).padding(horizontal = GnotesTokens.Space.lg, vertical = GnotesTokens.Space.md), contentAlignment = if (right) Alignment.CenterEnd else Alignment.CenterStart) { content() }
}

@Composable
fun ViewTableRow(
    row: ViewRow, title: String, cols: List<ViewColumn>, cells: (ViewColumn) -> List<ViewCell>, titleW: Dp, scroll: ScrollState, last: Boolean, onOpen: () -> Unit,
) {
    val c = Gnotes.colors
    Slice(false, last, onClick = onOpen) {
        Row(Modifier.horizontalScroll(scroll).heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
            Cell(titleW, false) { Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            cols.forEach { col ->
                val right = col.kind == "number" || col.kind == "rating"
                Cell(columnWidth(col), right) {
                    val cs = cells(col)
                    if (cs.size == 1 || cs.isEmpty()) cs.forEach { CellView(it, c.dimFg) }
                    else @OptIn(ExperimentalLayoutApi::class) FlowRow(horizontalArrangement = Arrangement.spacedBy(GnotesTokens.Space.sm), verticalArrangement = Arrangement.spacedBy(GnotesTokens.Space.xs)) { cs.forEach { CellView(it, c.dimFg) } }
                }
            }
        }
    }
}

@Composable
private fun CellView(x: ViewCell, dim: Color) {
    when (x) {
        is ViewCell.Meta -> Text(x.text, fontSize = GnotesTokens.Text.md, lineHeight = GnotesTokens.Text.mdLine, maxLines = 1, overflow = TextOverflow.Ellipsis)
        is ViewCell.Choice -> OptionPill(x.option)
        is ViewCell.Stars -> StarsText(x.n)
        is ViewCell.Tag -> TagPill(x.text)
        is ViewCell.Number -> Text(x.text, fontSize = GnotesTokens.Text.md, lineHeight = GnotesTokens.Text.mdLine, maxLines = 1)
    }
}

/** "Load more" under the rows. */
@Composable
fun LoadMoreRow(onClick: () -> Unit) {
    GTextButton(onClick, Modifier.fillMaxWidth().padding(top = GnotesTokens.Space.md)) { Text("Load more") }
}
