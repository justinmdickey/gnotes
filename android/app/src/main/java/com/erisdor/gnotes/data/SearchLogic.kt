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
