package com.erisdor.gnotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.withTimeoutOrNull
import com.erisdor.gnotes.data.EditorCommand
import com.erisdor.gnotes.data.KeyMap
import kotlin.math.roundToInt

/**
 * Selection across blocks. A text field cannot select past its own text, so every selection in the note editor lives in [BlockEditor.xsel]:
 * a field's own selection is handed over the moment it appears, the editor draws the handles and the Cut/Copy/Paste/Select all bar itself, and
 * long-press-then-drag runs over as many blocks as the finger crosses. Plain taps, the caret and the keyboard stay with the fields.
 */

/** Long press selects the word, dragging on widens it across blocks; a tap anywhere else drops the selection and any link popup. */
internal suspend fun PointerInputScope.selectionGestures(ed: BlockEditor, @Suppress("UNUSED_PARAMETER") state: LazyListState) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val slop = viewConfiguration.touchSlop
        val outcome = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            var o = 0
            while (o == 0) {
                val ev = awaitPointerEvent(PointerEventPass.Initial)
                val c = ev.changes.firstOrNull { it.id == down.id }
                o = when {
                    c == null -> 3
                    c.changedToUp() -> 1
                    (c.position - down.position).getDistance() > slop -> 2
                    else -> 0
                }
            }
            o
        }
        if (outcome == 1) { ed.linkPop = null; ed.pasteMenu = 0; if (ed.xsel != null && !ed.nearHandle(down.position)) ed.clearSel(); return@awaitEachGesture }
        if (outcome != null) return@awaitEachGesture
        // A long press.
        ed.linkPop = null
        if (ed.nearHandle(down.position) || ed.onHandle(down.position)) return@awaitEachGesture
        if (!ed.beginDrag(down.position)) return@awaitEachGesture
        while (true) {
            val ev = awaitPointerEvent(PointerEventPass.Initial)
            val c = ev.changes.firstOrNull { it.id == down.id }
            if (c == null || c.changedToUp() || !c.pressed) break
            ed.dragTo(c.position)
        }
        ed.endDrag()
    }
}

/** Keyboard shortcuts for a physical keyboard: Ctrl+A selects the whole note; Ctrl+C / X / V and Escape work on the selection; the format keys of [KeyMap] act on the focused block. */
internal fun editorKey(ed: BlockEditor, ev: KeyEvent): Boolean {
    if (ev.type != KeyEventType.KeyDown) return false
    if (ev.isCtrlPressed && ev.key == Key.A) { ed.selectAll(); return true }
    if (ev.isCtrlPressed && ev.key == Key.F) { ed.onFind?.invoke(); return true }
    val name = keyName(ev.key)
    val cmd = KeyMap.editorCommand(ev.isCtrlPressed, ev.isShiftPressed, name)
    if (cmd != null && editorCommand(ed, cmd)) return true
    if (ed.xsel == null) return false
    return when {
        ev.key == Key.Escape -> { ed.clearSel(); true }
        ev.isCtrlPressed && ev.key == Key.C -> { ed.clip()?.let { ed.putClip(it) }; true }
        ev.isCtrlPressed && ev.key == Key.X -> { ed.clip()?.let { ed.putClip(it) }; ed.replaceSel(""); true }
        ev.isCtrlPressed && ev.key == Key.V -> { ed.getClip()?.let { ed.replaceSel(it) }; true }
        else -> false
    }
}

/** The name [KeyMap] knows a physical key by: its letter or digit, "tab", or "" for any other key. */
private fun keyName(k: Key): String = when (k) {
    Key.Tab -> "tab"
    Key.Z -> "z"; Key.Y -> "y"; Key.B -> "b"; Key.I -> "i"; Key.X -> "x"
    Key.T -> "t"; Key.H -> "h"; Key.J -> "j"; Key.L -> "l"
    Key.Seven -> "7"; Key.Eight -> "8"
    else -> ""
}

/** Runs [cmd] in the editor: undo and redo, list indent (Tab only indents list items, so it still moves focus on a paragraph), the format bar's block styles and marks. False when the command cannot run, so the key falls through. */
private fun editorCommand(ed: BlockEditor, cmd: EditorCommand): Boolean = when (cmd) {
    EditorCommand.Undo -> { ed.undo(); true }
    EditorCommand.Redo -> { ed.redo(); true }
    EditorCommand.Indent, EditorCommand.Outdent -> {
        val e = ed.focused() ?: return false
        val dir = if (cmd == EditorCommand.Indent) 1 else -1
        // Only list items: anywhere else Tab keeps moving the focus, as it does in every field.
        if (!e.blk.kind.isItem) return false
        ed.indentBlock(e, dir)
    }
    EditorCommand.Bold -> { ed.onInline?.invoke("**"); true }
    EditorCommand.Italic -> { ed.onInline?.invoke("*"); true }
    EditorCommand.Strike -> { ed.onInline?.invoke("~~"); true }
    EditorCommand.Title -> { ed.setStyle("# "); true }
    EditorCommand.Heading -> { ed.setStyle("## "); true }
    EditorCommand.Subheading -> { ed.setStyle("### "); true }
    EditorCommand.Body -> { ed.setStyle(""); true }
    EditorCommand.Checklist -> { ed.setStyle("- [ ] "); true }
    EditorCommand.Numbered -> { ed.setStyle("1. "); true }
    EditorCommand.Bulleted -> { ed.setStyle("- "); true }
}

/**
 * The text toolbar the fields see: the editor draws its own bar for a selection, so theirs is dropped, and a bare caret's bar (Paste, Select all)
 * keeps working with Select all taking in the whole note rather than one block.
 */
internal class EditorToolbar(private val base: TextToolbar, private val ed: BlockEditor) : TextToolbar {
    override val status: TextToolbarStatus get() = base.status
    override fun hide() { if (ed.xsel == null) base.hide() }
    override fun showMenu(rect: Rect, onCopyRequested: (() -> Unit)?, onPasteRequested: (() -> Unit)?, onCutRequested: (() -> Unit)?, onSelectAllRequested: (() -> Unit)?) {
        if (ed.xsel != null || onCopyRequested != null) return
        base.showMenu(rect, null, onPasteRequested, null) { ed.selectAll() }
    }
    fun showPaste(rect: Rect, paste: () -> Unit, all: () -> Unit) = base.showMenu(rect, null, paste, null, all)
    fun show(rect: Rect, copy: () -> Unit, paste: () -> Unit, cut: () -> Unit, all: () -> Unit) = base.showMenu(rect, copy, paste, cut, all)
    fun close() = base.hide()
}

/** The selection's two handles and its bar. Positions follow the text while the page scrolls. */
@Composable
internal fun SelectionOverlay(ed: BlockEditor, state: LazyListState, toolbar: EditorToolbar) {
    val x = ed.xsel
    var pa by remember { mutableStateOf<Pair<Offset, Float>?>(null) }
    var pb by remember { mutableStateOf<Pair<Offset, Float>?>(null) }
    LaunchedEffect(x) {
        val s = ed.xsel
        if (s == null) { pa = null; pb = null; return@LaunchedEffect }
        while (true) { pa = ed.pointOf(s.aId, s.aOff); pb = ed.pointOf(s.fId, s.fOff); withFrameNanos { } }
    }
    ed.handlePoints = listOfNotNull(pa?.first, pb?.first)
    val ctx = LocalContext.current
    val color = Gnotes.colors.accentBg
    if (x != null) {
        val aFirst = ed.anchorFirst()
        pa?.let { (pt, lh) -> Handle(pt, lh, start = aFirst, color, onMove = { ed.moveEnd(true, it) }, onDone = ed::endDrag) }
        pb?.let { (pt, lh) -> Handle(pt, lh, start = !aFirst, color, onMove = { ed.moveEnd(false, it) }, onDone = ed::endDrag) }
    }
    // The bar sits above the start of the selection (or the top of the screen when the start has scrolled away).
    val first = if (x != null && ed.anchorFirst()) pa else pb
    val rx = (first?.first?.x ?: 120f); val ry = first?.let { it.first.y - it.second } ?: 0f
    val key = Triple((rx / 24f).roundToInt(), (ry / 24f).roundToInt(), x != null)
    LaunchedEffect(key, ed.dragging) {
        if (x != null && !ed.dragging) {
            val r = Rect(rx + ed.origin.x, maxOf(ry, 56f) + ed.origin.y, rx + ed.origin.x + 1f, maxOf(ry, 56f) + ed.origin.y + (first?.second ?: 40f))
            toolbar.show(
                r,
                copy = { ed.clip()?.let { ed.putClip(it) }; ed.clearSel() },
                paste = { ed.getClip()?.let { ed.replaceSel(it) } },
                cut = { ed.clip()?.let { ed.putClip(it) }; ed.replaceSel("") },
                all = { ed.selectAll() },
            )
        } else toolbar.close()
    }
    // A long press on empty space puts the caret there and offers Paste (the way a native field does); the next tap or edit drops the menu.
    val pm = ed.pasteMenu
    LaunchedEffect(pm) {
        if (pm == 0) { if (ed.xsel == null) toolbar.close(); return@LaunchedEffect }
        if (ed.xsel != null) return@LaunchedEffect
        // The field takes focus a beat after the press; wait for the caret to be on screen.
        var at: Pair<Offset, Float>? = null
        repeat(20) { if (at == null) { at = ed.caretPoint(); if (at == null) withFrameNanos { } } }
        val (pt, lh) = at ?: return@LaunchedEffect
        toolbar.showPaste(
            Rect(pt.x + ed.origin.x, pt.y - lh + ed.origin.y, pt.x + ed.origin.x + 1f, pt.y + ed.origin.y),
            paste = { ed.pasteAtCaret(); ed.pasteMenu = 0 },
            all = { ed.pasteMenu = 0; ed.selectAll() },
        )
        // Gone when the caret moves elsewhere (a tap, typing).
        val start = ed.focused()?.field?.selection
        snapshotFlow { ed.focused()?.field?.selection }.collect { if (it != start) { ed.pasteMenu = 0; toolbar.close() } }
    }
    DisposableEffect(Unit) { onDispose { toolbar.close() } }
    LaunchedEffect(ctx) { ed.context = ctx }
}

@Composable
private fun Handle(at: Offset, lineH: Float, start: Boolean, color: androidx.compose.ui.graphics.Color, onMove: (Offset) -> Unit, onDone: () -> Unit) {
    val now = rememberUpdatedState(at)
    val haptic = LocalHapticFeedback.current
    val size = 32.dp
    val shape = if (start) RoundedCornerShape(topStartPercent = 50, topEndPercent = 0, bottomEndPercent = 50, bottomStartPercent = 50)
    else RoundedCornerShape(topStartPercent = 0, topEndPercent = 50, bottomEndPercent = 50, bottomStartPercent = 50)
    Box(
        Modifier.offset { IntOffset((now.value.x - (if (start) size.toPx() else 0f)).roundToInt(), now.value.y.roundToInt()) }.size(size)
            .pointerInput(Unit) {
                var p = Offset.Zero
                detectDragGestures(
                    onDragStart = { p = now.value - Offset(0f, lineH / 2f); haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
                    onDragEnd = onDone, onDragCancel = onDone,
                ) { change, amount -> change.consume(); p += amount; onMove(p) }
            },
        contentAlignment = if (start) Alignment.TopEnd else Alignment.TopStart,
    ) { Box(Modifier.size(22.dp).background(color, shape)) }
}

/** A tap on a link, wiki link or tag: a small popup under the finger, like a word processor's. */
@Composable
internal fun LinkPopup(ed: BlockEditor, links: MdLinkHandler) {
    val lp = ed.linkPop ?: return
    val d = androidx.compose.ui.platform.LocalDensity.current
    val margin = with(d) { 16.dp.roundToPx() }; val gap = with(d) { 24.dp.roundToPx() }; val clearHandle = with(d) { 48.dp.roundToPx() }
    // Centred on the tap, kept 16dp inside the window, above the tapped line (below it, clear of the caret handle, when there is no room), never on the word.
    val pos = remember(lp, margin, gap, clearHandle) {
        object : androidx.compose.ui.window.PopupPositionProvider {
            override fun calculatePosition(anchorBounds: androidx.compose.ui.unit.IntRect, windowSize: androidx.compose.ui.unit.IntSize, layoutDirection: androidx.compose.ui.unit.LayoutDirection, popupContentSize: androidx.compose.ui.unit.IntSize): IntOffset {
                val tx = anchorBounds.left + lp.at.x.roundToInt(); val ty = anchorBounds.top + lp.at.y.roundToInt()
                val x = (tx - popupContentSize.width / 2).coerceIn(margin, maxOf(margin, windowSize.width - popupContentSize.width - margin))
                // Above the line by preference: the caret's own handle hangs just under it and would swallow taps on the buttons.
                val above = ty - gap - popupContentSize.height
                val below = ty + gap + clearHandle
                val y = if (above >= maxOf(margin, anchorBounds.top)) above else below
                return IntOffset(x, y)
            }
        }
    }
    Popup(popupPositionProvider = pos, onDismissRequest = { ed.linkPop = null }) {
        Surface(shape = RoundedCornerShape(12.dp), shadowElevation = 6.dp, color = Gnotes.colors.cardBg) {
            Row {
                GTextButton(flat = true, onClick = { ed.linkPop = null; links.open(lp.kind, lp.target) }) { Text("Open") }
                if (lp.editable) GTextButton(flat = true, onClick = { ed.linkPop = null; ed.linkRequest = true }) { Text("Edit") }
            }
        }
    }
}
