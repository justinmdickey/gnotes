package com.erisdor.gnotes.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.erisdor.gnotes.data.RichText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards that the reading view and the rich editor draw a note the same way: both take their looks from [NoteStyle], [NoteShape] and
 * [MdType], and those hold the design-system values (docs/design/DESIGN-SYSTEM.md, DIVERGENCES.md section 1).
 */
class NoteStyleTest {
    private fun styled(src: String, dark: Boolean): AnnotatedString = RichStyle(gnotesColors(dark, AccentColor.DEFAULT)).filter(AnnotatedString(src)).text

    @Test fun bodyIs17spAt155() {
        assertEquals(17.sp, MdType.body.fontSize)
        assertEquals(17.sp * 1.55f, MdType.body.lineHeight)
    }

    @Test fun headingsFollowTheTokenScale() {
        assertEquals(17.sp * 1.75f, MdType.heading(1).fontSize)
        assertEquals(17.sp * 1.35f, MdType.heading(2).fontSize)
        assertEquals(17.sp * 1.12f, MdType.heading(3).fontSize)
        assertEquals(800, MdType.heading(1).fontWeight!!.weight)
        assertEquals(800, MdType.heading(2).fontWeight!!.weight)
        assertEquals(700, MdType.heading(3).fontWeight!!.weight)
    }

    @Test fun shapesMatchTheSpec() {
        assertEquals(20.dp, NoteShape.checkbox)
        assertEquals(3.dp, NoteShape.quoteBar)
        assertEquals(9.dp, NoteShape.codeRadius)
    }

    @Test fun quoteIsDimAndUpright() {
        for (t in listOf(true, false)) {
            val c = gnotesColors(t, AccentColor.DEFAULT)
            val q = NoteStyle(c).quote
            assertEquals(c.dimFg, q.color)
            assertNull(q.fontStyle)
            assertNotEquals(FontStyle.Italic, q.fontStyle)
        }
    }

    @Test fun listMarkersAreDim() {
        for (t in listOf(true, false)) {
            val c = gnotesColors(t, AccentColor.DEFAULT)
            assertEquals(c.dimFg, NoteStyle(c).marker.color)
            assertEquals(c.dimFg, NoteStyle(c).number.color)
        }
    }

    @Test fun codeAndTagsUseTheTokenFills() {
        for (t in listOf(true, false)) {
            val c = gnotesColors(t, AccentColor.DEFAULT)
            assertEquals(c.codeBg, NoteStyle(c).code.background)
            assertEquals(c.accentSoft, NoteStyle(c).tag.background)
        }
    }

    /** The editor must style each piece with the shared source, not its own values. */
    @Test fun editorUsesTheSharedStyles() {
        for (t in listOf(true, false)) {
            val c = gnotesColors(t, AccentColor.DEFAULT); val ns = NoteStyle(c)
            val src = "a `code` and #tag\n> quote\n- [x] done"
            val s = styled(src, t)
            fun has(style: androidx.compose.ui.text.SpanStyle) = s.spanStyles.any { it.item == style }
            assertTrue("code", has(ns.code))
            assertTrue("tag", has(ns.tag))
            assertTrue("quote", has(ns.quote))
            assertTrue("done", has(ns.done))
        }
    }

    /** Boxes are drawn over a blank placeholder, so no glyph box can show through and differ from the round one. */
    @Test fun checkboxesAreNeverAGlyph() {
        val s = styled("- [ ] a\n- [x] b", true)
        assertTrue(RichText.BOX !in s.text)
        assertTrue("☑" !in s.text)
        assertEquals(2, s.text.count { it == RichStyle.PLACEHOLDER })
    }
}
