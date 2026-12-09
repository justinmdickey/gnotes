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
