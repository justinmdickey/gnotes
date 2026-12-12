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
import com.erisdor.gnotes.data.BKind
import com.erisdor.gnotes.data.BlockDoc
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.verticalScroll
import com.erisdor.gnotes.data.Kanban
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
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
import com.erisdor.gnotes.data.TasksLogic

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
    /** A kanban board changed: apply [edit] to the source of the board that starts at [start], as the note stands when it is applied. */
    onBoard: (start: Int, edit: (String) -> String) -> Unit = { _, _ -> },
    /** Drawn above the first line and below the last, in the page's column (a typed note's properties, Linked by property). */
    header: (@Composable () -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
) {
    val blocks = remember(text) { MarkdownDoc.parse(text) }
    val palette = palette()
    val quiet = remember { MutableInteractionSource() }
    LazyColumn(modifier, state = state, contentPadding = PaddingValues(top = S.lg, bottom = 112.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (header != null) item(key = "header") { Box(Modifier.widthIn(max = GnotesTokens.Markdown.measure).fillMaxWidth().padding(horizontal = GUTTER)) { header() } }
        itemsIndexed(blocks) { i, b ->
            val gap = gapAbove(blocks.getOrNull(i - 1), b)
            val board = if (b is MdBlock.Code) text.substring(b.start, b.end).takeIf { Kanban.isBoard(it) } else null
            if (board != null) {
                Box(Modifier.widthIn(max = GnotesTokens.Markdown.measure).fillMaxWidth().padding(start = GUTTER, end = GUTTER, top = gap)) {
                    KanbanBoard(board, canEdit) { f -> onBoard(b.start, f) }
                }
                return@itemsIndexed
            }
            Box(
                Modifier.widthIn(max = GnotesTokens.Markdown.measure).fillMaxWidth().padding(start = GUTTER, end = GUTTER, top = gap)
                    .then(if (canEdit && b !is MdBlock.Embed) Modifier.clickable(quiet, indication = null) { onEditAt(b.end) } else Modifier),
            ) {
                BlockView(b, palette, links, canEdit, onToggle, embed)
            }
        }
        if (footer != null) item(key = "footer") { Box(Modifier.widthIn(max = GnotesTokens.Markdown.measure).fillMaxWidth().padding(horizontal = GUTTER, vertical = GnotesTokens.Space.xl)) { footer() } }
    }
}

@Composable
internal fun palette(): MdPalette {
    val c = Gnotes.colors
    return remember(c) { MdPalette(c) }
}

@Composable
internal fun BlockView(b: MdBlock, p: MdPalette, links: MdLinkHandler, canEdit: Boolean, onToggle: (Int) -> Unit, embed: @Composable (MdBlock.Embed) -> Unit) {
    val fg = p.fg
    when (b) {
        is MdBlock.Heading -> PillText(inline(b.text, p, links), style = MdType.heading(b.level), color = p.s.headingColor(b.level))
        is MdBlock.Paragraph -> PillText(inline(b.text, p, links), style = MdType.body, color = fg)
        is MdBlock.Item -> ItemRow(b, p, links, canEdit, onToggle)
        is MdBlock.Quote -> QuoteFrame(p) { m, st, col -> PillText(inline(b.text, p, links), m, style = st, color = col) }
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

/** The colours a note is drawn in, and the day its dates are counted from. */
data class MdPalette(val c: GnotesColors, val today: java.time.LocalDate = java.time.LocalDate.now()) {
    val s = NoteStyle(c)
    val fg get() = c.fg; val dim get() = c.dimFg; val accent get() = c.accent; val codeBg get() = c.codeBg; val border get() = c.border
}

/** The note's side gutter on a phone (6.3). */
val GUTTER = 18.dp
private val S = GnotesTokens.Space
private val R = GnotesTokens.Radius

/** Space above a block: list rows sit close together, a heading gets air, everything else a regular gap. Shared with the block editor. */
internal fun gapFor(prev: BKind?, cur: BKind, level: Int) = when {
    prev == null -> 0.dp
    cur.isItem && prev.isItem -> S.xs2
    cur == BKind.Heading -> if (level <= 2) S.xl2 else S.xl
    prev == BKind.Heading -> S.md
    else -> S.lg
}

internal fun MdBlock.kindOf(): BKind = when (this) {
    is MdBlock.Heading -> BKind.Heading
    is MdBlock.Paragraph -> BKind.Paragraph
    is MdBlock.Item -> when (kind) { MdBlock.Item.Kind.Bullet -> BKind.Bullet; MdBlock.Item.Kind.Number -> BKind.Number; else -> BKind.Task }
    is MdBlock.Quote -> BKind.Quote
    is MdBlock.Code -> BKind.Code
    is MdBlock.Rule -> BKind.Rule
    is MdBlock.Table -> BKind.Table
    is MdBlock.Embed -> BKind.Embed
}

private fun gapAbove(prev: MdBlock?, b: MdBlock) = gapFor(prev?.kindOf(), b.kindOf(), (b as? MdBlock.Heading)?.level ?: 0)

@Composable
private fun ItemRow(b: MdBlock.Item, p: MdPalette, links: MdLinkHandler, canEdit: Boolean, onToggle: (Int) -> Unit) {
    val kind = when (b.kind) { MdBlock.Item.Kind.Bullet -> BKind.Bullet; MdBlock.Item.Kind.Number -> BKind.Number; else -> BKind.Task }
    ItemFrame(kind, b.depth, b.number, b.kind == MdBlock.Item.Kind.Done, canEdit, p, { onToggle(b.box) }) { m, st, col -> PillText(inline(b.text, p, links), m, style = st, color = col) }
}

/**
 * The row a list line is drawn in: its marker (bullet dot, number or round tick box) and, beside it, the text. The reading view fills [text]
 * with a label, the block editor with a text field, so both lay out exactly alike.
 */
@Composable
internal fun ItemFrame(
    kind: BKind, depth: Int, number: String, done: Boolean, canEdit: Boolean, p: MdPalette, onTick: () -> Unit,
    text: @Composable (Modifier, androidx.compose.ui.text.TextStyle, Color) -> Unit,
) {
    val haptics = rememberHaptics()
    Row(Modifier.fillMaxWidth().padding(start = S.xl2 * depth), verticalAlignment = Alignment.Top) {
        when (kind) {
            BKind.Bullet -> Box(Modifier.width(24.dp).height(26.dp), Alignment.Center) {
                Box(Modifier.size(if (depth % 2 == 0) 6.dp else 5.dp).clip(CircleShape).then(
                    if (depth % 2 == 0) Modifier.background(p.dim) else Modifier.border(1.2.dp, p.dim, CircleShape),
                ))
            }
            BKind.Number -> Text(
                "$number.", Modifier.widthIn(min = 24.dp).padding(end = S.sm), style = MdType.body.copy(fontWeight = MdType.bold), color = p.dim, textAlign = TextAlign.End,
            )
            else -> Box(
                Modifier.width(31.dp).height(30.dp)
                    .then(if (canEdit) Modifier.clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Checkbox) { haptics.toggle(!done); onTick() } else Modifier)
                    .semantics { contentDescription = if (done) "Done, tap to reopen" else "Open task, tap to tick" },
                Alignment.CenterStart,
            ) { TickBox(done, p.c) }
        }
        text(
            Modifier.weight(1f).padding(vertical = if (kind == BKind.Task) 2.dp else 0.dp).heightIn(min = 26.dp).wrapContentHeight(Alignment.CenterVertically),
            MdType.body.copy(textDecoration = if (done) TextDecoration.LineThrough else null), if (done) p.dim else p.fg,
        )
    }
}

/** A quote: a neutral bar down the left and dim text. The bar is drawn behind the row, so the text can be a plain label or a text field. */
@Composable
internal fun QuoteFrame(p: MdPalette, text: @Composable (Modifier, androidx.compose.ui.text.TextStyle, Color) -> Unit) {
    Row(Modifier.drawBehind {
        drawRoundRect(p.border, size = androidx.compose.ui.geometry.Size(NoteShape.quoteBar.toPx(), size.height), cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
    }) {
        Spacer(Modifier.width(NoteShape.quoteBar))
        text(Modifier.weight(1f).padding(start = S.lg), MdType.body, p.dim)
    }
}

/** The gnotes checkbox, the same in a note and in Tasks: a circle, filled blue with a white check when done. */
@Composable
fun TickBox(done: Boolean, c: GnotesColors = Gnotes.colors) {
    Box(
        Modifier.size(NoteShape.checkbox).clip(CircleShape).then(if (done) Modifier.background(c.accentBg) else Modifier.border(1.5.dp, c.dimFg, CircleShape)),
        Alignment.Center,
    ) { if (done) GIconView("check", tint = c.accentFg, size = 14) }
}

@Composable
private fun CodeCard(b: MdBlock.Code, p: MdPalette) {
    CodeFrame(b.lang, p) { m, st, col -> Text(b.code.ifEmpty { " " }, m, style = st, color = col, softWrap = false) }
}

/** The rounded card a code block sits on: its language at the top right, the code scrolling sideways. [code] is a label in the reading view and a text field in the editor. */
@Composable
internal fun CodeFrame(
    lang: String, p: MdPalette, modifier: Modifier = Modifier, onLang: ((String) -> Unit)? = null,
    code: @Composable (Modifier, androidx.compose.ui.text.TextStyle, Color) -> Unit,
) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(NoteShape.codeRadius)).background(p.codeBg)) {
        if (onLang != null) LanguageChip(lang, p, onLang, Modifier.align(Alignment.End).padding(top = 4.dp, end = 6.dp))
        else if (lang.isNotBlank()) Text(
            lang, Modifier.align(Alignment.End).padding(top = 6.dp, end = 12.dp),
            style = MaterialTheme.typography.bodySmall, color = p.dim,
        )
        code(Modifier.horizontalScroll(rememberScrollState()).padding(start = 14.dp, end = 14.dp, top = if (lang.isBlank() && onLang == null) 12.dp else 2.dp, bottom = 12.dp), MdType.code, p.fg)
    }
}

/** The code block's language label in the editor: tap for the web editor's list (plus Auto and Plain text). */
@Composable
private fun LanguageChip(lang: String, p: MdPalette, onLang: (String) -> Unit, modifier: Modifier) {
    var open by remember { mutableStateOf(false) }
    val label = when (lang) { "" -> "Auto"; "text" -> "Plain text"; else -> BlockDoc.CODE_LANGS.firstOrNull { it.first == lang }?.second ?: lang }
    Box(modifier) {
        Row(
            Modifier.heightIn(min = 32.dp).clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) { open = true }.padding(horizontal = 8.dp)
                .semantics { contentDescription = "Code language: $label" },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = p.dim)
            GIconView("expand", tint = p.dim, size = 12)
        }
        GMenu(open, { open = false }) {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                (listOf("" to "Auto", "text" to "Plain text") + BlockDoc.CODE_LANGS).forEach { (id, name) ->
                    DropdownMenuItem(text = { Text(name, fontWeight = if (id == lang) FontWeight.Bold else null) }, onClick = { open = false; onLang(id) })
                }
            }
        }
    }
}

/** Column widths and row heights of a table, kept from measuring so the lines can be drawn. */
private class GridSize { var cols = IntArray(0); var rows = IntArray(0) }

@Composable
private fun TableGrid(b: MdBlock.Table, p: MdPalette, links: MdLinkHandler) {
    val grid = remember(b) { GridSize() }
    val n = b.header.size
    val shape = RoundedCornerShape(R.md)
    Box(Modifier.horizontalScroll(rememberScrollState())) {
        Layout(
            modifier = Modifier.clip(shape).border(1.dp, p.border, shape).drawBehind {
                if (grid.rows.isNotEmpty()) drawRect(p.c.hover, size = androidx.compose.ui.geometry.Size(size.width, grid.rows[0].toFloat()))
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
    PillText(
        inline(text, p, links), Modifier.padding(horizontal = S.lg, vertical = S.md),
        style = MdType.cell.copy(fontWeight = if (header) MdType.bold else null), color = p.fg,
        textAlign = when (align) { MdBlock.Table.Align.Start -> TextAlign.Start; MdBlock.Table.Align.Center -> TextAlign.Center; MdBlock.Table.Align.End -> TextAlign.End },
    )
}

/** One line of Markdown as styled text; links, `[[wiki links]]` and `#tags` can be tapped. */
internal fun inline(source: String, p: MdPalette, links: MdLinkHandler): AnnotatedString {
    // A date reads as its due label on a small pill; the narrow spaces are the pill's side padding.
    val parsed = MdInline.parse(source) { "\u202F" + TasksLogic.writtenLabel(it, p.today).text + "\u202F" }
    return buildAnnotatedString {
        append(parsed.text)
        for (s in parsed.spans) {
            when (s.kind) {
                MdInline.Kind.Bold -> addStyle(p.s.bold, s.start, s.end)
                MdInline.Kind.Italic -> addStyle(p.s.italic, s.start, s.end)
                MdInline.Kind.Strike -> addStyle(p.s.strike, s.start, s.end)
                MdInline.Kind.Code -> addStyle(p.s.code, s.start, s.end)
                MdInline.Kind.Due -> {
                    val tone = TasksLogic.writtenLabel(s.target, p.today).tone
                    val wash = p.s.dueWash(tone)
                    addStyle(p.s.due.copy(color = p.s.dueInk(tone)), s.start, s.end)
                    addStringAnnotation(PILL_TAG, wash.toArgb().toUInt().toString(), s.start, s.end)
                }
                MdInline.Kind.Link, MdInline.Kind.Wiki, MdInline.Kind.Tag -> addLink(
                    LinkAnnotation.Clickable(
                        s.kind.name + ":" + s.target,
                        TextLinkStyles(if (s.kind == MdInline.Kind.Tag) p.s.tag else p.s.link),
                    ) { links.open(s.kind, s.target) },
                    s.start, s.end,
                )
            }
        }
    }
}

internal const val PILL_TAG = "pill"

/** Text whose due labels sit on a rounded pill: Compose cannot round a span's background, so it is drawn behind the lines. */
@Composable
internal fun PillText(
    text: AnnotatedString, modifier: Modifier = Modifier, style: androidx.compose.ui.text.TextStyle = androidx.compose.ui.text.TextStyle.Default,
    color: Color = Color.Unspecified, textAlign: TextAlign = TextAlign.Unspecified,
) {
    val pills = remember(text) { text.getStringAnnotations(PILL_TAG, 0, text.length) }
    if (pills.isEmpty()) { Text(text, modifier, style = style, color = color, textAlign = textAlign); return }
    var layout by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
    Text(
        text, modifier.drawBehind {
            val l = layout ?: return@drawBehind
            pills.forEach { a ->
                val wash = Color(a.item.toUInt().toInt())
                val path = l.getPathForRange(a.start, a.end)
                val b = path.getBounds()
                // One rounded rectangle per line the label covers (a label rarely wraps; when it does each part is a pill).
                drawRoundRect(wash, androidx.compose.ui.geometry.Offset(b.left, b.top), androidx.compose.ui.geometry.Size(b.width, b.height), androidx.compose.ui.geometry.CornerRadius(b.height / 2f))
            }
        },
        style = style, color = color, textAlign = textAlign, onTextLayout = { layout = it },
    )
}
