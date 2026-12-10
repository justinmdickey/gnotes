package com.erisdor.gnotes.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** WCAG contrast of the two themes' text and accent pairs, so a palette edit can't make them unreadable. */
class ThemeContrastTest {
    private fun ratio(a: Color, b: Color): Double {
        val (hi, lo) = listOf(a.luminance().toDouble(), b.luminance().toDouble()).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }

    @Test fun accentIsTheLibadwaitaBlue() {
        for (t in AppTheme.entries) {
            val c = themeColors(t)
            assertEquals(Color(0xFF3584E4), c.accentBg)
            assertEquals(Color(0xFFFFFFFF), c.accentFg)
            assertEquals(Color(0xFF78AEED), c.accent)
        }
    }

    @Test fun adwaitaSurfacesAreLibadwaitaDark() {
        val c = themeColors(AppTheme.Adwaita)
        assertEquals(Color(0xFF222226), c.windowBg); assertEquals(Color(0xFF1D1D20), c.viewBg); assertEquals(Color(0xFF2E2E32), c.headerbarBg)
    }

    @Test fun oledIsPureBlack() {
        val c = themeColors(AppTheme.Oled)
        assertEquals(Color.Black, c.windowBg); assertEquals(Color.Black, c.viewBg)
    }

    @Test fun textAndAccentAreReadableOnEverySurface() {
        for (t in AppTheme.entries) {
            val c = themeColors(t)
            for ((name, bg) in listOf("window" to c.windowBg, "view" to c.viewBg, "raised" to c.raised, "header" to c.headerbarBg)) {
                assertTrue("$t fg on $name", ratio(c.fg, bg) >= 7.0)
                assertTrue("$t accent text on $name", ratio(c.accent, bg) >= 4.5)
                assertTrue("$t secondary text on $name", ratio(c.dimFg.compositeOverOpaque(bg), bg) >= 4.5)
                assertTrue("$t muted text on $name", ratio(c.mutedFg.compositeOverOpaque(bg), bg) >= 4.5)
            }
        }
    }

    /** White on #3584e4 is libadwaita's own pair: 3.8:1, enough for the bold and large text and the glyphs it carries (3:1), not for body text. */
    @Test fun whiteOnAccentFillIsAtLeastThree() {
        assertTrue(ratio(Color.White, themeColors(AppTheme.Adwaita).accentBg) >= 3.0)
    }

    private fun Color.compositeOverOpaque(bg: Color) = this.compositeOver(bg)
}
