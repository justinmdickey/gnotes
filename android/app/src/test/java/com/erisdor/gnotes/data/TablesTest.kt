package com.erisdor.gnotes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** The native table block: GFM in, cells out, edits, and the same bytes back (`data/Tables.kt`; the web's `tables.ts` writes the same shape). */
class TablesTest {
    private val t = "| Name | Qty |\n| --- | --- |\n| Apple | 3 |\n| Pear | 12 |"
    private fun g(src: String = t) = Tables.parse(src)!!

    @Test fun parsesHeaderDelimiterAndRows() {
        val x = g()
        assertEquals(listOf("Name", "Qty"), x.header)
        assertEquals(listOf("---", "---"), x.delim)
        assertEquals(listOf(listOf("Apple", "3"), listOf("Pear", "12")), x.rows)
    }

    @Test fun notATableWithoutADelimiterRow() {
        assertNull(Tables.parse("| a | b |\n| c | d |"))
        assertNull(Tables.parse("| a | b |"))
        assertNull(Tables.parse("| a | b |\n| --- |"))
    }

    @Test fun anUnchangedTableWritesBackItsExactBytes() {
        val odd = listOf(
            t, Tables.STARTER,
            "a | b\n--|--\n1 | 2",                                 // no outer pipes
            "|a|b|\n|:-:|--:|\n|1|2|\n|3|",                         // tight, aligned, a short row
            "| Wide  column | x |\n|:--------|---:|\n| 1   |   2 |",// padded the way people align by hand
            "| a \\| b | c |\n| --- | --- |\n| x \\| y | z |",       // escaped pipes
        )
        for (s in odd) assertEquals(s, Tables.write(g(s), s))
    }

    @Test fun editingACellLeavesTheOtherLinesAsTheyWere() {
        val s = "|a|b|\n|:-:|--:|\n|1|2|\n|3|4|"
        val out = Tables.write(Tables.setCell(g(s), 1, 0, "x"), s)
        assertEquals("|a|b|\n|:-:|--:|\n|1|2|\n| x | 4 |", out)
    }

    @Test fun editingAndRevertingGivesTheOriginalBack() {
        val s = "|a|b|\n|---|---|\n|1|2|"
        val edited = Tables.setCell(g(s), 0, 1, "9")
        val back = Tables.setCell(edited, 0, 1, "2")
        assertEquals(s, Tables.write(back, s))
    }

    @Test fun writesTheWebsShape() {
        val x = Tables.insertRow(g(Tables.STARTER), 2)
        assertEquals("| Column 1 | Column 2 | Column 3 |\n| --- | --- | --- |\n|  |  |  |\n|  |  |  |\n|  |  |  |", Tables.write(x, Tables.STARTER))
        assertEquals("| A | B |\n| --- | --- |\n| 1 |  |", Tables.write(Tables.Grid(listOf("A", "B"), listOf("---", "---"), listOf(listOf("1", ""))), null))
    }

    @Test fun pipesInACellAreEscapedAndComeBack() {
        val x = Tables.setCell(g(), 0, 0, "a | b")
        val md = Tables.write(x, t)
        assertEquals("| Name | Qty |\n| --- | --- |\n| a \\| b | 3 |\n| Pear | 12 |", md)
        assertEquals("a | b", g(md).rows[0][0])
        assertEquals(2, g(md).cols)
        assertEquals("x \\| y", Tables.escape("x | y"))
        assertEquals("x \\| y", Tables.escape("x \\| y"))
        assertEquals("a b", Tables.escape(" a\nb "))
    }

    @Test fun insertRowAboveAndBelow() {
        assertEquals(listOf(listOf("", ""), listOf("Apple", "3"), listOf("Pear", "12")), Tables.insertRow(g(), 0).rows)
        assertEquals(listOf(listOf("Apple", "3"), listOf("", ""), listOf("Pear", "12")), Tables.insertRow(g(), 1).rows)
        assertEquals(listOf(listOf("Apple", "3"), listOf("Pear", "12"), listOf("", "")), Tables.insertRow(g(), 99).rows)
    }

    @Test fun deleteRow() {
        assertEquals(listOf(listOf("Pear", "12")), Tables.deleteRow(g(), 0).rows)
        assertEquals(g(), Tables.deleteRow(g(), 5))
        assertEquals(emptyList<List<String>>(), Tables.deleteRow(Tables.deleteRow(g(), 0), 0).rows)
    }

    @Test fun insertColumnLeftAndRightKeepsAlignmentOfTheOthers() {
        val s = "| a | b |\n|:---:| ---:|\n| 1 | 2 |"
        val l = Tables.insertColumn(g(s), 0)
        assertEquals(listOf("", "a", "b"), l.header)
        assertEquals(listOf("---", ":---:", "---:"), l.delim)
        assertEquals(listOf("", "1", "2"), l.rows[0])
        val r = Tables.insertColumn(g(s), 2)
        assertEquals(listOf("a", "b", ""), r.header)
        assertEquals(listOf(":---:", "---:", "---"), r.delim)
        assertEquals("|  | a | b |\n| --- | :---: | ---: |\n|  | 1 | 2 |", Tables.write(l, null))
    }

    @Test fun deleteColumnKeepsTheLastOne() {
        val s = "| a | b | c |\n| :-- | :-: | --: |\n| 1 | 2 | 3 |"
        val x = Tables.deleteColumn(g(s), 1)
        assertEquals(listOf("a", "c"), x.header); assertEquals(listOf(":--", "--:"), x.delim); assertEquals(listOf("1", "3"), x.rows[0])
        val one = Tables.deleteColumn(Tables.deleteColumn(x, 0), 0)
        assertEquals(listOf("c"), one.header)
        assertEquals(one, Tables.deleteColumn(one, 0))
    }

    @Test fun alignmentMarkersSurviveEdits() {
        val s = "| a | b | c |\n|:--|:-:|--:|\n| 1 | 2 | 3 |"
        val out = Tables.write(Tables.setCell(g(s), 0, 2, "z"), s)
        assertEquals("| a | b | c |\n|:--|:-:|--:|\n| 1 | 2 | z |", out)
        assertEquals(listOf("start", "center", "end"), (0..2).map { Tables.align(g(s), it) })
    }

    @Test fun shortAndLongRowsAreFilledOrCut() {
        val x = g("| a | b |\n| --- | --- |\n| 1 |\n| 1 | 2 | 3 |")
        assertEquals(listOf(listOf("1", ""), listOf("1", "2")), x.rows)
    }

    @Test fun anEditedTableIsStillATableTheReadingViewParses() {
        var x = g()
        x = Tables.insertColumn(x, 1); x = Tables.insertRow(x, 0); x = Tables.setCell(x, -1, 1, "Price | each"); x = Tables.setCell(x, 0, 0, "Fig")
        val md = Tables.write(x, t)
        val b = MarkdownDoc.parse(md).single() as MdBlock.Table
        assertEquals(listOf("Name", "Price | each", "Qty"), b.header)
        assertEquals(listOf("Fig", "", ""), b.rows[0])
        assertNotNull(Tables.parse(md))
    }

    @Test fun theTableBlockRoundTripsInANote() {
        val note = "# Shopping\n\n$t\n\nafter"
        val d = BlockDoc.parse(note)
        val i = d.blocks.indexOfFirst { it.kind == BKind.Table }
        assertEquals(note, d.markdown())
        val edited = d.setTable(i, Tables.write(Tables.setCell(g(), 1, 1, "13"), t))
        assertEquals("# Shopping\n\n| Name | Qty |\n| --- | --- |\n| Apple | 3 |\n| Pear | 13 |\n\nafter", edited.markdown())
        // Setting it back to its own text gives the original bytes again.
        assertEquals(note, edited.setTable(i, t).markdown())
    }

    @Test fun deletingTheTableBlock() {
        val d = BlockDoc.parse("a\n\n$t\n\nb")
        val i = d.blocks.indexOfFirst { it.kind == BKind.Table }
        assertEquals(listOf(BKind.Paragraph, BKind.Paragraph), d.deleteBlock(i).doc.blocks.map { it.kind })
        val only = BlockDoc.parse(t)
        assertEquals(listOf(BKind.Paragraph), only.deleteBlock(0).doc.blocks.map { it.kind })
    }
}
