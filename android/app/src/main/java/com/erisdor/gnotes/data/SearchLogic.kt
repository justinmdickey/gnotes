package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.SearchResult
import com.erisdor.gnotes.model.SnippetPart

object SearchLogic {
    /** Fewer than two characters is a keystroke, not a question: don't ask the server. */
    fun worthSearching(q: String) = q.trim().length >= 2

    /** Words search and meaning search can find the same note; show it once, words first. */
    fun merge(words: List<SearchResult>, meaning: List<SearchResult>): List<SearchResult> {
        val seen = HashSet<String>()
        return (words + meaning).filter { seen.add(it.note + "|" + (it.file ?: "")) }
    }

    /**
     * One list from the two searches, as the single search box shows it. Exact matches come first: a title equal to what was typed,
     * then a title that starts with it, then one that holds it; everything else keeps the server's order, keyword results before
     * results found by meaning, each note once.
     */
    fun combine(query: String, words: List<SearchResult>, meaning: List<SearchResult>): List<SearchResult> {
        val q = query.trim().lowercase()
        fun rank(r: SearchResult): Int {
            val t = r.title.trim().trimStart('#', ' ').lowercase()
            return when {
                q.isEmpty() -> 3
                t == q -> 0
                t.startsWith(q) -> 1
                t.contains(q) -> 2
                else -> 3
            }
        }
        val seen = HashSet<String>()
        val merged = (words + meaning).filter { seen.add(it.note) }
        return merged.withIndex().sortedWith(compareBy({ rank(it.value) }, { it.index })).map { it.value }
    }

    private val MARKUP = listOf(
        Regex("(?<![^\\s])[-*+]\\s\\[[ ]]\\s") to "\u2610 ",
        Regex("(?<![^\\s])[-*+]\\s\\[[xX]]\\s") to "\u2611 ",
        Regex("(?<![^\\s])[-*+]\\s") to "",
        Regex("(?<![^\\s])#{1,6}\\s") to "",
        Regex("(?<![^\\s])>\\s") to "",
        Regex("\\]\\([^)\\s]*\\)") to "",
        Regex("!?\\[(?=[^\\]\\n]*]\\()|\\[\\[|]]|\\*\\*|__|~~|`") to "",
    )

    /** [text] with its Markdown taken out (list marks, boxes become ☐/☑, headings, bold, code, links down to their words); [hits] move with it. */
    fun plain(text: String, hits: List<IntRange>): Pair<String, List<IntRange>> {
        val edits = ArrayList<Triple<Int, Int, String>>()
        for ((re, rep) in MARKUP) for (m in re.findAll(text)) {
            if (edits.none { it.first < m.range.last + 1 && m.range.first < it.second }) edits += Triple(m.range.first, m.range.last + 1, rep)
        }
        edits.sortBy { it.first }
        val sb = StringBuilder(); val map = IntArray(text.length + 1)
        var at = 0
        fun copyTo(end: Int) { while (at < end) { map[at] = sb.length; sb.append(text[at]); at++ } }
        for ((a, b, rep) in edits) { copyTo(a); for (i in a until b) map[i] = sb.length; sb.append(rep); at = b }
        copyTo(text.length); map[text.length] = sb.length
        return sb.toString() to hits.mapNotNull { h -> val x = map[h.first]; val y = map[(h.last + 1).coerceAtMost(text.length)]; if (y > x) x until y else null }
    }

    /** Where the first match of a search is in a note: [block] and the range in that block's own text. */
    data class Hit(val block: Int, val range: IntRange)

    /**
     * The first place in a note (its blocks' visible texts, in order) that a search found. The whole query as typed wins; when it does not
     * appear as written, the first block holding any of its words does, at the word that comes first in that block. Case is ignored.
     * Null when nothing in the note matches.
     */
    fun firstHit(blocks: List<String>, query: String): Hit? {
        val q = query.trim()
        if (q.isEmpty()) return null
        for ((i, t) in blocks.withIndex()) { val k = t.indexOf(q, ignoreCase = true); if (k >= 0) return Hit(i, k until k + q.length) }
        val words = q.split(Regex("\\s+")).filter { it.length >= 2 }.distinct()
        for ((i, t) in blocks.withIndex()) {
            val best = words.mapNotNull { w -> t.indexOf(w, ignoreCase = true).takeIf { it >= 0 }?.let { it until it + w.length } }.minByOrNull { it.first }
            if (best != null) return Hit(i, best)
        }
        return null
    }

    /** Snippet parts as plain text with hit ranges, for styling: `(text, ranges)`. */
    fun flatten(parts: List<SnippetPart>): Pair<String, List<IntRange>> {
        val sb = StringBuilder(); val hits = mutableListOf<IntRange>()
        for (p in parts) {
            if (p.hit && p.text.isNotEmpty()) hits += sb.length until sb.length + p.text.length
            sb.append(p.text)
        }
        return sb.toString() to hits
    }
}
