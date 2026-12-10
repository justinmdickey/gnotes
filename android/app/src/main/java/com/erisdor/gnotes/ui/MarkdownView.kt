package com.erisdor.gnotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.erisdor.gnotes.data.MarkdownDoc
import com.erisdor.gnotes.data.MdBlock
import com.erisdor.gnotes.data.MdInline

/** What a tap on a link, `[[wiki link]]` or `#tag` in the reading view asks for. */
fun interface MdLinkHandler { fun open(kind: MdInline.Kind, target: String) }

/**
 * A note drawn as a page: real headings, bullets, tick boxes, quotes, code cards, tables and pictures. Reading only; a tap on
 * the text asks the screen to edit at that place ([onEditAt]), a tap on a box ticks it ([onToggle]).
 */
@Composable
fun MarkdownView(
    text: String,
    state: LazyListState,
    modifier: Modifier = Modifier,
    canEdit: Boolean,
    onEditAt: (Int) -> Unit,
    onToggle: (Int) -> Unit,
    links: MdLinkHandler,
    embed: @Composable (MdBlock.Embed) -> Unit,
) {
    val blocks = remember(text) { MarkdownDoc.parse(text) }
    val palette = palette()
    val quiet = remember { MutableInteractionSource() }
    LazyColumn(modifier, state = state, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 112.dp)) {
        itemsIndexed(blocks) { i, b ->
            val gap = gapAbove(blocks.getOrNull(i - 1), b)
            Box(
                Modifier.fillMaxWidth().padding(top = gap)
                    .then(if (canEdit && b !is MdBlock.Embed) Modifier.clickable(quiet, indication = null) { onEditAt(b.end) } else Modifier),
            ) {
                BlockView(b, palette, links, canEdit, onToggle, embed)
            }
        }
    }
}

@Composable
private fun palette(): MdPalette {
    val c = Gnotes.colors
    val fg = MaterialTheme.colorScheme.onSurface
    return remember(c, fg) { MdPalette(fg, c.dimFg, c.accent, c.entryBg, c.border, c.accentBg) }
}

@Composable
private fun BlockView(b: MdBlock, p: MdPalette, links: MdLinkHandler, canEdit: Boolean, onToggle: (Int) -> Unit, embed: @Composable (MdBlock.Embed) -> Unit) {
    val fg = p.fg
    when (b) {
        is MdBlock.Heading -> Text(inline(b.text, p, links), style = MdType.heading(b.level), color = if (b.level > 4) p.dim else fg)
        is MdBlock.Paragraph -> Text(inline(b.text, p, links), style = MdType.body, color = fg)
        is MdBlock.Item -> ItemRow(b, p, links, canEdit, onToggle)
        is MdBlock.Quote -> Row(Modifier.height(IntrinsicSize.Min)) {
            Box(Modifier.width(3.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(p.accentBg.copy(alpha = 0.55f)))
            Text(inline(b.text, p, links), Modifier.padding(start = 14.dp, top = 2.dp, bottom = 2.dp), style = MdType.body.copy(fontStyle = FontStyle.Italic), color = p.dim)
        }
        is MdBlock.Code -> CodeCard(b, p)
        is MdBlock.Rule -> HorizontalDivider(Modifier.padding(vertical = 6.dp), color = p.border)
        is MdBlock.Table -> TableGrid(b, p, links)
        is MdBlock.Embed -> embed(b)
    }
}

/** Markdown that is only shown (a summary, an answer, a preview): the same look as a note, laid out in place, nothing to tap but links. */
@Composable
fun MarkdownText(text: String, modifier: Modifier = Modifier, links: MdLinkHandler = MdLinkHandler { _, _ -> }) {
    val blocks = remember(text) { MarkdownDoc.parse(text) }
    val p = palette()
    Column(modifier) {
        blocks.forEachIndexed { i, b ->
            Box(Modifier.fillMaxWidth().padding(top = gapAbove(blocks.getOrNull(i - 1), b))) {
                BlockView(b, p, links, false, {}) { e -> Text(e.label.ifBlank { "Attachment" }, color = p.dim) }
            }
        }
    }
}

data class MdPalette(val fg: Color, val dim: Color, val accent: Color, val codeBg: Color, val border: Color, val accentBg: Color, val today: java.time.LocalDate = java.time.LocalDate.now())

/** Space above a block: list rows sit close together, a heading gets air, everything else a regular gap. */
private fun gapAbove(prev: MdBlock?, b: MdBlock) = when {
    prev == null -> 0.dp
    b is MdBlock.Item && prev is MdBlock.Item -> 2.dp
    b is MdBlock.Heading -> if (b.level <= 2) 26.dp else 20.dp
    prev is MdBlock.Heading -> 8.dp
    else -> 12.dp
}

@Composable
private fun ItemRow(b: MdBlock.Item, p: MdPalette, links: MdLinkHandler, canEdit: Boolean, onToggle: (Int) -> Unit) {
    val done = b.kind == MdBlock.Item.Kind.Done
    Row(Modifier.fillMaxWidth().padding(start = (b.depth * 22).dp), verticalAlignment = Alignment.Top) {
        when (b.kind) {
            MdBlock.Item.Kind.Bullet -> Box(Modifier.width(24.dp).height(26.dp), Alignment.Center) {
                Box(Modifier.size(if (b.depth % 2 == 0) 6.dp else 5.dp).clip(CircleShape).then(
                    if (b.depth % 2 == 0) Modifier.background(p.dim) else Modifier.border(1.2.dp, p.dim, CircleShape),
                ))
            }
            MdBlock.Item.Kind.Number -> Text(
                b.number + ".", Modifier.widthIn(min = 24.dp).padding(end = 6.dp), style = MdType.body, color = p.dim, textAlign = TextAlign.End,
            )
            else -> Box(
                Modifier.width(31.dp).height(30.dp)
                    .then(if (canEdit) Modifier.clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Checkbox) { onToggle(b.box) } else Modifier)
                    .semantics { contentDescription = if (done) "Done, tap to reopen" else "Open task, tap to tick" },
                Alignment.CenterStart,
            ) { TickBox(done, p) }
        }
        Text(
            inline(b.text, p, links), Modifier.weight(1f).padding(vertical = if (b.kind == MdBlock.Item.Kind.Open || done) 2.dp else 0.dp).heightIn(min = 26.dp).wrapContentHeight(Alignment.CenterVertically),
            style = MdType.body.copy(textDecoration = if (done) TextDecoration.LineThrough else null), color = if (done) p.dim else p.fg,
        )
    }
}

/** The gnotes tick box: a rounded square, filled blue with a white check when done. */
@Composable
fun TickBox(done: Boolean, p: MdPalette = MdPalette(Color.Unspecified, Gnotes.colors.dimFg, Gnotes.colors.accent, Color.Unspecified, Gnotes.colors.border, Gnotes.colors.accentBg)) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        Modifier.size(21.dp).clip(shape).then(if (done) Modifier.background(p.accentBg) else Modifier.border(1.8.dp, p.dim, shape)),
        Alignment.Center,
    ) { if (done) GIconView("check", tint = Color.White, size = 15) }
}

@Composable
private fun CodeCard(b: MdBlock.Code, p: MdPalette) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(p.codeBg).border(1.dp, p.border, RoundedCornerShape(10.dp))) {
        if (b.lang.isNotBlank()) Text(
            b.lang, Modifier.align(Alignment.End).padding(top = 6.dp, end = 12.dp),
            style = MaterialTheme.typography.bodySmall, color = p.dim,
        )
        Text(
            b.code.ifEmpty { " " }, Modifier.horizontalScroll(rememberScrollState()).padding(start = 14.dp, end = 14.dp, top = if (b.lang.isBlank()) 12.dp else 2.dp, bottom = 12.dp),
            style = MdType.code, color = p.fg, softWrap = false,
        )
    }
}

/** Column widths and row heights of a table, kept from measuring so the lines can be drawn. */
private class GridSize { var cols = IntArray(0); var rows = IntArray(0) }

@Composable
private fun TableGrid(b: MdBlock.Table, p: MdPalette, links: MdLinkHandler) {
    val grid = remember(b) { GridSize() }
    val n = b.header.size
    val shape = RoundedCornerShape(10.dp)
    Box(Modifier.horizontalScroll(rememberScrollState())) {
        Layout(
            modifier = Modifier.clip(shape).border(1.dp, p.border, shape).drawBehind {
                if (grid.rows.isNotEmpty()) drawRect(p.codeBg, size = androidx.compose.ui.geometry.Size(size.width, grid.rows[0].toFloat()))
                var y = 0f
                for (r in 0 until grid.rows.size - 1) { y += grid.rows[r]; drawLine(p.border, Offset(0f, y), Offset(size.width, y), 1.dp.toPx()) }
                var x = 0f
                for (k in 0 until grid.cols.size - 1) { x += grid.cols[k]; drawLine(p.border, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx()) }
            },
            content = {
                b.header.forEachIndexed { k, cell -> Cell(cell, b.align[k], true, p, links) }
                b.rows.forEach { row -> row.forEachIndexed { k, cell -> Cell(cell, b.align[k], false, p, links) } }
            },
        ) { measurables, _ ->
            val maxCell = 260.dp.roundToPx()
            val placeables = measurables.map { it.measure(Constraints(maxWidth = maxCell)) }
            val rowCount = placeables.size / n
            val cols = IntArray(n) { k -> (0 until rowCount).maxOf { r -> placeables[r * n + k].width } }
            val rows = IntArray(rowCount) { r -> (0 until n).maxOf { k -> placeables[r * n + k].height } }
            grid.cols = cols; grid.rows = rows
            layout(cols.sum(), rows.sum()) {
                var y = 0
                for (r in 0 until rowCount) {
                    var x = 0
                    for (k in 0 until n) {
                        val pl = placeables[r * n + k]
                        val dx = when (b.align[k]) { MdBlock.Table.Align.Start -> 0; MdBlock.Table.Align.Center -> (cols[k] - pl.width) / 2; MdBlock.Table.Align.End -> cols[k] - pl.width }
                        pl.place(x + dx, y)
                        x += cols[k]
                    }
                    y += rows[r]
                }
            }
        }
    }
}

@Composable
private fun Cell(text: String, align: MdBlock.Table.Align, header: Boolean, p: MdPalette, links: MdLinkHandler) {
    Text(
        inline(text, p, links), Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        style = MdType.body.copy(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = if (header) FontWeight.SemiBold else null), color = p.fg,
        textAlign = when (align) { MdBlock.Table.Align.Start -> TextAlign.Start; MdBlock.Table.Align.Center -> TextAlign.Center; MdBlock.Table.Align.End -> TextAlign.End },
    )
}

/** One line of Markdown as styled text; links, `[[wiki links]]` and `#tags` can be tapped. */
internal fun inline(source: String, p: MdPalette, links: MdLinkHandler): AnnotatedString {
    val parsed = MdInline.parse(source) { com.erisdor.gnotes.data.TasksLogic.writtenWhen(it, p.today) }
    return buildAnnotatedString {
        append(parsed.text)
        for (s in parsed.spans) {
            when (s.kind) {
                MdInline.Kind.Bold -> addStyle(SpanStyle(fontWeight = FontWeight.Bold), s.start, s.end)
                MdInline.Kind.Italic -> addStyle(SpanStyle(fontStyle = FontStyle.Italic), s.start, s.end)
                MdInline.Kind.Strike -> addStyle(SpanStyle(textDecoration = TextDecoration.LineThrough), s.start, s.end)
                MdInline.Kind.Code -> addStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp, background = p.codeBg), s.start, s.end)
                MdInline.Kind.Due -> addStyle(SpanStyle(color = p.accent, fontWeight = FontWeight.Medium, fontSize = 14.sp, background = p.accentBg.copy(alpha = 0.14f)), s.start, s.end)
                MdInline.Kind.Link, MdInline.Kind.Wiki, MdInline.Kind.Tag -> addLink(
                    LinkAnnotation.Clickable(
                        s.kind.name + ":" + s.target,
                        TextLinkStyles(SpanStyle(color = p.accent, textDecoration = if (s.kind == MdInline.Kind.Link) TextDecoration.Underline else null)),
                    ) { links.open(s.kind, s.target) },
                    s.start, s.end,
                )
            }
        }
    }
}
