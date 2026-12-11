package com.erisdor.gnotes.data

import com.erisdor.gnotes.data.RichText.Kind

/**
 * Bold, italic, strike and code the way a word processor does them, on a block's Markdown text with the marks hidden. Pure functions on [Edit]
 * so the edges are tested on the JVM.
 *
 * - A selection toggles exactly its range ([toggleRange]): all bold already means unbold, otherwise bold the lot (merging runs it touches).
 *   Blanks at the range's ends stay outside, so it never writes `** word**`.
 * - A bare caret never edits the text. The bar arms or disarms the style for what is typed next ([typed] applies it), so `****` cannot appear.
 * - A caret at the end of a styled run is outside it ([snapCaret]); typing there is plain unless the style is armed. The bar shows what the
 *   next typed character will be ([active]).
 */
object Marks {
    val KINDS = listOf(Kind.Bold, Kind.Italic, Kind.Strike, Kind.Code)

    fun kindOf(mark: String): Kind = when (mark) { "**" -> Kind.Bold; "*" -> Kind.Italic; "~~" -> Kind.Strike; else -> Kind.Code }
    fun markOf(k: Kind): String = when (k) { Kind.Bold -> "**"; Kind.Italic -> "*"; Kind.Strike -> "~~"; else -> "`" }

    /** The result of a change and where the selection went. */
    data class Out(val text: String, val s: Int, val e: Int)

    private class Plan(val text: String) {
        val cuts = ArrayList<Pair<Int, Int>>()
        val adds = ArrayList<Pair<Int, String>>()
        fun cut(a: Int, b: Int) { if (b > a) cuts += a to b }
        fun add(at: Int, s: String) { adds += at to s }
        fun result(): String {
            val at = adds.groupBy({ it.first }, { it.second })
            val sb = StringBuilder()
            for (i in 0..text.length) {
                at[i]?.forEach { sb.append(it) }
                if (i < text.length && cuts.none { i >= it.first && i < it.second }) sb.append(text[i])
            }
            return sb.toString()
        }
        /** Where original offset [p] lands; [after] puts a caret after marks inserted at exactly [p]. */
        fun map(p: Int, after: Boolean): Int {
            var n = p
            for (c in cuts) n -= (minOf(c.second, p) - c.first).coerceAtLeast(0)
            for ((a, s) in adds) if (a < p || (after && a == p)) n += s.length
            return n
        }
    }

    private fun cs(t: RichText.Token) = t.os + t.open
    private fun ce(t: RichText.Token) = t.oe - t.close

    /** True when the caret is strictly inside a run of [kind]'s content (its ends count as outside). */
    fun inside(m: RichText.Model, kind: Kind, c: Int) = m.tokens.any { it.kind == kind && cs(it) < c && c < ce(it) }

    private fun hiddenAt(m: RichText.Model, i: Int) = m.segs.any { it.kind == RichText.SegKind.Hidden && i >= it.os && i < it.oe }

    /** Moves a range's ends off hidden marks (start forward, end backward) so it covers what is visible. */
    private fun snapRange(m: RichText.Model, a: Int, b: Int): Pair<Int, Int> {
        var s = a; var e = b
        while (true) { val h = m.segs.firstOrNull { it.kind == RichText.SegKind.Hidden && s >= it.os && s < it.oe } ?: break; s = h.oe }
        while (true) { val h = m.segs.firstOrNull { it.kind == RichText.SegKind.Hidden && e > it.os && e <= it.oe } ?: break; e = h.os }
        return s to e
    }

    private fun trim(text: String, a: Int, b: Int): Pair<Int, Int> {
        var s = a; var e = b
        while (s < e && text[s].isWhitespace()) s++
        while (e > s && text[e - 1].isWhitespace()) e--
        return s to e
    }

    /** Every visible character of [s, e) is inside a [kind] run. */
    private fun covered(m: RichText.Model, kind: Kind, s: Int, e: Int): Boolean {
        var seen = false
        for (i in s until e) {
            if (hiddenAt(m, i)) continue
            seen = true
            if (m.tokens.none { it.kind == kind && cs(it) <= i && i < ce(it) }) return false
        }
        return seen
    }

    /** Skips back over blanks and hidden marks. */
    private fun backOver(m: RichText.Model, text: String, from: Int): Int {
        var x = from
        while (true) {
            if (x > 0 && text[x - 1].isWhitespace()) { x--; continue }
            val h = m.segs.firstOrNull { it.kind == RichText.SegKind.Hidden && it.oe == x }
            if (h != null) { x = h.os; continue }
            return x
        }
    }

    private fun forwardOver(m: RichText.Model, from: Int): Int {
        var x = from
        while (true) { val h = m.segs.firstOrNull { it.kind == RichText.SegKind.Hidden && it.os == x } ?: return x; x = h.oe }
    }

    /**
     * Makes [from, to) [kind] ([on]) or plain. Blanks at its ends stay outside the marks unless [typed] is removing a style (the typed text is
     * kept exactly); [typed] ranges also join a run they touch. Null when there is nothing to change.
     */
    private fun setRange(text: String, kind: Kind, from: Int, to: Int, on: Boolean, typed: Boolean): Out? {
        val m = RichText.inlineModel(text)
        var (s, e) = snapRange(m, from, to)
        if (on || !typed) { val t = trim(text, s, e); s = t.first; e = t.second }
        if (e <= s) return null
        val plan = Plan(text)
        val runs = m.tokens.filter { it.kind == kind }
        if (!on) {
            for (t in runs) {
                val a = cs(t); val z = ce(t)
                if (a >= e || z <= s) continue
                val open = text.substring(t.os, a); val close = text.substring(z, t.oe)
                var lp = maxOf(s, a); while (lp > a && text[lp - 1].isWhitespace()) lp--
                if (lp > a) plan.add(lp, close) else plan.cut(t.os, a)
                var rp = minOf(e, z); while (rp < z && text[rp].isWhitespace()) rp++
                if (rp < z) plan.add(rp, open) else plan.cut(z, t.oe)
            }
        } else {
            var ns = s; var ne = e
            val before = if (typed) backOver(m, text, s) else -1
            val after = if (typed) forwardOver(m, e) else -1
            for (t in runs) {
                val a = cs(t); val z = ce(t)
                if ((a < e && z > s) || (typed && (z == before || a == after))) {
                    plan.cut(t.os, a); plan.cut(z, t.oe)
                    ns = minOf(ns, a); ne = maxOf(ne, z)
                }
            }
            // A range that begins or ends on another run's hidden marks takes the whole run, so the new marks never cut through it.
            for (t in m.tokens) {
                if (t.kind == kind) continue
                if (ns > t.os && ns <= cs(t)) ns = t.os
                if (ne >= ce(t) && ne < t.oe) ne = t.oe
            }
            val mark = markOf(kind)
            plan.add(ns, mark); plan.add(ne, mark)
        }
        return Out(plan.result(), plan.map(s, true), plan.map(e, false))
    }

    /** The format bar with a selection: toggles [kind] on exactly that range (all styled already: remove it). A bare caret is left alone. */
    fun toggleRange(e: Edit, kind: Kind): Edit {
        val a = minOf(e.start, e.end); val b = maxOf(e.start, e.end)
        if (a == b) return e
        val m = RichText.inlineModel(e.text)
        val (s0, e0) = snapRange(m, a, b)
        val (s, z) = trim(e.text, s0, e0)
        if (z <= s) return e
        val on = !covered(m, kind, s, z)
        return setRange(e.text, kind, a, b, on, false)?.let { Edit(it.text, it.s, it.e) } ?: e
    }

    /** What the bar shows: with a selection, styles covering all of it; with a caret, what the next typed character will be ([pend] overrides). */
    fun active(e: Edit, pend: Map<Kind, Boolean>?): Set<Kind> {
        val m = RichText.inlineModel(e.text)
        val a = minOf(e.start, e.end); val b = maxOf(e.start, e.end)
        if (a != b) {
            val (s0, e0) = snapRange(m, a, b)
            val (s, z) = trim(e.text, s0, e0)
            return KINDS.filter { covered(m, it, s, z) }.toSet()
        }
        return KINDS.filter { pend?.get(it) ?: inside(m, it, a) }.toSet()
    }

    /** A bare caret on or inside a hidden mark moves outside the run: before its opening marks, after its closing ones. */
    fun snapCaret(text: String, c: Int): Int {
        val m = RichText.inlineModel(text)
        var x = c
        repeat(4) {
            val t = m.tokens.firstOrNull { (x > it.os && x <= cs(it)) || (x >= ce(it) && x < it.oe) } ?: return x
            x = if (x <= cs(t)) t.os else t.oe
        }
        return x
    }

    /**
     * Typing with an armed or disarmed style: [new] is [old] plus text inserted at its caret, [pend] the styles the person asked for. Returns
     * the text with the typed characters marked (or unmarked) accordingly and the caret after them, or null when the typed text is left as is.
     */
    fun typed(old: Edit, new: Edit, pend: Map<Kind, Boolean>): Edit? {
        if (old.start != old.end || pend.isEmpty()) return null
        val a = old.start; val n = new.text.length - old.text.length
        if (n <= 0 || a + n > new.text.length) return null
        if (new.text.substring(0, a) != old.text.substring(0, a) || new.text.substring(a + n) != old.text.substring(a)) return null
        val ins = new.text.substring(a, a + n)
        if (ins.any { it == '\n' || it == '*' || it == '~' || it == '`' || it == '_' }) return null
        val m = RichText.inlineModel(old.text)
        var text = new.text; var s = a; var e = a + n; var changed = false
        for (k in KINDS) {
            val want = pend[k] ?: continue
            if (inside(m, k, a) == want) continue
            val r = setRange(text, k, s, e, want, true) ?: continue
            text = r.text; s = r.s; e = r.e; changed = true
        }
        if (!changed) return null
        return Edit(text, snapCaret(text, e))
    }
}
