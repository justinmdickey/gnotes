package com.erisdor.gnotes.data

import com.erisdor.gnotes.data.RichText.Kind

/**
 * Bold, italic, strike, code and links as a word processor does them, on [Styled] text (visible characters + runs; no Markdown marks).
 * Pure functions, tested on the JVM.
 *
 * - A selection toggles exactly its range ([toggleRange]); blanks at its ends are left out; all styled already means remove.
 * - A bare caret edits nothing. The bar arms or disarms a style for what is typed next (the editor keeps that as a pending map), so no
 *   empty run can exist.
 * - Typing inherits the style at the caret: strictly inside a run it continues it, at a run's end it does not, unless armed. A delete or an
 *   autocorrect replace keeps the style of the characters it removed ([input]).
 * - Typed `**word**`, `_word_`, `~~word~~`, `` `word` `` convert to a run when the closing mark is typed, and the marks are gone from the text.
 */
object Marks {
    val KINDS = Styles.MARKS

    fun kindOf(mark: String): Kind = when (mark) { "**" -> Kind.Bold; "*" -> Kind.Italic; "~~" -> Kind.Strike; else -> Kind.Code }

    private fun trim(t: String, a: Int, b: Int): Pair<Int, Int> {
        var s = a; var e = b
        while (s < e && t[s].isWhitespace()) s++
        while (e > s && t[e - 1].isWhitespace()) e--
        return s to e
    }

    /** The bar with a selection [a, b): toggles [kind] on exactly that range (all of it styled already: remove). A bare caret changes nothing. */
    fun toggleRange(s: Styled, a0: Int, b0: Int, kind: Kind): Styled {
        val (a, b) = trim(s.text, minOf(a0, b0).coerceIn(0, s.text.length), maxOf(a0, b0).coerceIn(0, s.text.length))
        if (b <= a) return s
        return if (Styles.covers(s.runs, kind, a, b)) s.copy(runs = Styles.norm(Styles.subtract(s.runs, a, b, setOf(kind)), s.text.length))
        else s.copy(runs = Styles.norm(s.runs + Run(a, b, kind), s.text.length))
    }

    /** What the bar shows: with a selection, the styles covering all of it; with a caret, what the next typed character will be ([pend] overrides). */
    fun active(s: Styled, a0: Int, b0: Int, pend: Map<Kind, Boolean>?): Set<Kind> {
        val a = minOf(a0, b0); val b = maxOf(a0, b0)
        if (a != b) { val (x, y) = trim(s.text, a, b); return KINDS.filter { Styles.covers(s.runs, it, x, y) }.toSet() }
        return KINDS.filter { pend?.get(it) ?: Styles.inside(s.runs, it, a) }.toSet()
    }

    // ---- links --------------------------------------------------------------------------------------------------------------------

    /** The link run the caret is in (its ends count) or the selection starts in. */
    fun linkAt(s: Styled, a: Int, b: Int = a): Run? =
        s.runs.firstOrNull { it.kind == Kind.Link && it.start <= a && (if (a == b) a <= it.end else a < it.end) }

    /** The range a new link goes on: the trimmed selection, else the word at the caret. Empty when there is neither. */
    fun linkRange(s: Styled, a0: Int, b0: Int): Pair<Int, Int> {
        val a = minOf(a0, b0); val b = maxOf(a0, b0); val t = s.text
        if (b > a) return trim(t, a, b)
        var x = a; var y = a
        while (x > 0 && t[x - 1].isLetterOrDigit()) x--
        while (y < t.length && t[y].isLetterOrDigit()) y++
        return x to y
    }

    /**
     * Puts [url] on the selection, the word at the caret, or the link already under the caret; with neither, the address itself is inserted as
     * the link's text. A blank [url] removes the link. Returns the new text and where the caret goes.
     */
    fun setLink(s: Styled, a0: Int, b0: Int, url: String): Pair<Styled, Int> {
        val existing = linkAt(s, minOf(a0, b0), maxOf(a0, b0))
        val (x, y) = if (existing != null && a0 == b0) existing.start to existing.end else linkRange(s, a0, b0)
        val clean = Styles.subtract(s.runs, x, y, setOf(Kind.Link))
        if (url.isBlank()) return s.copy(runs = Styles.norm(clean, s.text.length)) to maxOf(a0, b0)
        if (y > x) return s.copy(runs = Styles.norm(clean + Run(x, y, Kind.Link, url), s.text.length)) to y
        val r = Styles.replace(s, a0, a0, url, listOf(Run(0, 0, Kind.Link, url)))
        return r to a0 + url.length
    }

    // ---- typing -------------------------------------------------------------------------------------------------------------------

    /** A keyboard change located in the old text: [from, to) became [ins]. */
    class Change(val from: Int, val to: Int, val ins: String)

    /**
     * Where the keyboard's edit happened. The caret (or selection [a, b)) before it decides between readings that look alike: text typed or
     * pasted at the caret, a selection replaced, Backspace or Delete, and else the plain difference (an autocorrect over a word).
     */
    fun locate(old: String, new: String, a0: Int, b0: Int, hint: IntRange? = null): Change {
        if (hint != null && !hint.isEmpty()) {
            val f = hint.first.coerceIn(0, old.length); val z = (hint.last + 1).coerceIn(f, old.length)
            val e = new.length - (old.length - z)
            if (e >= f && new.startsWith(old.substring(0, f)) && new.endsWith(old.substring(z))) return Change(f, z, new.substring(f, e))
        }
        val a = minOf(a0, b0).coerceIn(0, old.length); val b = maxOf(a0, b0).coerceIn(0, old.length)
        val tail = old.length - b
        if (new.length >= a + tail && new.startsWith(old.substring(0, a)) && new.endsWith(old.substring(b))) return Change(a, b, new.substring(a, new.length - tail))
        if (a == b && new.length < old.length) {
            val k = old.length - new.length
            if (a - k >= 0 && old.removeRange(a - k, a) == new) return Change(a - k, a, "")
            if (a + k <= old.length && old.removeRange(a, a + k) == new) return Change(a, a + k, "")
        }
        var p = 0
        while (p < old.length && p < new.length && old[p] == new[p]) p++
        var q = 0
        while (q < old.length - p && q < new.length - p && old[old.length - 1 - q] == new[new.length - 1 - q]) q++
        return Change(p, old.length - q, new.substring(p, new.length - q))
    }

    /** The outcome of a keyboard change: the new text and runs, a caret to force (after a conversion; null leaves the keyboard's), the armed styles that carry on. */
    class Input(val styled: Styled, val caret: Int?, val pend: Map<Kind, Boolean>?)

    /**
     * The keyboard replaced [from, to) of [old] with [ins] (an insert, a delete, an autocorrect, a paste). [pend] is the armed/disarmed styles
     * when they apply to this spot. The unchanged ends of a replace are kept, so correcting a word keeps the styles of its untouched letters.
     */
    fun input(old: Styled, from: Int, to: Int, ins: String, pend: Map<Kind, Boolean>?): Input {
        val t = old.text
        var p = 0
        while (p < ins.length && p < to - from && t[from + p] == ins[p]) p++
        var q = 0
        while (q < ins.length - p && q < to - from - p && t[to - 1 - q] == ins[ins.length - 1 - q]) q++
        val f = from + p; val z = to - q; val text = ins.substring(p, ins.length - q)
        if (f == z && text.isEmpty()) return Input(old, null, pend)

        // The style the new text takes: the caret's (or the armed one) for an insert, the removed text's for a delete or replace.
        val used: Set<Kind>
        val inherit = ArrayList<Run>()
        if (f == z && to == from) {
            used = KINDS.filter { pend?.get(it) ?: Styles.inside(old.runs, it, f) }.toSet()
            old.runs.firstOrNull { it.kind == Kind.Link && it.start < f && f < it.end }?.let { inherit += it }
        } else {
            // A replace (the keyboard re-wrote a word) takes the style of the first character it covered, even when only its tail is new.
            used = KINDS.filter { Styles.runAt(old.runs, it, if (f == z && to > from) from else f) != null }.toSet()
            old.runs.firstOrNull { it.kind == Kind.Link && it.start <= f && z <= it.end }?.let { if (text.isNotEmpty()) inherit += it }
        }
        used.forEach { inherit += Run(0, 0, it) }
        var s = Styles.replace(old, f, z, text, inherit)
        var forced: Int? = null

        if (text.length > 1 && text.any { it == '*' || it == '_' || it == '~' || it == '`' || it == '[' }) {
            // Pasted Markdown becomes styles, not marks left in the text.
            val pp = Styles.parse(text)
            if (pp.text != text) {
                s = Styles.replace(old, f, z, pp.text, inherit)
                s = s.copy(runs = Styles.norm(s.runs + pp.runs.map { it.copy(start = it.start + f, end = it.end + f) }, s.text.length))
                forced = f + pp.text.length
            }
        } else if (f == z && text.length == 1 && text[0] in "*_~`") {
            shortcut(s, f + 1)?.let { (c, caret) -> return Input(c, caret, null) }
        }

        val caret = forced ?: (f + text.length)
        val def = KINDS.filter { Styles.inside(s.runs, it, caret) }.toSet()
        val next = HashMap<Kind, Boolean>()
        for (k in KINDS) if ((k in used) != (k in def)) next[k] = k in used
        return Input(s, forced, next.ifEmpty { null })
    }

    /** Typing the closing mark of `**x**`, `~~x~~`, `_x_`, `*x*` or `` `x` `` makes [x] a run and takes the marks out. */
    fun shortcut(s: Styled, caret: Int): Pair<Styled, Int>? {
        val t = s.text
        for ((m, kind) in listOf("**" to Kind.Bold, "__" to Kind.Bold, "~~" to Kind.Strike, "*" to Kind.Italic, "_" to Kind.Italic, "`" to Kind.Code)) {
            val cs = caret - m.length
            if (cs < 0 || !t.startsWith(m, cs)) continue
            val lineStart = t.lastIndexOf('\n', cs - 1) + 1
            var j = if (cs - m.length - 1 >= 0) t.lastIndexOf(m, cs - m.length - 1) else -1
            while (j >= lineStart) {
                val inner = t.substring(j + m.length, cs)
                if (valid(t, m, j, cs, caret, inner)) {
                    var r = Styles.replace(s, cs, caret, "", emptyList())
                    r = Styles.replace(r, j, j + m.length, "", emptyList())
                    val end = j + inner.length
                    return r.copy(runs = Styles.norm(r.runs + Run(j, end, kind), r.text.length)) to end
                }
                if (j == 0) break
                j = t.lastIndexOf(m, j - 1)
            }
        }
        return null
    }

    private fun word(c: Char?) = c != null && (c.isLetterOrDigit() || c == '_')

    private fun valid(t: String, m: String, j: Int, cs: Int, caret: Int, inner: String): Boolean {
        if (inner.isEmpty()) return false
        if (m == "`") return true
        if (inner.first().isWhitespace() || inner.last().isWhitespace()) return false
        if (m.length == 2) return true
        val c = m[0]
        if (inner.first() == c || inner.last() == c) return false
        val before = t.getOrNull(j - 1); val after = t.getOrNull(caret)
        return !(before == '*' || before == '_' || word(before)) && !(after == '*' || after == '_' || word(after))
    }

    /** [old] with the characters changed to match [text] (a keyboard-side fix such as deleting a whole date chip); the runs follow by offset. */
    fun rediff(old: Styled, text: String): Styled {
        if (old.text == text) return old
        var p = 0
        while (p < old.text.length && p < text.length && old.text[p] == text[p]) p++
        var q = 0
        while (q < old.text.length - p && q < text.length - p && old.text[old.text.length - 1 - q] == text[text.length - 1 - q]) q++
        return Styles.replace(old, p, old.text.length - q, text.substring(p, text.length - q), emptyList())
    }
}
