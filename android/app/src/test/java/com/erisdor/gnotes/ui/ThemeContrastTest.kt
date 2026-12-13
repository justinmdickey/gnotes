package com.erisdor.gnotes.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** WCAG contrast of text and accent pairs for both themes and every swatch, so a palette edit can't make them unreadable. */
class ThemeContrastTest {
    private fun ratio(a: Color, b: Color): Double {
        val (hi, lo) = listOf(a.luminance().toDouble(), b.luminance().toDouble()).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }

    @Test fun darkIsOledBlackAndLightIsTheSuiteGrey() {
        assertEquals(Color(0xFF000000), gnotesColors(true, AccentColor.DEFAULT).windowBg)
        assertEquals(Color(0xFFF1F1EE), gnotesColors(false, AccentColor.DEFAULT).windowBg)
    }

    @Test fun goldStaysBrightInLight() {
        assertEquals(Color(0xFFE9B949), gnotesColors(false, AccentColor.DEFAULT).accent)
    }

    @Test fun textIsReadableOnEverySurface() {
        for (dark in listOf(true, false)) {
            val c = gnotesColors(dark, AccentColor.DEFAULT)
            for ((name, bg) in listOf("window" to c.windowBg, "side" to c.sidebarBg, "raised" to c.raised)) {
                assertTrue("$dark fg on $name", ratio(c.fg, bg) >= 7.0)
                assertTrue("$dark secondary on $name", ratio(c.dimFg.compositeOver(bg), bg) >= 4.5)
                assertTrue("$dark muted on $name", ratio(c.mutedFg.compositeOver(bg), bg) >= 3.0)
            }
        }
    }

    @Test fun accentTextIsReadableOnDarkSurfacesForEverySwatch() {
        for ((name, argb) in AccentColor.SWATCHES) {
            val c = gnotesColors(true, argb)
            assertTrue("$name on black", ratio(c.accent, c.windowBg) >= 4.5)
        }
    }

    @Test fun onAccentIsReadableOnTheFill() {
        for (dark in listOf(true, false)) for ((name, argb) in AccentColor.SWATCHES) {
            val c = gnotesColors(dark, argb)
            assertTrue("$name $dark", ratio(c.accentFg, c.accentBg) >= 4.5)
        }
    }
}
