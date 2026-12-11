package com.erisdor.gnotes.data

import com.erisdor.gnotes.data.RichText.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossSelTest {
    private val note = "# Title\n\nFirst **bold** paragraph.\n\n- one\n- two\n\nLast line here"
    private fun doc(s: String = note) = BlockDoc.parse(s)

    @Test fun selectAllCoversTheWholeNote() {
        val d = doc()
        val (a, b) = CrossSel.all(d)!!
        assertEquals(SelPos(0, 0), a)
        assertEquals(SelPos(d.blocks.lastIndex, "Last line here".length), b)
        assertEquals("Title\n\nFirst bold paragraph.\n\none\ntwo\n\nLast line here", CrossSel.text(d, a, b))
        assertEquals(note, CrossSel.markdown(d, a, b))
    }

    @Test fun anEmptyNoteHasNothingToSelect() {
        assertNull(CrossSel.all(doc("")))
    }

    @Test fun copiedTextAcrossBlocksIsClean() {
        val d = doc()
        // From "paragraph." in block 1 ("First bold " is 11 visible characters) to "tw" in the second list item.
        val t = CrossSel.text(d, SelPos(1, 11), SelPos(3, 2))
        assertEquals("paragraph.\n\none\ntw", t)
    }

    @Test fun plainParagraphsCopyAsCleanTextAndStructureAsMarkdown() {
        val d = doc("Some **bold** words\n\nand more")
        assertEquals("bold words\n\nand", CrossSel.clip(d, SelPos(0, 5), SelPos(1, 3)))
        val e = doc()
        val md = CrossSel.clip(e, SelPos(1, 11), SelPos(3, 3))
        assertEquals("paragraph.\n\n- one\n- two", md)
    }

    @Test fun markdownKeepsMarksOfPartialBlocks() {
        val d = doc()
        assertEquals("**bold** paragraph.", CrossSel.markdown(d, SelPos(1, 6), SelPos(1, 21)))
    }

    @Test fun deletingAcrossBlocksJoinsTheEnds() {
        val d = doc()
        // from after "First " in block 1 to after "Last " in the last block
        val last = d.blocks.lastIndex
        val op = CrossSel.replace(d, SelPos(1, 6), SelPos(last, 5))!!
        assertEquals("# Title\n\nFirst line here", op.doc.markdown())
        assertEquals(2, op.doc.blocks.size)
        assertEquals(d.blocks[1].id, op.focus)
        assertEquals(6, op.caret)
    }

    @Test fun deleteKeepsTheFirstBlocksKindAndStyles() {
        val d = doc("Say **hello world** now\n\nbye")
        val op = CrossSel.replace(d, SelPos(0, 9), SelPos(1, 0))!!
        assertEquals("Say **hello**bye", op.doc.markdown())
    }

    @Test fun whenNothingOfTheFirstBlockIsLeftTheLastBlocksKindWins() {
        val d = doc("# Head\n\n- item\n- other")
        val op = CrossSel.replace(d, SelPos(0, 0), SelPos(1, 2))!!
        assertEquals("- em\n- other", op.doc.markdown())
        assertEquals(BKind.Bullet, op.doc.blocks[0].kind)
    }

    @Test fun deletingEverythingLeavesOneEmptyParagraph() {
        val d = doc()
        val (a, b) = CrossSel.all(d)!!
        val op = CrossSel.replace(d, a, b)!!
        assertEquals("", op.doc.markdown())
        assertEquals(1, op.doc.blocks.size)
        assertEquals(BKind.Paragraph, op.doc.blocks[0].kind)
    }

    @Test fun untouchedBlocksKeepTheirSourceByteForByte() {
        val src = "Intro\n\nSpaced   out   words\n\n| a | b |\n|---|---|\n| 1 | 2 |\n\nTail  text\n\nEnd"
        val d = doc(src)
        val last = d.blocks.lastIndex
        val op = CrossSel.replace(d, SelPos(last - 1, 2), SelPos(last, 1))!!
        assertEquals("Intro\n\nSpaced   out   words\n\n| a | b |\n|---|---|\n| 1 | 2 |\n\nTand", op.doc.markdown())
    }

    @Test fun aTableInsideTheRangeIsRemovedWhole() {
        val d = doc("One\n\n| a | b |\n|---|---|\n| 1 | 2 |\n\nTwo")
        val op = CrossSel.replace(d, SelPos(0, 1), SelPos(2, 1))!!
        assertEquals("Owo", op.doc.markdown())
    }

    @Test fun typingOverASelectionReplacesIt() {
        val d = doc("alpha\n\nbeta")
        val op = CrossSel.replace(d, SelPos(0, 2), SelPos(1, 2), "X")!!
        assertEquals("alXta", op.doc.markdown())
        assertEquals(3, op.caret)
    }

    @Test fun pastingLinesMakesParagraphs() {
        val d = doc("alpha\n\nbeta")
        val op = CrossSel.replace(d, SelPos(0, 2), SelPos(1, 2), "1\n2\n3")!!
        assertEquals("al1\n\n2\n\n3ta", op.doc.markdown())
        assertEquals(op.doc.blocks.last().id, op.focus)
        assertEquals(1, op.caret)
    }

    @Test fun anEmptySelectionDeletesNothing() {
        assertNull(CrossSel.replace(doc(), SelPos(1, 3), SelPos(1, 3)))
    }

    @Test fun boldOverSeveralBlocksTogglesTheWholeRange() {
        val d = doc("one two\n\nthree four")
        val on = CrossSel.toggle(d, SelPos(0, 4), SelPos(1, 5), Kind.Bold)
        assertEquals("one **two**\n\n**three** four", on.markdown())
        assertTrue(CrossSel.covers(on, SelPos(0, 4), SelPos(1, 5), Kind.Bold))
        val off = CrossSel.toggle(on, SelPos(0, 4), SelPos(1, 5), Kind.Bold)
        assertEquals("one two\n\nthree four", off.markdown())
    }

    @Test fun boldWhenOnlySomeIsBoldMakesAllBold() {
        val d = doc("**one** two\n\nthree")
        val on = CrossSel.toggle(d, SelPos(0, 0), SelPos(1, 5), Kind.Bold)
        assertEquals("**one two**\n\n**three**", on.markdown())
    }

    @Test fun toggleLeavesUntouchedBlocksAlone() {
        val d = doc("a\n\nodd   spaced\n\nb")
        val on = CrossSel.toggle(d, SelPos(0, 0), SelPos(0, 1), Kind.Bold)
        assertEquals("**a**\n\nodd   spaced\n\nb", on.markdown())
        assertNotNull(on)
    }

    // ---- paste: several lines are read as Markdown -------------------------------------------------------------------------------

    private val mixed = "- milk\n- eggs\n\n| a | b |\n|---|---|\n| 1 | 2 |"

    @Test fun aSingleLinePasteStaysPlainText() {
        val d = doc("alpha beta")
        val op = CrossSel.paste(d, SelPos(0, 5), SelPos(0, 5), "- milk")!!
        assertEquals("alpha- milk beta", op.doc.markdown())
        assertEquals(1, op.doc.blocks.size)
        assertEquals(BKind.Paragraph, op.doc.blocks[0].kind)
    }

    @Test fun pastedListAndTableBecomeBlocksAtTheCaret() {
        val d = doc("before\n\nafter")
        val op = CrossSel.paste(d, SelPos(0, 6), SelPos(0, 6), mixed)!!
        assertEquals(listOf(BKind.Paragraph, BKind.Bullet, BKind.Bullet, BKind.Table, BKind.Paragraph), op.doc.blocks.map { it.kind })
        assertEquals("before\n\n- milk\n- eggs\n\n| a | b |\n|---|---|\n| 1 | 2 |\n\nafter", op.doc.markdown())
        // The pasted table keeps its exact source and the caret lands after the pasted text (in a new line under the table).
        assertEquals("| a | b |\n|---|---|\n| 1 | 2 |", op.doc.blocks[3].body)
        assertEquals(4, op.doc.indexOf(op.focus))
        assertEquals("after", op.doc.blocks[4].body)
        assertEquals(0, op.caret)
        // With nothing after the table, the caret gets an empty line of its own.
        val end = CrossSel.paste(doc("before"), SelPos(0, 6), SelPos(0, 6), mixed)!!
        assertEquals(BKind.Paragraph, end.doc.blocks.last().kind)
        assertEquals(end.doc.blocks.last().id, end.focus)
    }

    @Test fun pasteIntoAnEmptyParagraphReplacesIt() {
        val d = doc("# T\n\nx")
        val e = CrossSel.paste(d, SelPos(1, 1), SelPos(1, 1), "- a\n- [ ] b\n## h")!!   // after "x"
        assertEquals(listOf(BKind.Heading, BKind.Paragraph, BKind.Bullet, BKind.Task, BKind.Heading), e.doc.blocks.map { it.kind })
        val empty = BlockDoc(listOf(BlockDoc.newBlock(BKind.Paragraph, "", "", "")))
        val op = CrossSel.paste(empty, SelPos(0, 0), SelPos(0, 0), "- one\n- two")!!
        assertEquals("- one\n- two", op.doc.markdown())
        assertEquals(listOf(BKind.Bullet, BKind.Bullet), op.doc.blocks.map { it.kind })
        assertEquals(op.doc.blocks[1].id, op.focus)
        assertEquals(3, op.caret)
    }

    @Test fun aPlainFirstLineCarriesOnTheParagraphAndTheRestOfItFollowsTheLastLine() {
        val d = doc("Hello world")
        val op = CrossSel.paste(d, SelPos(0, 6), SelPos(0, 6), "dear\n- milk\ntail")!!
        assertEquals(listOf(BKind.Paragraph, BKind.Bullet, BKind.Paragraph), op.doc.blocks.map { it.kind })
        assertEquals("Hello dear\n\n- milk\n\ntailworld", op.doc.markdown())
        assertEquals(op.doc.blocks[2].id, op.focus)
        assertEquals(4, op.caret)
    }

    @Test fun pastedPlainLinesEachBecomeAParagraph() {
        val op = CrossSel.paste(doc("x"), SelPos(0, 1), SelPos(0, 1), "one\ntwo\nthree")!!
        assertEquals("xone\n\ntwo\n\nthree", op.doc.markdown())
        assertEquals(3, op.doc.blocks.size)
    }

    @Test fun pasteOverASelectionAcrossBlocksReplacesIt() {
        val d = doc("# Title\n\nFirst paragraph.\n\nLast line")
        val op = CrossSel.paste(d, SelPos(1, 5), SelPos(2, 5), mixed)!!
        assertEquals("# Title\n\nFirst\n\n- milk\n- eggs\n\n| a | b |\n|---|---|\n| 1 | 2 |\n\nline", op.doc.markdown())
        assertTrue(op.doc.blocks.any { it.kind == BKind.Table })
    }

    @Test fun pasteKeepsUntouchedBlocksByteForByte() {
        val s = "#   Spaced  \n\n   *   odd bullet\n\ntext\n"
        val d = doc(s)
        val op = CrossSel.paste(d, SelPos(2, 4), SelPos(2, 4), "- a\n- b")!!
        assertTrue(op.doc.markdown().startsWith("#   Spaced  \n\n   *   odd bullet\n\ntext"))
    }

    @Test fun enterIsNotAPasteButSeveralLinesAre() {
        assertEquals(false, CrossSel.isPaste("\n"))
        assertEquals(false, CrossSel.isPaste("milk\n"))
        assertEquals(true, CrossSel.isPaste("- a\n- b"))
        assertEquals(true, CrossSel.isPaste("a\n\nb\n"))
    }
}
