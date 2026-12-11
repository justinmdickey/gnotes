package com.erisdor.gnotes.data

/**
 * A GFM pipe table as a grid of cells, for the block editor's native table. Cell texts are the cells' inline Markdown with `\|` already turned
 * back into `|`; [delim] holds the delimiter row's cells as written (`---`, `:---:`, `--:`), so a column keeps its alignment through every edit.
 * Writing it back ([write]) follows `web/src/lib/tables.ts`: `| a | b |` with one space inside each pipe, an empty cell as two spaces, `| --- |`
 * under the header. A line whose cells did not change is written as it was, so editing one cell leaves the rest of the table's bytes alone and a
 * table nobody changed (or changed and changed back) is the same bytes it came from.
 */
object Tables {
    data class Grid(val header: List<String>, val delim: List<String>, val rows: List<List<String>>) {
        val cols get() = header.size
    }

    const val STARTER = "| Column 1 | Column 2 | Column 3 |\n| --- | --- | --- |\n|  |  |  |\n|  |  |  |"

    /** Splits one table line at its unescaped pipes (outer pipes optional) into trimmed cells, `\|` read as `|`. Same rules as [MarkdownDoc]. */
    fun cells(line: String): List<String> = MarkdownDoc.cells(line)

    private fun pad(row: List<String>, n: Int) = List(n) { row.getOrElse(it) { "" } }

    /** The grid in the table source [src], or null when it is not a table (no delimiter row). Short rows are filled out, long ones cut. */
    fun parse(src: String): Grid? {
        val lines = src.split("\n")
        if (lines.size < 2) return null
        val header = cells(lines[0])
        if (header.isEmpty()) return null
        val delim = cells(lines[1])
        if (delim.size != header.size || delim.any { !DELIM.matches(it) }) return null
        return Grid(header, delim, lines.drop(2).filter { it.isNotBlank() }.map { pad(cells(it), header.size) })
    }

    private val DELIM = Regex(":?-+:?")

    fun escape(text: String) = text.trim().replace(Regex("\\\\?\\|"), "\\\\|").replace("\n", " ")

    private fun line(cells: List<String>) = "| " + cells.joinToString(" | ") { escape(it) } + " |"

    /** The Markdown of [g]; a line whose cells equal a line of [original] (the table as it was read) comes out exactly as that line. */
    fun write(g: Grid, original: String? = null): String {
        // Keyed by the cells, with a mark for the delimiter row so a header that looks like one is never confused with it.
        fun key(c: List<String>, delimiter: Boolean) = pad(c, g.cols).map { it.trim() } + (if (delimiter) listOf("\u0001") else emptyList())
        val kept = HashMap<List<String>, String>()
        original?.split("\n")?.forEachIndexed { i, l -> kept.putIfAbsent(key(cells(l), i == 1), l) }
        fun out(c: List<String>, delimiter: Boolean = false) =
            kept[key(c, delimiter)] ?: if (delimiter) "| " + c.joinToString(" | ") + " |" else line(pad(c, g.cols))
        return (listOf(out(g.header), out(g.delim, true)) + g.rows.map { out(it) }).joinToString("\n")
    }

    // ---- edits: pure functions on the grid ----------------------------------------------------------------------------------------

    /** Cell ([r], [c]) set to [text]; row -1 is the header. */
    fun setCell(g: Grid, r: Int, c: Int, text: String): Grid {
        if (c !in 0 until g.cols) return g
        fun put(row: List<String>) = row.toMutableList().also { it[c] = text }
        return if (r < 0) g.copy(header = put(g.header)) else if (r < g.rows.size) g.copy(rows = g.rows.toMutableList().also { it[r] = put(it[r]) }) else g
    }

    /** An empty body row inserted so that it becomes row [at] (0 = right under the header). */
    fun insertRow(g: Grid, at: Int): Grid =
        g.copy(rows = g.rows.toMutableList().also { it.add(at.coerceIn(0, it.size), List(g.cols) { "" }) })

    fun deleteRow(g: Grid, r: Int): Grid = if (r !in g.rows.indices) g else g.copy(rows = g.rows.filterIndexed { i, _ -> i != r })

    /** An empty column inserted so that it becomes column [at]. */
    fun insertColumn(g: Grid, at: Int): Grid {
        val k = at.coerceIn(0, g.cols)
        fun ins(row: List<String>, v: String) = row.toMutableList().also { it.add(k, v) }
        return Grid(ins(g.header, ""), ins(g.delim, "---"), g.rows.map { ins(it, "") })
    }

    /** Column [c] removed; the last column stays. */
    fun deleteColumn(g: Grid, c: Int): Grid {
        if (g.cols < 2 || c !in 0 until g.cols) return g
        fun del(row: List<String>) = row.filterIndexed { i, _ -> i != c }
        return Grid(del(g.header), del(g.delim), g.rows.map(::del))
    }

    /** 'start', 'center' or 'end' for column [c], from its delimiter cell. */
    fun align(g: Grid, c: Int): String { val d = g.delim.getOrElse(c) { "---" }; return if (d.startsWith(":") && d.endsWith(":")) "center" else if (d.endsWith(":")) "end" else "start" }
}
