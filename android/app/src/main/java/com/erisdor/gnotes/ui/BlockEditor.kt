package com.erisdor.gnotes.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.erisdor.gnotes.data.BKind
import com.erisdor.gnotes.data.BlockDoc
import com.erisdor.gnotes.data.BlockOp
import com.erisdor.gnotes.data.Blk
import com.erisdor.gnotes.data.Edit
import com.erisdor.gnotes.data.MdBlock
import com.erisdor.gnotes.data.Marks
import com.erisdor.gnotes.data.RichEdit
import com.erisdor.gnotes.data.RichText
import com.erisdor.gnotes.data.TasksLogic
import com.erisdor.gnotes.data.UndoStack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/**
 * Every text block's field starts with this invisible character. Backspace at the start of a block then deletes it, which is the one moment the
 * keyboard tells us "join with the block above"; the filter puts it back and does the join instead.
 */
internal const val SENT = '​'

/** One block on the page: its parsed form and, for text, the field you type in. */
@Stable
internal class EBlock(blk: Blk) {
    var blk by mutableStateOf(blk)
    val field: TextFieldState? = if (blk.kind.text) TextFieldState(SENT + blk.body, TextRange(blk.body.length + 1)) else null
    val id get() = blk.id

    fun body(): String {
        val t = field?.text ?: return blk.body
        return if (t.isNotEmpty() && t[0] == SENT) t.substring(1) else t.toString()
    }

    fun current(): Blk = if (field != null) blk.copy(body = body()) else blk
    fun setBody(s: String) { field?.setTextAndPlaceCursorAtEnd(SENT + s) }

    /** The selection in body offsets. */
    fun selection(): TextRange {
        val f = field ?: return TextRange.Zero
        val n = body().length
        return TextRange((f.selection.start - 1).coerceIn(0, n), (f.selection.end - 1).coerceIn(0, n))
    }
}

internal data class FocusReq(val id: Long, val caret: Int, val serial: Int)

/**
 * The note while it is edited: a list of blocks, each with its own text field. The note's Markdown is rebuilt from the blocks ([markdown]);
 * blocks nobody touched give back their original text, so opening and closing a note changes nothing. The pure edits live in [BlockDoc].
 */
@Stable
internal class BlockEditor(initial: String, focusOffset: Int, val scope: CoroutineScope) {
    val items = mutableStateListOf<EBlock>()
    private var tail = ""
    var focusedId by mutableLongStateOf(-1L)
    var focusReq by mutableStateOf<FocusReq?>(null)
    private var serial = 0
    private val history = UndoStack(initial)
    private var structural = false
    /** Bumped when the undo stack changes, so the bar's buttons redraw. */
    var historyTick by mutableIntStateOf(0)
        private set
    val canUndo get() = historyTick >= 0 && history.canUndo
    val canRedo get() = historyTick >= 0 && history.canRedo

    init {
        val d = BlockDoc.parse(initial)
        tail = d.tail
        items.addAll(d.blocks.map(::EBlock))
        val (i, pos) = d.locate(focusOffset.coerceIn(0, initial.length))
        textNear(d, i, pos)?.let { (id, p) -> focus(id, p) }
    }

    private fun textNear(d: BlockDoc, i: Int, pos: Int): Pair<Long, Int>? {
        if (d.blocks[i].kind.text) return d.blocks[i].id to pos
        (i + 1 until d.blocks.size).firstOrNull { d.blocks[it].kind.text }?.let { return d.blocks[it].id to 0 }
        (i - 1 downTo 0).firstOrNull { d.blocks[it].kind.text }?.let { return d.blocks[it].id to d.blocks[it].body.length }
        return null
    }

    fun doc() = BlockDoc(items.map { it.current() }, tail)
    fun markdown() = doc().markdown()
    fun focused(): EBlock? = items.firstOrNull { it.id == focusedId }

    /** The caret (or selection) as note offsets: what the rest of the screen (slash menu, "Open link", wiki suggestions) reads. */
    fun caret(): Pair<Int, Int> {
        val d = doc()
        val i = d.indexOf(focusedId)
        if (i < 0 || !d.blocks[i].kind.text) { val n = d.markdown().length; return n to n }
        val s = items[i].selection()
        return d.offsetOf(i, s.min) to d.offsetOf(i, s.max)
    }

    fun focus(id: Long, caret: Int) { focusReq = FocusReq(id, caret, ++serial) }
    fun consume(r: FocusReq) { if (focusReq == r) focusReq = null }

    private fun setDoc(d: BlockDoc) {
        val byId = items.associateBy { it.id }
        val next = d.blocks.map { b ->
            val e = byId[b.id]
            if (e == null) EBlock(b) else { e.blk = b; if (e.field != null && e.body() != b.body) e.setBody(b.body); e }
        }
        tail = d.tail
        items.clear(); items.addAll(next)
    }

    fun apply(op: BlockOp?) {
        if (op == null) return
        structural = true
        setDoc(op.doc)
        if (op.focus >= 0) focus(op.focus, op.caret)
    }

    // ---- what the fields report -----------------------------------------------------------------------------------------------------

    fun enter(e: EBlock, full: String, cuts: List<Int>, caret: Int) { val d = doc(); val i = d.indexOf(e.id); if (i >= 0) apply(d.enter(i, full, cuts, caret)) }
    fun backspace(e: EBlock) { val d = doc(); val i = d.indexOf(e.id); if (i >= 0) apply(d.backspaceAtStart(i, e.body())) }
    fun shortcut(e: EBlock) { val d = doc(); val i = d.indexOf(e.id); if (i >= 0) apply(d.shortcut(i, e.body())) }
    /** A change made on a kanban board, applied to the block's source as it stands now. */
    fun editBoard(e: EBlock, edit: (String) -> String) { val d = doc(); val i = d.indexOf(e.id); if (i >= 0) { structural = true; e.blk = d.setBoard(i, edit(d.blocks[i].body)).blocks[i] } }
    fun toggle(e: EBlock) { val d = doc(); val i = d.indexOf(e.id); if (i >= 0) apply(d.toggleTask(i)) }

    // ---- the format bar --------------------------------------------------------------------------------------------------------------

    fun setStyle(prefix: String) { val e = focused() ?: return; val d = doc(); val i = d.indexOf(e.id); if (i >= 0) apply(d.setStyle(i, prefix)) }
    fun indent(dir: Int) { val e = focused() ?: return; val d = doc(); val i = d.indexOf(e.id); if (i >= 0) apply(d.indent(i, dir)) }

    /** Styles asked for with no selection: they apply to what is typed at [at] in block [id], and lapse when the caret goes elsewhere. */
    class Pend(val id: Long, val at: Int, val kinds: Map<RichText.Kind, Boolean>)

    var pend by mutableStateOf<Pend?>(null)

    private fun pendFor(e: EBlock, caret: Int) = pend?.takeIf { it.id == e.id && it.at == caret }?.kinds

    /**
     * A format-bar mark. With a selection it toggles exactly that range (one undo step). With a caret it writes nothing: it arms the style for
     * what is typed next, or disarms it again (also inside styled text, where it ends the style at the caret).
     */
    fun toggleInline(mark: String) {
        val e = focused() ?: return
        val f = e.field ?: return
        if (e.blk.kind == BKind.Code) return
        val kind = Marks.kindOf(mark)
        val sel = e.selection()
        if (!sel.collapsed) {
            val r = Marks.toggleRange(Edit(e.body(), sel.min, sel.max), kind)
            pend = null
            if (r.text == e.body()) return
            structural = true
            f.edit { replace(0, length, SENT + r.text); selection = TextRange(r.start + 1, r.end + 1) }
            return
        }
        val body = e.body()
        val c = sel.start
        val kinds = (pendFor(e, c) ?: emptyMap()).toMutableMap()
        val now = Marks.active(Edit(body, c), kinds)
        val want = kind !in now
        if (want == Marks.inside(RichText.inlineModel(body), kind, c)) kinds.remove(kind) else kinds[kind] = want
        pend = if (kinds.isEmpty()) null else Pend(e.id, c, kinds)
    }

    /** Called by the field when its selection moves: a caret rests outside a run's hidden marks; armed styles lapse when it leaves its spot. */
    fun selectionMoved(e: EBlock) {
        val f = e.field ?: return
        val sel = e.selection()
        if (!sel.collapsed) { if (pend != null) pend = null; return }
        if (e.blk.kind != BKind.Code) {
            val c = Marks.snapCaret(e.body(), sel.start)
            if (c != sel.start) { f.edit { selection = TextRange(c + 1) }; return }
        }
        val p = pend
        if (p != null && (p.id != e.id || p.at != sel.start)) pend = null
    }

    /** Inline styles that apply to the next typed character (or to the whole selection), for the bar's accent colours. */
    fun marks(): Set<RichText.Kind> {
        val e = focused() ?: return emptySet()
        if (e.blk.kind == BKind.Code) return emptySet()
        val sel = e.selection()
        val body = e.body()
        val out = Marks.active(Edit(body, sel.min, sel.max), if (sel.collapsed) pendFor(e, sel.start) else null).toMutableSet()
        if (RichText.Kind.Link in RichText.inlineModel(body).activeAt(sel.start)) out += RichText.Kind.Link
        return out
    }

    /** Taps below the last block: the caret goes to the end of the note (a new line when the note ends in a picture, table or code). */
    fun tapBelow() {
        val d = doc()
        val last = d.blocks.lastIndex
        if (d.blocks[last].kind.text && d.blocks[last].kind != BKind.Code) focus(d.blocks[last].id, d.blocks[last].body.length)
        else apply(d.paragraphAfter(last))
    }

    // ---- text from outside the editor ------------------------------------------------------------------------------------------------

    /** The note's text changed outside the fields (an attachment added, the slash menu, the AI, the server): take it, keep the open blocks, put the caret at [caret]. */
    fun reload(text: String, caret: Int?) {
        if (text == markdown()) return
        val d = BlockDoc.reuseIds(doc(), BlockDoc.parse(text))
        setDoc(d)
        if (caret != null) {
            val (i, pos) = d.locate(caret.coerceIn(0, text.length))
            textNear(d, i, pos)?.let { (id, p) -> focus(id, p) }
        }
    }

    // ---- undo ------------------------------------------------------------------------------------------------------------------------

    fun noteChange(md: String) {
        history.changed(md, System.nanoTime() / 1_000_000, structural)
        structural = false
        historyTick++
    }

    private fun restore(t: String) {
        val old = markdown()
        var c = 0
        while (c < old.length && c < t.length && old[c] == t[c]) c++
        reload(t, c)
        historyTick++
    }

    fun undo() { history.undo()?.let(::restore) }
    fun redo() { history.redo()?.let(::restore) }
}

private val QUIET = MutableInteractionSource()

/** The page in edit mode: the same list, gutters, gaps and block drawings as the reading view, with a text field where the reading view has text. */
@Composable
internal fun BlockEditorView(
    ed: BlockEditor, state: LazyListState, modifier: Modifier, links: MdLinkHandler, due: (String) -> String,
    embed: @Composable (MdBlock.Embed) -> Unit, header: (@Composable () -> Unit)? = null, footer: (@Composable () -> Unit)? = null,
) {
    val p = palette()
    val solo = ed.items.size == 1
    LazyColumn(
        modifier.onPreviewKeyEvent { ev ->
            if (ev.type == KeyEventType.KeyDown && ev.isCtrlPressed && ev.key == Key.Z) { if (ev.isShiftPressed) ed.redo() else ed.undo(); true }
            else if (ev.type == KeyEventType.KeyDown && ev.isCtrlPressed && ev.key == Key.Y) { ed.redo(); true }
            else false
        },
        state = state, contentPadding = PaddingValues(top = GnotesTokens.Space.lg), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (header != null) item(key = "header") { Box(Modifier.widthIn(max = GnotesTokens.Markdown.measure).fillMaxWidth().padding(horizontal = GUTTER)) { header() } }
        itemsIndexed(ed.items, key = { _, e -> e.id }) { i, eb ->
            val b = eb.blk
            Box(Modifier.widthIn(max = GnotesTokens.Markdown.measure).fillMaxWidth().padding(start = GUTTER, end = GUTTER, top = gapFor(ed.items.getOrNull(i - 1)?.blk?.kind, b.kind, b.level))) {
                EBlockView(eb, ed, p, links, due, embed, placeholder = solo && b.kind == BKind.Paragraph)
            }
        }
        if (footer != null) item(key = "footer") { Box(Modifier.widthIn(max = GnotesTokens.Markdown.measure).fillMaxWidth().padding(horizontal = GUTTER, vertical = GnotesTokens.Space.xl)) { footer() } }
        // The room under the last block (the reading view's bottom padding): a tap here puts the caret at the end.
        item(key = "tail") { Box(Modifier.fillMaxWidth().height(112.dp).clickable(QUIET, indication = null) { ed.tapBelow() }) }
    }
    val req = ed.focusReq
    val shift = if (header != null) 1 else 0
    LaunchedEffect(req?.serial) {
        val r = req ?: return@LaunchedEffect
        val i = ed.items.indexOfFirst { it.id == r.id }
        if (i >= 0 && state.layoutInfo.visibleItemsInfo.none { it.index == i + shift }) state.scrollToItem(i + shift)
    }
}

@Composable
private fun EBlockView(eb: EBlock, ed: BlockEditor, p: MdPalette, links: MdLinkHandler, due: (String) -> String, embed: @Composable (MdBlock.Embed) -> Unit, placeholder: Boolean) {
    val b = eb.blk
    val ph = if (placeholder) "Title" else null
    when (b.kind) {
        BKind.Heading -> BlockField(eb, ed, p, due, MdType.heading(b.level), p.s.headingColor(b.level), Modifier.fillMaxWidth())
        BKind.Paragraph -> BlockField(eb, ed, p, due, MdType.body, p.fg, Modifier.fillMaxWidth(), placeholder = ph)
        BKind.Bullet, BKind.Number, BKind.Task -> {
            val done = b.kind == BKind.Task && Regex("\\[[xX]]").containsMatchIn(b.head)
            ItemFrame(b.kind, b.depth, Regex("\\d+").find(b.head)?.value ?: "1", done, true, p, { ed.toggle(eb) }) { m, st, col -> BlockField(eb, ed, p, due, st, col, m) }
        }
        BKind.Quote -> QuoteFrame(p) { m, st, col -> BlockField(eb, ed, p, due, st, col, m) }
        BKind.Code -> {
            val lang = Regex("^\\s*(?:```+|~~~+)\\s*([\\w+#.-]*)").find(b.head)?.groupValues?.get(1).orEmpty()
            val fr = remember { FocusRequester() }
            CodeFrame(lang, p, Modifier.clickable(QUIET, indication = null) { runCatching { fr.requestFocus() } }) { m, st, col -> BlockField(eb, ed, p, due, st, col, m, code = true, focus = fr) }
        }
        BKind.Board -> KanbanBoard(b.body, true) { f -> ed.editBoard(eb, f) }
        else -> b.md?.let { BlockView(it, p, links, true, {}, embed) }
    }
}

/** One text block's field: styled like the reading view's label, marks hidden, Enter / Backspace / shortcuts handled by [EditFilter]. */
@Composable
private fun BlockField(
    eb: EBlock, ed: BlockEditor, p: MdPalette, due: (String) -> String, style: TextStyle, color: Color, modifier: Modifier = Modifier,
    placeholder: String? = null, code: Boolean = false, focus: FocusRequester? = null,
) {
    val field = eb.field ?: return
    val fr = focus ?: remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val output = remember(p.c, due, code) { if (code) null else InlineOutput(p, due) }
    val filter = remember(eb) { EditFilter(eb, ed) }
    val req = ed.focusReq
    LaunchedEffect(req?.serial) {
        if (req != null && req.id == eb.id) {
            yield()
            runCatching { fr.requestFocus() }
            if (req.caret >= 0) {
                field.edit { selection = TextRange(1 + req.caret.coerceIn(0, eb.body().length)) }
                keyboard?.show()
            }
            ed.consume(req)
        }
    }
    // The caret never sits in front of the marker.
    LaunchedEffect(field) {
        snapshotFlow { field.selection }.collect { s ->
            if (s.min < 1 && field.text.isNotEmpty()) field.edit { selection = TextRange(maxOf(1, s.start), maxOf(1, s.end)) } else ed.selectionMoved(eb)
        }
    }
    val text = style.copy(color = color)
    BasicTextField(
        state = field,
        modifier = modifier.focusRequester(fr).onFocusChanged { if (it.isFocused) ed.focusedId = eb.id }.onPreviewKeyEvent { ev ->
            if (ev.type == KeyEventType.KeyDown && ev.key == Key.Backspace && !ev.isCtrlPressed && field.selection.collapsed && field.selection.start <= 1) { ed.backspace(eb); true } else false
        },
        textStyle = text,
        cursorBrush = SolidColor(Gnotes.colors.accentBg),
        lineLimits = TextFieldLineLimits.MultiLine(),
        keyboardOptions = KeyboardOptions(capitalization = if (code) KeyboardCapitalization.None else KeyboardCapitalization.Sentences),
        inputTransformation = filter,
        outputTransformation = output,
        decorator = if (placeholder == null) null else TextFieldDecorator { inner ->
            Box { if (field.text.length <= 1) Text(placeholder, style = text, color = Gnotes.colors.dimFg); inner() }
        },
    )
}

/** Keeps the marker, turns Enter into a split, a typed `- ` into a list line, and hidden marks into one-step deletes. */
private class EditFilter(val eb: EBlock, val ed: BlockEditor) : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        if (changes.changeCount == 0) { clamp(); return }
        val before = originalText
        var cur = asCharSequence()
        if (cur.isEmpty() || cur[0] != SENT) {
            val o = originalSelection
            // Backspace at the very start took the marker: join with the block above instead.
            if (o.collapsed && o.start == 1 && before.isNotEmpty() && cur.length == before.length - 1) { revertAllChanges(); ed.scope.launch { ed.backspace(eb) }; return }
            replace(0, 0, SENT.toString()); cur = asCharSequence()
        }
        clamp()
        val kind = eb.blk.kind
        val cuts = ArrayList<Int>()
        for (i in 0 until changes.changeCount) { val r = changes.getRange(i); for (k in r.min until minOf(r.max, cur.length)) if (cur[k] == '\n') cuts += k }
        if (cuts.isNotEmpty()) {
            val full = cur.substring(1)
            val leave = (kind == BKind.Quote || kind == BKind.Code) &&
                !(cuts.size == 1 && cuts[0] == cur.length - 1 && full.length >= 2 && full[full.length - 2] == '\n')
            if (!leave) {
                val caret = maxOf(0, selection.start - 1)
                revertAllChanges()
                ed.scope.launch { ed.enter(eb, full, cuts.map { it - 1 }, caret) }
                return
            }
        }
        if (kind == BKind.Paragraph && BlockDoc.hasMark(cur.substring(1)) && !BlockDoc.hasMark(if (before.isEmpty()) "" else before.substring(1))) {
            ed.scope.launch { ed.shortcut(eb) }
            return
        }
        if (kind != BKind.Code) {
            val p = ed.pend
            if (p != null) {
                val old = Edit(before.toString(), originalSelection.start, originalSelection.end)
                val typed = if (p.id == eb.id && p.at == originalSelection.start - 1) Marks.typed(old, Edit(cur.toString(), selection.start, selection.end), p.kinds) else null
                if (typed != null) {
                    replace(0, length, typed.text)
                    selection = TextRange(typed.start.coerceIn(1, length))
                    ed.pend = BlockEditor.Pend(eb.id, typed.start - 1, p.kinds)
                    return
                }
                // Text typed that needs no marks (a blank before the next word, say): the request stays, moved along with the caret.
                if (p.id == eb.id && p.at == originalSelection.start - 1 && selection.collapsed && cur.length > before.length) ed.pend = BlockEditor.Pend(eb.id, selection.start - 1, p.kinds)
            }
            val r = RichEdit.afterChange(Edit(before.toString(), originalSelection.start, originalSelection.end), Edit(cur.toString(), selection.start, selection.end))
            if (r.blocked == null && r.edit.text != cur.toString()) {
                replace(0, length, r.edit.text)
                selection = TextRange(r.edit.start.coerceIn(1, length), r.edit.end.coerceIn(1, length))
            }
        }
    }

    private fun TextFieldBuffer.clamp() {
        if (selection.min < 1 && length > 0) selection = TextRange(maxOf(1, selection.start), maxOf(1, selection.end))
    }
}

/** Hides a block's marks (`**`, links' brackets) and styles what they enclosed, with the same looks the reading view uses. */
private class InlineOutput(val p: MdPalette, val due: (String) -> String) : OutputTransformation {
    override fun TextFieldBuffer.transformOutput() {
        val full = asCharSequence().toString()
        if (full.length <= 1) return
        val m = RichText.inlineModel(full.substring(1), due)
        if (m.segs.isEmpty()) return
        for (s in m.segs.asReversed()) when (s.kind) {
            RichText.SegKind.Hidden -> replace(s.os + 1, s.oe + 1, "")
            RichText.SegKind.Replaced -> replace(s.os + 1, s.oe + 1, m.display.substring(s.ds, s.de))
            else -> {}
        }
        for (sp in m.spans) styleOf(sp)?.let { addStyle(it, sp.start + 1, sp.end + 1) }
    }

    private fun styleOf(s: RichText.Span): SpanStyle? = when (s.kind) {
        RichText.Kind.Bold -> p.s.bold
        RichText.Kind.Italic -> p.s.italic
        RichText.Kind.Strike -> p.s.strike
        RichText.Kind.Code -> p.s.code
        RichText.Kind.Link, RichText.Kind.Wiki -> p.s.link
        RichText.Kind.Tag -> p.s.tag
        RichText.Kind.Due -> TasksLogic.writtenLabel(s.target, p.today).tone.let { p.s.due.copy(color = p.s.dueInk(it), background = p.s.dueWash(it)) }
        else -> null
    }
}
