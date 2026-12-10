package com.erisdor.gnotes.data

import kotlin.math.min

/**
 * Text arithmetic for the editor: a three-way merge (so typing made while a save was in flight is laid on top of what the server
 * merged in from other writers) and a cursor mapper (so the caret stays on the same word when the text changes underneath it).
 * Pure Kotlin, character based, no Android.
 */
object TextMerge {
    /** One change from a base text: characters [start, end) of the base were replaced by [text]. */
    data class Hunk(val start: Int, val end: Int, val text: String)

    /** Above this many edits between two texts the diff gives up on precision and reports one big replacement. */
    private const val MAX_EDITS = 1500

    /** The changes that turn [a] into [b], in order, never overlapping. A common prefix and suffix are trimmed first. */
    fun hunks(a: String, b: String): List<Hunk> {
        if (a == b) return emptyList()
        var p = 0
        val lim = min(a.length, b.length)
        while (p < lim && a[p] == b[p]) p++
        var s = 0
        while (s < lim - p && a[a.length - 1 - s] == b[b.length - 1 - s]) s++
        val ma = a.substring(p, a.length - s)
        val mb = b.substring(p, b.length - s)
        val whole = listOf(Hunk(p, p + ma.length, mb))
        if (ma.isEmpty() || mb.isEmpty()) return whole
        val flags = myers(ma, mb) ?: return whole
        val (delA, insB) = flags
        val out = ArrayList<Hunk>()
        var i = 0
        var j = 0
        while (i < ma.length || j < mb.length) {
            val flagged = (i < ma.length && delA[i]) || (j < mb.length && insB[j])
            if (!flagged) { i++; j++; continue }
            val si = i
            val sb = StringBuilder()
            while ((i < ma.length && delA[i]) || (j < mb.length && insB[j])) {
                if (i < ma.length && delA[i]) i++
                if (j < mb.length && insB[j]) { sb.append(mb[j]); j++ }
            }
            out += Hunk(p + si, p + i, sb.toString())
        }
        return out
    }

    /** Myers' O(ND) diff: which characters of [a] are deleted and which of [b] are inserted. Null when the texts differ too much. */
    private fun myers(a: String, b: String): Pair<BooleanArray, BooleanArray>? {
        val n = a.length
        val m = b.length
        val max = min(n + m, MAX_EDITS)
        val off = max + 1
        var v = IntArray(2 * max + 3)
        val trace = ArrayList<IntArray>()
        var found = -1
        search@ for (d in 0..max) {
            trace.add(v.copyOf())
            var k = -d
            while (k <= d) {
                var x = if (k == -d || (k != d && v[off + k - 1] < v[off + k + 1])) v[off + k + 1] else v[off + k - 1] + 1
                var y = x - k
                while (x < n && y < m && a[x] == b[y]) { x++; y++ }
                v[off + k] = x
                if (x >= n && y >= m) { found = d; break@search }
                k += 2
            }
        }
        if (found < 0) return null
        val delA = BooleanArray(n)
        val insB = BooleanArray(m)
        var x = n
        var y = m
        for (d in found downTo 1) {
            val vp = trace[d]
            val k = x - y
            val prevK = if (k == -d || (k != d && vp[off + k - 1] < vp[off + k + 1])) k + 1 else k - 1
            val px = vp[off + prevK]
            val py = px - prevK
            while (x > px && y > py) { x--; y-- }
            if (x == px) { insB[py] = true } else { delA[px] = true }
            x = px
            y = py
        }
        return delA to insB
    }

    /**
     * Three-way merge: [base] is the text both sides started from, [local] is what this device made of it, [remote] what the
     * server made of it (other writers' edits). Changes in different places are both kept. Where both sides changed the same
     * spot, both sides' new text is kept (remote first) and the old text is gone, so nothing anybody typed is lost.
     */
    fun merge(base: String, local: String, remote: String): String {
        if (local == base) return remote
        if (remote == base || remote == local) return local
        data class Tagged(val h: Hunk, val mine: Boolean)
        val all = (hunks(base, local).map { Tagged(it, true) } + hunks(base, remote).map { Tagged(it, false) })
            .sortedWith(compareBy({ it.h.start }, { it.h.end }))
        val out = StringBuilder()
        var pos = 0
        var i = 0
        while (i < all.size) {
            val first = all[i]
            var s = first.h.start
            var e = first.h.end
            val cluster = arrayListOf(first)
            i++
            while (i < all.size && (all[i].h.start < e || all[i].h.start == s)) {
                cluster += all[i]; e = maxOf(e, all[i].h.end); i++
            }
            out.append(base, pos, s)
            if (cluster.all { it.mine == first.mine }) {
                // One side only: apply its hunks (they never overlap each other) with the untouched text between them.
                var at = s
                for (c in cluster) { out.append(base, at, c.h.start); out.append(c.h.text); at = c.h.end }
            } else {
                val seen = HashSet<Hunk>()
                for (c in cluster.filter { !it.mine }) if (seen.add(c.h)) out.append(c.h.text)
                for (c in cluster.filter { it.mine }) if (seen.add(c.h)) out.append(c.h.text)
            }
            pos = e
        }
        out.append(base, pos, base.length)
        return out.toString()
    }

    /** Where a caret at [offset] in [old] belongs in [new]: the same spot in the same word, whatever changed before it. */
    fun mapOffset(old: String, new: String, offset: Int): Int {
        val at = offset.coerceIn(0, old.length)
        var shift = 0
        for (h in hunks(old, new)) {
            if (h.start > at || (h.start == at && h.end == h.start)) break   // after the caret, or typed right at it: caret stays put
            if (h.end <= at) shift += h.text.length - (h.end - h.start)
            else return (h.start + shift + h.text.length).coerceIn(0, new.length)   // caret was inside text that got replaced
        }
        return (at + shift).coerceIn(0, new.length)
    }
}
