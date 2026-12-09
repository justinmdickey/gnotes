package com.erisdor.gnotes.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownStyleTest {
    @Test fun headingLevels() {
        assertEquals(1, MarkdownStyle.headingLevel("# Title"))
        assertEquals(3, MarkdownStyle.headingLevel("### Three"))
        assertEquals(0, MarkdownStyle.headingLevel("#tag"))
        assertEquals(0, MarkdownStyle.headingLevel("####### seven"))
        assertEquals(0, MarkdownStyle.headingLevel("plain"))
    }
    @Test fun listMarks() {
        assertEquals(2, MarkdownStyle.listMark("- item"))
        assertEquals(6, MarkdownStyle.listMark("- [ ] task"))
        assertEquals(6, MarkdownStyle.listMark("- [x] done"))
        assertEquals(4, MarkdownStyle.listMark("  * x"))
        assertEquals(0, MarkdownStyle.listMark("-nope"))
    }
}
