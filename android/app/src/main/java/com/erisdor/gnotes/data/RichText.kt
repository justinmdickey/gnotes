package com.erisdor.gnotes.data

/**
 * The rich editor's view of a note. The note's Markdown string is the only state and is never rewritten: this builds, from that string, a
 * *display* string (marks hidden, bullets and boxes drawn, tables laid out as a grid), the style spans over it, and the offset mapping between
 * the two. Every original character belongs to exactly one [Seg], so nothing the parser does not understand can be lost: it is copied
 * through as plain text. Pure Kotlin, tested without a device (see RichTextTest, which holds the round-trip samples).
 */
object RichText {
    enum class Kind { Bold, Italic, Strike, Code, Link, Wiki, Tag, Due, Heading, Title, Quote, Done, Dim, Mono, CodeBlock, Table, Bar, Rule, Number }

    /** A style over the *display* string. [level] is the heading level. */
    data class Span(val start: Int, val end: Int, val kind: Kind, val level: Int = 0, val target: String = "")

    /** An inline token's extent in the *original* text, with the length of its opening and closing marks: what the format bar toggles. */
    data class Token(val kind: Kind, val os: Int, val oe: Int, val open: Int, val close: Int)

    enum class SegKind { Copy, Hidden, Replaced }

    /** Original `[os, oe)` is shown as display `[ds, de)`: itself (Copy), nothing (Hidden) or other text (Replaced). */
    data class Seg(val os: Int, val oe: Int, val ds: Int, val de: Int, val kind: SegKind)

    /** A drawn checkbox: the display range of its placeholder glyph, where its `[` is in the original, and whether it is ticked. */
    data class Box(val ds: Int, val de: Int, val box: Int, val done: Boolean)

    class Model(
        val source: String, val display: String, val segs: List<Seg>, val spans: List<Span>, val boxes: List<Box>, val tokens: List<Token>,
        /** Line-start marks (`# `, `> `, `- `, `- [ ] `) in the original: Backspace right after one removes it whole. */
        val blockMarks: List<IntRange>,
        /** Tables, in the original: view-only. */
        val tables: List<IntRange>,
        /** Replaced inline pieces (dates, attachment links): removed whole. */
        val atoms: List<IntRange>,
    ) {
        /** Display offset of an original offset. */
        fun toDisplay(o: Int): Int {
            if (segs.isEmpty()) return 0
            if (o >= source.length) return display.length
            val s = segs[findByOrig(o.coerceAtLeast(0))]
            return when (s.kind) {
                SegKind.Copy -> s.ds + (o - s.os)
                SegKind.Hidden -> s.ds
                SegKind.Replaced -> if (o == s.os) s.ds else s.de
            }
        }

        /** Original offset of a display offset: the largest one that maps to it, so the caret ends up after hidden marks (inside a style at its start, outside at its end). */
        fun toOriginal(d: Int): Int {
            if (segs.isEmpty()) return 0
            if (d >= display.length) return source.length
            var lo = 0; var hi = segs.size - 1
            while (lo < hi) { val m = (lo + hi + 1) / 2; if (segs[m].ds <= d) lo = m else hi = m - 1 }
            val s = segs[lo]
            return when (s.kind) {
                SegKind.Copy -> s.os + minOf(d - s.ds, s.oe - s.os)
                SegKind.Hidden -> s.oe
                SegKind.Replaced -> if (d <= s.ds) s.os else s.oe
            }
        }

        private fun findByOrig(o: Int): Int {
            var lo = 0; var hi = segs.size - 1
            while (lo < hi) { val m = (lo + hi + 1) / 2; if (segs[m].os <= o) lo = m else hi = m - 1 }
            return lo
        }

        /** The original text, rebuilt from the segments: always equal to [source] (the round-trip invariant). */
        fun reconstruct(): String = buildString { segs.forEach { append(source, it.os, it.oe) } }

        /** The box under a display offset, if any. */
        fun boxAt(d: Int) = boxes.firstOrNull { d >= it.ds && d <= it.de }

        /** Inline styles on at the original caret [c]: the tokens that hold it (its marks hidden around). */
        fun activeAt(c: Int): Set<Kind> = tokens.filter { c >= it.os + it.open && c <= it.oe }.map { it.kind }.toSet()

        fun tokenAt(kind: Kind, c: Int) = tokens.filter { it.kind == kind && c >= it.os + it.open && c <= it.oe }.minByOrNull { it.oe - it.os }
    }

    private val HEADING = Regex("^(#{1,6})([ \\t]+)(.*)$")
    private val RULE = Regex("^\\s{0,3}([-*_])(?:\\s*\\1){2,}\\s*$")
    private val QUOTE = Regex("^(\\s*)((?:>\\s?)+)")
    private val ITEM = Regex("^(\\s*)([-*+]|\\d+[.)])([ \\t]+)(\\[([ xX])][ \\t]+)?(.*)$")
    private val FENCE = Regex("^\\s*(```+|~~~+)")
    const val BOX = "☐"
    const val BULLET = "•"
    const val BAR = "▎"
    const val RULE_GLYPH = "─"

    private class Builder(val src: String) {
        val sb = StringBuilder()
        val segs = ArrayList<Seg>()
        val spans = ArrayList<Span>()
        val boxes = ArrayList<Box>()
        val tokens = ArrayList<Token>()
        val blockMarks = ArrayList<IntRange>()
        val tables = ArrayList<IntRange>()
        val atoms = ArrayList<IntRange>()
        var pos = 0
        fun copy(os: Int, oe: Int) { if (oe <= os) return; check(os == pos); val ds = sb.length; sb.append(src, os, oe); segs += Seg(os, oe, ds, sb.length, SegKind.Copy); pos = oe }
        fun hide(os: Int, oe: Int) { if (oe <= os) return; check(os == pos); segs += Seg(os, oe, sb.length, sb.length, SegKind.Hidden); pos = oe }
        fun replace(os: Int, oe: Int, text: String) { if (oe <= os) return; check(os == pos); val ds = sb.length; sb.append(text); segs += Seg(os, oe, ds, sb.length, SegKind.Replaced); pos = oe }
        fun span(from: Int, kind: Kind, level: Int = 0, target: String = "") { if (sb.length > from) spans += Span(from, sb.length, kind, level, target) }
    }

    fun build(source: String, due: (String) -> String = { it }): Model {
        val b = Builder(source)
        val lines = source.split("\n")
        val starts = IntArray(lines.size)
        var p = 0
        for (i in lines.indices) { starts[i] = p; p += lines[i].length + 1 }

        // Front matter: a `---` first line and its closing `---` or `...`. Shown as plain dim text, never changed.
        var fmEnd = -1
        if (lines.size > 2 && lines[0].trimEnd() == "---") {
            val close = (1 until lines.size).firstOrNull { lines[it].trimEnd() == "---" || lines[it].trimEnd() == "..." }
            if (close != null) fmEnd = close
        }
        // Fenced code and tables come from the reading parser, so both views agree on what they are.
        val kindOf = Array(lines.size) { 0 }          // 0 normal, 1 fence, 2 code, 3 table start
        val tableAt = HashMap<Int, MdBlock.Table>()
        val tableEndLine = HashMap<Int, Int>()
        fun lineOf(off: Int): Int { var lo = 0; var hi = lines.size - 1; while (lo < hi) { val m = (lo + hi + 1) / 2; if (starts[m] <= off) lo = m else hi = m - 1 }; return lo }
        for (blk in MarkdownDoc.parse(source)) {
            if (lineOf(blk.start) <= fmEnd) continue
            when (blk) {
                is MdBlock.Code -> {
                    val a = lineOf(blk.start); val z = lineOf(blk.end)
                    for (k in a..z) kindOf[k] = if ((k == a || k == z) && FENCE.containsMatchIn(lines[k])) 1 else 2
                }
                is MdBlock.Table -> { val a = lineOf(blk.start); tableAt[a] = blk; tableEndLine[a] = lineOf(blk.end); kindOf[a] = 3 }
                else -> {}
            }
        }

        var i = 0
        while (i < lines.size) {
            val ls = starts[i]; val le = ls + lines[i].length
            val from = b.sb.length
            when {
                i <= fmEnd -> { b.copy(ls, le); b.span(from, Kind.Mono); b.span(from, Kind.Dim) }
                kindOf[i] == 1 -> { b.copy(ls, le); b.span(from, Kind.Mono); b.span(from, Kind.Dim); b.span(from, Kind.CodeBlock) }
                kindOf[i] == 2 -> { b.copy(ls, le); b.span(from, Kind.CodeBlock) }
                kindOf[i] == 3 -> {
                    val t = tableAt.getValue(i); val z = tableEndLine.getValue(i)
                    val grid = grid(t)
                    b.replace(ls, t.end.coerceAtMost(source.length).let { maxOf(it, le) }, grid)
                    b.spans += Span(from, b.sb.length, Kind.Table)
                    b.tables += ls until b.pos
                    i = z
                }
                else -> line(b, source, lines[i], ls, i, due)
            }
            val lineEnd = starts.getOrElse(i) { 0 } + lines[i].length
            if (i < lines.size - 1 && b.pos == maxOf(lineEnd, b.pos)) { val nl = b.pos; if (nl < source.length) b.copy(nl, nl + 1) }
            i++
        }
        return Model(source, b.sb.toString(), b.segs, b.spans, b.boxes, b.tokens, b.blockMarks, b.tables, b.atoms)
    }

    /** The inline marks of one block's text alone (no line marks, no title): what a block's own text field draws. */
    fun inlineModel(text: String, due: (String) -> String = { it }): Model {
        val b = Builder(text)
        inline(b, text, 0, text.length, due)
        return Model(text, b.sb.toString(), b.segs, b.spans, b.boxes, b.tokens, b.blockMarks, b.tables, b.atoms)
    }

    private fun grid(t: MdBlock.Table): String {
        val rows = listOf(t.header) + t.rows
        val cols = t.header.size
        val width = IntArray(cols) { c -> minOf(24, rows.maxOf { it.getOrElse(c) { "" }.length }).coerceAtLeast(1) }
        fun cell(s: String, c: Int) = (if (s.length > width[c]) s.take(width[c] - 1) + "…" else s).padEnd(width[c])
        val sep = (0 until cols).joinToString("─┼─") { RULE_GLYPH.repeat(width[it]) }
        val body = rows.mapIndexed { r, row -> (0 until cols).joinToString(" │ ") { cell(row.getOrElse(it) { "" }, it) }.trimEnd().also { _ -> r } }
        return (listOf(body.first(), sep) + body.drop(1)).joinToString("\n")
    }

    private fun line(b: Builder, src: String, text: String, ls: Int, index: Int, due: (String) -> String) {
        val le = ls + text.length
        if (text.isEmpty()) return
        val h = HEADING.matchEntire(text)
        if (h != null) {
            val markEnd = ls + h.groupValues[1].length + h.groupValues[2].length
            b.blockMarks += ls until markEnd
            b.hide(ls, markEnd)
            val from = b.sb.length
            inline(b, src, markEnd, le, due)
            b.span(from, Kind.Heading, h.groupValues[1].length)
            return
        }
        if (RULE.matches(text) && index > 0) { b.replace(ls, le, RULE_GLYPH.repeat(24)); b.span(b.sb.length - 24, Kind.Rule); return }
        val q = QUOTE.find(text)
        if (q != null) {
            val ms = ls + q.groupValues[1].length; val me = ls + q.value.length
            b.copy(ls, ms)
            b.blockMarks += ms until me
            b.replace(ms, me, BAR + " ")
            b.span(b.sb.length - 2, Kind.Bar)
            val from = b.sb.length
            inline(b, src, me, le, due)
            b.span(from, Kind.Quote)
            return
        }
        val m = ITEM.matchEntire(text)
        if (m != null) {
            val indent = m.groupValues[1].length
            val marker = m.groupValues[2]
            val box = m.groups[4]
            b.copy(ls, ls + indent)
            val ms = ls + indent
            if (box != null) {
                val me = ls + (box.range.last + 1) + (m.groups[6]?.range?.first ?: text.length).let { 0 }.let { 0 }
                val contentStart = ls + m.groups[6]!!.range.first.let { if (it > text.length) text.length else it }
                b.blockMarks += ms until contentStart
                val ds = b.sb.length
                b.replace(ms, contentStart, "$BOX  ")
                val done = m.groupValues[5].isNotBlank()
                b.boxes += Box(ds, ds + 1, ls + box.range.first, done)
                val from = b.sb.length
                inline(b, src, contentStart, le, due)
                if (done) { b.span(from, Kind.Done) }
                @Suppress("UNUSED_VARIABLE") val unused = me
            } else if (marker[0].isDigit()) {
                val contentStart = ls + m.groups[6]!!.range.first
                val from = b.sb.length
                b.copy(ms, contentStart)
                b.span(from, Kind.Number)
                inline(b, src, contentStart, le, due)
            } else {
                val contentStart = ls + m.groups[6]!!.range.first
                b.blockMarks += ms until contentStart
                b.replace(ms, contentStart, "$BULLET ")
                b.span(b.sb.length - 2, Kind.Dim)
                inline(b, src, contentStart, le, due)
            }
            return
        }
        val from = b.sb.length
        inline(b, src, ls, le, due)
        if (index == 0) b.span(from, Kind.Title)
    }

    /** One line's inline marks, over the original range `[os, oe)`. */
    private fun inline(b: Builder, src: String, os: Int, oe: Int, due: (String) -> String) {
        if (oe <= os) return
        val s = src.substring(os, oe)
        var at = 0
        for (m in MdInline.TOKEN.findAll(s)) {
            b.copy(os + at, os + m.range.first)
            at = m.range.last + 1
            val a = os + m.range.first; val z = os + at
            val g = m.groups
            fun wrap(kind: Kind, mark: Int, innerFrom: Int, innerTo: Int) {
                b.tokens += Token(kind, a, z, mark, mark)
                b.hide(a, a + mark)
                val from = b.sb.length
                inline(b, src, innerFrom, innerTo, due)
                b.span(from, kind)
                b.hide(z - mark, z)
            }
            when {
                g[2] != null -> {
                    val n = g[1]!!.value.length
                    b.tokens += Token(Kind.Code, a, z, n, n)
                    b.hide(a, a + n)
                    val from = b.sb.length
                    b.copy(a + n, z - n)
                    b.span(from, Kind.Code)
                    b.hide(z - n, z)
                }
                g[3] != null -> {
                    val raw = g[3]!!.value
                    val open = m.value.indexOf("[[") + 2
                    val bar = raw.indexOf('|')
                    val showFrom = a + open + (if (bar >= 0) bar + 1 else 0)
                    b.hide(a, showFrom)
                    val from = b.sb.length
                    b.copy(showFrom, z - 2)
                    b.span(from, Kind.Wiki)
                    b.hide(z - 2, z)
                }
                g[5] != null -> {
                    val target = g[5]!!.value
                    val label = g[4]!!.value
                    val bang = if (m.value.startsWith("!")) 1 else 0
                    if (target.startsWith("att:")) {
                        val shown = label.ifBlank { "Attachment" }
                        b.replace(a, z, shown); b.span(b.sb.length - shown.length, Kind.Link); b.atoms += a until z
                    } else if (label.isBlank()) b.copy(a, z)
                    else {
                        val lo = a + bang + 1; val hi = lo + label.length
                        b.hide(a, lo)
                        val from = b.sb.length
                        inline(b, src, lo, hi, due)
                        b.span(from, Kind.Link)
                        b.hide(hi, z)
                    }
                }
                g[6] != null || g[7] != null -> wrap(Kind.Bold, 2, a + 2, z - 2)
                g[8] != null -> wrap(Kind.Strike, 2, a + 2, z - 2)
                g[9] != null || g[10] != null -> wrap(Kind.Italic, 1, a + 1, z - 1)
                g[11] != null -> {
                    val url = g[11]!!.value.trimEnd('.', ',', ';', ':', '!', '?')
                    val from = b.sb.length
                    b.copy(a, a + url.length); b.span(from, Kind.Link)
                    b.copy(a + url.length, z)
                }
                g[12] != null -> { val from = b.sb.length; b.copy(a, z); b.span(from, Kind.Tag) }
                g[13] != null -> {
                    val shown = due(g[13]!!.value).ifEmpty { m.value }
                    b.replace(a, z, shown); b.span(b.sb.length - shown.length, Kind.Due, 0, g[13]!!.value); b.atoms += a until z
                }
                else -> b.copy(a, z)
            }
        }
        b.copy(os + at, oe)
    }
}

/**
 * What typing, deleting and the format bar do to the Markdown string when the marks are hidden. All pure functions on [Edit], so the tricky
 * edges (Backspace over a hidden mark, `[] `, a collapsed caret toggling bold) are tested on the JVM.
 */
object RichEdit {
    /** [edit] is the text to use, [blocked] says why a change was refused (tables are view-only). */
    data class Result(val edit: Edit, val blocked: String? = null)

    const val TABLE_MESSAGE = "Tables are changed through Edit as Markdown"

    /** Runs after the keyboard's change ([new]) has been accepted by the embed guard; [old] is what it started from. */
    fun afterChange(old: Edit, new: Edit): Result {
        if (old.text == new.text) return Result(new)
        var p = 0
        while (p < old.text.length && p < new.text.length && old.text[p] == new.text[p]) p++
        var q = 0
        while (q < old.text.length - p && q < new.text.length - p && old.text[old.text.length - 1 - q] == new.text[new.text.length - 1 - q]) q++
        val a = p; val b = old.text.length - q            // old[a, b) was replaced by new[a, new.length - q)
        val ins = new.text.substring(a, new.text.length - q)
        val model = RichText.build(old.text)

        // Tables are view-only: anything that cuts into one is refused.
        model.tables.firstOrNull { t -> if (a == b) a > t.first && a <= t.last else a <= t.last && b > t.first }?.let { return Result(old, TABLE_MESSAGE) }

        // Backspace: one character before a collapsed caret, which may be hidden.
        if (ins.isEmpty() && b - a == 1 && old.start == old.end && old.start == b) backspace(old, model, a)?.let { return Result(it) }

        // `[] ` typed at the start of a line becomes an unticked box.
        if (ins == " " && a == b && new.start == a + 1) {
            val ls = old.text.lastIndexOf('\n', a - 1).let { if (a == 0) 0 else it + 1 }
            val before = old.text.substring(ls, a)
            Regex("^(\\s*)\\[ ?]$").matchEntire(before)?.let { m ->
                val text = old.text.substring(0, ls) + m.groupValues[1] + "- [ ] " + old.text.substring(a)
                return Result(Edit(text, ls + m.groupValues[1].length + 6))
            }
        }
        return Result(cleanPairs(old, new, ins.isEmpty()))
    }

    /** An empty `****` or `~~~~` left by deleting the words between its marks goes away with them. */
    private fun cleanPairs(old: Edit, new: Edit, deleted: Boolean): Edit {
        if (!deleted || new.start != new.end) return new
        val t = new.text; val c = new.start
        for (m in listOf("**", "~~")) {
            if (c >= m.length && t.startsWith(m, c - m.length) && t.startsWith(m, c)) return Edit(t.removeRange(c - m.length, c + m.length), c - m.length)
        }
        return new
    }

    /** Backspace with a hidden mark (or a drawn bullet, box, date) before the caret: act on what the person sees. */
    private fun backspace(old: Edit, m: RichText.Model, deleted: Int): Edit? {
        val t = old.text; val c = old.start
        // A line-start mark: Backspace right after it removes the style, not a hidden character of it.
        m.blockMarks.firstOrNull { c == it.last + 1 }?.let { r -> return Edit(t.removeRange(r.first, r.last + 1), r.first) }
        m.atoms.firstOrNull { c == it.last + 1 }?.let { r -> return Edit(t.removeRange(r.first, r.last + 1), r.first) }
        val seg = m.segs.firstOrNull { deleted >= it.os && deleted < it.oe } ?: return null
        if (seg.kind != RichText.SegKind.Hidden) return null
        // Skip the hidden run, then delete the visible character before it.
        var i = m.segs.indexOf(seg)
        while (i >= 0 && m.segs[i].kind == RichText.SegKind.Hidden) i--
        if (i < 0) return Edit(t, c)
        val v = m.segs[i]
        if (v.kind == RichText.SegKind.Replaced) return Edit(t.removeRange(v.os, v.oe), v.os)
        val at = v.oe - 1
        return Edit(t.removeRange(at, at + 1), at)
    }

    /** Wraps or unwraps with [mark] like the format bar's buttons; a bare caret in a styled word unstyles that run, in a plain word styles the word. */
    fun toggleInline(e: Edit, mark: String): Edit {
        val kind = when (mark) { "**" -> RichText.Kind.Bold; "*" -> RichText.Kind.Italic; "~~" -> RichText.Kind.Strike; else -> RichText.Kind.Code }
        val m = RichText.build(e.text)
        val a = minOf(e.start, e.end); val b = maxOf(e.start, e.end)
        // Inside an existing run of this style (caret, or a selection within it): take its marks off.
        val tok = m.tokenAt(kind, a)?.takeIf { b <= it.oe }
        if (tok != null) {
            val text = e.text.removeRange(tok.oe - tok.close, tok.oe).removeRange(tok.os, tok.os + tok.open)
            fun adj(x: Int) = (x - tok.open * (if (x >= tok.os + tok.open) 1 else 0) - tok.close * (if (x >= tok.oe) 1 else 0)).coerceIn(0, text.length)
            return Edit(text, adj(e.start), adj(e.end))
        }
        if (a == b) {
            // A bare caret in a plain word styles the word.
            val t = e.text
            var s = a; var z = a
            while (s > 0 && t[s - 1].isLetterOrDigit()) s--
            while (z < t.length && t[z].isLetterOrDigit()) z++
            if (z > s && model0(m, s, z)) return Edit(t.substring(0, s) + mark + t.substring(s, z) + mark + t.substring(z), a + mark.length)
        }
        return MarkdownEdit.toggleInline(e, mark)
    }

    /** A word may be styled when none of it is hidden mark (the caret is not inside a link target, say). */
    private fun model0(m: RichText.Model, s: Int, z: Int) = m.segs.none { it.kind != RichText.SegKind.Copy && it.os < z && it.oe > s }

    /** Turns the selection (or the word, or [url] itself) into a `[text](url)` link. */
    fun link(e: Edit, url: String): Edit {
        val a = minOf(e.start, e.end); val b = maxOf(e.start, e.end)
        val label = if (b > a) e.text.substring(a, b) else url
        val md = "[$label]($url)"
        return Edit(e.text.substring(0, a) + md + e.text.substring(b), a + md.length)
    }

    /** True when the caret's line is a list item (the bar then offers indent and outdent). */
    fun inList(text: String, caret: Int): Boolean {
        val ls = text.lastIndexOf('\n', (caret - 1).coerceAtLeast(0)).let { if (caret == 0) 0 else it + 1 }
        val le = text.indexOf('\n', ls).let { if (it < 0) text.length else it }
        return Regex("^\\s*([-*+]|\\d+[.)])\\s").containsMatchIn(text.substring(ls, le))
    }

    /** The paragraph style of the caret's line: heading level 1..6, or 0. */
    fun headingAt(text: String, caret: Int): Int {
        val ls = text.lastIndexOf('\n', (caret - 1).coerceAtLeast(0)).let { if (caret == 0) 0 else it + 1 }
        val le = text.indexOf('\n', ls).let { if (it < 0) text.length else it }
        val l = text.substring(ls, le)
        return Regex("^(#{1,6}) ").find(l)?.groupValues?.get(1)?.length ?: 0
    }

    /** What kind of list line the caret is on: "- ", "- [ ] ", "1. ", "> " (as [MarkdownEdit.setBlock] writes them), else null. */
    fun blockAt(text: String, caret: Int): String? {
        val ls = text.lastIndexOf('\n', (caret - 1).coerceAtLeast(0)).let { if (caret == 0) 0 else it + 1 }
        val le = text.indexOf('\n', ls).let { if (it < 0) text.length else it }
        val l = text.substring(ls, le).trimStart()
        return when {
            Regex("^[-*+] \\[[ xX]] ").containsMatchIn(l) -> "- [ ] "
            Regex("^[-*+] ").containsMatchIn(l) -> "- "
            Regex("^\\d+[.)] ").containsMatchIn(l) -> "1. "
            l.startsWith("> ") -> "> "
            else -> null
        }
    }
}
