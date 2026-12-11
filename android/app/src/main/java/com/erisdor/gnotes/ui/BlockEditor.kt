package com.erisdor.gnotes.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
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
import com.erisdor.gnotes.data.Parsed
import com.erisdor.gnotes.data.Run
import com.erisdor.gnotes.data.Styled
import com.erisdor.gnotes.data.Styles
import com.erisdor.gnotes.data.RichEdit
import com.erisdor.gnotes.data.RichText
import com.erisdor.gnotes.data.SlashMenu
import com.erisdor.gnotes.data.Tables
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

/**
 * One block on the page: its parsed form and, for text, the field you type in. The field holds only the visible characters; bold, italic,
 * strike, code and links live in [runs] beside it. Markdown is made from them in [body] and read back into them in [setBody].
 */
@Stable
internal class EBlock(blk: Blk) {
    var blk by mutableStateOf(blk)
    private val first: Parsed? = if (blk.kind.text && blk.kind != BKind.Code) Styles.parse(blk.body) else null
    val field: TextFieldState? = if (blk.kind.text) (first?.text ?: blk.body).let { TextFieldState(SENT + it, TextRange(it.length + 1)) } else null
    var runs by mutableStateOf(first?.runs ?: emptyList())
    /** A table block's cells; null for every other block (and for a table that could not be taken apart, which stays as it is in reading view). */
    var table: ETable? = null
    /** What the block was when it was read: while text and runs still equal it, [body] gives back [baseMd] byte for byte. */
    private var base: Parsed? = first
    private var baseMd: String = blk.body
    val id get() = blk.id
    val styled get() = field != null && blk.kind != BKind.Code

    /** The visible text (no marker). */
    fun vis(): String {
        val t = field?.text ?: return blk.body
        return if (t.isNotEmpty() && t[0] == SENT) t.substring(1) else t.toString()
    }

    private fun unchanged(v: String): Parsed? = base?.takeIf { it.text == v && it.runs == Styles.norm(runs, v.length) }

    /** The block's Markdown: the original when nothing changed, otherwise written fresh with canonical marks. */
    fun body(): String {
        if (field == null) return blk.body
        val v = vis()
        if (!styled) return v
        return if (unchanged(v) != null) baseMd else Styles.serialise(Styled(v, runs)).md
    }

    /** For each visible offset (and the end), where it is in [body]. */
    private fun map(): IntArray {
        val v = vis()
        if (!styled) return IntArray(v.length + 1) { it }
        return unchanged(v)?.map ?: Styles.serialise(Styled(v, runs)).map
    }

    fun current(): Blk = if (field != null) blk.copy(body = body()) else blk
    fun setBody(s: String) {
        val f = field ?: return
        if (!styled) { f.setTextAndPlaceCursorAtEnd(SENT + s); return }
        val p = Styles.parse(s)
        base = p; baseMd = s
        f.setTextAndPlaceCursorAtEnd(SENT + p.text)
        runs = p.runs
    }

    /** The selection in visible offsets. */
    fun vsel(): TextRange {
        val f = field ?: return TextRange.Zero
        val n = vis().length
        return TextRange((f.selection.start - 1).coerceIn(0, n), (f.selection.end - 1).coerceIn(0, n))
    }

    /** The selection in [body] (Markdown) offsets: what the rest of the note works in. */
    fun selection(): TextRange {
        val v = vsel(); val m = map()
        return TextRange(m[v.start.coerceIn(0, m.size - 1)], m[v.end.coerceIn(0, m.size - 1)])
    }

    /** A [body] offset as a visible offset. */
    fun mdToVis(o: Int): Int = Styles.mdToVis(map(), o)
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
        items.addAll(d.blocks.map { EBlock(it).also(::attachTable) })
        val (i, pos) = d.locate(focusOffset.coerceIn(0, initial.length))
        textNear(d, i, pos)?.let { (id, p) -> focus(id, p) }
    }

    private fun textNear(d: BlockDoc, i: Int, pos: Int): Pair<Long, Int>? {
        if (d.blocks[i].kind.text) return d.blocks[i].id to pos
        (i + 1 until d.blocks.size).firstOrNull { d.blocks[it].kind.text }?.let { return d.blocks[it].id to 0 }
        (i - 1 downTo 0).firstOrNull { d.blocks[it].kind.text }?.let { return d.blocks[it].id to d.blocks[it].body.length }
        return null
    }

    private fun attachTable(e: EBlock) {
        if (e.blk.kind == BKind.Table && Tables.parse(e.blk.body) != null) e.table = ETable(e.blk.body, scope) { src, structural -> editTable(e, src, structural) }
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
            if (e == null) EBlock(b).also { attachTable(it) } else {
                e.blk = b
                if (e.field != null && e.body() != b.body) e.setBody(b.body)
                e.table?.let { if (it.source() != b.body) it.reset(b.body) }
                e
            }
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
    /** A change made in a table's cells: [src] is the table's Markdown as it now stands. */
    fun editTable(e: EBlock, src: String, structural: Boolean) {
        val d = doc(); val i = d.indexOf(e.id)
        if (i < 0 || d.blocks[i].body == src) return
        if (structural) this.structural = true
        e.blk = d.setTable(i, src).blocks[i]
    }

    fun deleteBlock(e: EBlock) { val d = doc(); val i = d.indexOf(e.id); if (i >= 0) apply(d.deleteBlock(i)) }

    /** Set by [insertBlock] for a new board, which then opens its first card for typing. */
    var freshBoard by mutableLongStateOf(-1L)

    /**
     * Puts the web's starter [src] (a table or a kanban board) in the note after the line at [caret] in [text], the same text edit the web makes
     * ([SlashMenu.insertBlock]), reads it into blocks and hands the caret to the new block: a table's first heading cell, a board's first card.
     */
    fun insertBlock(text: String, caret: Int, src: String) {
        structural = true
        val e = SlashMenu.insertBlock(Edit(text, caret), src)
        reload(e.text, null)
        val d = doc()
        val at = e.start - src.length - 1
        val i = d.starts().indexOfFirst { it == at }
        if (i < 0) return
        val b = items[i]
        focusedId = b.id
        if (b.blk.kind == BKind.Board) freshBoard = b.id
        else b.table?.request(-1, 0, true)
    }

    fun toggle(e: EBlock) { val d = doc(); val i = d.indexOf(e.id); if (i >= 0) apply(d.toggleTask(i)) }

    // ---- the format bar --------------------------------------------------------------------------------------------------------------

    fun setStyle(prefix: String) { val e = focused() ?: return; val d = doc(); val i = d.indexOf(e.id); if (i >= 0) apply(d.setStyle(i, prefix)) }
    fun indent(dir: Int) { val e = focused() ?: return; val d = doc(); val i = d.indexOf(e.id); if (i >= 0) apply(d.indent(i, dir)) }

    /** Styles asked for with no selection: they apply to what is typed at visible offset [at] in block [id], and lapse when the caret goes elsewhere. */
    class Pend(val id: Long, val at: Int, val kinds: Map<RichText.Kind, Boolean>)

    var pend by mutableStateOf<Pend?>(null)

    /** Set when a tap lands on a link: the screen then shows the link sheet. */
    var linkRequest by mutableStateOf(false)

    /** A tap on [e]: when the caret ends up in a link, ask for its sheet. */
    fun tapped(e: EBlock) {
        scope.launch {
            yield(); yield()
            val v = e.vsel()
            if (e.styled && v.collapsed && Marks.linkAt(Styled(e.vis(), e.runs), v.start) != null) { focusedId = e.id; linkRequest = true }
        }
    }

    private fun pendFor(e: EBlock, caret: Int) = pend?.takeIf { it.id == e.id && it.at == caret }?.kinds

    /**
     * A format-bar mark. With a selection it toggles exactly that range (one undo step). With a caret it writes nothing: it arms the style for
     * what is typed next, or disarms it again (also inside styled text, where it ends the style at the caret).
     */
    fun toggleInline(mark: String) {
        val e = focused() ?: return
        e.table?.let { it.toggle(Marks.kindOf(mark)); return }
        if (!e.styled) return
        val kind = Marks.kindOf(mark)
        val v = e.vsel()
        val st = Styled(e.vis(), e.runs)
        if (!v.collapsed) {
            val r = Marks.toggleRange(st, v.min, v.max, kind)
            pend = null
            if (r.runs != Styles.norm(e.runs, st.text.length)) { structural = true; e.runs = r.runs }
            return
        }
        val c = v.start
        val kinds = (pendFor(e, c) ?: emptyMap()).toMutableMap()
        val want = kind !in Marks.active(st, c, c, kinds)
        if (want == Styles.inside(st.runs, kind, c)) kinds.remove(kind) else kinds[kind] = want
        pend = if (kinds.isEmpty()) null else Pend(e.id, c, kinds)
    }

    /** Called by the field when its selection moves: armed styles lapse when the caret leaves their spot. */
    fun selectionMoved(e: EBlock) {
        val sel = e.vsel()
        val p = pend ?: return
        if (!sel.collapsed || p.id != e.id || p.at != sel.start) pend = null
    }

    /** Inline styles that apply to the next typed character (or to the whole selection), for the bar's accent colours. */
    fun marks(): Set<RichText.Kind> {
        val e = focused() ?: return emptySet()
        e.table?.let { return it.marks() }
        if (!e.styled) return emptySet()
        val v = e.vsel()
        val st = Styled(e.vis(), e.runs)
        val out = Marks.active(st, v.min, v.max, if (v.collapsed) pendFor(e, v.start) else null).toMutableSet()
        if (Marks.linkAt(st, v.min, v.max) != null) out += RichText.Kind.Link
        return out
    }

    /** The address of the link under the caret (or at the selection's start), for the link sheet. */
    fun linkUrl(): String? {
        val e = focused() ?: return null
        if (!e.styled) return null
        val v = e.vsel()
        return Marks.linkAt(Styled(e.vis(), e.runs), v.min, v.max)?.url
    }

    /** Puts [url] on the selection, the word at the caret or the link under it (blank removes it). One undo step. */
    fun setLink(url: String) {
        val e = focused() ?: return
        val f = e.field ?: return
        if (!e.styled) return
        val v = e.vsel()
        val (r, caret) = Marks.setLink(Styled(e.vis(), e.runs), v.min, v.max, url.trim())
        structural = true
        if (r.text != e.vis()) f.edit { replace(0, length, SENT + r.text); selection = TextRange(caret + 1) }
        e.runs = r.runs
        pend = null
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
        BKind.Board -> { LaunchedEffect(b.id) { if (ed.freshBoard == b.id) ed.freshBoard = -1L }; KanbanBoard(b.body, true, startEditing = if (ed.freshBoard == b.id) 0 to 0 else null) { f -> ed.editBoard(eb, f) } }
        BKind.Table -> {
            val t = eb.table
            if (t == null) b.md?.let { BlockView(it, p, links, true, {}, embed) }
            else TableBlock(t, ed.focusedId == eb.id, p, onFocus = { ed.focusedId = eb.id }, onDelete = { ed.deleteBlock(eb) })
        }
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
    val output = remember(p.c, due, code, eb) { if (code) null else InlineOutput(eb, p, due) }
    val filter = remember(eb) { EditFilter(eb, ed) }
    val req = ed.focusReq
    LaunchedEffect(req?.serial) {
        if (req != null && req.id == eb.id) {
            yield()
            runCatching { fr.requestFocus() }
            if (req.caret >= 0) {
                field.edit { selection = TextRange(1 + eb.mdToVis(req.caret.coerceIn(0, eb.body().length)).coerceIn(0, eb.vis().length)) }
                keyboard?.show()
            }
            ed.consume(req)
        }
    }
    // The caret never sits in front of the marker; armed styles lapse when it moves.
    LaunchedEffect(field) {
        snapshotFlow { field.selection }.collect { s ->
            if (s.min < 1 && field.text.isNotEmpty()) field.edit { selection = TextRange(maxOf(1, s.start), maxOf(1, s.end)) } else ed.selectionMoved(eb)
        }
    }
    val text = style.copy(color = color)
    BasicTextField(
        state = field,
        modifier = modifier.focusRequester(fr).pointerInput(eb) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val up = waitForUpOrCancellation(PointerEventPass.Initial)
                if (up != null && (up.position - down.position).getDistance() < viewConfiguration.touchSlop && up.uptimeMillis - down.uptimeMillis < 300) ed.tapped(eb)
            }
        }.onFocusChanged { if (it.isFocused) ed.focusedId = eb.id }.onPreviewKeyEvent { ev ->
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

/** Keeps the marker, turns Enter into a split, a typed `- ` into a list line, and keeps the style runs in step with every edit. */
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
        val oldVis = if (before.isNotEmpty() && before[0] == SENT) before.substring(1) else before.toString()
        val newVis = cur.substring(1)
        val oSel = originalSelection
        val oa = (minOf(oSel.start, oSel.end) - 1).coerceIn(0, oldVis.length); val ob = (maxOf(oSel.start, oSel.end) - 1).coerceIn(0, oldVis.length)
        val rep = changes.takeIf { it.changeCount == 1 }?.getOriginalRange(0)?.let { (it.min - 1)..(it.max - 2) }
        val ch = Marks.locate(oldVis, newVis, oa, ob, rep)

        // The style runs after this edit (Code blocks and plain blocks hold none).
        val old = Styled(oldVis, Styles.norm(eb.runs, oldVis.length))
        val p = ed.pend
        val pendMap = if (p != null && p.id == eb.id && ch.from <= p.at && p.at <= ch.to) p.kinds else null
        val res = if (eb.styled) Marks.input(old, ch.from, ch.to, ch.ins, pendMap) else null
        val styled = res?.styled ?: Styled(newVis, emptyList())

        // Enter splits the block: the note's Markdown (marks written) goes to the document, the keyboard's change is undone.
        val cutsVis = ArrayList<Int>()
        if (styled.text == newVis) for (k in ch.ins.indices) if (ch.ins[k] == '\n') cutsVis += ch.from + k
        if (cutsVis.isNotEmpty()) {
            val full: String; val cuts: List<Int>; val caret: Int
            val c = (selection.start - 1).coerceIn(0, styled.text.length)
            if (eb.styled) { val sr = Styles.serialise(styled); full = sr.md; cuts = cutsVis.map { sr.map[it] }; caret = sr.map[c] }
            else { full = newVis; cuts = cutsVis; caret = c }
            val leave = (kind == BKind.Quote || kind == BKind.Code) &&
                !(cuts.size == 1 && cuts[0] == full.length - 1 && full.length >= 2 && full[full.length - 2] == '\n')
            if (!leave) {
                revertAllChanges()
                ed.scope.launch { ed.enter(eb, full, cuts, caret) }
                return
            }
        }

        // Take the edit: runs, and the text itself when a typed or pasted Markdown mark was turned into a style.
        if (styled.text != newVis) replace(0, length, SENT + styled.text)
        res?.caret?.let { selection = TextRange(it + 1) }
        if (eb.styled) eb.runs = styled.runs

        if (kind == BKind.Paragraph && BlockDoc.hasMark(styled.text) && !BlockDoc.hasMark(oldVis)) {
            ed.scope.launch { ed.shortcut(eb) }
            return
        }
        if (kind != BKind.Code && res?.caret == null && styled.text == newVis) {
            val r = RichEdit.afterChange(Edit(before.toString(), originalSelection.start, originalSelection.end), Edit(cur.toString(), selection.start, selection.end))
            if (r.blocked == null && r.edit.text != cur.toString()) {
                val fixed = Marks.rediff(styled, r.edit.text.substring(1))
                replace(0, length, r.edit.text)
                selection = TextRange(r.edit.start.coerceIn(1, length), r.edit.end.coerceIn(1, length))
                eb.runs = fixed.runs
            }
        }
        // Armed or disarmed styles carry on with the caret.
        ed.pend = res?.pend?.takeIf { selection.collapsed }?.let { BlockEditor.Pend(eb.id, selection.start - 1, it) }
    }

    private fun TextFieldBuffer.clamp() {
        if (selection.min < 1 && length > 0) selection = TextRange(maxOf(1, selection.start), maxOf(1, selection.end))
    }
}

/** Draws a block's runs (and its wiki links, dates, tags, attachments, which stay written in the text) with the reading view's looks. */
private class InlineOutput(val eb: EBlock, val p: MdPalette, val due: (String) -> String) : OutputTransformation {
    private fun marker(c: Char) = c == '*' || c == '_' || c == '~' || c == '`'

    override fun TextFieldBuffer.transformOutput() {
        val full = asCharSequence().toString()
        if (full.length <= 1) return
        val vis = full.substring(1)
        // Literal marker characters are text here, never marks: hide them from the model so only the other constructs are found.
        val m = RichText.inlineModel(vis.map { if (marker(it)) 'a' else it }.joinToString(""), due)
        val moved = m.segs.any { it.kind != RichText.SegKind.Copy }
        for (s in m.segs.asReversed()) when (s.kind) {
            RichText.SegKind.Hidden -> replace(s.os + 1, s.oe + 1, "")
            RichText.SegKind.Replaced -> {
                val shown = m.display.substring(s.ds, s.de)
                val real = vis.substring(s.os, s.oe)
                val label = if (real.any(::marker)) Regex("^!?\\[([^\\]\\n]*)]").find(real)?.groupValues?.get(1)?.ifBlank { null } else null
                replace(s.os + 1, s.oe + 1, label ?: shown)
            }
            else -> {}
        }
        for (sp in m.spans) styleOf(sp)?.let { addStyle(it, sp.start + 1, sp.end + 1) }
        val dlen = if (moved) m.display.length else vis.length
        for (r in eb.runs) {
            val st = runStyle(r) ?: continue
            val a = if (moved) m.toDisplay(r.start) else r.start
            val z = if (moved) m.toDisplay(r.end) else r.end
            if (z > a && z <= dlen) addStyle(st, a + 1, z + 1)
        }
    }

    private fun runStyle(r: Run): SpanStyle? = when (r.kind) {
        RichText.Kind.Bold -> p.s.bold
        RichText.Kind.Italic -> p.s.italic
        RichText.Kind.Strike -> p.s.strike
        RichText.Kind.Code -> p.s.code
        RichText.Kind.Link -> p.s.link
        else -> null
    }

    private fun styleOf(s: RichText.Span): SpanStyle? = when (s.kind) {
        RichText.Kind.Link, RichText.Kind.Wiki -> p.s.link
        RichText.Kind.Tag -> p.s.tag
        RichText.Kind.Due -> TasksLogic.writtenLabel(s.target, p.today).tone.let { p.s.due.copy(color = p.s.dueInk(it), background = p.s.dueWash(it)) }
        else -> null
    }
}
