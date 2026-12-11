package com.erisdor.gnotes.data

/**
 * A kanban board kept as plain Markdown in a ```kanban fenced block, a port of the web app's `kanban.ts`: each `## Name` starts a column and each
 * `- text` (or `- [ ] text`) under it is a card. Everything here works on the block's own source (fence lines included) and every edit is the
 * smallest change to that text, the same one the web makes, so the same edit gives the same bytes on both. Lines that are not a column or a card
 * stay in the text and are not drawn.
 */
object Kanban {
    data class Card(
        /** The card's whole line, as offsets in the block source. */
        val from: Int, val to: Int, val textFrom: Int, val text: String,
        /** null for a plain card; for a task, whether it is done. */
        val done: Boolean?,
        /** Where the task's `x` or space sits. */
        val mark: Int,
    )

    data class Column(val title: String, val titleFrom: Int, val cards: List<Card>, /** End of the last card, or of the heading. */ val end: Int)

    data class Board(val from: Int, val to: Int, /** Start of the closing fence's line; null while the fence is still open. */ val close: Int?, val columns: List<Column>)

    private val OPEN = Regex("^\\s{0,3}(`{3,}|~{3,})\\s*kanban\\s*$")
    private val CLOSE = Regex("^\\s{0,3}(`{3,}|~{3,})\\s*$")
    private val HEADING = Regex("^(\\s{0,3}##(?:[ \\t]+|$))(.*)$")
    private val CARD = Regex("^(\\s*[-*+](?:[ \\t]+|$))(\\[([ xX])](?:[ \\t]+|$))?(.*)$")

    /** True when the first line of [src] opens a kanban fence. */
    fun isBoard(src: String) = OPEN.matches(src.substringBefore('\n'))

    private class Line(val text: String, val from: Int)

    private fun lines(src: String): List<Line> {
        var at = 0
        return src.split("\n").map { t -> Line(t, at).also { at += t.length + 1 } }
    }

    fun parse(src: String): Board {
        val lines = lines(src)
        val last = lines.last()
        val closed = lines.size > 1 && CLOSE.matches(last.text)
        val cols = ArrayList<Column>()
        val cards = ArrayList<MutableList<Card>>()
        val ends = ArrayList<Int>()
        for (line in lines.subList(1, if (closed) lines.size - 1 else lines.size)) {
            val h = HEADING.matchEntire(line.text)
            if (h != null) {
                cols += Column(h.groupValues[2], line.from + h.groupValues[1].length, emptyList(), line.from + line.text.length)
                cards.add(ArrayList()); ends.add(line.from + line.text.length)
                continue
            }
            val c = CARD.matchEntire(line.text)
            // Cards before the first column, and any other lines, stay in the text but are not drawn.
            if (c == null || cols.isEmpty()) continue
            val box = c.groups[2]?.value
            val textFrom = line.from + c.groupValues[1].length + (box?.length ?: 0)
            val to = line.from + line.text.length
            cards.last().add(Card(line.from, to, textFrom, c.groupValues[4], if (box != null) c.groupValues[3] != " " else null, line.from + c.groupValues[1].length + 1))
            ends[ends.lastIndex] = to
        }
        return Board(0, last.from + last.text.length, if (closed) last.from else null, cols.mapIndexed { i, c -> c.copy(cards = cards[i], end = ends[i]) })
    }

    private fun splice(src: String, from: Int, to: Int, insert: String) = src.substring(0, from) + insert + src.substring(to)

    /** Text written where a card's or title's text starts, with a space after a bare `-` or `##`. */
    private fun textAt(src: String, pos: Int, old: String, text: String): String {
        var t = text
        if (old.isEmpty() && t.isNotEmpty() && !src[pos - 1].isWhitespace()) t = " $t"
        return splice(src, pos, pos + old.length, t)
    }

    /** Replaces card [card] of column [col]'s text. */
    fun setCard(src: String, col: Int, card: Int, text: String): String {
        val c = parse(src).columns.getOrNull(col)?.cards?.getOrNull(card) ?: return src
        return textAt(src, c.textFrom, c.text, text)
    }

    fun setTitle(src: String, col: Int, text: String): String {
        val c = parse(src).columns.getOrNull(col) ?: return src
        return textAt(src, c.titleFrom, c.title, text)
    }

    data class Added(val src: String, val index: Int)

    /** Adds an empty card after card [after] (-1: at the column's end); [Added.index] is where it landed. */
    fun addCard(src: String, col: Int, after: Int = -1): Added {
        val column = parse(src).columns.getOrNull(col) ?: return Added(src, -1)
        val prev = if (after < 0) column.cards.lastOrNull() else column.cards.getOrNull(after)
        val index = if (after < 0) column.cards.size else after + 1
        val at = if (after < 0) column.end else prev!!.to
        return Added(splice(src, at, at, if (prev?.done != null) "\n- [ ] " else "\n- "), index)
    }

    fun deleteCard(src: String, col: Int, card: Int): String {
        val c = parse(src).columns.getOrNull(col)?.cards?.getOrNull(card) ?: return src
        return splice(src, c.from - 1, c.to, "")
    }

    fun toggle(src: String, col: Int, card: Int): String {
        val c = parse(src).columns.getOrNull(col)?.cards?.getOrNull(card) ?: return src
        val done = c.done ?: return src
        return splice(src, c.mark, c.mark + 1, if (done) " " else "x")
    }

    /** Adds a column named "New column" at the end; the result's column count minus one is its index. */
    fun addColumn(src: String): String {
        val board = parse(src)
        val at: Int
        val insert: String
        if (board.close == null) {
            at = board.to
            insert = "\n\n## New column"
        } else {
            at = board.close
            val prev = lines(src).last { it.from < at }
            insert = "${if (prev.text.isNotEmpty() && prev.from != board.from) "\n" else ""}## New column\n"
        }
        return splice(src, at, at, insert)
    }

    /** Moves card's line to sit before card [before] of column [toCol] (or at its end). */
    fun moveCard(src: String, fromCol: Int, card: Int, toCol: Int, before: Int): String {
        val board = parse(src)
        val c = board.columns.getOrNull(fromCol)?.cards?.getOrNull(card) ?: return src
        val column = board.columns.getOrNull(toCol) ?: return src
        if (fromCol == toCol && (before == card || before == card + 1)) return src
        val line = src.substring(c.from, c.to)
        val next = column.cards.getOrNull(before)
        val removal = Triple(c.from - 1, c.to, "")
        val insertion = if (next != null) Triple(next.from, next.from, "$line\n") else Triple(column.end, column.end, "\n$line")
        // Apply the later change first so the earlier offsets stay valid.
        var out = src
        for ((f, t, s) in listOf(removal, insertion).sortedByDescending { it.first }) out = splice(out, f, t, s)
        return out
    }
}
