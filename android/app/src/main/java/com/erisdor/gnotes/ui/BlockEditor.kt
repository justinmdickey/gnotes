package com.erisdor.gnotes.ui

import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.zIndex
import androidx.compose.foundation.content.MediaType
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.hasMediaType
import kotlinx.coroutines.flow.collectLatest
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
import androidx.compose.material3.MaterialTheme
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
import com.erisdor.gnotes.data.CrossSel
import com.erisdor.gnotes.data.SelPos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.unit.Density
import com.erisdor.gnotes.data.Edit
import com.erisdor.gnotes.data.LinkPaste
import com.erisdor.gnotes.data.MdBlock
import com.erisdor.gnotes.data.Marks
import com.erisdor.gnotes.data.NoteFind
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

    /** Where the field sits on screen and how its text is laid out: what the cross-block selection needs to hit-test and to place its handles. */
    var coords: LayoutCoordinates? = null
    var layoutOf: (() -> TextLayoutResult?)? = null
    var density: Density? = null
    fun layout(): TextLayoutResult? = layoutOf?.invoke()

    private fun model(due: (String) -> String): RichText.Model? {
        if (!styled) return null
        val v = vis()
        if (v.isEmpty()) return null
        val m = RichText.inlineModel(v.map { if (it == '*' || it == '_' || it == '~' || it == '`') 'a' else it }.joinToString(""), due)
        return if (m.segs.any { it.kind != RichText.SegKind.Copy }) m else null
    }
    /** A visible offset as the field draws it (dates and links are shown shorter or longer than they are written), without the marker. */
    fun toDisplay(v: Int, due: (String) -> String): Int = model(due)?.toDisplay(v) ?: v
    fun toVis(d: Int, due: (String) -> String): Int = (model(due)?.toOriginal(d) ?: d).coerceIn(0, vis().length)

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

    /** A visible offset as a [body] offset. */
    fun toMd(v: Int): Int { val m = map(); return m[v.coerceIn(0, m.size - 1)] }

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
        // A note opens without a caret (and so without the keyboard): the keyboard comes up when you tap into the text.
        if (focusOffset >= 0) {
            val (i, pos) = d.locate(focusOffset.coerceIn(0, initial.length))
            textNear(d, i, pos)?.let { (id, p) -> focus(id, p) }
        }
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
    /** The note's Markdown. Empty paragraphs at the very end (left by Enter) are on the page to type on but are not part of the note. */
    fun markdown() = doc().withoutTrailingEmpty().markdown()
    fun focused(): EBlock? = items.firstOrNull { it.id == focusedId }

    /** The caret (or selection) as note offsets: what the rest of the screen (slash menu, "Open link", wiki suggestions) reads. */
    fun caret(): Pair<Int, Int> {
        val d = doc()
        val i = d.indexOf(focusedId)
        val n = markdown().length
        if (i < 0 || !d.blocks[i].kind.text) return n to n
        val s = items[i].selection()
        return d.offsetOf(i, s.min).coerceAtMost(n) to d.offsetOf(i, s.max).coerceAtMost(n)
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
    fun indent(dir: Int) { val e = focused() ?: return; indentBlock(e, dir) }
    /** Moves list line [e] one level in or out; true when it moved (a line that cannot go further stays put). */
    fun indentBlock(e: EBlock, dir: Int): Boolean {
        val d = doc(); val i = d.indexOf(e.id)
        if (i < 0 || !d.canIndent(i, dir)) return false
        val keep = e.selection().start
        apply(d.indent(i, dir).let { it.copy(focus = if (focusedId == e.id) e.id else -1L, caret = keep) })
        return true
    }
    /** Whether the bar's indent ([dir] > 0) or outdent button does anything at the caret. */
    fun canIndent(dir: Int): Boolean { val e = focused() ?: return false; val d = doc(); val i = d.indexOf(e.id); return i >= 0 && d.canIndent(i, dir) }

    /** The bar's code block button: the block with the caret becomes a code block, a selection over several lines or blocks wraps just those (the same again undoes it). */
    fun codeBlock() {
        val e = focused() ?: return
        val d = doc(); val i = d.indexOf(e.id)
        if (i < 0) return
        // A selection made by dragging lives in the editor (xsel); one the field holds itself is read from the field.
        val span = range()
        if (span != null && span.first.block != span.second.block) {
            val (x, y) = span.first.block to span.second.block
            clearSel(); pend = null
            apply(d.wrapBlocks(x, y))
            return
        }
        val r = rangeIn(e)
        val (a, z) = if (r != null) e.toMd(r.first) to e.toMd(r.last + 1) else e.selection().let { it.min to it.max }
        clearSel()
        pend = null
        apply(d.wrapCode(i, a, z))
    }

    /** The language label of code block [e] ("" for none, "text" for plain). */
    fun setLang(e: EBlock, lang: String) { val d = doc(); val i = d.indexOf(e.id); if (i >= 0) apply(d.setLang(i, lang)) }

    /** Types [text] at the caret, over the selection if there is one. */
    fun insertText(text: String) {
        val e = focused() ?: return
        val d = doc(); val i = d.indexOf(e.id)
        if (i < 0 || !d.blocks[i].kind.text) return
        val v = e.vsel()
        pend = null
        apply(CrossSel.replace(d, SelPos(i, v.min), SelPos(i, v.max), text))
    }

    /** Styles asked for with no selection: they apply to what is typed at visible offset [at] in block [id], and lapse when the caret goes elsewhere. */
    class Pend(val id: Long, val at: Int, val kinds: Map<RichText.Kind, Boolean>)

    var pend by mutableStateOf<Pend?>(null)

    /** Set when a tap lands on a link: the screen then shows the link sheet. */
    var linkRequest by mutableStateOf(false)

    /** What a tap on a link offers, and where (in the editor's own coordinates). [url] null: a wiki link or tag, which can only be opened. */
    class LinkPop(val kind: com.erisdor.gnotes.data.MdInline.Kind, val target: String, val editable: Boolean, val at: Offset)
    var linkPop by mutableStateOf<LinkPop?>(null)

    /** A tap on [e] at [root] (window coordinates): the caret goes there as usual; when it lands in a link, a wiki link or a tag, a small popup offers Open (and Edit for a link). */
    fun tapped(e: EBlock, root: Offset) {
        scope.launch {
            yield(); yield()
            val v = e.vsel()
            if (!e.styled || !v.collapsed) return@launch
            val link = Marks.linkAt(Styled(e.vis(), e.runs), v.start)
            if (link != null) { focusedId = e.id; linkPop = LinkPop(com.erisdor.gnotes.data.MdInline.Kind.Link, link.url, true, root - origin); return@launch }
            val c = caret()
            when (val t = com.erisdor.gnotes.data.MarkdownEdit.targetAt(markdown(), c.first)) {
                is com.erisdor.gnotes.data.MarkdownEdit.Target.Wiki -> linkPop = LinkPop(com.erisdor.gnotes.data.MdInline.Kind.Wiki, t.title, false, root - origin)
                is com.erisdor.gnotes.data.MarkdownEdit.Target.Tag -> linkPop = LinkPop(com.erisdor.gnotes.data.MdInline.Kind.Tag, t.tag, false, root - origin)
                is com.erisdor.gnotes.data.MarkdownEdit.Target.Url -> linkPop = LinkPop(com.erisdor.gnotes.data.MdInline.Kind.Link, t.url, false, root - origin)
                null -> {}
            }
        }
    }

    // ---- selection across blocks ------------------------------------------------------------------------------------------------------

    /**
     * The selection, wherever it is: from [aId]/[aOff] (where it began) to [fId]/[fOff] (the end that moves), in visible offsets. Every selection
     * lives here, not in a field: a field's own selection is handed over at once (see [fromField]) because a field cannot reach past its own text.
     */
    class XSel(val aId: Long, val aOff: Int, val fId: Long, val fOff: Int)
    var xsel by mutableStateOf<XSel?>(null)
    /** True while a finger is selecting or dragging a handle: the toolbar waits and the fields' own selections are ignored. */
    var dragging by mutableStateOf(false)
    var due: (String) -> String = { it }
    /** Window position of the editor's top left, its height, and how close to an edge a drag starts to scroll. */
    var origin by mutableStateOf(Offset.Zero)
    var viewH by mutableFloatStateOf(0f)
    var edgePx = 100f
    /** -1 or 1 while a drag is held near the top or bottom edge (the page scrolls), and where the finger is. */
    var edge by mutableIntStateOf(0)
    var lastPt = Offset.Zero
    /** Which handle a handle drag holds (true = start), or null for a long-press drag; the edge scroll re-applies it. */
    var handleAnchor: Boolean? = null
    private var word: Triple<Long, Int, Int>? = null

    /** The selection in document order, as positions in the block list; null when there is none. */
    fun range(): Pair<SelPos, SelPos>? {
        val x = xsel ?: return null
        val ia = items.indexOfFirst { it.id == x.aId }; val ib = items.indexOfFirst { it.id == x.fId }
        if (ia < 0 || ib < 0) return null
        val a = SelPos(ia, x.aOff.coerceIn(0, items[ia].vis().length)); val b = SelPos(ib, x.fOff.coerceIn(0, items[ib].vis().length))
        return if (a == b) null else CrossSel.order(a, b)
    }

    /** The part of the selection inside [e], in its visible offsets. */
    fun rangeIn(e: EBlock): IntRange? {
        val (a, b) = range() ?: return null
        val i = items.indexOf(e)
        if (i < a.block || i > b.block) return null
        val n = e.vis().length
        val s = if (i == a.block) a.off else 0
        val z = if (i == b.block) b.off else n
        return if (z > s) s until z else null
    }

    fun clearSel() { xsel = null; dragging = false; edge = 0; pasteMenu = 0 }

    /** True when the selection runs right over [e], a block with no text of its own (a table, a picture, a board): it is copied and deleted with the rest. */
    fun covers(e: EBlock): Boolean {
        val (a, b) = range() ?: return false
        val i = items.indexOf(e)
        return e.field == null && i > a.block && i < b.block
    }

    // ---- moving a block by its handle ---------------------------------------------------------------------------------------------

    /**
     * A block (and the list lines nested under it) held by its handle. [others] are the rest of the blocks in note order and [slot] how many of
     * them come before the held group right now, so the page can show the new order while the note itself is not touched until the drop.
     * [pointer] is the finger (editor coordinates) and [grab] how far below the group's top it took hold.
     */
    class DragState(val group: List<Long>, val others: List<Long>, slot: Int, val grab: Float, pointer: Float) {
        var slot by mutableIntStateOf(slot)
        var pointer by mutableFloatStateOf(pointer)
        var lastShift = 0f
        fun order() = others.take(slot) + group + others.drop(slot)
    }
    var drag by mutableStateOf<DragState?>(null)

    /** The blocks as the page shows them: the note's order, or the order the held block would land in. */
    fun shown(): List<EBlock> {
        val d = drag ?: return items
        val by = items.associateBy { it.id }
        return d.order().mapNotNull { by[it] }
    }

    /** Handle rectangles (editor coordinates) so a long press on one is not taken for the start of a text selection. */
    val handleZones = HashMap<Long, androidx.compose.ui.geometry.Rect>()
    fun onHandle(p: Offset) = handleZones.values.any { it.contains(p) }

    fun startDrag(id: Long, pointer: Float, itemTop: Float): Boolean {
        val i = items.indexOfFirst { it.id == id }
        if (i < 0 || drag != null) return false
        val end = BlockDoc(items.map { it.blk }, tail).groupEnd(i)
        val group = items.subList(i, end).map { it.id }
        val others = items.map { it.id }.filter { it !in group }
        clearSel(); linkPop = null
        drag = DragState(group, others, i, pointer - itemTop, pointer)
        return true
    }

    /** The hold is let go: the note takes the new order ([commit]) or keeps the old one. */
    fun endDrag(commit: Boolean) {
        val d = drag ?: return
        drag = null
        if (!commit) return
        val i = items.indexOfFirst { it.id == d.group[0] }
        if (i < 0) return
        val next = d.others.getOrNull(d.slot)
        val before = next?.let { id -> items.indexOfFirst { it.id == id } } ?: items.size
        apply(doc().move(i, before))
    }

    /** One step up or down for the screen reader's "Move up" / "Move down" actions. */
    fun moveStep(id: Long, dir: Int): Boolean {
        val d = doc(); val i = d.indexOf(id)
        if (i < 0) return false
        val op = if (dir < 0) { if (i == 0) null else d.move(i, i - 1) } else { val e = d.groupEnd(i); if (e >= d.blocks.size) null else d.move(i, d.groupEnd(e)) }
        apply(op ?: return false)
        return true
    }

    // ---- keeping the caret in view -------------------------------------------------------------------------------------------------

    /** Where the caret is, in editor coordinates: its bottom left and the line height. Null when no field has it or it is not on screen. */
    fun caretPoint(): Pair<Offset, Float>? {
        val e = focused() ?: return null
        e.table?.let { t -> return t.caretRoot()?.let { (p, h) -> (p - origin) to h } }
        if (e.field == null) return null
        return pointOf(e.id, e.vsel().end)
    }

    /** Changes when the caret moves, the text under it grows, or the room above the keyboard changes: the page then checks the caret is in view. */
    fun caretKey(): List<Any?> {
        val e = focused()
        val t = e?.table?.active
        return listOf(focusedId, e?.field?.selection, e?.field?.text?.length, t?.field?.selection, t?.field?.text?.length, viewH, items.size)
    }

    /** A picture or GIF the keyboard or the clipboard handed over: the screen uploads it and puts it in the note at the caret. */
    var onImage: ((android.net.Uri) -> Unit)? = null

    /** An inline mark (**, *, ~~) from a hardware keyboard: the screen runs it the way the format bar does. */
    var onInline: ((String) -> Unit)? = null

    /** Ctrl+F on a hardware keyboard: the screen opens the find bar. */
    var onFind: (() -> Unit)? = null

    // ---- showing where a search found its words -----------------------------------------------------------------------------------

    /** A short-lived highlight on a match: [from, to) in block [id]'s visible text. [serial] tells one request from the next. */
    class Flash(val id: Long, val from: Int, val to: Int, val serial: Int)
    var flash by mutableStateOf<Flash?>(null)
    private var flashSerial = 0

    /** Finds the first match of [query] in the note (in the text as it reads, marks aside) and asks the page to scroll to it and light it for a moment. */
    fun reveal(query: String): Boolean {
        val texts = items.map { if (it.field != null) it.vis() else "" }
        val hit = com.erisdor.gnotes.data.SearchLogic.firstHit(texts, query) ?: return false
        flash = Flash(items[hit.block].id, hit.range.first, hit.range.last + 1, ++flashSerial)
        return true
    }

    /** One find hit: a span [from, to) in block [id]'s visible text. */
    class Found(val id: Long, val from: Int, val to: Int)

    /** True while the find bar is open: the lit match stays lit instead of fading after a moment. */
    var holdFlash by mutableStateOf(false)

    /** Every match of [query] across the text blocks, in reading order (case-insensitive, via [NoteFind.matches] on each block's visible text). */
    fun findAll(query: String): List<Found> {
        val out = mutableListOf<Found>()
        for (e in items) {
            if (e.field == null) continue
            for (r in NoteFind.matches(e.vis(), query)) out.add(Found(e.id, r.first, r.last + 1))
        }
        return out
    }

    /** Lights [f] and scrolls to it (the same Flash the search-result jump uses); null clears the light. */
    fun showFound(f: Found?) {
        flash = if (f == null) null else Flash(f.id, f.from, f.to, ++flashSerial)
    }

    /** Ends find: clears the light and holdFlash. */
    fun endFind() {
        flash = null
        holdFlash = false
    }

    /** The lit part of [e], in its visible offsets. */
    fun flashIn(e: EBlock): IntRange? = flash?.takeIf { it.id == e.id }?.let { f -> val n = e.vis().length; val a = f.from.coerceIn(0, n); val z = f.to.coerceIn(a, n); if (z > a) a until z else null }

    private fun setSel(a: SelPos, b: SelPos) {
        xsel = if (a == b) null else XSel(items[a.block].id, a.off, items[b.block].id, b.off)
    }

    fun selectAll() {
        val (a, b) = CrossSel.all(doc()) ?: return
        setSel(a, b)
    }

    /** A field's own selection became non-empty (long press, double tap, the keyboard): it becomes the editor's, and the field keeps just a caret. */
    fun fromField(e: EBlock, s: TextRange) {
        val n = e.vis().length
        xsel = XSel(e.id, (s.start - 1).coerceIn(0, n), e.id, (s.end - 1).coerceIn(0, n))
        e.field?.edit { selection = TextRange(s.max) }
    }

    fun clip(): String? { val (a, b) = range() ?: return null; return CrossSel.clip(doc(), a, b) }

    /** Replaces the selection with [ins] (nothing: delete). Several lines are read as Markdown, as for any paste. One undo step. */
    fun replaceSel(ins: String) {
        val (a, b) = range() ?: return
        val op = (if (ins.contains('\n')) CrossSel.paste(doc(), a, b, ins) else CrossSel.replace(doc(), a, b, ins)) ?: return
        xsel = null
        pend = null
        apply(op)
    }

    /** Several lines pasted into block [e] over visible offsets [from, to): they become blocks at the caret (see [CrossSel.paste]). */
    fun paste(e: EBlock, from: Int, to: Int, text: String) {
        val d = doc(); val i = d.indexOf(e.id)
        if (i < 0) return
        val op = CrossSel.paste(d, SelPos(i, from), SelPos(i, to), text) ?: return
        pend = null
        apply(op)
    }

    /** Bold, italic, strike or code over everything selected. */
    fun toggleSel(kind: RichText.Kind) {
        val (a, b) = range() ?: return
        val d = CrossSel.toggle(doc(), a, b, kind)
        structural = true
        for ((i, blk) in d.blocks.withIndex()) {
            val e = items[i]
            if (e.field != null && e.styled && blk.body != e.body()) e.runs = Styles.parse(blk.body).runs
        }
    }

    fun selCovers(kind: RichText.Kind): Boolean { val (a, b) = range() ?: return false; return CrossSel.covers(doc(), a, b, kind) }

    /** Handle positions (editor coordinates), set by the overlay, so a tap on one is not taken for a tap elsewhere. */
    var handlePoints: List<Offset> = emptyList()
    fun nearHandle(p: Offset) = handlePoints.any { (it - p).getDistance() < edgePx * 0.7f }

    /** Whether the end the selection began at comes first in the note. */
    fun anchorFirst(): Boolean {
        val x = xsel ?: return true
        val ia = items.indexOfFirst { it.id == x.aId }; val ib = items.indexOfFirst { it.id == x.fId }
        return ia < ib || (ia == ib && x.aOff <= x.fOff)
    }

    var context: android.content.Context? = null
    fun putClip(t: String) {
        val c = context ?: return
        c.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(android.content.ClipData.newPlainText("note", t))
    }
    fun getClip(): String? {
        val c = context ?: return null
        val clip = c.getSystemService(android.content.ClipboardManager::class.java)?.primaryClip ?: return null
        return if (clip.itemCount > 0) clip.getItemAt(0).coerceToText(c)?.toString()?.takeIf { it.isNotEmpty() } else null
    }

    private class Hit(val e: EBlock, val vis: Int, val word: IntRange, val onText: Boolean)

    /** The text position under [p] (editor coordinates): the nearest text block vertically, and the character in it. */
    private fun hit(p: Offset): Hit? {
        val root = p + origin
        var best: EBlock? = null; var bd = Float.MAX_VALUE
        for (e in items) {
            val c = e.coords ?: continue
            if (e.field == null || !c.isAttached || e.layout() == null) continue
            val top = c.positionInRoot().y; val bot = top + c.size.height
            val d = if (root.y < top) top - root.y else if (root.y > bot) root.y - bot else 0f
            if (d < bd) { bd = d; best = e }
        }
        val e = best ?: return null
        val lay = e.layout() ?: return null
        val local = root - e.coords!!.positionInRoot()
        val disp = lay.getOffsetForPosition(local).coerceIn(1, maxOf(1, lay.layoutInput.text.length))
        val w = lay.getWordBoundary(disp.coerceAtMost(maxOf(0, lay.layoutInput.text.length - 1)))
        val v = e.toVis(disp - 1, due)
        val ws = e.toVis((w.start - 1).coerceAtLeast(0), due); val we = e.toVis((w.end - 1).coerceAtLeast(0), due)
        // A press in empty space or past the end of a line is not on a word: it places the caret instead of selecting one.
        val line = lay.getLineForVerticalPosition(local.y.coerceIn(0f, lay.size.height.toFloat()))
        val on = com.erisdor.gnotes.data.PressTarget.onText(local.x, local.y, lay.getLineLeft(line), lay.getLineRight(line), lay.size.height.toFloat(), 12f)
        return Hit(e, v, ws..maxOf(ws, we), on)
    }

    private fun pos(id: Long, off: Int): Pair<Int, Int> = items.indexOfFirst { it.id == id } to off

    private fun updateEdge(p: Offset) {
        lastPt = p
        edge = if (p.y < edgePx) -1 else if (p.y > viewH - edgePx) 1 else 0
    }

    /** Bumped to ask the selection overlay for a Paste menu at the caret (a long press on empty space); 0 when there is none. */
    var pasteMenu by mutableIntStateOf(0)

    /** A long press away from any word: the caret goes to visible offset [vis] of [e] and a Paste menu opens there. */
    private fun placeCaret(e: EBlock, vis: Int) {
        clearSel(); linkPop = null
        focus(e.id, -1)
        e.field?.edit { selection = TextRange(1 + vis.coerceIn(0, e.vis().length)) }
        pasteMenu = ++serial
    }

    /** Pastes the clipboard at the caret, over the selection if there is one. */
    fun pasteAtCaret() {
        val t = getClip() ?: return
        val e = focused() ?: return
        val v = e.vsel()
        if (t.contains('\n')) paste(e, v.min, v.max, t) else insertText(t)
    }

    /** A long press at [p]: the word under it is selected and the finger can now drag to widen it, over as many blocks as it likes. */
    fun beginDrag(p: Offset): Boolean {
        val h = hit(p) ?: return false
        if (!h.onText) { placeCaret(h.e, h.vis); return false }
        pasteMenu = 0
        dragging = true
        word = Triple(h.e.id, h.word.first, h.word.last)
        xsel = XSel(h.e.id, h.word.first, h.e.id, h.word.last)
        h.e.field?.edit { selection = TextRange(1 + h.word.last) }
        updateEdge(p)
        return true
    }

    fun dragTo(p: Offset) {
        val w = word ?: return
        val h = hit(p) ?: return
        updateEdge(p)
        // The finger still on the pressed word (a held press jitters a little): the whole word stays selected, as on a native field.
        if (h.e.id == w.first && h.vis in w.second..w.third) { xsel = XSel(w.first, w.second, w.first, w.third); return }
        val (pi, po) = pos(h.e.id, h.vis); val (wi, wo) = pos(w.first, w.second)
        val front = pi < wi || (pi == wi && po < wo)
        xsel = if (front) XSel(w.first, w.third, h.e.id, h.vis) else XSel(w.first, w.second, h.e.id, h.vis)
    }

    fun endDrag() {
        dragging = false; edge = 0; word = null; handleAnchor = null
        if (range() == null) xsel = null
    }

    /** A handle dragged to [p]: [anchor] says which end of the selection it is. */
    fun moveEnd(anchor: Boolean, p: Offset) {
        val x = xsel ?: return
        val h = hit(p) ?: return
        dragging = true; handleAnchor = anchor
        updateEdge(p)
        xsel = if (anchor) XSel(h.e.id, h.vis, x.fId, x.fOff) else XSel(x.aId, x.aOff, h.e.id, h.vis)
    }

    /** Where a selection end is on screen, in editor coordinates: the bottom left of its character, and the line height. Null while its block is off screen. */
    fun pointOf(id: Long, off: Int): Pair<Offset, Float>? {
        val e = items.firstOrNull { it.id == id } ?: return null
        val c = e.coords ?: return null
        val lay = e.layout() ?: return null
        if (!c.isAttached || e.field == null) return null
        val d = (e.toDisplay(off.coerceIn(0, e.vis().length), due) + 1).coerceIn(0, lay.layoutInput.text.length)
        val r = lay.getCursorRect(d)
        return (c.positionInRoot() + r.bottomLeft - origin) to r.height
    }

    private fun pendFor(e: EBlock, caret: Int) = pend?.takeIf { it.id == e.id && it.at == caret }?.kinds

    /**
     * A format-bar mark. With a selection it toggles exactly that range (one undo step). With a caret it writes nothing: it arms the style for
     * what is typed next, or disarms it again (also inside styled text, where it ends the style at the caret).
     */
    fun toggleInline(mark: String) {
        if (xsel != null) { toggleSel(Marks.kindOf(mark)); return }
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
        if (xsel != null) return Marks.KINDS.filter { selCovers(it) }.toSet()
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

    /** A note opened to be written in (Today's): the caret goes under the heading, or at the end of what is there, and the keyboard comes up. */
    fun focusBody() { apply(doc().bodyCaret()) }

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

/** The page: the same list, gutters, gaps and block drawings as the reading view, with a text field where the reading view has text. */
@Composable
internal fun BlockEditorView(
    ed: BlockEditor, state: LazyListState, modifier: Modifier, links: MdLinkHandler, due: (String) -> String,
    embed: @Composable (MdBlock.Embed) -> Unit, header: (@Composable () -> Unit)? = null, footer: (@Composable () -> Unit)? = null,
) {
    val p = palette()
    val solo = ed.items.size == 1
    val density = LocalDensity.current
    ed.due = due
    ed.edgePx = with(density) { 72.dp.toPx() }
    val base = LocalTextToolbar.current
    val toolbar = remember(base, ed) { EditorToolbar(base, ed) }
    val colors = LocalTextSelectionColors.current
    val handles = remember(colors) { TextSelectionColors(handleColor = Color.Transparent, backgroundColor = colors.backgroundColor) }
    CompositionLocalProvider(LocalTextToolbar provides toolbar, LocalTextSelectionColors provides handles) {
        Box(
            modifier.onGloballyPositioned { ed.origin = it.positionInRoot(); ed.viewH = it.size.height.toFloat() }
                .pointerInput(ed) { selectionGestures(ed, state) }
                .onPreviewKeyEvent { ev -> editorKey(ed, ev) },
        ) {
            LazyColumn(
                Modifier.fillMaxSize(),
                state = state, contentPadding = PaddingValues(top = GnotesTokens.Space.lg), horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (header != null) item(key = "header") { Box(Modifier.widthIn(max = GnotesTokens.Markdown.measure).fillMaxWidth().padding(horizontal = GUTTER)) { header() } }
                val shown = ed.shown()
                itemsIndexed(shown, key = { _, e -> e.id }) { i, eb ->
                    val b = eb.blk
                    val dg = ed.drag
                    val held = dg != null && eb.id in dg.group
                    val lift = if (held) Modifier.zIndex(1f).graphicsLayer { translationY = ed.shiftOf(state); shadowElevation = 14f; shape = LIFT; clip = false }
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f), LIFT) else if (dg != null) Modifier.animateItem() else Modifier
                    Box(Modifier.widthIn(max = GnotesTokens.Markdown.measure).fillMaxWidth().then(lift).padding(top = gapFor(shown.getOrNull(i - 1)?.blk?.kind, b.kind, b.level))) {
                        Box(Modifier.fillMaxWidth().padding(start = GUTTER, end = GUTTER)) {
                            EBlockView(eb, ed, p, links, due, embed, placeholder = solo && b.kind == BKind.Paragraph)
                        }
                        if (!b.kind.text || ed.focusedId == eb.id || held) DragHandle(eb, ed, state, held, Modifier.align(Alignment.TopStart).width(GUTTER).matchParentSize())
                    }
                }
                if (footer != null) item(key = "footer") { Box(Modifier.widthIn(max = GnotesTokens.Markdown.measure).fillMaxWidth().padding(horizontal = GUTTER, vertical = GnotesTokens.Space.xl)) { footer() } }
                // The room under the last block (the reading view's bottom padding): a tap here puts the caret at the end.
                item(key = "tail") { Box(Modifier.fillMaxWidth().height(112.dp).clickable(QUIET, indication = null) { ed.tapBelow() }) }
            }
            SelectionOverlay(ed, state, toolbar)
            LinkPopup(ed, links)
        }
    }
    val req = ed.focusReq
    val shift = if (header != null) 1 else 0
    LaunchedEffect(req?.serial) {
        val r = req ?: return@LaunchedEffect
        val i = ed.items.indexOfFirst { it.id == r.id }
        if (i >= 0 && state.layoutInfo.visibleItemsInfo.none { it.index == i + shift }) state.scrollToItem(i + shift)
    }
    LaunchedEffect(ed.flash?.serial) {
        val f = ed.flash ?: return@LaunchedEffect
        val i = ed.items.indexOfFirst { it.id == f.id }
        if (i >= 0) state.scrollToItem((i + shift - 1).coerceAtLeast(0))
        if (!ed.holdFlash) {
            kotlinx.coroutines.delay(2800)
            if (ed.flash === f) ed.flash = null
        }
    }
    LaunchedEffect(state.isScrollInProgress) { if (state.isScrollInProgress) ed.linkPop = null }
    // The caret line always sits above the keyboard and the format bar, with a little air below it: after typing, Enter, a tap into a cell near the
    // bottom, or the keyboard coming up and shrinking the page.
    val margin = with(density) { 28.dp.toPx() }
    LaunchedEffect(ed, state) {
        snapshotFlow { ed.caretKey() }.collectLatest {
            if (ed.dragging || ed.xsel != null || ed.drag != null) return@collectLatest
            repeat(3) { withFrameNanos { } }
            val (at, h) = ed.caretPoint() ?: return@collectLatest
            val top = at.y - h
            val dy = when {
                ed.viewH <= 0f -> 0f
                at.y + margin > ed.viewH -> at.y + margin - ed.viewH
                top - margin < 0f -> top - margin
                else -> 0f
            }
            if (dy != 0f) state.animateScrollBy(dy)
        }
    }
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(ed.drag != null) {
        // A held block: it takes the place of the neighbour its edge has passed, and the page scrolls while it is held near the top or bottom.
        var last = -1
        while (true) {
            val dg = ed.drag ?: break
            val infos = state.layoutInfo.visibleItemsInfo.associateBy { it.key }
            val mine = dg.group.mapNotNull { infos[it] }
            if (mine.isNotEmpty()) {
                val top = dg.pointer - dg.grab
                val height = (mine.last().offset + mine.last().size) - mine.first().offset
                val next = dg.others.getOrNull(dg.slot)?.let { infos[it] }
                val prev = dg.others.getOrNull(dg.slot - 1)?.let { infos[it] }
                if (next != null && next.offset + next.size / 2f < top + height) dg.slot++
                else if (prev != null && prev.offset + prev.size / 2f > top) dg.slot--
            }
            if (dg.slot != last) { if (last >= 0) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); last = dg.slot }
            val edge = ed.edgePx
            val speed = when {
                dg.pointer < edge -> -(1f - dg.pointer.coerceAtLeast(0f) / edge) * 26f - 4f
                dg.pointer > ed.viewH - edge -> (1f - (ed.viewH - dg.pointer).coerceAtLeast(0f) / edge) * 26f + 4f
                else -> 0f
            }
            if (speed != 0f) state.scrollBy(speed)
            withFrameNanos { }
        }
    }
    LaunchedEffect(ed.edge) {
        // A drag held near the top or bottom edge keeps scrolling, and the selection keeps following the finger.
        while (ed.edge != 0) { state.scrollBy(14f * ed.edge); ed.handleAnchor?.let { ed.moveEnd(it, ed.lastPt) } ?: ed.dragTo(ed.lastPt); withFrameNanos { } }
    }
}

private val LIFT = RoundedCornerShape(8.dp)

/** How far the held block is drawn from where it sits in the list, so it follows the finger. */
private fun BlockEditor.shiftOf(state: LazyListState): Float {
    val d = drag ?: return 0f
    val first = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == d.group[0] } ?: return d.lastShift
    return ((d.pointer - d.grab) - first.offset).also { d.lastShift = it }
}

/**
 * The grip in the left gutter of a block (of the focused block, and always of a table, picture, board or rule): a long press lifts the block,
 * dragging moves it between the others, letting go drops it. Only this strip reacts, so a long press on the text still selects it.
 */
@Composable
private fun DragHandle(eb: EBlock, ed: BlockEditor, state: LazyListState, held: Boolean, modifier: Modifier) {
    val haptic = LocalHapticFeedback.current
    var coords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val ink = if (held) Gnotes.colors.accentBg else Gnotes.colors.dimFg.copy(alpha = 0.55f)
    DisposableEffect(eb.id) { onDispose { ed.handleZones.remove(eb.id) } }
    Box(
        modifier.onGloballyPositioned { c ->
            coords = c
            val o = c.positionInRoot() - ed.origin
            ed.handleZones[eb.id] = androidx.compose.ui.geometry.Rect(o, androidx.compose.ui.geometry.Size(c.size.width.toFloat(), c.size.height.toFloat()))
        }.semantics {
            contentDescription = "Move block"
            customActions = listOf(CustomAccessibilityAction("Move up") { ed.moveStep(eb.id, -1) }, CustomAccessibilityAction("Move down") { ed.moveStep(eb.id, 1) })
        }.pointerInput(eb.id) {
            detectDragGesturesAfterLongPress(
                onDragStart = { off ->
                    val c = coords ?: return@detectDragGesturesAfterLongPress
                    val top = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == eb.id }?.offset?.toFloat() ?: return@detectDragGesturesAfterLongPress
                    if (ed.startDrag(eb.id, c.positionInRoot().y - ed.origin.y + off.y, top)) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                },
                onDragEnd = { if (ed.drag != null) { ed.endDrag(true); haptic.performHapticFeedback(HapticFeedbackType.LongPress) } },
                onDragCancel = { ed.endDrag(false) },
                onDrag = { change, amount -> change.consume(); ed.drag?.let { it.pointer += amount.y } },
            )
        },
        Alignment.TopCenter,
    ) {
        Canvas(Modifier.padding(top = 10.dp).size(width = 10.dp, height = 16.dp)) {
            val r = 1.6.dp.toPx()
            for (col in 0..1) for (row in 0..2) drawCircle(ink, r, androidx.compose.ui.geometry.Offset(size.width * (0.25f + 0.5f * col), size.height * (0.1f + 0.4f * row)))
        }
    }
}

@Composable
private fun EBlockView(eb: EBlock, ed: BlockEditor, p: MdPalette, links: MdLinkHandler, due: (String) -> String, embed: @Composable (MdBlock.Embed) -> Unit, placeholder: Boolean) {
    val b = eb.blk
    val selBg = LocalTextSelectionColors.current.backgroundColor
    val ph = if (placeholder) "Title" else null
    when (b.kind) {
        BKind.Heading -> BlockField(eb, ed, p, due, MdType.heading(b.level), p.s.headingColor(b.level), Modifier.fillMaxWidth())
        BKind.Paragraph -> BlockField(eb, ed, p, due, MdType.body, p.fg, Modifier.fillMaxWidth(), placeholder = ph)
        BKind.Bullet, BKind.Number, BKind.Task -> {
            val done = b.kind == BKind.Task && Regex("\\[[xX]]").containsMatchIn(b.head)
            val haptics = rememberHaptics()
            var drag by remember { mutableFloatStateOf(0f) }
            val reach = with(LocalDensity.current) { 56.dp.toPx() }
            Box(
                Modifier.graphicsLayer { translationX = drag.coerceIn(-reach, reach) * 0.4f }.pointerInput(eb.id) {
                    detectHorizontalDragGestures(
                        onDragStart = { drag = 0f },
                        onDragCancel = { drag = 0f },
                        onDragEnd = {
                            val dir = if (drag > reach) 1 else if (drag < -reach) -1 else 0
                            drag = 0f
                            if (dir != 0 && ed.indentBlock(eb, dir)) haptics.confirm()
                        },
                        onHorizontalDrag = { _, dx -> drag += dx },
                    )
                },
            ) { ItemFrame(b.kind, b.depth, Regex("\\d+").find(b.head)?.value ?: "1", done, true, p, { ed.toggle(eb) }) { m, st, col -> BlockField(eb, ed, p, due, st, col, m) } }
        }
        BKind.Quote -> QuoteFrame(p) { m, st, col -> BlockField(eb, ed, p, due, st, col, m) }
        BKind.Code -> {
            val lang = Regex("^\\s*(?:```+|~~~+)\\s*([\\w+#.-]*)").find(b.head)?.groupValues?.get(1).orEmpty()
            val fr = remember { FocusRequester() }
            CodeFrame(lang, p, Modifier.clickable(QUIET, indication = null) { runCatching { fr.requestFocus() } }, onLang = { ed.setLang(eb, it) }) { m, st, col -> BlockField(eb, ed, p, due, st, col, m, code = true, focus = fr) }
        }
        BKind.Board -> { LaunchedEffect(b.id) { if (ed.freshBoard == b.id) ed.freshBoard = -1L }; KanbanBoard(b.body, true, startEditing = if (ed.freshBoard == b.id) 0 to 0 else null) { f -> ed.editBoard(eb, f) } }
        BKind.Table -> {
            val t = eb.table
            if (t == null) b.md?.let { BlockView(it, p, links, true, {}, embed) }
            else TableBlock(t, ed.focusedId == eb.id, p, onFocus = { ed.focusedId = eb.id }, onDelete = { ed.deleteBlock(eb) }, selected = ed.covers(eb), selectionColor = selBg)
        }
        else -> if (b.md != null) {
            // A picture, rule or board inside a selection is lit like the text around it.
            Box(Modifier.drawWithContent { drawContent(); if (ed.covers(eb)) drawRect(selBg) }) { BlockView(b.md!!, p, links, true, {}, embed) }
        }
    }
}

/** One text block's field: styled like the reading view's label, marks hidden, Enter / Backspace / shortcuts handled by [EditFilter]. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun BlockField(
    eb: EBlock, ed: BlockEditor, p: MdPalette, due: (String) -> String, style: TextStyle, color: Color, modifier: Modifier = Modifier,
    placeholder: String? = null, code: Boolean = false, focus: FocusRequester? = null,
) {
    val field = eb.field ?: return
    val fr = focus ?: remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val selBg = LocalTextSelectionColors.current.backgroundColor
    eb.density = LocalDensity.current
    val flashBg = Gnotes.colors.accentBg.copy(alpha = 0.45f)
    val output = remember(p.c, due, code, eb, selBg, flashBg) { if (code) HighlightOutput(eb, ed, selBg, flashBg) else InlineOutput(eb, ed, p, due, selBg, flashBg) }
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
            if (s.min < 1 && field.text.isNotEmpty()) field.edit { selection = TextRange(maxOf(1, s.start), maxOf(1, s.end)) }
            else if (!s.collapsed) { if (ed.dragging) field.edit { selection = TextRange(s.max) } else ed.fromField(eb, s) }
            else ed.selectionMoved(eb)
        }
    }
    val text = style.copy(color = color)
    BasicTextField(
        state = field,
        modifier = modifier.focusRequester(fr).contentReceiver { tc ->
            // A picture or GIF from the keyboard or the clipboard goes in the note like one picked with the photo button; anything else is for the field.
            val take = ed.onImage
            if (take == null || !tc.hasMediaType(MediaType.Image)) tc
            else tc.consume { item -> val u = item.uri; if (u != null) { take(u); true } else false }
        }.pointerInput(eb) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val up = waitForUpOrCancellation(PointerEventPass.Initial)
                if (up != null && (up.position - down.position).getDistance() < viewConfiguration.touchSlop && up.uptimeMillis - down.uptimeMillis < 300) {
                    eb.coords?.let { ed.tapped(eb, it.positionInRoot() + up.position) }
                }
            }
        }.onGloballyPositioned { eb.coords = it }.onFocusChanged { if (it.isFocused) ed.focusedId = eb.id }.onPreviewKeyEvent { ev ->
            if (ed.xsel != null && ev.type == KeyEventType.KeyDown && (ev.key == Key.Backspace || ev.key == Key.Delete) && !ev.isCtrlPressed) { ed.replaceSel(""); true }
            else if (ev.type == KeyEventType.KeyDown && ev.key == Key.Backspace && !ev.isCtrlPressed && field.selection.collapsed && field.selection.start <= 1) { ed.backspace(eb); true } else false
        },
        textStyle = text,
        cursorBrush = SolidColor(Gnotes.colors.accentBg),
        lineLimits = TextFieldLineLimits.MultiLine(),
        onTextLayout = { eb.layoutOf = it },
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
        if (ed.xsel != null) {
            // Typing, pasting or deleting while text is selected replaces the selection, however many blocks it covers.
            val oldV = if (before.isNotEmpty() && before[0] == SENT) before.substring(1) else before.toString()
            val ins = if (cur.isNotEmpty() && cur[0] == SENT) Marks.locate(oldV, cur.substring(1), (originalSelection.min - 1).coerceIn(0, oldV.length), (originalSelection.max - 1).coerceIn(0, oldV.length)).ins else ""
            revertAllChanges()
            ed.scope.launch { ed.replaceSel(ins) }
            return
        }
        ed.linkPop = null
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

        // Several lines pasted at once are Markdown to read into blocks (a code block or a quote keeps them as typed text).
        if (kind != BKind.Code && kind != BKind.Quote && CrossSel.isPaste(ch.ins)) {
            val from = ch.from; val to = ch.to; val ins = ch.ins
            revertAllChanges()
            ed.scope.launch { ed.paste(eb, from, to, ins) }
            return
        }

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

        // A URL pasted over selected text becomes a Markdown link over it, read as any other mark (the web and Linux apps do the same).
        if (eb.styled && kind != BKind.Code && ch.to > ch.from && ch.ins.length > 1 && !ch.ins.contains('\n') && !ch.ins.contains('[') && !ch.ins.contains(']') && !oldVis.contains('\n')) {
            val sel = oldVis.substring(ch.from, ch.to)
            LinkPaste.wrap(sel, ch.ins)?.let { link ->
                val a = ch.from; val z = ch.from + link.length
                replace(0, length, SENT + oldVis.substring(0, a) + link + oldVis.substring(ch.to))
                selection = TextRange(z + 1)
                eb.runs = (Styles.parse(oldVis.substring(0, a) + link + oldVis.substring(ch.to))).runs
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
private class InlineOutput(val eb: EBlock, val ed: BlockEditor, val p: MdPalette, val due: (String) -> String, val selBg: Color, val flashBg: Color) : OutputTransformation {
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
        ed.rangeIn(eb)?.let { r ->
            val a = if (moved) m.toDisplay(r.first) else r.first
            val z = if (moved) m.toDisplay(r.last + 1) else r.last + 1
            if (z > a && z <= dlen) addStyle(SpanStyle(background = selBg), a + 1, z + 1)
        }
        ed.flashIn(eb)?.let { r ->
            val a = if (moved) m.toDisplay(r.first) else r.first
            val z = if (moved) m.toDisplay(r.last + 1) else r.last + 1
            if (z > a && z <= dlen) addStyle(SpanStyle(background = flashBg), a + 1, z + 1)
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

/** The selection's colour on a block that has no inline model (code). */
private class HighlightOutput(val eb: EBlock, val ed: BlockEditor, val selBg: Color, val flashBg: Color) : OutputTransformation {
    override fun TextFieldBuffer.transformOutput() {
        ed.flashIn(eb)?.let { r -> if (r.last + 2 <= length) addStyle(SpanStyle(background = flashBg), r.first + 1, r.last + 2) }
        val r = ed.rangeIn(eb) ?: return
        if (r.last + 2 <= length) addStyle(SpanStyle(background = selBg), r.first + 1, r.last + 2)
    }
}
