package com.erisdor.gnotes.data

/**
 * Pure logic for "find in note" (Ctrl+F): case-insensitive match positions, label formatting,
 * index stepping with wrap, and finding the first match at or after a caret. No Android imports.
 */
object NoteFind {
    /**
     * Every non-overlapping, case-insensitive occurrence of [query] in [text],
     * as ranges of offsets into [text] (end inclusive). Empty query: none.
     */
    fun matches(text: String, query: String): List<IntRange> {
        if (query.isEmpty()) return emptyList()
        val result = mutableListOf<IntRange>()
        var i = 0
        while (i < text.length) {
            if (text.regionMatches(i, query, 0, query.length, ignoreCase = true)) {
                result.add(IntRange(i, i + query.length - 1))
                i += query.length
            } else {
                i++
            }
        }
        return result
    }

    /**
     * The label beside the bar: "No results" with no matches,
     * else "<index+1> of <count>". Empty query: "".
     */
    fun label(index: Int, count: Int, query: String): String {
        if (query.isEmpty()) return ""
        if (count == 0) return "No results"
        return "${index + 1} of $count"
    }

    /**
     * The index after stepping from [index] by [dir] (1 next, -1 previous),
     * wrapping round; 0 when [count] is 0.
     */
    fun step(index: Int, count: Int, dir: Int): Int {
        if (count == 0) return 0
        return ((index + dir) % count + count) % count
    }

    /**
     * The first match that starts at or after [caret], wrapping to 0;
     * -1 when there are none. Where a new query starts from.
     */
    fun first(matches: List<IntRange>, caret: Int): Int {
        if (matches.isEmpty()) return -1
        for (i in matches.indices) {
            if (matches[i].first >= caret) return i
        }
        return 0
    }
}
