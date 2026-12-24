package com.erisdor.gnotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp

/*
 * The lifted group every section and list stands on: the card colour, radius 14, 12 dp from the screen's edges, a 1 dp hairline
 * around it and between its rows. [RowGroup] is for a few rows, [groupRow] for the rows of a lazy list.
 */

val GroupRadius: Dp = 14.dp
val GroupMargin: Dp = 12.dp

/** Rows on one group; the lines between them follow the rows that are there, so a hidden row leaves no double line. */
@Composable
fun RowGroup(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val line = Gnotes.colors.hairline
    // y of the line above every row but the first
    val cuts = remember { mutableStateOf(emptyList<Int>()) }
    Layout(
        content,
        modifier.groupSlice(first = true, last = true, fill = Gnotes.colors.cardBg, line = line).drawWithContent {
            drawContent()
            val w = 1.dp.toPx()
            cuts.value.forEach { y -> drawLine(line, Offset(0f, y + w / 2), Offset(size.width, y + w / 2), w) }
        },
    ) { measurables, constraints ->
        val gap = 1.dp.roundToPx()
        val rows = measurables.map { it.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)) }.filter { it.height > 0 }
        val height = rows.sumOf { it.height } + gap * (rows.size - 1).coerceAtLeast(0)
        layout(constraints.constrainWidth(rows.maxOfOrNull { it.width } ?: 0), height) {
            var y = 0
            val at = mutableListOf<Int>()
            rows.forEachIndexed { i, r ->
                if (i > 0) { at += y; y += gap }
                r.placeRelative(0, y)
                y += r.height
            }
            cuts.value = at
        }
    }
}

/** Row [index] of [count] in a lazy list, drawn as its slice of one group, with the group's side margin. [fill] is opaque, so a swipe hides what is behind. */
@Composable
fun Modifier.groupRow(index: Int, count: Int, fill: Color = Gnotes.colors.cardBg): Modifier =
    padding(horizontal = GroupMargin).groupSlice(index == 0, index == count - 1, fill, Gnotes.colors.hairline)

/** The outline of row [index] of [count]: only the first and last row have round corners. */
fun groupShape(index: Int, count: Int): RoundedCornerShape = sliceShape(index == 0, index == count - 1)

private fun sliceShape(first: Boolean, last: Boolean): RoundedCornerShape {
    val top = if (first) GroupRadius else 0.dp
    val bottom = if (last) GroupRadius else 0.dp
    return RoundedCornerShape(top, top, bottom, bottom)
}

private fun Modifier.groupSlice(first: Boolean, last: Boolean, fill: Color, line: Color): Modifier =
    clip(sliceShape(first, last)).background(fill).drawWithContent {
        drawContent()
        val w = 1.dp.toPx()
        val r = GroupRadius.toPx()
        // The outline of the whole group, moved so that only this row's part of it falls inside the clip.
        val y0 = if (first) w / 2 else -2 * r
        val y1 = if (last) size.height - w / 2 else size.height + 2 * r
        drawRoundRect(line, Offset(w / 2, y0), Size(size.width - w, y1 - y0), CornerRadius(r - w / 2), Stroke(w))
        if (!last) drawLine(line, Offset(0f, size.height - w / 2), Offset(size.width, size.height - w / 2), w)
    }

/** The mark of a row that opens a page. */
@Composable
fun Chevron(modifier: Modifier = Modifier) = Icon(GIcon["next"], contentDescription = null, tint = Gnotes.colors.mutedFg, modifier = modifier.size(20.dp))
