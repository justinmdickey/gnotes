package com.erisdor.gnotes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class BlockMoveTest {
    private fun doc(s: String) = BlockDoc.parse(s)
    private fun move(s: String, idx: Int, before: Int) = doc(s).move(idx, before)?.doc?.markdown()

    @Test fun movingAParagraphDownKeepsEveryOtherBlockAsItWas() {
        val s = "# T\n\nfirst\n\nsecond\n\nthird\n"
        assertEquals("# T\n\nsecond\n\nfirst\n\nthird\n", move(s, 1, 3))
        assertEquals("# T\n\nsecond\n\nthird\n\nfirst\n", move(s, 1, 4))
    }

    @Test fun movingToTheTopAndFromTheTop() {
        val s = "one\n\ntwo\n\nthree"
        assertEquals("three\n\none\n\ntwo", move(s, 2, 0))
        assertEquals("two\n\nthree\n\none", move(s, 0, 3))
    }

    @Test fun droppingWhereItIsIsNothing() {
        val d = doc("a\n\nb\n\nc")
        assertNull(d.move(1, 1)); assertNull(d.move(1, 2)); assertNull(d.move(0, 0)); assertNull(d.move(2, 3))
        assertNull(d.move(5, 0)); assertNull(d.move(0, 9))
    }

    @Test fun aChecklistItemStaysInItsListWhenMovedWithinIt() {
        val s = "Todo\n\n- [ ] one\n- [x] two\n- [ ] three\n\nafter"
        assertEquals("Todo\n\n- [ ] one\n- [ ] three\n- [x] two\n\nafter", move(s, 2, 4))
        assertEquals("Todo\n\n- [ ] three\n- [ ] one\n- [x] two\n\nafter", move(s, 3, 1))
    }

    @Test fun theFirstItemLeavingTheListDoesNotGlueTheRestToTheParagraphAbove() {
        val s = "intro\n\n- a\n- b\n- c"
        // a goes to the end of the note, below c
        assertEquals("intro\n\n- b\n- c\n- a", move(s, 1, 4))
        // a goes in front of intro: the list keeps a blank line from the paragraph
        assertEquals("- a\n\nintro\n\n- b\n- c", move(s, 1, 0))
    }

    @Test fun anItemMovedOutOfTheMiddleOfAListLeavesTheListIntact() {
        val s = "- a\n- b\n- c\n\ntail"
        assertEquals("- a\n- c\n- b\n\ntail", move(s, 1, 3))
        // below the paragraph: the list closes up and the item stands alone after a blank line
        assertEquals("- a\n- c\n\ntail\n\n- b", move(s, 1, 4))
    }

    @Test fun aParentItemTravelsWithItsSubItems() {
        val s = "- a\n  - a1\n  - a2\n- b\n- c"
        val d = doc(s)
        assertEquals(3, d.groupEnd(0))
        assertEquals("- b\n- a\n  - a1\n  - a2\n- c", move(s, 0, 4))
        assertEquals("- a\n  - a1\n  - a2\n- c\n- b", move(s, 4, 3))
        assertEquals("- b\n- c\n- a\n  - a1\n  - a2", move(s, 0, 5))
        // a sub-item alone moves alone
        assertEquals("- a\n  - a2\n  - a1\n- b\n- c", move(s, 1, 3))
        // dropping a group inside itself is not a move
        assertNull(d.move(0, 2))
    }

    @Test fun aNestedItemDroppedBelowAParagraphComesUpToTheTopLevel() {
        assertEquals("- a\n\npara\n\n- a1\n", move("- a\n  - a1\n\npara\n", 1, 3))
    }

    @Test fun aNumberedListIsCountedAgain() {
        val s = "1. one\n2. two\n3. three"
        assertEquals("1. three\n2. one\n3. two", move(s, 2, 0))
        assertEquals("1. two\n2. three\n3. one", move(s, 0, 3))
    }

    @Test fun tablesPicturesAndCodeMoveWithTheirBytes() {
        val table = "| A | B |\n|---|:-:|\n| 1 | 2 |"
        val code = "```kotlin\nval x = 1\n\nval y = 2\n```"
        val pic = "![Photo](att:abc123)"
        val s = "intro\n\n$table\n\n$pic\n\n$code\n\nend"
        assertEquals("intro\n\n$pic\n\n$table\n\n$code\n\nend", move(s, 1, 3))
        assertEquals("$code\n\nintro\n\n$table\n\n$pic\n\nend", move(s, 3, 0))
        assertEquals("intro\n\n$table\n\n$code\n\nend\n\n$pic", move(s, 2, 5))
    }

    @Test fun theMovedTextOfOtherBlocksIsUntouchedEvenWithOddSpacing() {
        val s = "#   Spaced heading  \n\n\n   *   odd bullet\n\n>quote\n>  two\n\ntext with trailing  \n"
        val d = doc(s)
        val before = d.blocks.map { it.source() }
        val out = d.move(2, 0)!!.doc
        assertEquals(setOf(before[2]), setOf(out.blocks[0].source()))
        assertEquals(before[0], out.blocks[1].source()); assertEquals(before[1], out.blocks[2].source()); assertEquals(before[3], out.blocks[3].source())
        // and moving it back gives the same blocks again
        val back = out.move(0, 3)!!.doc
        assertEquals(before, back.blocks.map { it.source() })
    }

    @Test fun theLeadingBlankLinesOfTheNoteStayAtTheTop() {
        val s = "\n\none\n\ntwo\n"
        assertEquals("\n\ntwo\n\none\n", move(s, 0, 2))
    }

    @Test fun movesNeverChangeWhatTheBlocksAreOnReading() {
        val frags = listOf(
            "plain words", "another paragraph", "# Heading one", "## Heading two", "- bullet a", "- bullet b", "- [ ] task a", "- [x] task b",
            "> quoted text", "```js\nlet a = 1;\n```", "| A | B |\n| --- | --- |\n| 1 | 2 |", "---", "![Photo](att:abc)", "last words",
        )
        val rnd = Random(7)
        repeat(400) { round ->
            val n = 3 + rnd.nextInt(6)
            val pick = List(n) { frags[rnd.nextInt(frags.size)] }
            val note = buildString {
                pick.forEachIndexed { i, f ->
                    if (i > 0) append(if (isItem(pick[i - 1]) && isItem(f)) "\n" else "\n\n")
                    append(f)
                }
                append("\n")
            }
            val d = doc(note)
            if (d.markdown() != note) return@repeat
            val idx = rnd.nextInt(d.blocks.size); var before = rnd.nextInt(d.blocks.size + 1)
            val op = d.move(idx, before) ?: return@repeat
            val end = d.groupEnd(idx)
            val srcs = d.blocks.map { it.source() }
            val group = srcs.subList(idx, end)
            val rest = srcs.subList(0, idx) + srcs.subList(end, srcs.size)
            val at = if (before > idx) before - group.size else before
            val want = rest.subList(0, at) + group + rest.subList(at, rest.size)
            val read = doc(op.doc.markdown())
            assertEquals("round $round: $note move $idx->$before gave ${op.doc.markdown()}", want, read.blocks.map { it.source() })
            assertEquals(want, op.doc.blocks.map { it.source() })
            assertNotNull(op)
        }
    }

    private fun isItem(f: String) = f.startsWith("- ")
}
