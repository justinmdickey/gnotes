package com.erisdor.gnotes.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    private val style = MarkdownStyle(androidx.compose.ui.graphics.Color.Gray, androidx.compose.ui.graphics.Color.Blue)

    @Test fun displayWithoutLinksKeepsTheTextAndStyles() {
        val d = style.display("# Hi\n- **b**")
        assertEquals("# Hi\n- **b**", d.text)
        assertTrue(d.styles.isNotEmpty())
        assertTrue(d.styles.all { it.start < it.end && it.end <= d.text.length })
    }

    @Test fun displayShowsAttachmentLinksAsLabelsAndStylesFollow() {
        val d = style.display("see ![Photo](att:11111111-2222-3333-4444-555555555555) #tag")
        assertEquals("see Photo #tag", d.text)
        assertTrue(d.styles.all { it.end <= d.text.length })
        val link = d.styles.first { it.item.textDecoration == androidx.compose.ui.text.style.TextDecoration.Underline }
        assertEquals("Photo", d.text.substring(link.start, link.end))
        val tag = d.styles.first { it.item.color == androidx.compose.ui.graphics.Color.Blue && it.item.textDecoration == null }
        assertEquals("#tag", d.text.substring(tag.start, tag.end))
    }
}
