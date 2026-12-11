package com.erisdor.gnotes.data

import com.erisdor.gnotes.data.RichText.Kind

/** A styled stretch of a block's visible text: bold, italic, strike or code, or a link (with its address in [url]). */
data class Run(val start: Int, val end: Int, val kind: Kind, val url: String = "")

/**
 * What a rich-editor block holds while it is edited: only the visible characters plus a list of style runs beside them, the way an
 * AnnotatedString or a word processor keeps them. No Markdown marks live in [text]. Markdown exists at load ([Styles.parse]) and save
 * ([Styles.serialise]) only.
 */
data class Styled(val text: String, val runs: List<Run> = emptyList())

/** A block's Markdown read into [text] + [runs]; [map] gives, for each visible character (and one past the end), its offset in the Markdown. */
class Parsed(val text: String, val runs: List<Run>, val map: IntArray) {
    val styled get() = Styled(text, runs)
    /** The caret at Markdown offset [o] as a visible offset: the number of visible characters before it. */
    fun mdToVis(o: Int): Int = mdToVis(map, text.length, o)
}

/** Markdown out of [styled], with the same character map as [Parsed]. */
class Serial(val md: String, val map: IntArray) {
    fun mdToVis(o: Int): Int = mdToVis(map, map.size - 1, o)
    fun visToMd(v: Int): Int = map[v.coerceIn(0, map.size - 1)]
}

private fun mdToVis(map: IntArray, len: Int, o: Int): Int {
    var lo = 0; var hi = len
    while (lo < hi) { val m = (lo + hi) / 2; if (map[m] < o) lo = m + 1 else hi = m }
    return lo
}

object Styles {
    /** The caret at Markdown offset [o] as a visible offset, given a block's character [map]. */
    fun mdToVis(map: IntArray, o: Int): Int = mdToVis(map, map.size - 1, o)

    val MARKS = listOf(Kind.Bold, Kind.Italic, Kind.Strike, Kind.Code)
    private val ORDER = listOf(Kind.Link, Kind.Bold, Kind.Italic, Kind.Strike, Kind.Code)

    /** Canonical run list: clamped, no empty runs, touching runs of one kind (and address) merged, sorted. */
    fun norm(runs: List<Run>, len: Int): List<Run> {
        val out = ArrayList<Run>()
        val groups = runs.map { it.copy(start = it.start.coerceIn(0, len), end = it.end.coerceIn(0, len)) }.filter { it.end > it.start }
            .groupBy { it.kind to it.url }
        for ((key, g) in groups) {
            var cur: Run? = null
            for (r in g.sortedBy { it.start }) {
                val c = cur
                if (c != null && r.start <= c.end) cur = c.copy(end = maxOf(c.end, r.end))
                else { if (c != null) out += c; cur = r }
            }
            cur?.let { out += it }
            @Suppress("UNUSED_VARIABLE") val k = key
        }
        return out.sortedWith(compareBy({ it.start }, { it.end }, { it.kind.ordinal }, { it.url }))
    }

    /** [runs] with [a, b) taken out of every run (or only of [kinds]). */
    fun subtract(runs: List<Run>, a: Int, b: Int, kinds: Set<Kind>? = null): List<Run> {
        if (b <= a) return runs
        val out = ArrayList<Run>()
        for (r in runs) {
            if (kinds != null && r.kind !in kinds || r.end <= a || r.start >= b) { out += r; continue }
            if (r.start < a) out += r.copy(end = a)
            if (r.end > b) out += r.copy(start = b)
        }
        return out
    }

    /** Every character of [a, b) is in a run of [kind]. */
    fun covers(runs: List<Run>, kind: Kind, a: Int, b: Int): Boolean {
        if (b <= a) return false
        var x = a
        for (r in runs.filter { it.kind == kind }.sortedBy { it.start }) {
            if (r.end <= x) continue
            if (r.start > x) return false
            x = r.end
            if (x >= b) return true
        }
        return x >= b
    }

    /** True when [c] is strictly inside a run of [kind]: its two ends count as outside, so typing at the end of bold text is plain. */
    fun inside(runs: List<Run>, kind: Kind, c: Int) = runs.any { it.kind == kind && it.start < c && c < it.end }

    /** The run of [kind] that holds the character at [i], if any. */
    fun runAt(runs: List<Run>, kind: Kind, i: Int) = runs.firstOrNull { it.kind == kind && it.start <= i && i < it.end }

    /**
     * Text [from, to) replaced by [ins]; the runs follow by offset (deleted text shrinks them, empty ones go) and the new text carries
     * exactly the runs in [inherit] (their start and end are ignored).
     */
    fun replace(s: Styled, from: Int, to: Int, ins: String, inherit: List<Run>): Styled {
        val n = ins.length; val delta = n - (to - from)
        val moved = s.runs.map { r ->
            val a = if (r.start <= from) r.start else if (r.start >= to) r.start + delta else from + n
            val b = if (r.end <= from) r.end else if (r.end >= to) r.end + delta else from
            r.copy(start = a, end = b)
        }.filter { it.end > it.start }
        val text = s.text.substring(0, from) + ins + s.text.substring(to)
        var runs = subtract(moved, from, from + n)
        if (n > 0) runs = runs + inherit.map { it.copy(start = from, end = from + n) }
        return Styled(text, norm(runs, text.length))
    }

    // ---- Markdown in --------------------------------------------------------------------------------------------------------------

    /** Bold, italic, strike, code and ordinary links become runs; every other construct (wiki links, dates, tags, attachments) stays as written. */
    fun parse(md: String): Parsed {
        val sb = StringBuilder(); val map = ArrayList<Int>(); val runs = ArrayList<Run>()
        walk(md, 0, sb, map, runs)
        map += md.length
        return Parsed(sb.toString(), norm(runs, sb.length), map.toIntArray())
    }

    private fun walk(s: String, base: Int, sb: StringBuilder, map: MutableList<Int>, runs: MutableList<Run>) {
        var at = 0
        fun raw(a: Int, b: Int) { for (i in a until b) { sb.append(s[i]); map += base + i } }
        for (m in MdInline.TOKEN.findAll(s)) {
            raw(at, m.range.first); at = m.range.last + 1
            val g = m.groups
            val from = sb.length
            fun inner(group: Int, kind: Kind, url: String = "") {
                val gr = g[group]!!
                walk(gr.value, base + gr.range.first, sb, map, runs)
                runs += Run(from, sb.length, kind, url)
            }
            when {
                g[2] != null -> { val gr = g[2]!!; for (k in gr.value.indices) { sb.append(gr.value[k]); map += base + gr.range.first + k }; runs += Run(from, sb.length, Kind.Code) }
                g[6] != null -> inner(6, Kind.Bold)
                g[7] != null -> inner(7, Kind.Bold)
                g[8] != null -> inner(8, Kind.Strike)
                g[9] != null -> inner(9, Kind.Italic)
                g[10] != null -> inner(10, Kind.Italic)
                g[5] != null && !m.value.startsWith("!") && !g[5]!!.value.startsWith("att:") && g[4]!!.value.isNotBlank() -> inner(4, Kind.Link, g[5]!!.value)
                else -> raw(m.range.first, m.range.last + 1)
            }
        }
        raw(at, s.length)
    }

    // ---- Markdown out -------------------------------------------------------------------------------------------------------------

    /**
     * The canonical Markdown of an edited block: runs merged, blanks kept outside the marks, a run never crosses a line, bold outside italic
     * (`**_x_**`), `_` for italic unless a word character touches it (then `*`), a longer backtick fence when the code holds backticks.
     */
    fun serialise(s: Styled): Serial {
        val t = s.text; val runs = norm(s.runs, t.length)
        val sb = StringBuilder(); val map = IntArray(t.length + 1)
        fun visible(a: Int, b: Int) { for (i in a until b) { map[i] = sb.length; sb.append(t[i]) } }
        fun at(kind: Kind, i: Int) = runs.firstOrNull { it.kind == kind && it.start <= i && i < it.end }
        fun word(c: Char) = c.isLetterOrDigit() || c == '_'
        fun emit(a: Int, b: Int, k: Int) {
            if (b <= a) return
            if (k == ORDER.size) { visible(a, b); return }
            val kind = ORDER[k]
            var i = a
            while (i < b) {
                val run = at(kind, i)
                var j = i + 1
                while (j < b && at(kind, j) == run) j++
                if (run == null) { emit(i, j, k + 1); i = j; continue }
                var x = i; var y = j
                while (x < y && t[x].isWhitespace()) x++
                while (y > x && t[y - 1].isWhitespace()) y--
                if (x >= y) { emit(i, j, k + 1); i = j; continue }
                emit(i, x, k + 1)
                when (kind) {
                    Kind.Link -> { sb.append('['); emit(x, y, k + 1); sb.append("](").append(run.url).append(')') }
                    Kind.Bold -> { sb.append("**"); emit(x, y, k + 1); sb.append("**") }
                    Kind.Strike -> { sb.append("~~"); emit(x, y, k + 1); sb.append("~~") }
                    Kind.Italic -> {
                        val before = sb.lastOrNull()
                        val star = (before != null && word(before)) || (y < b && word(t[y]))
                        val m = if (star) "*" else "_"
                        sb.append(m); emit(x, y, k + 1); sb.append(m)
                    }
                    else -> {
                        val body = t.substring(x, y)
                        var longest = 0; var cur = 0
                        for (c in body) { if (c == '`') { cur++; longest = maxOf(longest, cur) } else cur = 0 }
                        val fence = "`".repeat(longest + 1)
                        sb.append(fence); visible(x, y); sb.append(fence)
                    }
                }
                emit(y, j, k + 1)
                i = j
            }
        }
        var ls = 0
        while (true) {
            val nl = t.indexOf('\n', ls)
            val le = if (nl < 0) t.length else nl
            emit(ls, le, 0)
            if (nl < 0) break
            map[nl] = sb.length; sb.append('\n')
            ls = nl + 1
        }
        map[t.length] = sb.length
        return Serial(sb.toString(), map)
    }
}
