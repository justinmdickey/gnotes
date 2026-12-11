package com.erisdor.gnotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.data.Marks
import com.erisdor.gnotes.data.Parsed
import com.erisdor.gnotes.data.RichText
import com.erisdor.gnotes.data.Run
import com.erisdor.gnotes.data.Styled
import com.erisdor.gnotes.data.Styles
import com.erisdor.gnotes.data.Tables
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/** One table cell while it is edited: the field holds the visible text, bold / italic / strike / code / links live in [runs] beside it (the block editor's span model). */
@Stable
internal class CellEd(md: String) {
    private val first: Parsed = Styles.parse(md)
    val field = TextFieldState(first.text, TextRange(first.text.length))
    var runs by mutableStateOf(first.runs)
    private var base: Parsed? = first
    private var baseMd = md
    val focus = FocusRequester()
    /** Where the cell is on screen and how its text is laid out, for keeping the caret in view. */
    var coords: androidx.compose.ui.layout.LayoutCoordinates? = null
    var layoutOf: (() -> androidx.compose.ui.text.TextLayoutResult?)? = null

    fun vis(): String = field.text.toString()

    /** The cell's Markdown: as it was read while nothing changed, otherwise written fresh. */
    fun md(): String {
        val v = vis()
        val b = base
        return if (b != null && b.text == v && b.runs == Styles.norm(runs, v.length)) baseMd else Styles.serialise(Styled(v, Styles.norm(runs, v.length))).md
    }

    fun set(md: String) {
        val p = Styles.parse(md)
        base = p; baseMd = md
        field.setTextAndPlaceCursorAtEnd(p.text)
        runs = p.runs
    }
}

/**
 * A table block while it is edited: a grid of [CellEd]s. Every change (a keystroke, a style, a row or column added or removed) is written back
 * through [onChange] as the table's Markdown ([Tables.write]), so the rest of the note sees an ordinary GFM table.
 */
@Stable
internal class ETable(src: String, private val scope: CoroutineScope, private val onChange: (String, Boolean) -> Unit) {
    private var original = src
    private var delim: List<String> = emptyList()
    var header by mutableStateOf<List<CellEd>>(emptyList())
        private set
    var rows by mutableStateOf<List<List<CellEd>>>(emptyList())
        private set
    var active by mutableStateOf<CellEd?>(null)
    /** A cell waiting to take the caret (set from outside or by Next); [selectAll] when it should select its text. */
    var target by mutableStateOf<CellEd?>(null)
    var selectAll = false

    init { reset(src) }

    val cols get() = header.size

    fun reset(src: String) {
        val g = Tables.parse(src) ?: Tables.Grid(listOf(""), listOf("---"), emptyList())
        original = src
        delim = g.delim
        header = g.header.map(::CellEd)
        rows = g.rows.map { r -> r.map(::CellEd) }
        active = null
    }

    fun grid() = Tables.Grid(header.map { it.md() }, delim, rows.map { r -> r.map { it.md() } })
    fun source() = Tables.write(grid(), original)

    /** Where [c] is: -1 is the header. */
    fun rowOf(c: CellEd?): Int = if (c == null) -1 else if (header.any { it === c }) -1 else rows.indexOfFirst { r -> r.any { it === c } }
    fun colOf(c: CellEd?): Int = if (c == null) 0 else (if (rowOf(c) < 0) header else rows[rowOf(c)]).indexOfFirst { it === c }.coerceAtLeast(0)
    /** Runs [f] outside the keyboard's edit (state changes do not belong inside an input filter). */
    fun later(f: () -> Unit) { scope.launch { f() } }

    fun cellAt(r: Int, c: Int): CellEd? = (if (r < 0) header else rows.getOrNull(r))?.getOrNull(c)

    fun align(k: Int) = Tables.align(Tables.Grid(emptyList(), delim, emptyList()), k)

    fun commit(structural: Boolean = false) = onChange(source(), structural)

    fun request(r: Int, c: Int, all: Boolean = false) { selectAll = all; target = cellAt(r, c) }

    private fun blankRow() = List(cols) { CellEd("") }

    fun insertRow(at: Int, col: Int = colOf(active)) {
        val k = at.coerceIn(0, rows.size)
        rows = rows.toMutableList().also { it.add(k, blankRow()) }
        commit(true); request(k, col)
    }

    fun deleteRow(r: Int) {
        if (r !in rows.indices) return
        rows = rows.filterIndexed { i, _ -> i != r }
        commit(true); active = null
    }

    fun insertColumn(at: Int) {
        val k = at.coerceIn(0, cols)
        fun ins(row: List<CellEd>) = row.toMutableList().also { it.add(k, CellEd("")) }
        val r = rowOf(active)
        delim = delim.toMutableList().also { it.add(k, "---") }
        header = ins(header); rows = rows.map(::ins)
        commit(true); request(r, k)
    }

    fun deleteColumn(c: Int) {
        if (cols < 2 || c !in 0 until cols) return
        fun del(row: List<CellEd>) = row.filterIndexed { i, _ -> i != c }
        delim = delim.filterIndexed { i, _ -> i != c }
        header = del(header); rows = rows.map(::del)
        commit(true); active = null
    }

    /** Next on the keyboard: the cell to the right, then the first cell of the next row; after the last cell a new row. */
    fun next(from: CellEd) {
        val r = rowOf(from); val c = colOf(from)
        when {
            c + 1 < cols -> request(r, c + 1, true)
            r + 1 < rows.size -> request(r + 1, 0, true)
            else -> { rows = rows.toMutableList().also { it.add(blankRow()) }; commit(true); request(rows.lastIndex, 0) }
        }
    }

    /** The format bar's mark on the selected text of the active cell. */
    fun toggle(kind: RichText.Kind) {
        val cell = active ?: return
        val sel = cell.field.selection
        if (sel.collapsed) return
        val st = Styled(cell.vis(), Styles.norm(cell.runs, cell.vis().length))
        cell.runs = Marks.toggleRange(st, sel.min, sel.max, kind).runs
    }

    fun marks(): Set<RichText.Kind> {
        val cell = active ?: return emptySet()
        val sel = cell.field.selection
        val st = Styled(cell.vis(), Styles.norm(cell.runs, cell.vis().length))
        return Marks.active(st, sel.min, sel.max, null)
    }

    /** The caret of the active cell in window coordinates: its bottom left and the line height; null when it is not laid out. */
    fun caretRoot(): Pair<androidx.compose.ui.geometry.Offset, Float>? {
        val cell = active ?: return null
        val c = cell.coords ?: return null
        val lay = cell.layoutOf?.invoke() ?: return null
        if (!c.isAttached) return null
        val r = lay.getCursorRect(cell.field.selection.end.coerceIn(0, lay.layoutInput.text.length))
        return (c.positionInRoot() + r.bottomLeft) to r.height
    }

    /** The width of column [c], from its longest text. */
    fun width(c: Int): Int {
        val n = (listOf(header) + rows).maxOf { it.getOrNull(c)?.field?.text?.length ?: 0 }
        return (n * 9 + 34).coerceIn(96, 240)
    }
}

/** Keeps a cell's runs in step with typing and turns Enter into "go to the next cell". */
private class CellFilter(val cell: CellEd, val t: ETable) : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        if (changes.changeCount == 0) return
        val old = originalText.toString()
        val cur = asCharSequence().toString()
        if (cur.contains('\n')) { revertAllChanges(); t.later { t.next(cell) }; return }
        val o = originalSelection
        val rep = changes.takeIf { it.changeCount == 1 }?.getOriginalRange(0)?.let { it.min..(it.max - 1) }
        val ch = Marks.locate(old, cur, o.min.coerceIn(0, old.length), o.max.coerceIn(0, old.length), rep)
        val res = Marks.input(Styled(old, Styles.norm(cell.runs, old.length)), ch.from, ch.to, ch.ins, null)
        if (res.styled.text != cur) replace(0, length, res.styled.text)
        res.caret?.let { selection = TextRange(it) }
        cell.runs = res.styled.runs
    }
}

private class CellOutput(val cell: CellEd, val p: MdPalette) : OutputTransformation {
    override fun TextFieldBuffer.transformOutput() {
        for (r in cell.runs) {
            val st: SpanStyle = when (r.kind) {
                RichText.Kind.Bold -> p.s.bold; RichText.Kind.Italic -> p.s.italic; RichText.Kind.Strike -> p.s.strike
                RichText.Kind.Code -> p.s.code; RichText.Kind.Link -> p.s.link; else -> continue
            }
            if (r.end > r.start && r.end <= length) addStyle(st, r.start, r.end)
        }
    }
}

/** A table in the block editor: tap a cell and type, Next moves on, + adds a row or column, and the strip under the table has the rest. */
@Composable
internal fun TableBlock(t: ETable, focusedHere: Boolean, p: MdPalette, onFocus: () -> Unit, onDelete: () -> Unit, selected: Boolean = false, selectionColor: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Transparent) {
    val c = Gnotes.colors
    val shape = RoundedCornerShape(GnotesTokens.Radius.md)
    val ar = t.rowOf(t.active); val ac = t.colOf(t.active)
    Column(Modifier.fillMaxWidth().semantics { contentDescription = "Table" }) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.Top) {
            Column(Modifier.width(IntrinsicSize.Max)) {
                // A table inside a selection across blocks is lit all over, cells included, like the text around it.
                Column(Modifier.clip(shape).border(1.dp, c.border, shape).drawWithContent { drawContent(); if (selected) drawRect(selectionColor) }) {
                    (listOf(t.header) + t.rows).forEachIndexed { ri, row ->
                        val r = ri - 1
                        Row(Modifier.height(IntrinsicSize.Min).background(if (r < 0) c.hover else androidx.compose.ui.graphics.Color.Transparent)) {
                            row.forEachIndexed { k, cell ->
                                TableCell(cell, t, r, k, p, onFocus)
                            }
                        }
                    }
                }
                AddButton("Add row", Modifier.fillMaxWidth().padding(top = 4.dp)) { t.insertRow(t.rows.size, 0) }
            }
            AddButton("Add column", Modifier.padding(start = 4.dp).fillMaxHeight().width(40.dp)) { t.insertColumn(t.cols) }
        }
        if (focusedHere && t.active != null) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            StripButton("Row above", ar >= 0) { t.insertRow(ar) }
            StripButton("Row below", true) { t.insertRow(ar + 1) }
            StripButton("Column left", true) { t.insertColumn(ac) }
            StripButton("Column right", true) { t.insertColumn(ac + 1) }
            StripButton("Delete row", ar >= 0) { t.deleteRow(ar) }
            StripButton("Delete column", t.cols > 1) { t.deleteColumn(ac) }
            StripButton("Delete table", true, destructive = true) { onDelete() }
        }
    }
}

@Composable
private fun AddButton(label: String, modifier: Modifier, onClick: () -> Unit) {
    val c = Gnotes.colors
    Box(
        modifier.heightIn(min = 36.dp).clip(RoundedCornerShape(GnotesTokens.Radius.md)).background(c.raised).border(1.dp, c.hairline, RoundedCornerShape(GnotesTokens.Radius.md))
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick).semantics { contentDescription = label },
        Alignment.Center,
    ) { GIconView("plus", tint = c.accent, size = 16) }
}

@Composable
private fun StripButton(label: String, enabled: Boolean, destructive: Boolean = false, onClick: () -> Unit) {
    val c = Gnotes.colors
    Box(
        Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(50)).background(c.raised).border(1.dp, c.hairline, RoundedCornerShape(50))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 14.dp).semantics { contentDescription = label },
        Alignment.Center,
    ) { Text(label, color = if (!enabled) c.dimFg.copy(alpha = 0.5f) else if (destructive) c.destructive else c.accent, fontSize = GnotesTokens.Text.md, fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun TableCell(cell: CellEd, t: ETable, r: Int, k: Int, p: MdPalette, onFocus: () -> Unit) {
    val c = Gnotes.colors
    val keyboard = LocalSoftwareKeyboardController.current
    val filter = remember(cell) { CellFilter(cell, t) }
    val output = remember(cell, p.c) { CellOutput(cell, p) }
    val align = when (t.align(k)) { "center" -> TextAlign.Center; "end" -> TextAlign.End; else -> TextAlign.Start }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(cell) {
        snapshotFlow { cell.field.text.toString() to cell.runs }.collect { t.commit() }
    }
    LaunchedEffect(t.target) {
        if (t.target === cell) {
            yield()
            runCatching { cell.focus.requestFocus() }
            val n = cell.vis().length
            cell.field.edit { selection = if (t.selectAll) TextRange(0, n) else TextRange(n) }
            keyboard?.show()
            t.target = null
        }
    }
    val base = MdType.cell.copy(color = p.fg, textAlign = align, fontWeight = if (r < 0) MdType.bold else null)
    Box(
        Modifier.width(t.width(k).dp).fillMaxHeight().heightIn(min = 48.dp)
            .border(0.5.dp, if (focused) c.accentBg else c.border).padding(horizontal = GnotesTokens.Space.lg, vertical = GnotesTokens.Space.md),
        Alignment.CenterStart,
    ) {
        BasicTextField(
            state = cell.field,
            modifier = Modifier.fillMaxWidth().focusRequester(cell.focus).onGloballyPositioned { cell.coords = it }.onFocusChanged { focused = it.isFocused; if (it.isFocused) { t.active = cell; onFocus() } }
                .semantics { contentDescription = if (r < 0) "Column ${k + 1} heading" else "Row ${r + 1}, column ${k + 1}" },
            textStyle = base,
            cursorBrush = SolidColor(c.accentBg),
            lineLimits = TextFieldLineLimits.MultiLine(),
            onTextLayout = { cell.layoutOf = it },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            inputTransformation = filter,
            outputTransformation = output,
        )
    }
}
