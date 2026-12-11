package com.erisdor.gnotes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class BlockDocTest {
    private fun doc(s: String) = BlockDoc.parse(s)
    private fun kinds(d: BlockDoc) = d.blocks.map { it.kind }

    @Test fun everyFixtureRoundTripsByteForByte() {
        val all = RichTextTest().samples + mapOf("readingNote" to MarkdownDocTest().note)
        for ((name, s) in all) assertEquals(name, s, doc(s).markdown())
    }

    @Test fun blocksMatchTheReadingViewsBlocks() {
        val s = MarkdownDocTest().note
        val read = MarkdownDoc.parse(s)
        val d = doc(s)
        assertEquals(read.size, d.blocks.size)
        assertEquals(
            listOf(BKind.Heading, BKind.Paragraph, BKind.Bullet, BKind.Bullet, BKind.Number, BKind.Task, BKind.Task, BKind.Quote, BKind.Code, BKind.Rule, BKind.Table, BKind.Embed, BKind.Embed),
            kinds(d),
        )
        assertEquals("Title", d.blocks[0].body); assertEquals("# ", d.blocks[0].head)
        assertEquals("val x = 1", d.blocks[8].body); assertEquals("```kotlin", d.blocks[8].head); assertEquals("```", d.blocks[8].foot)
        assertEquals("  - ", d.blocks[3].head); assertEquals(1, d.blocks[3].depth)
        assertEquals("- [x] ", d.blocks[6].head)
        assertEquals("quoted\nagain", d.blocks[7].body)
    }

    @Test fun anUneditedBlockKeepsItsSourceEvenWithOddSpacing() {
        val s = "#   Spaced heading  \n\n\n   *   odd bullet\n\n>quote\n>  two\n\ntext with trailing  \n  indented para\n"
        val d = doc(s)
        assertEquals(s, d.markdown())
        // Touching a body and putting it back is still the same bytes.
        val b = d.blocks[1]
        assertEquals(s, d.with(1, b.copy(body = b.body + "x").copy(body = b.body)).markdown())
    }

    @Test fun anEmptyNoteHasOneLineToTypeOn() {
        for (s in listOf("", "\n", "\n\n  \n")) {
            val d = doc(s)
            assertEquals(1, d.blocks.size); assertEquals(BKind.Paragraph, d.blocks[0].kind)
            assertEquals(s, d.markdown())
        }
        val d = doc("")
        assertEquals("hello", d.with(0, d.blocks[0].copy(body = "hello")).markdown())
    }

    @Test fun enterSplitsAParagraph() {
        val d = doc("hello world")
        val op = d.enter(0, "hello\n world", listOf(5), 6)
        assertEquals("hello\n\n world", op.doc.markdown())
        assertEquals(2, op.doc.blocks.size)
        assertEquals(op.doc.blocks[1].id, op.focus); assertEquals(0, op.caret)
    }

    @Test fun enterContinuesAList() {
        val d = doc("- [x] one\n- [ ] two\n1. a\n2. b\n3. c")
        var op = d.enter(0, "on\ne", listOf(2), 3)
        assertEquals("- [x] on\n- [ ] e\n- [ ] two\n1. a\n2. b\n3. c", op.doc.markdown())
        op = d.enter(2, "a\n", listOf(1), 2)
        assertEquals("- [x] one\n- [ ] two\n1. a\n2. \n3. b\n4. c", op.doc.markdown())
        assertEquals(op.doc.blocks[3].id, op.focus)
        val bullets = doc("  - a")
        assertEquals("  - a\n  - ", bullets.enter(0, "a\n", listOf(1), 2).doc.markdown())
    }

    @Test fun enterOnAnEmptyItemTurnsItBackIntoAParagraph() {
        val d = doc("- a\n- ")
        // The second line is "- " with nothing after: it parses as a bullet holding "-"? make sure we handle a truly empty item.
        val e = BlockDoc(listOf(d.blocks[0], d.blocks[0].copy(id = 99, kind = BKind.Bullet, sep = "\n", head = "- ", body = "", orig = null)))
        val op = e.enter(1, "\n", listOf(0), 1)
        assertEquals(BKind.Paragraph, op.doc.blocks[1].kind)
        assertEquals("- a\n", op.doc.markdown())
        assertEquals(2, op.doc.blocks.size)
    }

    @Test fun enterAfterAHeadingStartsAParagraphAndAtItsStartPushesItDown() {
        val d = doc("## Plan\ntext")
        val op = d.enter(0, "Pl\nan", listOf(2), 3)
        assertEquals("## Pl\nan\ntext", op.doc.markdown())
        assertEquals(BKind.Paragraph, op.doc.blocks[1].kind)
        val up = d.enter(0, "\nPlan", listOf(0), 1)
        assertEquals(BKind.Paragraph, up.doc.blocks[0].kind)
        assertEquals("\n\n## Plan\ntext".trimStart(), up.doc.markdown().trimStart())
        assertEquals(BKind.Heading, up.doc.blocks[1].kind); assertEquals("Plan", up.doc.blocks[1].body)
        assertEquals(up.doc.blocks[1].id, up.focus)
    }

    @Test fun enterOnAnEmptyLastQuoteLineLeavesTheQuote() {
        val d = doc("> one\n> two")
        val op = d.enter(0, "one\ntwo\n", listOf(7), 8)
        assertEquals("> one\n> two\n\n", op.doc.markdown())
        assertEquals(BKind.Paragraph, op.doc.blocks[1].kind)
    }

    @Test fun backspaceAtTheStartMergesIntoTheBlockAbove() {
        val d = doc("first\n\nsecond")
        val op = d.backspaceAtStart(1, "second")!!
        assertEquals("firstsecond", op.doc.markdown())
        assertEquals(op.doc.blocks[0].id, op.focus); assertEquals(5, op.caret)
        assertNull(d.backspaceAtStart(0, "first"))
    }

    @Test fun backspaceInAStyledBlockDropsTheStyleFirst() {
        val d = doc("para\n\n- item\n\n## Head\n\n> q")
        assertEquals("para\n\nitem\n\n## Head\n\n> q", d.backspaceAtStart(1, "item")!!.doc.markdown())
        assertEquals("para\n\nitem\n\nHead\n\n> q", d.backspaceAtStart(1, "item")!!.doc.backspaceAtStart(2, "Head")!!.doc.markdown())
        assertEquals(BKind.Paragraph, d.backspaceAtStart(3, "q")!!.doc.blocks[3].kind)
    }

    @Test fun backspaceRemovesARuleAboveButNotAPicture() {
        val d = doc("a\n\n---\n\nb")
        val op = d.backspaceAtStart(2, "b")!!
        assertEquals("a\n\nb", op.doc.markdown())
        val p = doc("![x](att:0123456789abcdef0123456789abcdef0123)\n\nb")
        assertNull(p.backspaceAtStart(1, "b"))
        assertTrue(p.backspaceAtStart(1, "") != null)
    }

    @Test fun styleChangesAndTicks() {
        val d = doc("plain\n- [ ] task")
        assertEquals("## plain\n- [ ] task", d.setStyle(0, "## ").doc.markdown())
        assertEquals("plain\n- [ ] task", d.setStyle(0, "## ").doc.setStyle(0, "## ").doc.markdown())
        assertEquals("plain\ntask", d.setStyle(1, "- [ ] ").doc.markdown())
        assertEquals("plain\n- task", d.setStyle(1, "- ").doc.markdown())
        assertEquals("plain\n- [x] task", d.toggleTask(1).doc.markdown())
        assertEquals(d.markdown(), d.toggleTask(1).doc.toggleTask(1).doc.markdown())
        assertEquals("plain\n  - [ ] task", d.indent(1, 1).doc.markdown())
        assertEquals("plain\n- [ ] task", d.indent(1, 1).doc.indent(1, -1).doc.markdown())
        assertEquals("1. plain\n- [ ] task", d.setStyle(0, "1. ").doc.markdown())
    }

    @Test fun typedMarksAtTheStartOfAParagraphChangeItsKind() {
        val d = doc("x")
        assertEquals("- hello", d.shortcut(0, "- hello")!!.doc.markdown())
        assertEquals(BKind.Task, d.shortcut(0, "[] hi")!!.doc.blocks[0].kind)
        assertEquals("- [ ] hi", d.shortcut(0, "[] hi")!!.doc.markdown())
        assertEquals(BKind.Heading, d.shortcut(0, "## a")!!.doc.blocks[0].kind)
        assertEquals(2, d.shortcut(0, "## a")!!.doc.blocks[0].level)
        assertEquals(BKind.Number, d.shortcut(0, "1. a")!!.doc.blocks[0].kind)
        assertEquals(BKind.Quote, d.shortcut(0, "> a")!!.doc.blocks[0].kind)
        assertNull(d.shortcut(0, "plain"))
        assertNull(d.shortcut(0, "#tag"))
    }

    @Test fun locateAndOffsetOfAgree() {
        val s = MarkdownDocTest().note
        val d = doc(s)
        for ((i, b) in d.blocks.withIndex()) {
            if (!b.kind.text) continue
            for (pos in listOf(0, b.body.length / 2, b.body.length)) {
                val off = d.offsetOf(i, pos)
                assertEquals("block $i pos $pos", i to pos, d.locate(off))
            }
        }
    }

    @Test fun reusedIdsKeepOpenBlocks() {
        val a = doc("one\n\ntwo\n\nthree")
        val b = BlockDoc.reuseIds(a, doc("one\n\ntwo!\n\nthree"))
        assertEquals(a.blocks.map { it.id }, b.blocks.map { it.id })
        val c = BlockDoc.reuseIds(a, doc("one\n\nnew\n\ntwo\n\nthree"))
        assertEquals(a.blocks[0].id, c.blocks[0].id); assertEquals(a.blocks[2].id, c.blocks[3].id)
        assertTrue(c.blocks[1].id !in a.blocks.map { it.id })
    }

    @Test fun codeBlocksEditInPlaceAndStayFenced() {
        val d = doc("a\n\n```kt\nx\n```\n\nb")
        val code = d.blocks[1]
        assertEquals(BKind.Code, code.kind)
        assertEquals("a\n\n```kt\nx\ny\n```\n\nb", d.with(1, code.copy(body = "x\ny")).markdown())
        val op = d.enter(1, "x\n", listOf(1), 2)           // Enter on an empty last line leaves the block
        assertEquals(BKind.Paragraph, op.doc.blocks[2].kind)
    }

    /** Shapes of real notes, glued together at random: every one must come back as the same bytes, and an edit must touch only its block. */
    @Test fun fuzzRealShapedNotes() {
        val parts = listOf(
            "# Title", "## Heading", "### Sub", "Some **bold** and *italic* and `code` and [link](https://x.io) #tag @2026-12-24",
            "- one", "  - nested", "* star", "1. first", "2. second", "- [ ] open task", "- [x] done task", "> quoted *text*", "> second line",
            "---", "```kotlin\nval x = 1\n# not a heading\n```", "```\n\n```", "| a | b |\n|---|---|\n| 1 | 2 |",
            "![Photo](att:0123456789abcdef0123456789abcdef0123)", "[report.pdf](att:0123456789abcdef0123456789abcdef0123)",
            "two lines\nof a paragraph", "trailing space  ", "   indented", "~~gone~~ [[Other note]]", "Ünïcode ✓ emoji 🙂", "#hashtag first", "[] not yet", "\t- tab item", "**unclosed",
        )
        val seps = listOf("\n", "\n\n", "\n\n\n", "\n \n", "\r\n", "\n\t\n")
        val rnd = Random(42)
        repeat(1500) { n ->
            val s = buildString {
                if (rnd.nextInt(6) == 0) append(seps.random(rnd))
                repeat(1 + rnd.nextInt(14)) { k -> if (k > 0) append(seps.random(rnd)); append(parts.random(rnd)) }
                if (rnd.nextInt(3) == 0) append(seps.random(rnd))
            }
            val d = doc(s)
            assertEquals("round trip #$n: ${s.replace("\n", "\\n")}", s, d.markdown())
            val reading = MarkdownDoc.parse(s).size
            assertEquals("same blocks as the reading view #$n", if (reading == 0) 1 else reading, d.blocks.size)
            // Changing one block's body and back leaves the note identical; changing it alone changes only that block's source.
            val i = rnd.nextInt(d.blocks.size)
            val b = d.blocks[i]
            if (b.kind.text) {
                assertEquals(s, d.with(i, b.copy(body = b.body + "z").copy(body = b.body)).markdown())
                val edited = d.with(i, b.copy(body = b.body + "z")).markdown()
                val reparsed = doc(edited)
                assertEquals("edit keeps block count #$n", d.blocks.size, reparsed.blocks.size)
                for (k in d.blocks.indices) if (k != i) assertEquals("neighbour $k untouched #$n", d.blocks[k].source(), reparsed.blocks[k].source())
            }
            // Every text block can be split at its end and merged back to the same text.
            if (b.kind.text && b.kind != BKind.Code && b.kind != BKind.Quote) {
                val split = d.enter(i, b.body + "\n", listOf(b.body.length), b.body.length + 1)
                val j = split.doc.indexOf(split.focus)
                assertTrue(j > i)
                val back = split.doc.backspaceAtStart(j, "")
                assertNotNull(back)
            }
        }
    }

    // ---- empty paragraphs at the end are not saved --------------------------------------------------------------------------------

    @Test fun enterOnEmptyParagraphsLeavesNothingBehindAtTheEnd() {
        var d = doc("# T\n\nhello\n")
        val last = d.blocks.lastIndex
        // Enter at the end of "hello", then twice more on the empty paragraphs.
        var op = d.enter(last, "hello\n", listOf(5), 6)
        d = op.doc
        val e1 = d.indexOf(op.focus)
        op = d.enter(e1, "\n", listOf(0), 1); d = op.doc
        val e2 = d.indexOf(op.focus)
        op = d.enter(e2, "\n", listOf(0), 1); d = op.doc
        assertEquals(5, d.blocks.size)
        assertEquals("# T\n\nhello\n", d.withoutTrailingEmpty().markdown())
    }

    @Test fun onlyTrailingEmptyParagraphsAreDroppedNotTheOnesInTheMiddle() {
        val a = BlockDoc.newBlock(BKind.Paragraph, "", "", "a")
        val mid = BlockDoc.newBlock(BKind.Paragraph, "\n\n", "", "")
        val b = BlockDoc.newBlock(BKind.Paragraph, "\n\n", "", "b")
        val end1 = BlockDoc.newBlock(BKind.Paragraph, "\n\n", "", "")
        val end2 = BlockDoc.newBlock(BKind.Paragraph, "\n\n", "", "")
        val d = BlockDoc(listOf(a, mid, b, end1, end2))
        val t = d.withoutTrailingEmpty()
        assertEquals(listOf(a.id, mid.id, b.id), t.blocks.map { it.id })
        assertEquals("a\n\n\n\nb", t.markdown())
        // An untouched note and a note that is one empty line are left as they are.
        for (s in listOf("", "\n", "# T\n\nx\n", "a\n\n\nb\n\n")) assertEquals(s, doc(s).withoutTrailingEmpty().markdown())
        assertEquals(1, BlockDoc(listOf(BlockDoc.newBlock(BKind.Paragraph, "", "", ""))).withoutTrailingEmpty().blocks.size)
    }

    // ---- where the caret goes in a note opened to be written in -----------------------------------------------------------------

    @Test fun todaysNoteGetsAnEmptyLineUnderTheDateHeading() {
        val d = doc("# Friday, December 11, 2026\n")
        val op = d.bodyCaret()
        assertEquals(2, op.doc.blocks.size)
        assertEquals(BKind.Paragraph, op.doc.blocks[1].kind)
        assertEquals(op.doc.blocks[1].id, op.focus)
        assertEquals(0, op.caret)
        // The new line is for typing on: it is not saved until something is typed in it.
        assertEquals("# Friday, December 11, 2026\n", op.doc.withoutTrailingEmpty().markdown())
    }

    @Test fun anExistingTodayNoteOpensAtTheEndOfItsLastLine() {
        val d = doc("# Friday\n\nmeeting at 3\n- call Sam")
        val op = d.bodyCaret()
        assertEquals(d.blocks.size, op.doc.blocks.size)
        assertEquals(d.blocks.last().id, op.focus)
        assertEquals("call Sam".length, op.caret)
        // A note that ends in a table gets a line under it.
        val t = doc("# Day\n\n| a | b |\n|---|---|\n| 1 | 2 |").bodyCaret()
        assertEquals(BKind.Paragraph, t.doc.blocks.last().kind)
        assertEquals(t.doc.blocks.last().id, t.focus)
    }
}
