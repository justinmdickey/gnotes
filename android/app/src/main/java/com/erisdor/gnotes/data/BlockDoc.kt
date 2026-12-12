package com.erisdor.gnotes.data

import java.util.concurrent.atomic.AtomicLong

enum class BKind(val text: Boolean) {
    Paragraph(true), Heading(true), Bullet(true), Number(true), Task(true), Quote(true), Code(true),
    Rule(false), Table(false), Embed(false),
    /** A ```kanban fence: [Blk.body] holds its whole source, which only the board's own edits change. */
    Board(false),
    /** Anything the parser could not take apart; shown as in the reading view and never changed. */
    Raw(false);

    val isItem get() = this == Bullet || this == Number || this == Task
}

/**
 * One block of a note for the block editor. [sep] is the text between the previous block and this one (newlines, blank lines), [head] the
 * syntax in front of the text (`## `, `  - [ ] `, `3. `, a code fence's opening line) and [body] the text you edit. A block that has not
 * been changed gives back its original source, so a note you only looked at serialises to the same bytes it came from.
 */
data class Blk(
    val id: Long, val kind: BKind, val sep: String, val head: String, val body: String,
    val foot: String = "", val level: Int = 0, val md: MdBlock? = null, val orig: Orig? = null,
) {
    data class Orig(val kind: BKind, val head: String, val body: String, val src: String)

    fun source(): String {
        val o = orig
        return if (o != null && o.kind == kind && o.head == head && o.body == body) o.src else regen()
    }

    private fun regen(): String = when (kind) {
        BKind.Paragraph -> body
        BKind.Heading, BKind.Bullet, BKind.Number, BKind.Task -> head + body
        BKind.Quote -> body.split("\n").joinToString("\n") { if (it.isEmpty()) ">" else "> $it" }
        BKind.Code -> (listOf(head) + body.split("\n") + listOfNotNull(foot.ifEmpty { null })).joinToString("\n")
        BKind.Board, BKind.Table -> body
        else -> orig?.src ?: body
    }

    val depth: Int get() = head.takeWhile { it == ' ' || it == '\t' }.sumOf { if (it == '\t') 2 else 1 } / 2
}

/** What an operation did: the new note and where the caret goes ([caret] is an offset in [focus]'s body, -1 keeps it where it is). */
data class BlockOp(val doc: BlockDoc, val focus: Long, val caret: Int)

/**
 * A note as an ordered list of blocks plus the text after the last one. Parsed with the same [MarkdownDoc] the reading view uses, so the two
 * views agree on what each block is. [markdown] is the exact inverse of [parse] for a note nobody edited; the edits (split, merge, set a
 * style, tick, indent) are pure functions here so they are tested on the JVM.
 */
data class BlockDoc(val blocks: List<Blk>, val tail: String = "") {
    fun markdown(): String = buildString { for (b in blocks) { append(b.sep); append(b.source()) }; append(tail) }

    /**
     * The note without the empty paragraphs at its very end (what Enter leaves behind): they are for typing on, not for keeping, so they are
     * not saved. Empty paragraphs anywhere else are left alone, and at least one block always stays.
     */
    fun withoutTrailingEmpty(): BlockDoc {
        var n = blocks.size
        while (n > 1 && blocks[n - 1].kind == BKind.Paragraph && blocks[n - 1].body.isEmpty()) n--
        return if (n == blocks.size) this else copy(blocks = blocks.subList(0, n))
    }

    /** Start offset in [markdown] of each block's source. */
    fun starts(): IntArray {
        val out = IntArray(blocks.size)
        var p = 0
        for ((i, b) in blocks.withIndex()) { p += b.sep.length; out[i] = p; p += b.source().length }
        return out
    }

    fun indexOf(id: Long) = blocks.indexOfFirst { it.id == id }

    /** The block holding note offset [offset] and the matching offset in its body. A caret in blank space goes to the next block's start. */
    fun locate(offset: Int): Pair<Int, Int> {
        val st = starts()
        for (i in blocks.indices) {
            val end = st[i] + blocks[i].source().length
            if (offset <= end) return i to bodyPos(blocks[i], (offset - st[i]).coerceAtLeast(0))
        }
        val last = blocks.lastIndex
        return last to blocks[last].body.length
    }

    /** The note offset of [pos] in block [idx]'s body. */
    fun offsetOf(idx: Int, pos: Int): Int = starts()[idx] + srcPos(blocks[idx], pos)

    fun with(idx: Int, b: Blk) = copy(blocks = blocks.toMutableList().also { it[idx] = b })

    // ---- operations --------------------------------------------------------------------------------------------------------------

    /**
     * The keyboard's Enter, as the field saw it: [fullBody] is the block's text with the new newlines in, [cuts] where those newlines are.
     * Splits the block there. A list item continues the list (a box starts unticked, a number counts up); Enter on an empty item turns it
     * back into a paragraph; a heading is followed by a paragraph. In a quote or a code block Enter on an empty last line leaves the block.
     */
    fun enter(idx: Int, fullBody: String, cuts: List<Int>, caret: Int): BlockOp {
        val b = blocks[idx]
        val pieces = ArrayList<String>()
        var at = 0
        for (c in cuts) { pieces += fullBody.substring(at, c); at = c + 1 }
        pieces += fullBody.substring(at)
        val starts = ArrayList<Int>().also { l -> var s = 0; l += 0; for (c in cuts) { s = c + 1; l += s } }
        fun where(): Pair<Int, Int> { var k = 0; for (i in starts.indices) if (starts[i] <= caret) k = i; return k to (caret - starts[k]).coerceAtLeast(0) }

        if (b.kind.isItem && pieces.size == 2 && pieces[0].isEmpty() && pieces[1].isEmpty())
            return BlockOp(with(idx, b.copy(kind = BKind.Paragraph, head = "", body = "", level = 0)), b.id, 0)

        val list = blocks.toMutableList()
        if (b.kind == BKind.Heading && pieces[0].isEmpty() && pieces.size == 2) {
            // Enter at the start of a heading: an empty paragraph goes above it, the heading stays under the caret.
            val above = newBlock(BKind.Paragraph, b.sep, "", "")
            list[idx] = b.copy(sep = "\n\n", body = pieces[1])
            list.add(idx, above)
            return BlockOp(BlockDoc(list, tail), b.id, 0)
        }
        val made = ArrayList<Blk>()
        if (b.kind == BKind.Quote || b.kind == BKind.Code) {
            val keep = pieces[0].removeSuffix("\n")
            list[idx] = b.copy(body = keep)
            made += newBlock(BKind.Paragraph, "\n\n", "", pieces.drop(1).joinToString("\n"))
        } else {
            list[idx] = b.copy(body = pieces[0])
            var prev = list[idx]
            for (k in 1 until pieces.size) { val n = following(prev, pieces[k]); made += n; prev = n }
        }
        list.addAll(idx + 1, made)
        val (pi, pos) = where()
        var doc = BlockDoc(list, tail)
        if (b.kind == BKind.Number) doc = doc.renumber(idx, made.size)
        val focus = if (pi == 0) b.id else made[pi - 1].id
        return BlockOp(doc, focus, pos)
    }

    /** Bumps the numbers of the list lines under [idx] + [added] that were counting on from [idx]. */
    private fun renumber(idx: Int, added: Int): BlockDoc {
        val list = blocks.toMutableList()
        val first = list[idx]
        val depth = first.depth
        var expectOld = (numberOf(first) ?: return this) + 1
        var next = (numberOf(list[idx + added]) ?: return this) + 1
        var i = idx + added + 1
        while (i < list.size && list[i].kind == BKind.Number && list[i].depth == depth && numberOf(list[i]) == expectOld) {
            list[i] = list[i].copy(head = list[i].head.replace(Regex("\\d+"), next.toString()))
            expectOld++; next++; i++
        }
        return copy(blocks = list)
    }

    private fun numberOf(b: Blk) = Regex("\\d+").find(b.head)?.value?.toIntOrNull()

    /** The block that follows [prev] when Enter is pressed in it: the next list line, or a paragraph. */
    private fun following(prev: Blk, text: String): Blk = when {
        prev.kind == BKind.Task -> newBlock(BKind.Task, "\n", prev.head.replace(Regex("\\[[xX]]"), "[ ]"), text)
        prev.kind == BKind.Number -> newBlock(BKind.Number, "\n", prev.head.replace(Regex("\\d+")) { ((it.value.toIntOrNull() ?: 0) + 1).toString() }, text)
        prev.kind == BKind.Bullet -> newBlock(BKind.Bullet, "\n", prev.head, text)
        prev.kind == BKind.Heading -> newBlock(BKind.Paragraph, "\n", "", text)
        else -> newBlock(BKind.Paragraph, "\n\n", "", text)
    }

    /**
     * Backspace with the caret at the start of block [idx]. A styled block becomes a paragraph first; a paragraph joins the block above
     * (a rule above it is removed); in front of a picture, table or code the key does nothing unless the paragraph is empty. Null: nothing to do.
     */
    fun backspaceAtStart(idx: Int, body: String): BlockOp? {
        val b = blocks[idx].copy(body = body)
        when {
            b.kind == BKind.Code -> {
                if (body.isNotEmpty()) return null
                return removeBlock(idx)
            }
            b.kind != BKind.Paragraph && b.kind.text -> return BlockOp(with(idx, b.copy(kind = BKind.Paragraph, head = "", level = 0, body = body)), b.id, 0)
        }
        if (idx == 0) return null
        val prev = blocks[idx - 1]
        val list = blocks.toMutableList()
        return when {
            prev.kind == BKind.Rule -> { list.removeAt(idx - 1); list[idx - 1] = b.copy(sep = prev.sep); BlockOp(copy(blocks = list), b.id, 0) }
            prev.kind.text && prev.kind != BKind.Code -> {
                list[idx - 1] = prev.copy(body = prev.body + body); list.removeAt(idx)
                BlockOp(copy(blocks = list), prev.id, prev.body.length)
            }
            body.isEmpty() -> removeBlock(idx)
            else -> null
        }
    }

    /** Drops block [idx] and puts the caret at the end of the closest text block before it (or the start of the one after). */
    fun removeBlock(idx: Int): BlockOp? {
        if (blocks.size == 1) return null
        val gone = blocks[idx]
        val list = blocks.toMutableList()
        list.removeAt(idx)
        if (idx < list.size) list[idx] = list[idx].copy(sep = if (idx == 0) gone.sep else list[idx].sep)
        val before = (idx - 1 downTo 0).firstOrNull { list[it].kind.text }
        if (before != null) return BlockOp(copy(blocks = list), list[before].id, list[before].body.length)
        val after = (idx until list.size).firstOrNull { list[it].kind.text } ?: return BlockOp(copy(blocks = list), -1, 0)
        return BlockOp(copy(blocks = list), list[after].id, 0)
    }

    /** The format bar's paragraph style on block [idx]: [prefix] is "", `# `, `## `, `### `, `- `, `- [ ] `, `1. ` or `> `; the same style again goes back to a paragraph. */
    fun setStyle(idx: Int, prefix: String): BlockOp {
        val b = blocks[idx]
        if (!b.kind.text || b.kind == BKind.Code) return BlockOp(this, b.id, -1)
        val indent = if (b.kind.isItem) b.head.takeWhile { it == ' ' || it == '\t' } else ""
        val target = when {
            prefix.isEmpty() -> BKind.Paragraph
            prefix.startsWith("#") -> BKind.Heading
            prefix == "- [ ] " -> BKind.Task
            prefix == "- " -> BKind.Bullet
            prefix == "1. " -> BKind.Number
            prefix == "> " -> BKind.Quote
            else -> return BlockOp(this, b.id, -1)
        }
        val level = if (target == BKind.Heading) prefix.trim().length else 0
        val same = target != BKind.Paragraph && b.kind == target && (target != BKind.Heading || b.level == level)
        val k = if (same) BKind.Paragraph else target
        val head = if (same) "" else when (k) {
            BKind.Paragraph -> ""
            BKind.Heading -> prefix
            BKind.Quote -> "> "
            else -> indent + prefix
        }
        val body = if (k == BKind.Quote || k == BKind.Paragraph) b.body else b.body.replace("\n", " ")
        val nb = b.copy(kind = k, head = head, level = if (k == BKind.Heading) level else 0, body = body)
        return BlockOp(with(idx, nb), b.id, if (body == b.body) -1 else body.length)
    }

    fun toggleTask(idx: Int): BlockOp {
        val b = blocks[idx]
        if (b.kind != BKind.Task) return BlockOp(this, b.id, -1)
        val done = Regex("\\[[xX]]").containsMatchIn(b.head)
        return BlockOp(with(idx, b.copy(head = b.head.replace(Regex("\\[[ xX]]"), if (done) "[ ]" else "[x]"))), b.id, -1)
    }

    /**
     * True when [indent] with [dir] would change item [idx]: a nested item can sit at most one level under the item right above it, and
     * an item at the left edge cannot go further out.
     */
    fun canIndent(idx: Int, dir: Int): Boolean {
        val b = blocks.getOrNull(idx) ?: return false
        if (!b.kind.isItem) return false
        if (dir < 0) return b.head.isNotEmpty() && (b.head[0] == ' ' || b.head[0] == '\t')
        val prev = blocks.getOrNull(idx - 1)
        return prev == null || !prev.kind.isItem || b.depth <= prev.depth
    }

    /** Item [idx] one level in ([dir] > 0) or out; numbered items are counted again on both levels. Anything but a list item is left as it is. */
    fun indent(idx: Int, dir: Int): BlockOp {
        val b = blocks[idx]
        if (!b.kind.isItem || !canIndent(idx, dir)) return BlockOp(this, b.id, -1)
        val head = if (dir > 0) "  " + b.head else if (b.head.startsWith("  ")) b.head.substring(2) else b.head.substring(1)
        var d = with(idx, b.copy(head = head))
        if (b.kind == BKind.Number) {
            // The moved line counts on from the numbered line before it at its new level (or starts again at 1), then both runs are numbered straight.
            val depth = d.blocks[idx].depth
            var prevN: Int? = null
            var j = idx - 1
            while (j >= 0 && d.blocks[j].kind.isItem && d.blocks[j].depth >= depth) {
                if (d.blocks[j].depth == depth && d.blocks[j].kind == BKind.Number) { prevN = numberOf(d.blocks[j]); break }
                j--
            }
            val n = (prevN ?: 0) + 1
            d = d.with(idx, d.blocks[idx].copy(head = d.blocks[idx].head.replace(Regex("\\d+"), n.toString())))
            d = d.renumberRunAt(idx)
            val old = b.depth
            val other = (idx - 1 downTo 0).takeWhile { d.blocks[it].kind.isItem }.firstOrNull { d.blocks[it].kind == BKind.Number && d.blocks[it].depth == old }
                ?: (idx + 1 until d.blocks.size).takeWhile { d.blocks[it].kind.isItem }.firstOrNull { d.blocks[it].kind == BKind.Number && d.blocks[it].depth == old }
            if (other != null) d = d.renumberRunAt(other)
        }
        return BlockOp(d, b.id, -1)
    }

    // ---- code blocks ----------------------------------------------------------------------------------------------------------------

    /** The fence text for [body]: three backticks, or one more than the longest run of them in the code. */
    private fun fence(body: String): String {
        val longest = Regex("`+").findAll(body).maxOfOrNull { it.value.length } ?: 0
        return "`".repeat(maxOf(3, longest + 1))
    }

    private fun codeBlk(id: Long, sep: String, body: String, lang: String): Blk {
        val f = fence(body)
        return Blk(id, BKind.Code, sep, f + lang, body, f)
    }

    /** The language written after the opening fence of code block [b] ("" when there is none). */
    fun langOf(b: Blk): String = if (b.kind != BKind.Code) "" else Regex("^\\s*(?:`{3,}|~{3,})\\s*([\\w+#.-]*)").find(b.head)?.groupValues?.get(1).orEmpty()

    /**
     * The format bar's code block button on block [idx]: a paragraph, heading, list line or quote becomes a fenced block holding its text
     * (the same call on a code block turns it back into a paragraph). Pictures, tables and boards are left alone.
     */
    fun toggleCode(idx: Int, lang: String = ""): BlockOp {
        val b = blocks[idx]
        if (b.kind == BKind.Code) return BlockOp(with(idx, b.copy(kind = BKind.Paragraph, head = "", foot = "", level = 0, md = null, orig = null)), b.id, 0)
        if (!b.kind.text) return BlockOp(this, b.id, -1)
        return BlockOp(with(idx, codeBlk(b.id, if (idx > 0 && newlines(b.sep) < 2) "\n\n" else b.sep, b.body, lang)), b.id, 0)
    }

    /**
     * The code block button with a selection in block [idx] (offsets [from], [to] in its body). A selection inside one line converts the whole
     * block ([toggleCode]; mid-sentence code is the inline button's job). A selection over several lines wraps exactly those lines: the lines
     * above and below stay in blocks of the original kind.
     */
    fun wrapCode(idx: Int, from: Int, to: Int, lang: String = ""): BlockOp {
        val b = blocks[idx]
        if (!b.kind.text || b.kind == BKind.Code) return toggleCode(idx, lang)
        val a0 = from.coerceIn(0, b.body.length); var z0 = to.coerceIn(a0, b.body.length)
        if (z0 > a0 && b.body[z0 - 1] == '\n') z0--
        if (!b.body.substring(a0, z0).contains('\n')) return toggleCode(idx, lang)
        val a = b.body.lastIndexOf('\n', a0 - 1).let { if (a0 == 0) 0 else it + 1 }
        val z = b.body.indexOf('\n', z0).let { if (it < 0) b.body.length else it }
        if (a == 0 && z == b.body.length) return toggleCode(idx, lang)
        val pre = b.body.substring(0, a).trimEnd('\n'); val mid = b.body.substring(a, z); val post = b.body.substring(z).trimStart('\n')
        val out = ArrayList<Blk>()
        if (pre.isNotEmpty()) out += b.copy(body = pre, md = null, orig = null)
        val code = codeBlk(if (pre.isEmpty()) b.id else nextId(), if (pre.isEmpty()) (if (idx > 0 && newlines(b.sep) < 2) "\n\n" else b.sep) else "\n\n", mid, lang)
        out += code
        if (post.isNotEmpty()) out += newBlock(BKind.Paragraph, "\n\n", "", post)
        val list = blocks.toMutableList()
        list.removeAt(idx); list.addAll(idx, out)
        return BlockOp(copy(blocks = list), code.id, 0)
    }

    /** One code block holding exactly blocks [first]..[last] (a selection over several blocks): each block's text on its own lines. */
    fun wrapBlocks(first: Int, last: Int, lang: String = ""): BlockOp {
        if (first >= last) return toggleCode(first, lang)
        val span = blocks.subList(first, last + 1)
        val body = span.joinToString("\n") { if (it.kind.text) it.body else it.source() }
        val sep = blocks[first].sep.let { if (first > 0 && newlines(it) < 2) "\n\n" else it }
        val code = codeBlk(blocks[first].id, sep, body, lang)
        val list = blocks.toMutableList()
        repeat(last - first + 1) { list.removeAt(first) }
        list.add(first, code)
        return BlockOp(copy(blocks = list), code.id, 0)
    }

    /** Code block [idx] with [lang] after its fence ("" = none, "text" = plain). */
    fun setLang(idx: Int, lang: String): BlockOp {
        val b = blocks[idx]
        if (b.kind != BKind.Code) return BlockOp(this, b.id, -1)
        val m = Regex("^(\\s*(?:`{3,}|~{3,}))").find(b.head) ?: return BlockOp(this, b.id, -1)
        return BlockOp(with(idx, b.copy(head = m.value + lang)), b.id, -1)
    }

    /**
     * Typing `# `, `- `, `1. `, `> ` or `[] ` at the start of a paragraph makes it that kind of block. [typed] is the paragraph's new text; null
     * when it does not start with such a mark.
     */
    fun shortcut(idx: Int, typed: String): BlockOp? {
        val b = blocks[idx]
        if (b.kind != BKind.Paragraph) return null
        val m = SHORTCUT.find(typed) ?: return null
        val mark = m.value
        val rest = typed.substring(mark.length)
        val nb = when {
            mark.startsWith("#") -> b.copy(kind = BKind.Heading, head = mark, level = mark.trim().length, body = rest)
            mark.startsWith("[") -> b.copy(kind = BKind.Task, head = "- [ ] ", body = rest)
            mark.startsWith("- [") || mark.startsWith("* [") || mark.startsWith("+ [") -> b.copy(kind = BKind.Task, head = if (mark.contains(Regex("[xX]"))) "- [x] " else "- [ ] ", body = rest)
            mark.startsWith(">") -> b.copy(kind = BKind.Quote, head = "> ", body = rest)
            mark[0].isDigit() -> b.copy(kind = BKind.Number, head = mark, body = rest)
            else -> b.copy(kind = BKind.Bullet, head = mark, body = rest)
        }
        return BlockOp(with(idx, nb), b.id, 0)
    }

    /** Block [idx], a kanban board, with its source replaced by [src] (an edit made on the board). */
    fun setBoard(idx: Int, src: String): BlockDoc {
        val b = blocks[idx]
        return if (b.kind != BKind.Board) this else with(idx, b.copy(body = src))
    }

    /** Block [idx], a table, with its source replaced by [src] (an edit made in its cells). */
    fun setTable(idx: Int, src: String): BlockDoc {
        val b = blocks[idx]
        return if (b.kind != BKind.Table) this else with(idx, b.copy(body = src))
    }

    /**
     * Where the group that moves with block [idx] ends (exclusive): the block itself and, for a list line, the lines nested deeper right under it,
     * so a list item is dragged with its sub-items.
     */
    fun groupEnd(idx: Int): Int {
        val b = blocks[idx]
        var e = idx + 1
        if (b.kind.isItem) while (e < blocks.size && blocks[e].kind.isItem && blocks[e].depth > b.depth) e++
        return e
    }

    /**
     * Moves block [idx] (with its group, see [groupEnd]) in front of the block that is at [before] now (`blocks.size` = to the very end). Every
     * block keeps its own text byte for byte; only the blank lines at the three places that changed neighbours are repaired so the Markdown still
     * reads as the same blocks (a list line gets a single newline to its list, anything else a blank line), a list line that lands somewhere it
     * cannot be as deep as it was is brought up to the depth that fits, and a numbered list that was moved into or out of is counted again.
     * Null when nothing would change.
     */
    fun move(idx: Int, before: Int): BlockOp? {
        if (idx !in blocks.indices || before !in 0..blocks.size) return null
        val end = groupEnd(idx)
        if (before in idx..end) return null
        val group = blocks.subList(idx, end).toMutableList()
        val rest = (blocks.subList(0, idx) + blocks.subList(end, blocks.size)).toMutableList()
        // The seam the group leaves: the block after it now follows the block before it.
        val removedNumbered = group[0].kind == BKind.Number
        if (idx < rest.size) {
            val y = rest[idx]
            val sep = if (idx == 0) group[0].sep else if (newlines(group[0].sep) > newlines(y.sep)) group[0].sep else y.sep
            rest[idx] = y.copy(sep = if (idx == 0) sep else fit(sep, rest[idx - 1], y))
        }
        val at = if (before > idx) before - group.size else before
        // The seam the group enters.
        val p = rest.getOrNull(at - 1)
        val q = rest.getOrNull(at)
        group[0] = group[0].let { x ->
            when {
                at == 0 -> x.copy(sep = q?.sep ?: x.sep)
                p!!.kind.isItem && x.kind.isItem -> x.copy(sep = "\n")
                else -> x.copy(sep = fit(x.sep, p, x))
            }
        }
        if (group[0].kind.isItem) {
            val max = if (p != null && p.kind.isItem) p.depth + 1 else 0
            val excess = group[0].depth - max
            if (excess > 0) for (k in group.indices) group[k] = group[k].copy(head = shallower(group[k].head, excess * 2))
        }
        // The block that now follows the group: a list line that used to open its list now continues the moved line's list.
        if (q != null) rest[at] = q.copy(sep = if (group.last().kind.isItem && q.kind.isItem && p?.kind?.isItem != true) "\n" else fit(if (at == 0) "" else q.sep, group.last(), q))
        rest.addAll(at, group)
        var doc = copy(blocks = rest)
        if (removedNumbered || group[0].kind == BKind.Number) {
            doc = doc.renumberRunAt(at)
            doc = doc.renumberRunAt(if (at <= idx) idx + group.size else idx)
        }
        return if (doc.markdown() == markdown()) null else BlockOp(doc, -1, -1)
    }

    private fun newlines(s: String) = s.count { it == '\n' }

    /** [old] when it already separates [prev] from [cur] safely, otherwise the separator that does. */
    private fun fit(old: String, prev: Blk, cur: Blk): String {
        if (newlines(old) >= 2) return old
        val tight = (prev.kind.isItem && cur.kind.isItem) || prev.kind == BKind.Heading || cur.kind == BKind.Heading
        return if (tight) (if (old == "\n") old else "\n") else "\n\n"
    }

    private fun shallower(head: String, by: Int): String {
        var cut = 0; var n = 0
        while (cut < head.length && n < by && (head[cut] == ' ' || head[cut] == '\t')) { n += if (head[cut] == '\t') 2 else 1; cut++ }
        return head.substring(cut)
    }

    /** Numbers the run of numbered lines (same depth, nested lines allowed between) that block [at] belongs to, one after the other from its first. */
    private fun renumberRunAt(at: Int): BlockDoc {
        val list = blocks.toMutableList()
        val at0 = at.coerceIn(0, list.lastIndex)
        // Find a numbered line at or next to the position.
        val anchor = listOf(at0, at0 - 1, at0 + 1).firstOrNull { it in list.indices && list[it].kind == BKind.Number } ?: return this
        val depth = list[anchor].depth
        fun inRun(i: Int) = list[i].kind.isItem && (list[i].depth > depth || (list[i].kind == BKind.Number && list[i].depth == depth))
        var s = anchor
        while (s - 1 >= 0 && inRun(s - 1)) s--
        while (s < list.size && !(list[s].kind == BKind.Number && list[s].depth == depth)) s++
        var e = s
        while (e < list.size && inRun(e)) e++
        var n = (s until e).filter { list[it].kind == BKind.Number && list[it].depth == depth }.mapNotNull { numberOf(list[it]) }.minOrNull() ?: return this
        var i = s
        while (i < list.size && inRun(i)) {
            if (list[i].kind == BKind.Number && list[i].depth == depth) {
                val want = list[i].head.replace(Regex("\\d+"), n.toString())
                if (want != list[i].head) list[i] = list[i].copy(head = want)
                n++
            }
            i++
        }
        return copy(blocks = list)
    }

    /** Block [idx] removed; when it is the only block the note keeps one empty paragraph to type on. */
    fun deleteBlock(idx: Int): BlockOp {
        removeBlock(idx)?.let { return it }
        val n = newBlock(BKind.Paragraph, blocks[idx].sep, "", "")
        return BlockOp(copy(blocks = listOf(n)), n.id, 0)
    }

    /**
     * Where the caret goes when a note is opened to be written in (Today's note): the end of the last line, or on a new empty line under a
     * last block that has no line to continue (the date heading, a table, a picture, code).
     */
    fun bodyCaret(): BlockOp {
        val last = blocks.lastIndex
        val b = blocks[last]
        return if (b.kind.text && b.kind != BKind.Code && b.kind != BKind.Heading) BlockOp(this, b.id, b.body.length) else paragraphAfter(last)
    }

    /** A new, empty paragraph after block [idx] (tapping below a picture, a table or code at the end of the note). */
    fun paragraphAfter(idx: Int): BlockOp {
        val n = newBlock(BKind.Paragraph, "\n\n", "", "")
        val list = blocks.toMutableList(); list.add(idx + 1, n)
        return BlockOp(copy(blocks = list), n.id, 0)
    }

    companion object {
        private val ids = AtomicLong(1)
        fun nextId() = ids.getAndIncrement()
        /** True when [text] starts with a mark that turns a paragraph into a list line, heading or quote. */
        fun hasMark(text: String) = SHORTCUT.containsMatchIn(text)
        /** What the web editor's language picker offers (`COMMON` in codeBlocks.ts): what is written after the fence, and its label. */
        val CODE_LANGS: List<Pair<String, String>> = listOf(
            "bash" to "Shell", "c" to "C", "cpp" to "C++", "csharp" to "C#", "css" to "CSS", "diff" to "Diff", "dockerfile" to "Dockerfile",
            "go" to "Go", "html" to "HTML", "java" to "Java", "javascript" to "JavaScript", "json" to "JSON", "kotlin" to "Kotlin", "lua" to "Lua",
            "markdown" to "Markdown", "php" to "PHP", "powershell" to "PowerShell", "python" to "Python", "ruby" to "Ruby", "rust" to "Rust",
            "sql" to "SQL", "swift" to "Swift", "toml" to "TOML", "typescript" to "TypeScript", "xml" to "XML", "yaml" to "YAML",
        )
        private val SHORTCUT = Regex("^(?:#{1,6} |[-*+] \\[[ xX]] |\\[ ?] |[-*+] |\\d{1,3}[.)] |> )")

        fun newBlock(kind: BKind, sep: String, head: String, body: String, level: Int = 0, foot: String = "") =
            Blk(nextId(), kind, sep, head, body, foot, level)

        /** A paragraph holding all of [text] when there is nothing else (an empty note still has one line to type on). */
        private fun empty(text: String) = Blk(nextId(), BKind.Paragraph, text, "", "", "", 0, null, Blk.Orig(BKind.Paragraph, "", "", ""))

        private val ITEM = Regex("^(\\s*)(?:([-*+])|(\\d+)[.)])\\s+(?:\\[([ xX])]\\s+)?(.*)$")

        fun parse(text: String): BlockDoc {
            val md = MarkdownDoc.parse(text)
            if (md.isEmpty()) return BlockDoc(listOf(empty(text)), "")
            val out = ArrayList<Blk>()
            var prev = 0
            for (b in md) {
                val s = b.start.coerceAtMost(text.length); val e = b.end.coerceIn(s, text.length)
                val src = text.substring(s, e)
                out += derive(b, text.substring(prev, s), src)
                prev = e
            }
            return BlockDoc(out, text.substring(prev))
        }

        private fun derive(b: MdBlock, sep: String, src: String): Blk {
            val id = nextId()
            fun text(kind: BKind, head: String, body: String, foot: String = "", level: Int = 0) =
                Blk(id, kind, sep, head, body, foot, level, b, Blk.Orig(kind, head, body, src))
            return when (b) {
                is MdBlock.Heading -> {
                    val m = Regex("^(#{1,6})\\s+(.*)$").matchEntire(src)
                    if (m == null) raw(id, sep, src, b) else text(BKind.Heading, src.dropLast(m.groupValues[2].length), m.groupValues[2], level = b.level)
                }
                is MdBlock.Paragraph -> text(BKind.Paragraph, "", src)
                is MdBlock.Item -> {
                    val m = ITEM.matchEntire(src)
                    if (m == null) raw(id, sep, src, b) else {
                        val body = m.groupValues[5]
                        val kind = when (b.kind) { MdBlock.Item.Kind.Bullet -> BKind.Bullet; MdBlock.Item.Kind.Number -> BKind.Number; else -> BKind.Task }
                        text(kind, src.dropLast(body.length), body)
                    }
                }
                is MdBlock.Quote -> text(BKind.Quote, "> ", b.text)
                is MdBlock.Code -> if (Kanban.isBoard(src)) Blk(id, BKind.Board, sep, "", src, "", 0, b, Blk.Orig(BKind.Board, "", src, src)) else {
                    val lines = src.split("\n")
                    val mark = Regex("^\\s*(```+|~~~+)").find(lines[0])?.groupValues?.get(1)
                    val closed = mark != null && lines.size >= 2 && lines.last().trimStart().startsWith(mark)
                    val body = lines.subList(1.coerceAtMost(lines.size), lines.size - (if (closed) 1 else 0)).joinToString("\n")
                    text(BKind.Code, lines[0], body, if (closed) lines.last() else "")
                }
                is MdBlock.Rule -> Blk(id, BKind.Rule, sep, "", src, "", 0, b, Blk.Orig(BKind.Rule, "", src, src))
                is MdBlock.Table -> Blk(id, BKind.Table, sep, "", src, "", 0, b, Blk.Orig(BKind.Table, "", src, src))
                is MdBlock.Embed -> Blk(id, BKind.Embed, sep, "", src, "", 0, b, Blk.Orig(BKind.Embed, "", src, src))
            }
        }

        private fun raw(id: Long, sep: String, src: String, b: MdBlock) = Blk(id, BKind.Raw, sep, "", src, "", 0, b, Blk.Orig(BKind.Raw, "", src, src))

        /** [new] with the ids of [old]'s blocks where a block is the same line of the note (or the same kind in the same place), so open text fields survive a re-read. */
        fun reuseIds(old: BlockDoc, new: BlockDoc): BlockDoc {
            val a = old.blocks; val b = new.blocks.toMutableList()
            fun same(x: Blk, y: Blk) = x.sep == y.sep && x.kind == y.kind && x.source() == y.source()
            var pre = 0
            while (pre < a.size && pre < b.size && same(a[pre], b[pre])) { b[pre] = b[pre].copy(id = a[pre].id); pre++ }
            var suf = 0
            while (suf < a.size - pre && suf < b.size - pre && same(a[a.size - 1 - suf], b[b.size - 1 - suf])) { b[b.size - 1 - suf] = b[b.size - 1 - suf].copy(id = a[a.size - 1 - suf].id); suf++ }
            val ma = a.size - pre - suf; val mb = b.size - pre - suf
            if (ma == mb) for (k in 0 until ma) if (a[pre + k].kind == b[pre + k].kind) b[pre + k] = b[pre + k].copy(id = a[pre + k].id)
            return new.copy(blocks = b)
        }

        /** Where body offset [pos] sits in the block's source (past the line marks). */
        internal fun srcPos(b: Blk, pos: Int): Int {
            val src = b.source()
            return when (b.kind) {
                BKind.Heading, BKind.Bullet, BKind.Number, BKind.Task -> b.head.length + pos
                BKind.Code -> b.head.length + 1 + pos
                BKind.Quote -> {
                    val body = b.body.split("\n"); val lines = src.split("\n")
                    var left = pos; var off = 0
                    for (i in body.indices) {
                        val lead = (lines.getOrNull(i)?.length ?: 0) - body[i].length
                        if (left <= body[i].length || i == body.lastIndex) return off + lead.coerceAtLeast(0) + left.coerceAtMost(body[i].length)
                        left -= body[i].length + 1; off += (lines.getOrNull(i)?.length ?: 0) + 1
                    }
                    pos
                }
                else -> pos
            }
        }

        internal fun bodyPos(b: Blk, off: Int): Int {
            val src = b.source()
            return when (b.kind) {
                BKind.Heading, BKind.Bullet, BKind.Number, BKind.Task -> (off - b.head.length).coerceIn(0, b.body.length)
                BKind.Code -> (off - b.head.length - 1).coerceIn(0, b.body.length)
                BKind.Quote -> {
                    val body = b.body.split("\n"); val lines = src.split("\n")
                    var left = off; var at = 0
                    for (i in body.indices) {
                        val len = lines.getOrNull(i)?.length ?: 0
                        if (left <= len || i == body.lastIndex) { val lead = len - body[i].length; return (at + (left - lead).coerceIn(0, body[i].length)) }
                        left -= len + 1; at += body[i].length + 1
                    }
                    0
                }
                BKind.Paragraph -> off.coerceIn(0, b.body.length)
                else -> 0
            }
        }
    }
}
