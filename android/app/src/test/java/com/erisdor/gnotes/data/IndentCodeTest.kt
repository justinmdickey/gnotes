package com.erisdor.gnotes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Indent / outdent and code blocks on the block model, always checked through the saved Markdown and a re-read of it. */
class IndentCodeTest {
    private fun doc(s: String) = BlockDoc.parse(s)
    private fun again(d: BlockDoc) = BlockDoc.parse(d.markdown())

    @Test fun indentNestsOneLevelUnderTheLineAbove() {
        val d = doc("- a\n- b\n- c")
        val one = d.indent(1, 1).doc
        assertEquals("- a\n  - b\n- c", one.markdown())
        assertEquals(listOf(0, 1, 0), again(one).blocks.map { it.depth })
        assertFalse("two levels under a top line is not a list", one.canIndent(1, 1))
        assertEquals(one.markdown(), one.indent(1, 1).doc.markdown())
        assertEquals("- a\n- b\n- c", one.indent(1, -1).doc.markdown())
        assertFalse(d.canIndent(1, -1))
        assertEquals(d.markdown(), d.indent(1, -1).doc.markdown())
    }

    @Test fun deeperLinesFollowTheLineAboveAndOutdentWalksBack() {
        val d = doc("- a\n  - b\n  - c")
        assertTrue(d.canIndent(2, 1))
        val deep = d.indent(2, 1).doc
        assertEquals("- a\n  - b\n    - c", deep.markdown())
        assertEquals(listOf(0, 1, 2), again(deep).blocks.map { it.depth })
        assertEquals(d.markdown(), deep.indent(2, -1).doc.markdown())
    }

    @Test fun tasksKeepTheirBoxWhenMoved() {
        val d = doc("- [ ] a\n- [x] b")
        val m = d.indent(1, 1).doc
        assertEquals("- [ ] a\n  - [x] b", m.markdown())
        assertEquals(BKind.Task, again(m).blocks[1].kind)
        assertEquals(1, again(m).blocks[1].depth)
    }

    @Test fun numberedLinesAreCountedAgainOnBothLevels() {
        val d = doc("1. a\n2. b\n3. c")
        val m = d.indent(1, 1).doc
        assertEquals("1. a\n  1. b\n2. c", m.markdown())
        assertEquals("1. a\n2. b\n3. c", m.indent(1, -1).doc.markdown())
        val n = doc("1. a\n  1. x\n  2. y\n2. b").indent(2, -1).doc
        assertEquals("1. a\n  1. x\n2. y\n3. b", n.markdown())
    }

    @Test fun onlyListLinesMove() {
        val d = doc("plain\n\n> quote")
        assertFalse(d.canIndent(0, 1)); assertFalse(d.canIndent(1, 1))
        assertEquals(d.markdown(), d.indent(0, 1).doc.markdown())
    }

    @Test fun aParagraphBecomesACodeBlockAndBack() {
        val d = doc("intro\n\nlet x = 1\nlet y = 2\n\nend")
        val c = d.toggleCode(1).doc
        assertEquals("intro\n\n```\nlet x = 1\nlet y = 2\n```\n\nend", c.markdown())
        val r = again(c)
        assertEquals(BKind.Code, r.blocks[1].kind); assertEquals("let x = 1\nlet y = 2", r.blocks[1].body)
        assertEquals(d.markdown(), c.toggleCode(1).doc.markdown())
    }

    @Test fun listLinesAndHeadingsConvertToo() {
        val d = doc("- a\n- b\n- c")
        val c = d.toggleCode(1, "kotlin").doc
        assertEquals("- a\n\n```kotlin\nb\n```\n- c", c.markdown())
        assertEquals("kotlin", again(c).let { it.langOf(it.blocks[1]) })
        assertEquals(listOf(BKind.Bullet, BKind.Code, BKind.Bullet), again(c).blocks.map { it.kind })
        val h = doc("## Title").toggleCode(0).doc
        assertEquals("```\nTitle\n```", h.markdown())
    }

    @Test fun aSelectionInsideOneLineConvertsTheWholeBlock() {
        val d = doc("before middle after")
        assertEquals("```python\nbefore middle after\n```", d.wrapCode(0, 7, 13, "python").doc.markdown())
        assertEquals("```\nbefore middle after\n```", d.wrapCode(0, 3, 3).doc.markdown())
        assertEquals(1, d.wrapCode(0, 7, 13).doc.blocks.size)
    }

    @Test fun aSelectionOverSeveralLinesWrapsExactlyThoseLines() {
        val d = doc("one\ntwo\nthree\nfour")
        val op = d.wrapCode(0, 5, 9)
        assertEquals("one\n\n```\ntwo\nthree\n```\n\nfour", op.doc.markdown())
        val r = again(op.doc)
        assertEquals(listOf(BKind.Paragraph, BKind.Code, BKind.Paragraph), r.blocks.map { it.kind })
        assertEquals("two\nthree", r.blocks[1].body)
        assertEquals(BKind.Code, op.doc.blocks[op.doc.indexOf(op.focus)].kind)
        assertEquals("```\none\ntwo\n```\n\nthree\nfour", d.wrapCode(0, 0, 6).doc.markdown())
        assertEquals("```\none\ntwo\nthree\nfour\n```", d.wrapCode(0, 1, 18).doc.markdown())
    }

    @Test fun aSelectionOverSeveralBlocksWrapsExactlyThoseBlocks() {
        val d = doc("intro\n\nalpha\n\n- beta\n\ngamma\n\noutro")
        val op = d.wrapBlocks(1, 3)
        assertEquals("intro\n\n```\nalpha\nbeta\ngamma\n```\n\noutro", op.doc.markdown())
        val r = again(op.doc)
        assertEquals(listOf(BKind.Paragraph, BKind.Code, BKind.Paragraph), r.blocks.map { it.kind })
        assertEquals("alpha\nbeta\ngamma", r.blocks[1].body)
    }

    @Test fun theLanguageLabelIsRewrittenInPlace() {
        val d = doc("```\nx\n```")
        val k = d.setLang(0, "rust").doc
        assertEquals("```rust\nx\n```", k.markdown())
        assertEquals("rust", k.langOf(again(k).blocks[0]))
        assertEquals("```text\nx\n```", k.setLang(0, "text").doc.markdown())
        assertEquals("```\nx\n```", k.setLang(0, "").doc.markdown())
        assertEquals("```\nx\n```", doc("~~~\nx\n~~~").setLang(0, "").doc.markdown().replace("~~~", "```"))
    }

    @Test fun codeWithFencesInItGetsALongerFence() {
        val c = doc("use ``` to fence").toggleCode(0).doc
        assertEquals("````\nuse ``` to fence\n````", c.markdown())
        assertEquals("use ``` to fence", again(c).blocks[0].body)
    }

    @Test fun everyWebLanguageIsOffered() {
        assertEquals(26, BlockDoc.CODE_LANGS.size)
        for ((id, _) in BlockDoc.CODE_LANGS) {
            val m = doc("x").toggleCode(0, id).doc.markdown()
            assertEquals(id, BlockDoc.parse(m).let { it.langOf(it.blocks[0]) })
        }
    }
}
