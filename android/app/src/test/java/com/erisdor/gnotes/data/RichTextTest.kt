package com.erisdor.gnotes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RichTextTest {
    private val samples = mapOf(
        "headings" to "# Title\n\n## Sub heading\nplain text\n#tag line\n",
        "lists" to "- one\n- two\n  - nested\n* star\n+ plus\n1. first\n2) second\n",
        "checklist" to "- [ ] buy milk\n- [x] done **bold** thing\n  - [X] nested\n",
        "links" to "see [the site](https://example.com/a?b=1) and https://example.org/x. ![pic](att:0123456789abcdef0123456789abcdef0123) [file](att:0123456789abcdef0123456789abcdef0123)\n",
        "wikilinks" to "link [[Other note]] and [[Other note|alias]] and ![[embed]]\n",
        "code" to "inline `a*b*c` and ``x`y``\n\n```kotlin\nval a = **not bold**\n# not heading\n```\nafter\n",
        "table" to "| a | b |\n|---|---|\n| 1 | 2 |\n| 3 | 4 |\n\nafter table\n",
        "frontmatter" to "---\ntitle: X\ntags: [a, b]\n---\n# Body\n- [ ] task @2026-12-24 14:30 every week\n",
        "quote" to "> quoted *it*\n>> deeper\n\n---\n~~gone~~ and _it_ and __b__\n",
        "odd" to "**unclosed and ` stray\n\n\n  trailing spaces  \n[] not yet\n",
        "empty" to "",
    )

    @Test fun everySampleReconstructsByteForByte() {
        for ((name, s) in samples) {
            val m = RichText.build(s)
            assertEquals("reconstruct $name", s, m.reconstruct())
            assertEquals("contiguous $name", s.length, m.segs.lastOrNull()?.oe ?: 0)
            var o = 0; var d = 0
            for (g in m.segs) { assertEquals("gap $name", o, g.os); assertEquals("dgap $name", d, g.ds); o = g.oe; d = g.de }
            assertEquals("display length $name", m.display.length, d)
        }
    }

    @Test fun offsetsMapBothWaysAndStayInBounds() {
        for ((name, s) in samples) {
            val m = RichText.build(s)
            var last = -1
            for (o in 0..s.length) {
                val d = m.toDisplay(o)
                assertTrue("$name display in range", d in 0..m.display.length)
                assertTrue("$name monotone", d >= last); last = d
                assertTrue("$name back in range", m.toOriginal(d) in 0..s.length)
            }
            for (d in 0..m.display.length) assertTrue(m.toOriginal(d) in 0..s.length)
        }
    }

    @Test fun marksAreHiddenAndGlyphsDrawn() {
        val m = RichText.build("# Hi\n- **a** [x](http://u.io)\n- [x] done")
        assertEquals("Hi\n${RichText.BULLET} a x\n${RichText.BOX}  done", m.display)
        assertEquals(1, m.boxes.size); assertTrue(m.boxes[0].done)
        assertEquals(RichText.RULE_GLYPH.length, 1)
    }

    @Test fun anUneditedChangeCallbackIsANoOp() {
        for ((name, s) in samples) {
            val e = Edit(s, minOf(2, s.length))
            assertEquals(name, e.text, RichEdit.afterChange(e, e).edit.text)
        }
    }

    @Test fun boldOnThenOffIsIdentical() {
        val s = "hello brave world"
        val on = RichEdit.toggleInline(Edit(s, 6, 11), "**")
        assertEquals("hello **brave** world", on.text)
        val off = RichEdit.toggleInline(Edit(on.text, on.start, on.end), "**")
        assertEquals(s, off.text)
    }

    @Test fun doubleCheckboxToggleIsIdentical() {
        val s = "- [ ] a\n- [x] b\n"
        val m = RichText.build(s)
        val b = m.boxes[0]
        val once = MarkdownEdit.toggleCheckboxAt(s, b.box)!!.text
        assertTrue(once != s)
        assertEquals(s, MarkdownEdit.toggleCheckboxAt(once, b.box)!!.text)
    }

    @Test fun backspaceAfterABlockMarkRemovesTheWholeMark() {
        val old = Edit("# Title", 2)
        val new = Edit("#Title", 1)
        assertEquals("Title", RichEdit.afterChange(old, new).edit.text)
        val bul = Edit("- item", 2)
        assertEquals("item", RichEdit.afterChange(bul, Edit("-item", 1)).edit.text)
    }

    @Test fun bracketsTypedAtLineStartBecomeAChecklistItem() {
        val r = RichEdit.afterChange(Edit("[]", 2), Edit("[] ", 3))
        assertEquals("- [ ] ", r.edit.text); assertEquals(6, r.edit.start)
    }

    @Test fun tablesRefuseEdits() {
        val s = "| a | b |\n|---|---|\n| 1 | 2 |"
        val r = RichEdit.afterChange(Edit(s, 4), Edit(s.substring(0, 4) + "X" + s.substring(4), 5))
        assertEquals(s, r.edit.text); assertEquals(RichEdit.TABLE_MESSAGE, r.blocked)
    }
}
