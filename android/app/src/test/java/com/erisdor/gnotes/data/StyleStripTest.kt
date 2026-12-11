package com.erisdor.gnotes.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** What the format bar's text-style strip (Title, Heading, Subheading, Body) asks of the block editor: apply the style, keep the same block focused, leave the caret alone. */
class StyleStripTest {
    @Test fun everyStyleKeepsTheFocusedBlockAndTheCaret() {
        val d = BlockDoc.parse("hello world")
        for ((prefix, expect) in listOf("# " to "# hello world", "## " to "## hello world", "### " to "### hello world")) {
            val op = d.setStyle(0, prefix)
            assertEquals(expect, op.doc.markdown())
            assertEquals("same block stays focused", d.blocks[0].id, op.focus)
            assertEquals("caret stays where it was", -1, op.caret)
        }
    }

    @Test fun bodyTurnsAHeadingBackAndKeepsTheCaret() {
        val d = BlockDoc.parse("## Title here")
        val op = d.setStyle(0, "")
        assertEquals("Title here", op.doc.markdown())
        assertEquals(d.blocks[0].id, op.focus)
        assertEquals(-1, op.caret)
    }

    @Test fun switchingBetweenHeadingLevelsIsOneStep() {
        val d = BlockDoc.parse("# One")
        assertEquals("### One", d.setStyle(0, "### ").doc.markdown())
    }
}
