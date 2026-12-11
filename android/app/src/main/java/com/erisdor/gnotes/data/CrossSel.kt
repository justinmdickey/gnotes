package com.erisdor.gnotes.data

import com.erisdor.gnotes.data.RichText.Kind

/** A point in a note as the editor sees it: a block's index and an offset in that block's *visible* text (always 0 in a block with no text). */
data class SelPos(val block: Int, val off: Int) : Comparable<SelPos> {
    override fun compareTo(other: SelPos) = compareValuesBy(this, other, { it.block }, { it.off })
}

/**
 * A selection that may run over several blocks, as pure functions on a [BlockDoc] (the editor keeps its fields apart; a word processor's
 * selection does not). Positions are visible offsets, the same ones the fields hold. A block with no text (rule, table, picture, board) is
 * inside the selection when the range passes through it, and is then copied whole and deleted whole.
 *
 * Only blocks the selection touches are rewritten; every other block keeps its source byte for byte.
 */
object CrossSel {
    private val NONE = Styled("", emptyList())

    /** The visible text and style runs of a block, as its field holds them (code and non-text blocks hold no runs). */
    fun styled(b: Blk): Styled = when {
        !b.kind.text -> NONE
        b.kind == BKind.Code -> Styled(b.body, emptyList())
        else -> Styles.parse(b.body).styled
    }

    private fun slice(s: Styled, a: Int, b: Int): Styled {
        val x = a.coerceIn(0, s.text.length); val y = b.coerceIn(x, s.text.length)
        return Styled(s.text.substring(x, y), Styles.norm(s.runs.filter { it.end > x && it.start < y }.map { it.copy(start = maxOf(it.start, x) - x, end = minOf(it.end, y) - x) }, y - x))
    }

    private fun concat(a: Styled, b: Styled): Styled =
        Styled(a.text + b.text, Styles.norm(a.runs + b.runs.map { it.copy(start = it.start + a.text.length, end = it.end + a.text.length) }, a.text.length + b.text.length))

    private fun bodyOf(kind: BKind, s: Styled) = if (kind == BKind.Code) s.text else Styles.serialise(s).md
    private fun caretIn(kind: BKind, s: Styled, vis: Int) = if (kind == BKind.Code) vis else Styles.serialise(s).visToMd(vis)

    /** The whole note: from the start of the first block to the end of the last. Null for a note with nothing in it. */
    fun all(d: BlockDoc): Pair<SelPos, SelPos>? {
        val l = d.blocks.lastIndex
        if (l < 0) return null
        val a = SelPos(0, 0); val b = SelPos(l, styled(d.blocks[l]).text.length)
        return if (d.blocks.size == 1 && b.off == 0) null else a to b
    }

    fun isEmpty(a: SelPos, b: SelPos) = a == b

    /** [a] and [b] put in document order. */
    fun order(a: SelPos, b: SelPos) = if (a <= b) a to b else b to a

    /** A position clamped to the note. */
    fun clamp(d: BlockDoc, p: SelPos): SelPos {
        val i = p.block.coerceIn(0, d.blocks.lastIndex)
        return SelPos(i, if (i == p.block) p.off.coerceIn(0, styled(d.blocks[i]).text.length) else if (p.block < 0) 0 else styled(d.blocks[i]).text.length)
    }

    /** The selected text, cleanly: visible characters only, blocks apart by the whitespace the note has between them. */
    fun text(d: BlockDoc, a0: SelPos, b0: SelPos): String {
        val (a, b) = order(a0, b0)
        val sb = StringBuilder()
        for (i in a.block..b.block) {
            val blk = d.blocks[i]
            if (i > a.block) sb.append(blk.sep)
            if (!blk.kind.text) { sb.append(blk.source()); continue }
            val s = styled(blk).text
            sb.append(s.substring(if (i == a.block) a.off.coerceIn(0, s.length) else 0, if (i == b.block) b.off.coerceIn(0, s.length) else s.length))
        }
        return sb.toString()
    }

    /** The selected text as Markdown: whole blocks give back their exact source (list marks, headings, tables), partial ones their marks. */
    fun markdown(d: BlockDoc, a0: SelPos, b0: SelPos): String {
        val (a, b) = order(a0, b0)
        val sb = StringBuilder()
        for (i in a.block..b.block) {
            val blk = d.blocks[i]
            if (i > a.block) sb.append(blk.sep)
            if (!blk.kind.text) { sb.append(blk.source()); continue }
            val s = styled(blk)
            val x = if (i == a.block) a.off.coerceIn(0, s.text.length) else 0
            val y = if (i == b.block) b.off.coerceIn(0, s.text.length) else s.text.length
            if (x == 0 && y == s.text.length) { sb.append(blk.source()); continue }
            val part = slice(s, x, y)
            sb.append(blk.copy(head = "", orig = null, body = bodyOf(blk.kind, part), foot = "", kind = if (blk.kind == BKind.Code) BKind.Paragraph else blk.kind).source())
        }
        return sb.toString()
    }

    /**
     * What Copy puts on the clipboard: clean text for a selection inside plain paragraphs, Markdown when it takes in structure (a list,
     * a heading, a quote, code, a table...) so pasting it back keeps the structure.
     */
    fun clip(d: BlockDoc, a0: SelPos, b0: SelPos): String {
        val (a, b) = order(a0, b0)
        val structured = (a.block..b.block).any { d.blocks[it].kind != BKind.Paragraph && (it != a.block || a.off == 0 || !d.blocks[it].kind.text) }
        return if (structured) markdown(d, a, b) else text(d, a, b)
    }

    /**
     * The selection [a, b) replaced by [ins] (empty deletes). The ends merge into one block that keeps the first block's kind, or the last
     * block's when nothing of the first is left; the blocks in between are gone. A newline in [ins] starts a new paragraph. Null when there is
     * nothing to replace (an empty selection with nothing to insert).
     */
    fun replace(d: BlockDoc, a0: SelPos, b0: SelPos, ins: String = ""): BlockOp? {
        val (a, b) = order(clamp(d, a0), clamp(d, b0))
        if (a == b && ins.isEmpty()) return null
        val lo = d.blocks[a.block]; val hi = d.blocks[b.block]
        val head = if (lo.kind.text) slice(styled(lo), 0, a.off) else null
        val tailFrom = styled(hi)
        val tail = if (hi.kind.text) slice(tailFrom, b.off, tailFrom.text.length) else null
        val headEmpty = head == null || head.text.isEmpty()

        val base = when {
            head != null && !headEmpty -> lo
            tail != null && a.block != b.block -> hi.copy(sep = lo.sep)
            head != null -> lo
            tail != null -> hi
            else -> null
        }
        val before = d.blocks.subList(0, a.block)
        val after = d.blocks.subList(b.block + 1, d.blocks.size)
        val lines = ins.split("\n")
        val first = lines.first()
        val headText = concat(head ?: NONE, Styled(first, emptyList()))
        val out = ArrayList<Blk>(before)

        if (base == null) {
            // Only blocks without text were selected: the typed text (or one empty paragraph) takes their place.
            val p = BlockDoc.newBlock(BKind.Paragraph, lo.sep, "", "")
            val made = lines.mapIndexed { k, t -> if (k == 0) p.copy(body = Styles.serialise(Styled(t, emptyList())).md) else BlockDoc.newBlock(BKind.Paragraph, "\n\n", "", Styles.serialise(Styled(t, emptyList())).md) }
            out += made; out += after
            val last = made.last()
            return BlockOp(BlockDoc(out, d.tail).fixSep(), last.id, last.body.length)
        }

        val wholeMerge = a.block != b.block && headText.text.isEmpty() && (tail?.text?.isEmpty() != false) && lines.size == 1
        val kind = if (wholeMerge && base.kind != BKind.Code) BKind.Paragraph else base.kind
        val keepHead = if (wholeMerge) "" else base.head
        val lastText = if (lines.size == 1) concat(headText, tail ?: NONE) else headText
        out += base.copy(kind = kind, head = keepHead, level = if (kind == BKind.Heading) base.level else 0, body = bodyOf(kind, lastText), orig = base.orig)
        var focus = base.id
        var caret = caretIn(kind, lastText, headText.text.length)
        if (lines.size > 1) {
            for (k in 1 until lines.size) {
                val t = if (k == lines.lastIndex) concat(Styled(lines[k], emptyList()), tail ?: NONE) else Styled(lines[k], emptyList())
                val n = BlockDoc.newBlock(BKind.Paragraph, "\n\n", "", Styles.serialise(t).md)
                out += n
                if (k == lines.lastIndex) { focus = n.id; caret = Styles.serialise(t).visToMd(lines[k].length) }
            }
        }
        out += after
        return BlockOp(BlockDoc(out, d.tail).fixSep(), focus, caret)
    }

    /**
     * Pasted [text] in place of the selection [a0, b0) (an empty range is a caret). A single line goes in as plain text, as [replace] does.
     * Several lines are read as Markdown, the way the web editor reads a paste: list lines, checklists, headings, quotes, code and tables
     * become blocks at the caret; a plain first line carries on the paragraph it lands in and a plain last line takes the rest of it. Lines
     * of plain text each become a paragraph. The caret ends up after the pasted text.
     */
    fun paste(d: BlockDoc, a0: SelPos, b0: SelPos, text: String): BlockOp? {
        val body = text.replace("\r\n", "\n").replace('\r', '\n').trim('\n')
        if (!body.contains('\n')) return replace(d, a0, b0, body)
        val parsed = readPasted(body)
        if (parsed.all { it.kind == BKind.Paragraph && it.body.isEmpty() }) return replace(d, a0, b0, body)
        val (a, b) = order(clamp(d, a0), clamp(d, b0))
        val lo = d.blocks[a.block]; val hi = d.blocks[b.block]
        val loS = styled(lo); val hiS = styled(hi)
        val head = if (lo.kind.text) slice(loS, 0, a.off) else null
        val tail = if (hi.kind.text) slice(hiS, b.off, hiS.text.length) else null
        val before = d.blocks.subList(0, a.block); val after = d.blocks.subList(b.block + 1, d.blocks.size)
        val made = ArrayList<Blk>()
        val mid = parsed.toMutableList()
        fun sep(prev: Blk?, next: Blk) = if (prev == null) "" else if (prev.kind.isItem && next.kind.isItem) "\n" else "\n\n"

        if (head != null && head.text.isNotEmpty()) {
            val p1 = mid.first()
            if (p1.kind == BKind.Paragraph && lo.kind != BKind.Code) {
                made += lo.copy(body = bodyOf(lo.kind, concat(head, styled(p1))), orig = lo.orig)
                mid.removeAt(0)
            } else made += if (head.text.length == loS.text.length) lo else lo.copy(body = bodyOf(lo.kind, head), orig = lo.orig)
        }
        for (m in mid) {
            val prev = (made.lastOrNull() ?: before.lastOrNull())
            made += m.copy(sep = sep(prev, m))
        }
        var focus: Long; var caret: Int
        val last = made.last()
        val joinTail = tail != null && tail.text.isNotEmpty() && last.kind == BKind.Paragraph && hi.kind == BKind.Paragraph
        if (joinTail) {
            val ls = styled(last)
            made[made.lastIndex] = last.copy(body = bodyOf(BKind.Paragraph, concat(ls, tail!!)), orig = last.orig)
            focus = last.id; caret = caretIn(BKind.Paragraph, concat(ls, tail), ls.text.length)
        } else if (tail != null && tail.text.isNotEmpty()) {
            val t = if (tail.text.length == hiS.text.length) hi else hi.copy(body = bodyOf(hi.kind, tail), orig = hi.orig)
            val n = t.copy(sep = sep(last, t))
            made += n
            // After a text block the caret closes it; after a table or code it opens the rest of the line that was split.
            if (last.kind.text) { focus = last.id; caret = last.body.length } else { focus = n.id; caret = 0 }
        } else if (last.kind.text) { focus = last.id; caret = last.body.length }
        else {
            // The paste ends in a table or code: the caret goes to the start of the next line when the note has one, else to a new empty line.
            val next = after.firstOrNull()?.takeIf { it.kind.text && it.kind != BKind.Code }
            if (next != null) { focus = next.id; caret = 0 }
            else { val p = BlockDoc.newBlock(BKind.Paragraph, "\n\n", "", ""); made += p; focus = p.id; caret = 0 }
        }
        return BlockOp(BlockDoc(before + made + after, d.tail).fixSep(), focus, caret)
    }

    /** Whether a change that put [ins] in a field was a paste of several lines (not the Enter key, which inserts one newline). */
    fun isPaste(ins: String) = ins.length > 1 && ins.contains('\n') && ins.trim('\n', '\r').isNotEmpty() && ins.trim('\n', '\r').let { it.contains('\n') }

    /** Pasted Markdown as blocks. A paragraph of several lines is one paragraph per line (a paste has no soft line breaks to keep). */
    internal fun readPasted(body: String): List<Blk> {
        val out = ArrayList<Blk>()
        for (b in BlockDoc.parse(body).blocks) {
            if (b.kind == BKind.Paragraph && b.body.contains('\n')) {
                b.body.split('\n').filter { it.isNotBlank() }.forEachIndexed { k, line ->
                    out += BlockDoc.newBlock(BKind.Paragraph, if (k == 0) b.sep else "\n\n", "", line.trim())
                }
            } else out += b
        }
        return out
    }

    /** The first block of a note has no text before it. */
    private fun BlockDoc.fixSep(): BlockDoc {
        if (blocks.isEmpty()) return this
        val f = blocks[0]
        return if (f.sep.isEmpty()) this else copy(blocks = listOf(f.copy(sep = "")) + blocks.drop(1))
    }

    /** Whether [kind] is on every character of the selection (what the bar shows as active). */
    fun covers(d: BlockDoc, a0: SelPos, b0: SelPos, kind: Kind): Boolean {
        val (a, b) = order(a0, b0)
        var any = false
        for (i in a.block..b.block) {
            val blk = d.blocks[i]
            if (!blk.kind.text || blk.kind == BKind.Code) continue
            val s = styled(blk)
            val x = if (i == a.block) a.off else 0; val y = if (i == b.block) b.off else s.text.length
            val (p, q) = trimmed(s.text, x, y)
            if (q <= p) continue
            any = true
            if (!Styles.covers(s.runs, kind, p, q)) return false
        }
        return any
    }

    private fun trimmed(t: String, a: Int, b: Int): Pair<Int, Int> {
        var s = a.coerceIn(0, t.length); var e = b.coerceIn(s, t.length)
        while (s < e && t[s].isWhitespace()) s++
        while (e > s && t[e - 1].isWhitespace()) e--
        return s to e
    }

    /** Bold, italic, strike or code over the whole selection: removed when all of it has it already, else put on all of it. */
    fun toggle(d: BlockDoc, a0: SelPos, b0: SelPos, kind: Kind): BlockDoc {
        val (a, b) = order(clamp(d, a0), clamp(d, b0))
        val remove = covers(d, a, b, kind)
        val list = d.blocks.toMutableList()
        for (i in a.block..b.block) {
            val blk = list[i]
            if (!blk.kind.text || blk.kind == BKind.Code) continue
            val s = styled(blk)
            val x = if (i == a.block) a.off else 0; val y = if (i == b.block) b.off else s.text.length
            val (p, q) = trimmed(s.text, x, y)
            if (q <= p) continue
            val r = if (remove) s.copy(runs = Styles.norm(Styles.subtract(s.runs, p, q, setOf(kind)), s.text.length))
            else s.copy(runs = Styles.norm(s.runs + Run(p, q, kind), s.text.length))
            if (r.runs != s.runs) list[i] = blk.copy(body = Styles.serialise(r).md)
        }
        return d.copy(blocks = list)
    }
}
